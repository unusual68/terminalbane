package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224 · 剑 → getter 插桩/改调用 接线】把剑的命中/右键蓄力直接接到 {@link HealthLockTable}。
 *
 * <p>为什么需要：agent 的 {@code HealthGetterShield} 入口闸与全类调用点改写只在目标进入
 * {@code HealthLockTable} 后才让 {@code getHealth/isAlive/isDeadOrDying/setHealth/吸收}
 * 读出 0/false/true/0；此前锁只在“改血/钉死”写血路径里被动套上。现在：
 * <ul>
 *   <li><b>左键/挥剑/右键实体</b>：{@link SwordEntry#claim} 命中后 {@link #watch} 记录，
 *       下一个服务端 tick 若目标仍活着且可攻击，即加 {@code SOURCE_SWORD} 读锁 —— 不改
 *       当 tick 的 BaneCore 处决逻辑，却能在它没把真血写穿/没摘掉时，让 getter 闸+改调用
 *       接管原版死亡链，并让右键事件拦截覆盖该目标；</li>
 *   <li><b>右键蓄力</b>：{@code BaneSwordItem.onUseTick} 每 8 tick 对周围（时间删去/全清半径）
 *       非玩家活体 {@link #armNearby} 加读锁 → 蓄力期间它们所有健康读取被闸成 0，回血/免死
 *       事件被拦；松开后由既有全清链/原版死亡计时收尾；</li>
 *   <li><b>全维度清除</b>：{@code MassKill.runBatch} 对 BaneCore 处理过且玩家仍持剑的活体
 *       目标补 {@link #armIfSwordHeld}，防止批量处决后残留读层旧血；</li>
 *   <li>只对**可攻击**（{@link CombatPolicy#mayAttack}）、非玩家、非我方实体、服务端活体加锁；
 *       上述入口都不写入任何血量/不摘除实体；真血写入仍由既有链路完成。</li>
 * </ul>
 *
 * <p>生命周期：待接（PENDING）只活 1 个 tick 左右；读锁最多保留 {@link #ARM_TTL_MS}，目标
 * removed/level 为空/超时即自动 {@code HealthLockTable.unlock(SOURCE_SWORD)}。弱引用不持有目标，
 * 表有界（{@link #MAX_PENDING}/{@link #MAX_ARMED}），不写字段、不抛异常。
 */
public final class SwordHealthGate {

    /** 待接记录最多保留这么久（正常下一 tick 就处理掉）。 */
    private static final long PENDING_TTL_MS = 2000L;
    /**
     * 剑读锁保留时长【20261224】。
     * <p>钉血每 tick 刷新、右键蓄力每 8 tick 刷新，正常路径根本用不到这么久；TTL 只用于
     * 异常/停 tick/目标脱离后自动释放，避免残留把目标长期读成 0 血。8 秒（~160 tick）足够覆盖
     * 原版 deathTime 20 tick + 卡顿，同时把“放弃钉血后仍被读锁遮住”的窗口压到可接受的几秒。
     */
    private static final long ARM_TTL_MS = 8_000L;
    private static final int MAX_PENDING = 128;
    private static final int MAX_ARMED = 256;
    private static final int PENDING_PER_TICK = 64;

    private static final class Pending {
        final Entity target;
        final Player actor;
        final String source;
        final long born;
        /** 【20261225】入表时用的 UUID 键（兼容旧 UUID 表；对象身份索引才是主键）。 */
        final UUID key;

        Pending(Entity target, Player actor, String source, UUID key) {
            this.target = target;
            this.actor = actor;
            this.source = source == null ? "-" : source;
            this.born = TrustedClock.monoMillis();
            this.key = key;
        }
    }

    private static final class Armed {
        final Entity target;
        /** 【20261225】首次入表时记录的 UUID 键：同一对象刷新沿用这个键，不再因 getUUID() 每次随机而新增条目。 */
        final UUID key;
        volatile String source;
        volatile long expireAt;

        Armed(Entity target, UUID key, String source, long expireAt) {
            this.target = target;
            this.key = key;
            this.source = source;
            this.expireAt = expireAt;
        }
    }

    /** 兼容索引（UUID 键）：网络/旧调用仍可按 UUID 查；对象身份索引是主判据。 */
    private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<UUID, Pending>();
    private static final Map<UUID, Armed> ARMED = new ConcurrentHashMap<UUID, Armed>();
    /**
     * 【20261225】对象身份索引（键 = 实体对象本身，不用 equals/hashCode）。
     * <p>目标 getUUID() 每次调用都随机时，只按 UUID 建表会导致：每次 watch/lockNow/refresh 都新建条目
     * （表被撑满、上限被占）、refresh 找不到旧条目、release(UUID) 解错对象。现在与 UUID 表双写：
     * 同一对象只保留一条；上限仍按 UUID 表（=对象数）计；清理/释放时两表一起摘。
     */
    private static final Map<Entity, Pending> PENDING_OBJ =
            Collections.synchronizedMap(new IdentityHashMap<Entity, Pending>());
    private static final Map<Entity, Armed> ARMED_OBJ =
            Collections.synchronizedMap(new IdentityHashMap<Entity, Armed>());
    /** 按对象身份找待接/读锁（不看 UUID）。 */
    private static Pending pendingOf(Entity e) {
        if (e == null) {
            return null;
        }
        try {
            synchronized (PENDING_OBJ) {
                return PENDING_OBJ.get(e);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Armed armedOf(Entity e) {
        if (e == null) {
            return null;
        }
        try {
            synchronized (ARMED_OBJ) {
                return ARMED_OBJ.get(e);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 从两表摘掉一条待接（对象索引 + 记录下来的 UUID 键；幂等）。 */
    private static void unindexPending(Pending p) {
        if (p == null) {
            return;
        }
        try {
            synchronized (PENDING_OBJ) {
                if (PENDING_OBJ.get(p.target) == p) {
                    PENDING_OBJ.remove(p.target);
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (p.key != null) {
            PENDING.remove(p.key, p);
        }
    }

    /** 从两表摘掉一条读锁（对象索引 + 记录的 UUID 键；幂等）。 */
    private static void unindexArmed(Armed a) {
        if (a == null) {
            return;
        }
        try {
            synchronized (ARMED_OBJ) {
                if (ARMED_OBJ.get(a.target) == a) {
                    ARMED_OBJ.remove(a.target);
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (a.key != null) {
            ARMED.remove(a.key, a);
        }
    }

    /** 按对象清掉所有待接条目（含历史遗留的同一个对象多条）。 */
    private static void removePendingByTarget(Entity target) {
        if (target == null) {
            return;
        }
        try {
            Pending p0;
            synchronized (PENDING_OBJ) {
                p0 = PENDING_OBJ.remove(target);
            }
            if (p0 != null && p0.key != null) {
                PENDING.remove(p0.key, p0);
            }
            for (Map.Entry<UUID, Pending> en : PENDING.entrySet()) {
                Pending p = en.getValue();
                if (p != null && p.target == target) {
                    PENDING.remove(en.getKey(), p);
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    private static final AtomicLong WATCHED = new AtomicLong();
    private static final AtomicLong PENDING_ARMS = new AtomicLong();
    private static final AtomicLong NEARBY_SCANS = new AtomicLong();
    private static final AtomicLong NEARBY_ARMS = new AtomicLong();
    private static final AtomicLong ARMS = new AtomicLong();
    /** 【20261224】命中当 tick 立即加锁（不等下一 tick 待接）成功次数。 */
    private static final AtomicLong IMMEDIATE = new AtomicLong();
    /** 【20261224】钉血维护/剑目标刷新读锁次数。 */
    private static final AtomicLong REFRESHES = new AtomicLong();
    private static final AtomicLong RELEASES = new AtomicLong();
    private static final AtomicLong SKIPS = new AtomicLong();
    private static final AtomicLong TICKS = new AtomicLong();
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    static {
        try {
            ModeSession.onDisabled(ModeSession.Scope.ATTACK, SwordHealthGate::releaseAll);
        } catch (Throwable ignored) {
            /* 允许：模式回调注册失败不影响攻击路径 */
        }
    }

    private SwordHealthGate() {
    }

    /**
     * 剑命中后的“待接”登记：当 tick 只记录，不立刻加锁；下一个服务端 tick 由 {@link #tick}
     * 确认目标仍在/可攻击后再 {@link #armNow}。这样不会干扰同一 tick 里 BaneCore/改血的
     * 血量快照与真血写入；若那一刀已经把人打没了，待接记录直接丢弃。
     */
    public static void watch(Player actor, Entity target, String source) {
        try {
            if (actor == null || target == null || !(target instanceof LivingEntity le)) {
                return;
            }
            if (EntityRole.isRealPlayer(le) || le.isRemoved() || le.level() == null || le.level().isClientSide()) {
                return;
            }
            UUID id = le.getUUID();
            if (id == null) {
                return;
            }
            // 【20261225】同一对象去重：先按对象身份移除旧待接（随机 UUID 目标不再每次新建占上限），
            //   历史遗留的同对象多条也一并清掉。
            removePendingByTarget(le);
            if (PENDING.size() >= MAX_PENDING) {
                SKIPS.incrementAndGet();
                return;
            }
            Pending np = new Pending(le, actor, source, id);
            PENDING.put(id, np);
            synchronized (PENDING_OBJ) {
                PENDING_OBJ.put(le, np);
            }
            WATCHED.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：接线失败退回既有路径 */
        }
    }

    /**
     * 【20261224】命中当 tick **立即**加/刷新剑读锁（不再只登记待接、等下一 tick）。
     *
     * <p>为什么：改血/起钉后目标若 getter 仍在读旧血，原版死亡链当 tick 就看不到 0；
     * 上一 tick 的待接窗口足够让“每 tick 回夹型/静态血表型” Boss 把血读回旧值（实机 omnimobs）。
     * 这里在 {@code HealthOnlyAttack.changeHealth} 的写血/起钉完成后同步上锁，并取消同一目标的
     * 待接记录（不重复接线）。只做读锁登记，不写血/不放行任何死亡链动作。
     *
     * @return true = 剑读锁已在册（新接或刷新）
     */
    public static boolean lockNow(Player actor, Entity target, String source) {
        try {
            if (!(target instanceof LivingEntity le)) {
                return false;
            }
            // 【20261225】按对象去重清待接（随机 UUID 下只按 id 删不掉旧条目）。
            UUID id = le.getUUID();
            removePendingByTarget(le);
            if (id != null) {
                Pending byId = PENDING.get(id);
                if (byId != null && byId.target == le) {
                    PENDING.remove(id, byId);
                }
            }
            if (!armNow(le, actor, source == null ? "now" : source, true)) {
                return false;
            }
            IMMEDIATE.incrementAndGet();
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SwordHealthGate.lockNow", t);
            return false;
        }
    }

    /**
     * 【20261224】钉血维护每 tick 刷新剑读锁：目标已在册（剑命中过/之前接过）或攻击者手里仍持剑时
     * 重新 {@code HealthLockTable.lock(SOURCE_SWORD)} 并续期；不满足条件不新接（不扩大锁范围）。
     *
     * @return true = 本次刷新/重接成功
     */
    public static boolean refresh(Player actor, Entity target) {
        try {
            if (!(target instanceof LivingEntity le)) {
                return false;
            }
            UUID id = le.getUUID();
            // 【20261225】对象身份优先找旧读锁（随机 UUID 目标 refresh 找不到对象锁的根因）；
            //   找不到再按 UUID 兼容回退。
            Armed byObj = armedOf(le);
            Armed byUuid = (byObj == null && id != null) ? ARMED.get(id) : null;
            boolean known = (byObj != null && byObj.target == le)
                    || (byUuid != null && byUuid.target == le);
            if (!known && (actor == null || !holdsSword(actor))) {
                return false;
            }
            if (!armNow(le, actor, "refresh", true)) {
                return false;
            }
            REFRESHES.incrementAndGet();
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SwordHealthGate.refresh", t);
            return false;
        }
    }

    /**
     * 【20261224】立即摘掉指定实体的剑读锁/待接（按实体对象）。
     * <p>用于 cancelPin 还原原血前：否则 getHealth 入口闸仍返回 0、写入口闸仍拒写 >0，
     * {@code setHealth(originalHealth)} 会被挡住，原血还原落空。幂等、不抛异常。
     */
    public static void release(Entity target) {
        try {
            if (target == null) {
                return;
            }
            UUID id = target.getUUID();
            // 【20261225】按对象身份清：对象索引 + UUID 表里**所有 target==该对象**的条目（含历史遗留多条）。
            List<Armed> gone = new ArrayList<Armed>();
            synchronized (ARMED_OBJ) {
                Armed ao = ARMED_OBJ.remove(target);
                if (ao != null) {
                    gone.add(ao);
                    if (ao.key != null) {
                        ARMED.remove(ao.key, ao);
                    }
                }
            }
            for (Map.Entry<UUID, Armed> en : ARMED.entrySet()) {
                Armed a = en.getValue();
                if (a != null && a.target == target && ARMED.remove(en.getKey(), a)) {
                    if (!gone.contains(a)) {
                        gone.add(a);
                    }
                    unindexArmed(a);
                }
            }
            if (id != null) {
                Armed byId = ARMED.get(id);
                if (byId != null && byId.target == target && ARMED.remove(id, byId)) {
                    if (!gone.contains(byId)) {
                        gone.add(byId);
                    }
                    unindexArmed(byId);
                }
            }
            for (Armed a : gone) {
                try {
                    if (a.target != null) {
                        HealthLockTable.unlock(a.target, HealthLockTable.SOURCE_SWORD);
                    }
                } catch (Throwable ignored) {
                    /* 允许：单条解锁失败不影响其余清理 */
                }
            }
            removePendingByTarget(target);
            if (id != null) {
                Pending p = PENDING.get(id);
                if (p != null && p.target == target && PENDING.remove(id, p)) {
                    unindexPending(p);
                }
            }
            HealthLockTable.unlock(target, HealthLockTable.SOURCE_SWORD);
            RELEASES.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("SwordHealthGate.release", t);
        }
    }

    /** 【20261224】按 UUID 摘掉剑读锁/待接（实体对象已查不到时的兜底；解锁 ARMED 里记录的对象）。 */
    public static void release(UUID id) {
        try {
            if (id == null) {
                return;
            }
            Pending p = PENDING.remove(id);
            if (p != null) {
                unindexPending(p);
            }
            Armed a = ARMED.remove(id);
            if (a != null) {
                unindexArmed(a);
                if (a.target != null) {
                    HealthLockTable.unlock(a.target, HealthLockTable.SOURCE_SWORD);
                }
            }
            RELEASES.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("SwordHealthGate.releaseId", t);
        }
    }

    /** 【20261224】目标当前是否仍被剑读锁在册（按对象身份，且未过 TTL）。诊断/测试用。 */
    public static boolean isArmed(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            // 【20261225】对象身份优先，UUID 兼容回退。
            Armed a = armedOf(target);
            if (a == null) {
                UUID id = target.getUUID();
                a = id == null ? null : ARMED.get(id);
                if (a != null && a.target != target) {
                    a = null;
                }
            }
            return a != null && a.target == target && TrustedClock.monoMillis() <= a.expireAt;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【20261224】读锁状态短描述（诊断用）：在册(剩余秒/来源/来源键) 或 未接。 */
    public static String lockLine(Entity target) {
        try {
            if (target == null) {
                return "剑锁=无目标";
            }
            // 【20261225】对象身份索引优先（随机 UUID 目标 lockLine 也能读到在册/剩余秒数）。
            Armed a = armedOf(target);
            if (a == null || a.target != target) {
                UUID id = target.getUUID();
                a = id == null ? null : ARMED.get(id);
            }
            if (a == null || a.target != target) {
                boolean table = HealthLockTable.isZeroLocked(target);
                return table ? "剑锁=未接(读锁表命中)" : "剑锁=未接";
            }
            long left = a.expireAt - TrustedClock.monoMillis();
            if (left <= 0L) {
                return "剑锁=已过期(" + a.source + ")";
            }
            return "剑锁=在册(剩" + (left / 1000.0D) + "s/来源=" + a.source + ")";
        } catch (Throwable t) {
            return "剑锁=?";
        }
    }

    /**
     * 立即给“玩家手里仍持我方剑”的已处决幸存目标补剑读锁（供批量清除/全维度清除用）。
     * 目标已移除/非活体/玩家/我方/不可攻击则跳过。
     */
    public static void armIfSwordHeld(Entity target, Player actor, String source) {
        try {
            if (actor == null || !holdsSword(actor)) {
                return;
            }
            if (target instanceof LivingEntity le) {
                armNow(le, actor, source, true);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /**
     * 右键蓄力期间：对周围（半径内）非玩家活体加剑读锁（getter 闸/改调用会在它们所有读取上返回 0）。
     *
     * @return 本次新接入/刷新的目标数
     */
    public static int armNearby(ServerPlayer sp, double radius) {
        try {
            if (sp == null || sp.level() == null || sp.level().isClientSide()) {
                return 0;
            }
            if (!(sp.level() instanceof ServerLevel level)) {
                return 0;
            }
            double r = Math.max(4.0D, Math.min(128.0D, radius));
            AABB box = sp.getBoundingBox().inflate(r);
            List<Entity> found = new ArrayList<Entity>();
            try {
                found.addAll(level.getEntities(sp, box, e -> {
                    try {
                        return e instanceof LivingEntity && !EntityRole.isRealPlayer(e)
                                && e != sp && !e.isRemoved() && !EntityRole.isOurs(e)
                                && CombatPolicy.mayAttack(sp, e);
                    } catch (Throwable t) {
                        return false;
                    }
                }));
            } catch (Throwable t) {
                SilentWatch.count("SwordHealthGate.nearbyQuery", t);
                return 0;
            }
            NEARBY_SCANS.incrementAndGet();
            int n = 0;
            int limit = Math.min(found.size(), MAX_ARMED);
            for (int i = 0; i < limit; i++) {
                Entity e = found.get(i);
                if (e instanceof LivingEntity le) {
                    try {
                        if (armNow(le, sp, "hold", true)) {
                            n++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (n > 0) {
                NEARBY_ARMS.addAndGet(n);
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 服务端每 tick 调用：处理上一 tick 的待接 + 定期清理已移除/过期的剑读锁。 */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        long n = TICKS.incrementAndGet();
        try {
            if (!PENDING.isEmpty() && BUSY.compareAndSet(false, true)) {
                try {
                    long now = TrustedClock.monoMillis();
                    int done = 0;
                    Iterator<Map.Entry<UUID, Pending>> it = PENDING.entrySet().iterator();
                    while (it.hasNext() && done < PENDING_PER_TICK) {
                        Map.Entry<UUID, Pending> en = it.next();
                        Pending p = en.getValue();
                        it.remove();
                        done++;
                        if (p == null) {
                            continue;
                        }
                        unindexPending(p);
                        if (now - p.born > PENDING_TTL_MS) {
                            SKIPS.incrementAndGet();
                            continue;
                        }
                        if (p.actor == null || p.actor.isRemoved() || p.actor.level() == null) {
                            SKIPS.incrementAndGet();
                            continue;
                        }
                        Entity t = p.target;
                        if (!(t instanceof LivingEntity le) || le.isRemoved()
                                || le.level() == null || le.level().isClientSide()) {
                            SKIPS.incrementAndGet();
                            continue;
                        }
                        if (!CombatPolicy.mayAttack(p.actor, le)) {
                            SKIPS.incrementAndGet();
                            continue;
                        }
                        if (armNow(le, p.actor, "watch:" + p.source, false)) {
                            PENDING_ARMS.incrementAndGet();
                        }
                    }
                } finally {
                    BUSY.set(false);
                }
            }
            if (n % 5L == 0L && !ARMED.isEmpty()) {
                cleanupArmed(TrustedClock.monoMillis());
            }
        } catch (Throwable t) {
            SilentWatch.count("SwordHealthGate.tick", t);
        }
    }

    /** 清理被移除/超时的剑读锁。 */
    private static void cleanupArmed(long now) {
        try {
            Iterator<Map.Entry<UUID, Armed>> it = ARMED.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Armed> en = it.next();
                Armed a = en.getValue();
                if (a == null) {
                    it.remove();
                    continue;
                }
                Entity t = a.target;
                boolean drop = now > a.expireAt || t == null || t.isRemoved()
                        || t.level() == null || t.level().isClientSide();
                if (!drop) {
                    continue;
                }
                it.remove();
                unindexArmed(a);
                try {
                    HealthLockTable.unlock(t, HealthLockTable.SOURCE_SWORD);
                } catch (Throwable ignored) {
                }
                RELEASES.incrementAndGet();
            }
            // 待接表也做 TTL 兜底（服务端停 tick 后再恢复时清掉陈项）
            Iterator<Map.Entry<UUID, Pending>> pit = PENDING.entrySet().iterator();
            while (pit.hasNext()) {
                Map.Entry<UUID, Pending> en = pit.next();
                Pending p = en.getValue();
                if (p == null || now - p.born > PENDING_TTL_MS) {
                    pit.remove();
                    if (p != null) {
                        unindexPending(p);
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 真正加锁：返回 true = 新接入或刷新了已有剑读锁。 */
    private static boolean armNow(LivingEntity le, Player actor, String source, boolean checkAuth) {
        try {
            if (le == null || EntityRole.isRealPlayer(le) || le.level() == null || le.level().isClientSide()
                    || le.isRemoved()) {
                SKIPS.incrementAndGet();
                return false;
            }
            if (EntityRole.isOurs(le)) {
                SKIPS.incrementAndGet();
                return false;
            }
            // 就绪门：世界/掉落表尚未就绪时不要用读锁间接致死（与 BaneCore 致死段同口径）。
            if (!ReadyGate.lethalOk()) {
                SKIPS.incrementAndGet();
                return false;
            }
            if (checkAuth && actor != null && !CombatPolicy.mayAttack(actor, le)) {
                SKIPS.incrementAndGet();
                return false;
            }
            UUID id = le.getUUID();
            if (id == null) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            // 【20261225】对象身份优先：同一对象已有 Armed ⇒ 沿用其 recorded key 刷新（不新增条目）；
            //   找不到再按 UUID 兼容回退。
            Armed old = armedOf(le);
            if (old != null && old.target != le) {
                old = null;
            }
            if (old == null) {
                Armed byId = ARMED.get(id);
                if (byId != null && byId.target == le) {
                    old = byId;
                }
            }
            if (old == null) {
                // 新目标才做世界身份复核与上限检查（removed/不在世界的不新建；热路径复用不重复查）。
                if (le.isRemoved()) {
                    SKIPS.incrementAndGet();
                    return false;
                }
                boolean present = true;
                try {
                    if (le.level() instanceof ServerLevel sl) {
                        present = EntityTablePurge.directPresent(sl, le) || BaneCore.stillInLevel(le);
                    } else {
                        present = BaneCore.stillInLevel(le);
                    }
                } catch (Throwable ignored) {
                    present = true;   // fail-closed：不确定时按仍在世界
                }
                if (!present) {
                    SKIPS.incrementAndGet();
                    return false;
                }
                if (ARMED.size() >= MAX_ARMED) {
                    // 有界：先清掉已移除/过期，再不行就拒绝新目标
                    cleanupArmed(now);
                    if (ARMED.size() >= MAX_ARMED) {
                        SKIPS.incrementAndGet();
                        return false;
                    }
                }
            }
            UUID key = old != null && old.key != null ? old.key : id;
            HealthLockTable.lock(le, HealthLockTable.SOURCE_SWORD);
            boolean fresh = old == null;
            Armed na;
            if (old != null) {
                // 同一对象刷新：沿用旧条目与旧 key，只续 TTL/来源。
                old.source = source == null ? "-" : source;
                old.expireAt = now + ARM_TTL_MS;
                na = old;
                if (key != null && ARMED.get(key) != na) {
                    ARMED.put(key, na);
                }
                synchronized (ARMED_OBJ) {
                    ARMED_OBJ.put(le, na);
                }
                // 历史遗留：同对象多于一条时顺手并掉，只留这一条。
                for (Map.Entry<UUID, Armed> en : ARMED.entrySet()) {
                    Armed a = en.getValue();
                    if (a != null && a != na && a.target == le) {
                        ARMED.remove(en.getKey(), a);
                    }
                }
            } else {
                na = new Armed(le, key, source == null ? "-" : source, now + ARM_TTL_MS);
                if (key != null) {
                    ARMED.put(key, na);
                }
                synchronized (ARMED_OBJ) {
                    ARMED_OBJ.put(le, na);
                }
            }
            if (fresh) {
                ARMS.incrementAndGet();
                GuardEvents.reportThrottled("swordHealthLock:" + key,
                        "[20261224 剑·血读锁] 目标已接上 getter 闸/改调用（来源=" + source
                                + "，在册=" + ARMED.size() + "）｜" + le.getClass().getSimpleName());
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean holdsSword(Player p) {
        try {
            return p.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem
                    || p.getOffhandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 释放全部剑读锁（模式关闭/换局/测试隔离用）。 */
    public static void releaseAll() {
        try {
            for (Map.Entry<UUID, Armed> en : ARMED.entrySet()) {
                Armed a = en.getValue();
                if (a != null && a.target != null) {
                    try {
                        HealthLockTable.unlock(a.target, HealthLockTable.SOURCE_SWORD);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        ARMED.clear();
        PENDING.clear();
        synchronized (ARMED_OBJ) {
            ARMED_OBJ.clear();
        }
        synchronized (PENDING_OBJ) {
            PENDING_OBJ.clear();
        }
    }

    /** 当前被剑读锁钉住的目标数。 */
    public static int armedCount() {
        return ARMED.size();
    }

    public static String line() {
        return "剑读锁=待" + PENDING.size() + "/在册" + ARMED.size()
                + "/接" + ARMS.get() + "/待接成" + PENDING_ARMS.get()
                + "/即锁" + IMMEDIATE.get() + "/刷新" + REFRESHES.get()
                + "/近扫" + NEARBY_SCANS.get() + "接" + NEARBY_ARMS.get()
                + "/释" + RELEASES.get() + "/跳" + SKIPS.get()
                + "/观" + WATCHED.get();
    }
}
