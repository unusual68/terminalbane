package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR85s · 2026-10-23】左键攻击方式之一：**只改血**（{@link BaneConfig.LeftClickMode#HEALTH_ONLY}）。
 *
 * <p><b>为什么要这个模式</b>：面对「血量被藏在别处 / 死亡链被架空」的对手（本轮测试靶
 * healthtestentity 的 Tier1~4 就是这样：getHealth/isAlive/isDeadOrDying 全被 mixin 接管，
 * hurt 每次最多扣 10 且每 10 tick 只能挨一下、最低 1 点），全链处决会把「拆甲 / 破壁 / 写血 / die / 除名」
 * 一次性全打出去——**打死了也说不清是哪一步起的作用**。只改血把变量收到一个：
 * 只写血量，然后看 getHealth 读不回 0，就知道「血压根没写进去」；读回 0 却不死，
 * 就知道「血写进去了、死亡链被架空」。
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>只做血量写入（{@code setHealth} + {@link HealthFieldProbe} 行为指纹字段写）；
 *       不 {@code die()}、不除名、不拆甲、不触发掉落/死亡事件；</li>
 *   <li>写自己人/对手都要过 {@link Suppressor#enterBypass()}（否则被自家血量闸门取消）；</li>
 *   <li>未就绪（{@link ReadyGate#lethalOk()} 假）时不写——与全链处决同口径；</li>
 *   <li>异常一律吞掉并计数，绝不把异常抛回 tick 路径。</li>
 * </ul>
 */
public final class HealthOnlyAttack {

    /** 只改血命中次数（自证）。 */
    private static final AtomicLong HITS = new AtomicLong();
    /** 只改血判定为「已死」的次数。 */
    private static final AtomicLong DEAD = new AtomicLong();
    private static volatile String last = "无";
    /** 【CR85s】2 tick 后复核：只改血在“每 tick 回夹”的靶子上会当场假死，必须晚一拍再读一次。 */
    private static final Queue<Pending> PENDING = new ConcurrentLinkedQueue<Pending>();
    private static final AtomicLong BOUNCED = new AtomicLong();

    // ────────────────────────────── 只改血·钉死（HEALTH_PIN）──────────────────────────────
    /** 钉血目标：每 tick 末把血写 0，连续 20 tick 让原版 deathTime 走到 20 ⇒ remove(KILLED)。 */
    private static final java.util.Map<UUID, Pin> PINS = new java.util.concurrent.ConcurrentHashMap<UUID, Pin>();

    /** 【CR88m】热路径短路：没有任何钉血目标时，HealthPin 的两个 mixin 不必过 MixinGate。
     *  异常时返回 true（保守：宁可不跳过，也不能把保护跳过）。 */
    public static boolean armed() {
        try {
            return !PINS.isEmpty();
        } catch (Throwable t) {
            return true;
        }
    }

    /** 钉血成功移除计数。 */
    private static final AtomicLong PINNED_KILLED = new AtomicLong();
    /** 钉血失败（时间到仍在）计数。 */
    private static final AtomicLong PINNED_FAILED = new AtomicLong();
    /** 【CR87g】超时后强制死亡（deathTime/tickDeath/remove 兜底）成功计数。 */
    private static final AtomicLong PINNED_FORCED = new AtomicLong();
    /** 钉血兜底 tick 上限（原版 deathTime 阈值是 20）。 */
    private static final int PIN_TICKS = 30;
    /** HEAD 钉血的重入闸（writeZero 里的探测会再读 getHealth，绝不能递归）。 */
    private static final ThreadLocal<Boolean> IN_PIN = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final class Pin {
        final UUID id;
        final ServerLevel level;
        final String type;
        int ticks = PIN_TICKS;

        Pin(UUID id, ServerLevel level, String type) {
            this.id = id;
            this.level = level;
            this.type = type;
        }
    }

    private static final class Pending {
        final UUID id;
        final ServerLevel level;
        final String type;
        final float before;
        final float immediate;
        int ticks = 2;

        Pending(UUID id, ServerLevel level, String type, float before, float immediate) {
            this.id = id;
            this.level = level;
            this.type = type;
            this.before = before;
            this.immediate = immediate;
        }
    }

    private HealthOnlyAttack() {
    }

    /** 由 {@link GuardTicker#tick(MinecraftServer)} 每 tick 调用（2 tick 后复核）。 */
    static void afterTick(MinecraftServer server) {
        if (PENDING.isEmpty()) {
            return;
        }
        try {
            for (Pending p = PENDING.peek(); p != null; p = PENDING.peek()) {
                if (p.ticks-- > 0) {
                    break; // 队列按提交顺序，队头没到点 => 后面也没到
                }
                PENDING.poll();
                float after = Float.NaN;
                boolean removed = true;
                try {
                    Entity e = find(p.level, p.id);
                    removed = e == null || e.isRemoved();
                    if (e instanceof LivingEntity le) {
                        after = le.getHealth();
                    }
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.verify", t);
                }
                boolean bounced = !removed && !(after <= 0.0F);
                if (bounced) {
                    BOUNCED.incrementAndGet();
                }
                GuardEvents.reportThrottled("healthOnlyAfter",
                        "[只改血·2 tick 后] " + p.type + " 血 " + trim(p.before) + " → 即时 " + trim(p.immediate)
                                + " → 复核 " + (removed ? "已不在世界" : trim(after))
                                + (bounced ? "｜★回夹（目标自己把血写回去了）" : ""));
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.afterTick", t);
        }
    }

    private static Entity find(ServerLevel level, UUID id) {
        try {
            for (Entity e : level.getAllEntities()) {
                if (e != null && id.equals(e.getUUID())) {
                    return e;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.find", t);
        }
        return null;
    }

    /**
     * 对目标执行一次「只改血」。
     *
     * @return true = 写完血后读回 ≤ 0 或已进入死亡态（血生效）；false = 血没落下去/不适用
     */
    public static boolean strike(Entity entity, Player player) {
        if (!(entity instanceof LivingEntity living)) {
            return false;
        }
        float before = 0.0F;
        float after = 0.0F;
        int fields = 0;
        // 【CR85x · 2026-10-23】★绝不在客户端写血★
        //   实机证据（19:54 局）：客户端实体也被钉名单命中 ⇒ 客户端每 tick 做反射/换表，
        //   getHealth 被写成 0 ⇒ 客户端把实体当“已死”（不再正常渲染/追踪），
        //   玩家看到的是旧位置的模型，而真正判定箱在服务端位置 ⇒ “只能打旁边的空气”。
        //   客户端还会因此长时间不 tick（K 键界面打不开）。所有写血只在服务端做。
        if (living.level() == null || living.level().isClientSide()) {
            return false;
        }
        byte[] prev = Suppressor.enterBypass();
        try {
            if (!ReadyGate.lethalOk()) {
                GuardEvents.reportThrottled("healthOnlyNotReady",
                        "[只改血] 游戏尚未就绪 ⇒ 本次不写血（与全链处决同口径）");
                return false;
            }
            before = living.getHealth();
            try {
                living.setHealth(0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.setHealth", t);
            }
            // 行为指纹：不点名任何对手，试探哪个字段/同步项真的驱动 getHealth，然后把它写成 0
            try {
                fields = HealthFieldProbe.writeHealth(living, 0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.probe", t);
            }
            // 【CR87h】自定义生命（如 DiexvCreeperEntity 的 haveDiexv/giveDiexv）：
            //   它的死亡判定不看 getHealth，必须把自定义生命也清零。
            try {
                if (CustomLifeProbe.zero(living)) {
                    fields++;
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.customLife", t);
            }
            // 【CR85v】“面板外血量”（omnimobs BossEntity 被自家 coremod 改成读 HealthManager 静态表）：
            //   原版血量写完也读不回来 ⇒ 必须把它的表也清零（只改血、不触发自毁/删除）
            try {
                if (OmniHealthBreaker.zeroHealthOnly(living)) {
                    fields++;
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.panel", t);
            }
            after = living.getHealth();
            boolean dead = after <= 0.0F || living.isDeadOrDying() || living.isRemoved();
            HITS.incrementAndGet();
            if (dead) {
                DEAD.incrementAndGet();
            }
            last = typeName(living) + " 血 " + trim(before) + "→即时" + trim(after)
                    + "（字段写 " + fields + "）" + (dead ? "｜即时已死" : "｜仍活");
            GuardEvents.reportThrottled("healthOnlyHit", "[只改血] " + last
                    + "（2 tick 后自动复核；对“每 tick 回夹”的靶子即时值不算数）");
            // 2 tick 后复核（由 GuardTicker 驱动）：把「当场写下去」与「下一 tick 被目标写回」分开
            try {
                if (living.level() instanceof ServerLevel sl) {
                    PENDING.offer(new Pending(living.getUUID(), sl, typeName(living), before, after));
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.enqueue", t);
            }
            return dead;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.strike", t);
            return false;
        } finally {
            Suppressor.exitBypass(prev);
        }
    }

    // ────────────────────────────── 只改血·钉死 ──────────────────────────────

    /**
     * 【CR85s2】**只改血·钉死**：把目标的血每 tick 钉回 0，靠原版 `tickDeath` 的 deathTime 机制移除它。
     *
     * <p><b>为什么这样能杀</b>（原版事实，javap 核过 LivingEntity）：
     * <ul>
     *   <li>`baseTick()` 每 tick 检查 `isDeadOrDying()`，为真且实体在 ticking 区块 ⇒ `tickDeath()`；</li>
     *   <li>`tickDeath()` 把 `deathTime` 加 1；到 20 ⇒ `broadcastEntityEvent(60)` + `remove(KILLED)`。</li>
     * </ul>
     * 目标自己的 tick 每 tick 把血“回夹”到 ≥1，但它是在 `super.tick()` **之后**才写回；
     * 我们在**服务端 tick 末**再写 0 ⇒ 下一 tick 的 `baseTick` 每次都看到 0 ⇒ deathTime 连续 +1 ⇒ 20 tick 被移除。
     *
     * <p><b>怎么对“血藏在别处”的目标也生效</b>：反射调用它自己的 `writeProtectedHealth(float)`
     * （这个靶模组 Tier1~4 都实现了它，内部会把**全部存储层**一起写：字段/Map/AES/原生桥/堆外缓冲/同步项），
     * 再叠加 `setHealth(0)` + `HealthFieldProbe`（防其它实现没这个方法）。
     *
     * <p>纪律：仍然**不调用 die()/discard()/remove()** —— 移除是原版 deathTime 自己做的；
     * 我们只做“写血”这一件事。
     */
    public static boolean strikePin(Entity entity, Player player) {
        if (!(entity instanceof LivingEntity living)) {
            return false;
        }
        try {
            if (!ReadyGate.lethalOk()) {
                GuardEvents.reportThrottled("healthPinNotReady",
                        "[只改血·钉死] 游戏尚未就绪 ⇒ 不起钉（与全链处决同口径）");
                return false;
            }
            if (living.level() == null || living.level().isClientSide()) {
                return false; // 【CR85x】客户端不写血（见 strike 顶部注释）
            }
            if (!(living.level() instanceof ServerLevel sl)) {
                return false;
            }
            // 【CR87g】pin-only 接管：无条件登记（不再看全局 healthTakeover）。
            //   表值 0 + PINNED 写拒绝 ⇒ 目标 m_8119_ 的 setHealth(1) 回填不再生效。
            try {
                HealthTakeover.beginPin(living);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.takeoverBegin", t);
            }
            writeZero(living);
            PINS.put(living.getUUID(), new Pin(living.getUUID(), sl, typeName(living)));
            HITS.incrementAndGet();
            GuardEvents.reportThrottled("healthPinStart",
                    "[只改血·钉死] 已起钉：" + typeName(living) + "｜每 tick 末写血 0，"
                            + "等原版 deathTime 走满 20 tick（最多 " + PIN_TICKS + " tick）");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.strikePin", t);
            return false;
        }
    }

    /**
     * 【CR85u】由 {@code LivingEntityHealthPinMixin} 在 `baseTick()` 的 HEAD 调用（死亡检查之前）。
     * 不在钉名单 ⇒ 立即返回（每个实体每 tick 一次 Map 查询；钉名单为空时连查询都不做）。
     */
    public static void beforeBaseTick(Object self) {
        if (PINS.isEmpty()) {
            return;
        }
        if (!(self instanceof LivingEntity living)) {
            return;
        }
        // 【CR85x】客户端实体也可能命中同一 UUID —— 这里直接跳过，绝不写客户端血量
        if (living.level() == null || living.level().isClientSide()) {
            return;
        }
        try {
            if (!PINS.containsKey(living.getUUID())) {
                return;
            }
            if (Boolean.TRUE.equals(IN_PIN.get())) {
                return;
            }
            IN_PIN.set(Boolean.TRUE);
            try {
                writeZero(living);
            } finally {
                IN_PIN.set(Boolean.FALSE);
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.beforeBaseTick", t);
        }
    }

    /** 服务端 tick 末（GuardTicker）调用：把钉住的每个目标血写 0，并检查是否已被原版移除。 */
    static void pinTick(MinecraftServer server) {
        if (PINS.isEmpty()) {
            return;
        }
        try {
            for (Pin p : new java.util.ArrayList<Pin>(PINS.values())) {
                Entity e = find(p.level, p.id);
                if (e == null || e.isRemoved()) {
                    PINS.remove(p.id);
                    PINNED_KILLED.incrementAndGet();
                    GuardEvents.reportThrottled("healthPinKilled",
                            "[只改血·钉死] " + p.type + " 已被移除（原版 deathTime 机制，剩余 "
                                    + p.ticks + " tick）｜累计 " + PINNED_KILLED.get());
                    // 【2026-10-25 修 diexv 残影】原版 deathTime 移除通常会发移除包；但 diexv 的
                    //   EntityMixin 会 cancel setRemoved（haveDiexv>0），客户端模型留下。
                    //   记进 GHOSTS，让客户端 EntityPurgeClient 按 UUID 强制摘掉；DeepCleanup 补移除包/清容器。
                    try {
                        if (e != null) {
                            GhostRegistry.rememberGhost(e);
                            DeepCleanup.onRemoved(e);
                        } else {
                            GhostRegistry.rememberGhost(p.id, p.type);
                        }
                    } catch (Throwable ignored) {
                        /* 允许：清理失败不影响击杀结果 */
                    }
                    HealthTakeover.end(p.id);
                    continue;
                }
                if (e instanceof LivingEntity le) {
                    writeZero(le);
                }
                if (--p.ticks <= 0) {
                    // 【CR87g 第三层】30 tick 还没被原版 deathTime 移除 ⇒ 强制死亡兜底。
                    //   先设 deathTime=20 + 调 tickDeath；仍不 removed 就 remove(KILLED)。
                    boolean forced = false;
                    if (e instanceof LivingEntity leForce) {
                        forced = forceDeath(leForce);
                    }
                    PINS.remove(p.id);
                    HealthTakeover.end(p.id);
                    if (forced) {
                        PINNED_FORCED.incrementAndGet();
                        // 强制移除同样可能被 diexv 的 setRemoved mixin 挡住 ⇒ 走客户端幽灵清理。
                        try {
                            GhostRegistry.rememberGhost(e);
                            DeepCleanup.onRemoved(e);
                        } catch (Throwable ignored) {
                            /* 允许：清理失败不影响击杀结果 */
                        }
                        GuardEvents.reportThrottled("healthPinForced",
                                "[只改血·钉死·兜底] " + p.type + " 超时后强制移除"
                                        + "（deathTime/tickDeath/remove）｜累计兜底 " + PINNED_FORCED.get());
                        continue;
                    }
                    PINNED_FAILED.incrementAndGet();
                    float after = e instanceof LivingEntity le2 ? le2.getHealth() : Float.NaN;
                    String diag = "";
                    try {
                        float prot = e instanceof LivingEntity le3 ? protectedHealthOf(le3) : Float.NaN;
                        boolean dod = e instanceof LivingEntity le3 && le3.isDeadOrDying();
                        boolean alive = e.isAlive();
                        int dt = deathTimeOf(e);
                        diag = "｜deathTime=" + dt + "｜isDeadOrDying=" + dod + "｜isAlive=" + alive
                                + "｜protected=" + trim(prot)
                                + "｜写入器=" + healthWritersOf(e.getClass()).length
                                + "｜pos=" + e.blockPosition().toShortString();
                    } catch (Throwable ignored) {
                        /* 允许：诊断字段取不到就不显示 */
                    }
                    GuardEvents.reportThrottled("healthPinFailed",
                            "[只改血·钉死] " + p.type + " 超时仍在（血=" + trim(after) + "）" + diag
                                    + " ⇒ 血的读取层没被写穿，或原版 deathTime 没推进"
                                    + "｜累计失败 " + PINNED_FAILED.get());
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.pinTick", t);
        }
    }

    /** 读原版 deathTime（f_20919_）；取不到返回 -1。 */
    private static int deathTimeOf(Entity e) {
        try {
            Class<?> k = e.getClass();
            int guard = 0;
            while (k != null && guard++ < 16) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if ("f_20919_".equals(f.getName())) {
                        f.setAccessible(true);
                        return f.getInt(e);
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
            /* 允许：字段名随映射变化时静默 */
        }
        return -1;
    }

    /**
     * 【CR87g 第三层】**强制死亡兜底**：30 tick 还没被原版 deathTime 移除时使用。
     * <p>顺序：① deathTime=20；② 反射调 `m_6153_`（tickDeath）；③ 仍 removed=false ⇒ `remove(KILLED)`。
     * 只对已进入钉血名单的目标调用；正常实体永远走不到这里。
     *
     * @return true = 目标已 removed（或强制移除成功）
     */
    private static boolean forceDeath(LivingEntity e) {
        try {
            if (e == null) {
                return false;
            }
            if (e.isRemoved()) {
                return true;
            }
            // 【CR87h】兜底前再清一次自定义生命：否则 haveDiexv()>0 仍会 cancel tickDeath/remove。
            try {
                CustomLifeProbe.zero(e);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.forceDeath.customLife", t);
            }
            boolean set = setDeathTimeOf(e, 20);
            boolean ticked = invokeTickDeath(e);
            boolean removed = e.isRemoved();
            if (!removed) {
                try {
                    e.remove(Entity.RemovalReason.KILLED);
                } catch (Throwable t) {
                    SilentWatch.note("HealthOnlyAttack.forceDeath.remove", t);
                }
                removed = e.isRemoved();
            }
            GuardEvents.reportThrottled("healthPinForce:" + e.getUUID(),
                    "[只改血·钉死·兜底] " + typeName(e) + " 强制死亡：deathTime=" + set
                            + "｜tickDeath=" + ticked + "｜removed=" + removed);
            return removed;
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.forceDeath", t);
            return false;
        }
    }

    /** 反射写原版 deathTime（f_20919_）。 */
    private static boolean setDeathTimeOf(Entity e, int value) {
        try {
            Class<?> k = e.getClass();
            int guard = 0;
            while (k != null && guard++ < 16) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if ("f_20919_".equals(f.getName())) {
                        f.setAccessible(true);
                        f.setInt(e, value);
                        return true;
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
            /* 允许：字段名随映射变化时静默 */
        }
        return false;
    }

    /** 反射调原版 tickDeath（m_6153_）；取不到返回 false。 */
    private static boolean invokeTickDeath(LivingEntity e) {
        try {
            Class<?> k = e.getClass();
            int guard = 0;
            while (k != null && guard++ < 16) {
                for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                    if ("m_6153_".equals(m.getName()) && m.getParameterCount() == 0) {
                        m.setAccessible(true);
                        m.invoke(e);
                        return true;
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
            /* 允许：映射变化时静默 */
        }
        return false;
    }

    /**
     * 【CR87f】反射读 `protected$getProtectedHealth()`（healthtestentity 这类“血藏在别处”的靶子的唯一真值源）。
     * 取不到返回 NaN；只用于诊断，不参与任何写血决策。
     */
    private static float protectedHealthOf(LivingEntity e) {
        try {
            for (java.lang.reflect.Method m : e.getClass().getMethods()) {
                String n = m.getName();
                if (!"protected$getProtectedHealth".equals(n) && !"protectedHealth".equals(n)) {
                    continue;
                }
                if (m.getParameterCount() != 0) {
                    continue;
                }
                Class<?> rt = m.getReturnType();
                if (rt != float.class && rt != Float.class) {
                    continue;
                }
                m.setAccessible(true);
                Object v = m.invoke(e);
                if (v instanceof Number num) {
                    return num.floatValue();
                }
            }
        } catch (Throwable ignored) {
            /* 允许：诊断读不到就返回 NaN */
        }
        return Float.NaN;
    }

    /** 写 0：原版同步项 + 行为指纹字段 + 目标自己的 writeProtectedHealth（若存在）。 */
    private static void writeZero(LivingEntity living) {
        if (living.level() == null || living.level().isClientSide()) {
            return; // 【CR85x】双保险：客户端一律不写
        }
        // 【CR85x3】接管期间同步维护表值（setHealth 会被接管 mixin 接住，这里兜 selfHeal 类路径）
        try {
            HealthTakeover.set(living, 0.0F);
        } catch (Throwable t) {
            SilentWatch.note("HealthOnlyAttack.takeoverSet", t);
        }
        byte[] prev = Suppressor.enterBypass();
        try {
            try {
                living.setHealth(0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.setHealth", t);
            }
            try {
                HealthFieldProbe.writeHealth(living, 0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.probe", t);
            }
            try {
                java.lang.reflect.Method[] ws = healthWritersOf(living.getClass());
                if (ws.length == 0) {
                    // 【CR87f】没有写入器时留证：下一局直接看到“类没被识别”，不用再猜
                    GuardEvents.reportThrottled("healthWriterNone:" + living.getClass().getName(),
                            "[只改血·钉死] 未找到血量写入器（类=" + living.getClass().getName()
                                    + "）⇒ 只靠字段/同步层，protected 读回=" + trim(protectedHealthOf(living)));
                }
                for (java.lang.reflect.Method w : ws) {
                    try {
                        w.invoke(living, Float.valueOf(0.0F));
                    } catch (Throwable ignored) {
                        /* 单个写入器失败不影响其它层 */
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.protected", t);
            }
            // 【CR87h】自定义生命：DiexvCreeperEntity 的 haveDiexv/giveDiexv 不在 health 命名空间里，
            //   必须单独清零；否则它的 haveDiexv()>0 会继续 cancel tickDeath/remove。
            try {
                CustomLifeProbe.zero(living);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.customLife", t);
            }
            // 【CR85v】面板外血量（omnimobs HealthManager 静态表）也清零
            try {
                OmniHealthBreaker.zeroHealthOnly(living);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.panel", t);
            }
            // 【CR85u】同步层也钉 0（治“getHealth 读同步数据项”的实现）
            try {
                SyncHealthPin.pinDead(living, 0.0F);
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.zero.sync", t);
            }
        } finally {
            Suppressor.exitBypass(prev);
        }
    }

    /** 【CR85u】每个类的“血量写入器”缓存（名字含 health、单 float 参数、void 返回）。 */
    private static final java.util.Map<Class<?>, java.lang.reflect.Method[]> WRITERS =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method[]>();

    /**
     * 找**所有**可能的血量写入入口（不再只认 `writeProtectedHealth` 一个名字）：
     * `void xxxHealth(float)` 形态即可（排除 max/min/damage/heal/setHealth 这些会改错语义的）。
     * 命中与否由写入后 `getHealth()` 是否真的下降来验证 —— 写不动的会自动被忽略（值已写坏也无所谓，
     * 因为目标本来就在我们的钉死名单里）。
     */
    private static java.lang.reflect.Method[] healthWritersOf(Class<?> c) {
        return WRITERS.computeIfAbsent(c, k -> {
            java.util.List<java.lang.reflect.Method> out = new java.util.ArrayList<java.lang.reflect.Method>();
            try {
                Class<?> q = k;
                int guard = 0;
                while (q != null && guard++ < 16) {
                    for (java.lang.reflect.Method m : q.getDeclaredMethods()) {
                        if (m.getParameterCount() != 1 || m.getParameterTypes()[0] != float.class
                                || m.getReturnType() != void.class) {
                            continue;
                        }
                        String n = m.getName().toLowerCase(java.util.Locale.ROOT);
                        if (!n.contains("health")) {
                            continue;
                        }
                        // 【CR87f】★这里曾经把 writeProtectedHealth 自己排除了★：
                        //   `health` 的字符里含 `heal` ⇒ 旧的 n.contains("heal") 恒真
                        //   ⇒ Tier2~4 唯一的“多层写 0”入口从来没被调用过（血恒读回 150/200）。
                        //   现在只排除**真正的 heal 语义**（heal、healXxx）与 setHealth，
                        //   `writeProtectedHealth` / `syncProtectedHealth` 一律保留。
                        boolean healLike = n.equals("heal") || n.startsWith("heal");
                        if (n.contains("max") || n.contains("min") || n.contains("damage")
                                || healLike || n.equals("sethealth")) {
                            continue;
                        }
                        try {
                            m.setAccessible(true);
                            out.add(m);
                        } catch (Throwable ignored) {
                            /* 允许：拿不到句柄的方法跳过 */
                        }
                    }
                    if (q == net.minecraft.world.entity.LivingEntity.class) {
                        break;
                    }
                    q = q.getSuperclass();
                }
            } catch (Throwable t) {
                SilentWatch.note("HealthOnlyAttack.healthWritersOf", t);
            }
            return out.toArray(new java.lang.reflect.Method[0]);
        });
    }

    public static String line() {
        return "只改血=中" + HITS.get() + "/死" + DEAD.get()
                + "｜钉死=成" + PINNED_KILLED.get() + "/败" + PINNED_FAILED.get()
                + "/兜底" + PINNED_FORCED.get()
                + "｜" + CustomLifeProbe.line()
                + "（最近：" + last + "）";
    }

    private static String typeName(LivingEntity e) {
        try {
            return String.valueOf(e.getType().toShortString());
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static String trim(float v) {
        try {
            return String.format(java.util.Locale.ROOT, "%.1f", Float.valueOf(v));
        } catch (Throwable ignored) {
            return String.valueOf(v);
        }
    }
}
