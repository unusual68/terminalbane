package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修432 · 取长补短】<b>血量"同步层兜底"（钉住）</b>。
 *
 * <p>动机（对手侧实证）：外部模组 6.8.10sp 会把自己玩家的 {@code SynchedEntityData}
 * 用 {@code klassPtr} 换成 {@code 外部安全同步血量代理} —— 那个子类在
 * {@code DATA_HEALTH} 这一项上<b>一律返回/写入 20.0f</b>，等于把"血量"钉死在<b>同步数据层</b>，
 * 而不是在每个实体类里打补丁。
 *
 * <p>我们这边对应的两个反问题：
 * <ol>
 *   <li><b>已判死的目标被"改回血"（诈尸）</b>：对手把血写回 &gt; 0 ⇒ 我们在这里按名单<b>每 5 tick 复核并重钉 0</b>
 *       （同时写实体自身与同步数据项）；</li>
 *   <li><b>我方剑携带者被"偷改血"</b>（例如被改到 0 但不走死亡流程）⇒ 采样自然血量，异常时写回。</li>
 * </ol>
 *
 * <p>纪律：
 * <ul>
 *   <li>不点名：判据是"是不是我们刚判死的目标"与"是不是握着我们这把剑的玩家"（都是结构性事实）；</li>
 *   <li>名单有上限（{@link #MAX_PIN}），条目有 TTL（{@link #TTL_MS}），复核节流（每 5 tick 一次、每次最多 8 条）；</li>
 *   <li>玩家侧只做"异常归零"这一种情形，正常受伤/正常死亡完全不碰。</li>
 * </ul>
 * 计数进自证行：{@code 血钉=钉N/复M/完K/护L}。
 */
public final class SyncHealthPin {

    /** 新钉入名单的次数。 */
    public static final AtomicLong PINS = new AtomicLong();
    /** 复核时发现"又被改回血" ⇒ 重钉的次数。 */
    public static final AtomicLong REPINS = new AtomicLong();
    /** 目标真的消失（removed）⇒ 结账。 */
    public static final AtomicLong DONE = new AtomicLong();
    /** 我方玩家侧"异常归零被写回"的次数。 */
    public static final AtomicLong PLAYER_FIX = new AtomicLong();
    /** 玩家血量采样次数。 */
    public static final AtomicLong PLAYER_SAMPLE = new AtomicLong();

    private static final int MAX_PIN = 64;
    private static final long TTL_MS = 20_000L;
    private static final int PER_PASS = 8;
    /** 复核节流：每 5 tick 一次。 */
    private static final int CHECK_EVERY = 5;
    /** 玩家侧采样/守护：每 10 tick 一次。 */
    private static final int PLAYER_EVERY = 10;

    /** 一条"应钉 0 血"的账。 */
    private static final class Pin {
        final WeakReference<LivingEntity> ref;
        /** 【20261224】按 UUID/id 回查到的“当前承载对象”（复活/重建换了对象时，用它加/摘读锁）。 */
        volatile WeakReference<LivingEntity> currentRef;
        final int entityId;
        /** 【20261223-4】按 id 回查时必须同时核对 UUID：实体 id 会回收复用/被覆写，只认 id 会把无关活体钉成 0 血。 */
        final java.util.UUID entityUuid;
        /** 【20261225】UUID 兼容表键（仅 UUID 稳定的目标才写；随机 UUID 为 null，只进对象索引）。 */
        final java.util.UUID mapKey;
        /** 【20261225】HealthSeal 键（原始稳定 UUID；随机 UUID 为 null ⇒ 不封不污染 SEALS）。 */
        final java.util.UUID sealKey;
        final float value;
        final long born;
        /** 【修1130】这条钉已经被"三路全压回"的次数；到上限就放弃（转诊断）。 */
        int tries;
        /** 【20261223-5】上次跑 pinNow 全流程的时间（同一实例同一钉值 250ms 内不重复跑）。 */
        long lastPinNowMs;

        Pin(LivingEntity e, float value, java.util.UUID mapKey, java.util.UUID sealKey) {
            this.ref = new WeakReference<>(e);
            this.currentRef = this.ref;
            int id0 = -1;
            java.util.UUID u0 = null;
            try {
                id0 = e.getId();
            } catch (Throwable ignored) {
            }
            try {
                u0 = e.getUUID();
            } catch (Throwable ignored) {
            }
            this.entityId = id0;
            this.entityUuid = u0;
            this.mapKey = mapKey;
            this.sealKey = sealKey;
            this.value = value;
            this.born = TrustedClock.monoMillis();
        }
    }

    /** UUID 兼容索引（仅 UUID 稳定的目标；随机 UUID 不写入，避免垃圾键把表灌满/污染规范表）。 */
    private static final com.terminalbane.core.CanonicalMap<Pin> PINS_MAP = new com.terminalbane.core.CanonicalMap<Pin>();
    /**
     * 【20261225】对象身份主索引（IdentityHashMap，键 = 目标对象本身）。
     * <p>目标 getUUID() 每次调用都随机时：pinDead 每次新建 Pin、unpin 找不到、条目靠 TTL/MAX 回收。
     * 现在同一对象复用同一条 Pin（不因随机 UUID 重建），检查/重钉走 Pin 里的弱引用，不再 UUID 查表。
     */
    private static final Map<LivingEntity, Pin> PINS_OBJ =
            Collections.synchronizedMap(new IdentityHashMap<LivingEntity, Pin>());
    private static final com.terminalbane.core.CanonicalMap<Float> PLAYER_LAST = new com.terminalbane.core.CanonicalMap<Float>();
    private static final AtomicLong TICKS = new AtomicLong();

    private SyncHealthPin() {
    }

    static {
        ModeSession.onDisabled(ModeSession.Scope.ATTACK, SyncHealthPin::clearAttackPins);
    }

    /**
     * 【20261225】取**稳定** UUID：连续两次 getUUID() 必须相同；否则返回 null（随机 UUID 目标）。
     * 不稳定目标只走对象索引，不写 PINS_MAP / HealthSeal（避免每次生成新垃圾键）。
     */
    private static UUID stableUuid(Entity e) {
        try {
            UUID a = e.getUUID();
            UUID b = e.getUUID();
            if (a == null || b == null || !a.equals(b)) {
                return null;
            }
            return a;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按对象身份找 Pin（对象索引优先；兼容旧表里只在 PINS_MAP 的条目）。 */
    private static Pin pinOf(Entity e) {
        if (e == null) {
            return null;
        }
        try {
            synchronized (PINS_OBJ) {
                Pin p = PINS_OBJ.get(e);
                if (p != null) {
                    return p;
                }
            }
            for (Pin p : PINS_MAP.values()) {
                if (p != null && p.ref.get() == e) {
                    return p;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return null;
    }

    /** 当前全部 Pin 的快照（对象索引 ∪ UUID 兼容表，按 Pin 身份去重）。 */
    private static List<Pin> pinSnapshot() {
        List<Pin> out = new ArrayList<Pin>();
        java.util.Set<Pin> seen = Collections.newSetFromMap(new IdentityHashMap<Pin, Boolean>());
        try {
            synchronized (PINS_OBJ) {
                for (Pin p : PINS_OBJ.values()) {
                    if (p != null && seen.add(p)) {
                        out.add(p);
                    }
                }
            }
            for (Pin p : PINS_MAP.values()) {
                if (p != null && seen.add(p)) {
                    out.add(p);
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return out;
    }

    /** 从对象索引与 UUID 兼容表同时摘掉一条 Pin（幂等）。 */
    private static void unindexPin(Pin p) {
        if (p == null) {
            return;
        }
        try {
            synchronized (PINS_OBJ) {
                Iterator<Map.Entry<LivingEntity, Pin>> it = PINS_OBJ.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<LivingEntity, Pin> en = it.next();
                    if (en.getValue() == p) {
                        it.remove();
                    }
                }
            }
            if (p.mapKey != null) {
                PINS_MAP.remove(p.mapKey, p);
            }
            for (Map.Entry<UUID, Pin> en : PINS_MAP.entrySet()) {
                if (en.getValue() == p) {
                    PINS_MAP.remove(en.getKey(), p);
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 对象是否仍在世界：直接容器按引用复核（异常按“还在”处理，fail-closed）。 */
    private static boolean worldPresent(LivingEntity e) {
        if (e == null) {
            return false;
        }
        try {
            if (e.level() instanceof ServerLevel sl) {
                try {
                    if (EntityTablePurge.directPresent(sl, e)) {
                        return true;
                    }
                } catch (Throwable t) {
                    SilentWatch.note("SyncHealthPin.worldPresent.direct", t);
                }
            }
            return BaneCore.stillInLevel(e);
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.worldPresent", t);
            return true;
        }
    }

    private static boolean hasAnyPin() {
        return !PINS_MAP.isEmpty() || objPinSize() > 0;
    }

    private static int objPinSize() {
        try {
            synchronized (PINS_OBJ) {
                return PINS_OBJ.size();
            }
        } catch (Throwable ignored) {
            return PINS_MAP.size();
        }
    }

    private static int pinCount() {
        java.util.Set<Pin> seen = Collections.newSetFromMap(new IdentityHashMap<Pin, Boolean>());
        synchronized (PINS_OBJ) {
            for (Pin p : PINS_OBJ.values()) {
                if (p != null) {
                    seen.add(p);
                }
            }
        }
        for (Pin p : PINS_MAP.values()) {
            if (p != null) {
                seen.add(p);
            }
        }
        return seen.size();
    }

    private static void clearAttackPins() {
        for (Pin pin : pinSnapshot()) {
            if (pin == null) {
                continue;
            }
            unindexPin(pin);
            if (pin.sealKey != null) {
                HealthSeal.forget(pin.sealKey);
            }
            LivingEntity le = pin.ref.get();
            if (le != null) {
                HealthTakeover.end(le);
            } else if (pin.mapKey != null) {
                HealthTakeover.end(pin.mapKey);
            }
            unlockPin(pin);
        }
        synchronized (PINS_OBJ) {
            PINS_OBJ.clear();
        }
        PINS_MAP.clear();
    }

    static void unpin(UUID id) {
        if (id == null) {
            return;
        }
        Pin p = PINS_MAP.remove(id);
        if (p == null) {
            // 兼容：对象索引里的 Pin 可能因 UUID 随机/规范化差异没在 PINS_MAP 以该 id 为键
            for (Pin q : pinSnapshot()) {
                if (q != null && (id.equals(q.sealKey) || id.equals(q.mapKey))) {
                    p = q;
                    break;
                }
            }
        }
        if (p != null) {
            unindexPin(p);
            unlockPin(p);
            if (p.sealKey != null) {
                HealthSeal.forget(p.sealKey);
            } else {
                HealthSeal.forget(id);
            }
        } else {
            HealthSeal.forget(id);
        }
    }

    /** 【20261225】按**对象身份**摘钉（随机 UUID 目标用；unpin(UUID) 找不到时由调用方用这个）。 */
    static void unpin(Entity e) {
        if (e == null) {
            return;
        }
        Pin p = pinOf(e);
        if (p == null) {
            return;
        }
        unindexPin(p);
        unlockPin(p);
        if (p.sealKey != null) {
            HealthSeal.forget(p.sealKey);
        }
    }

    /** 【20261224】读锁同步：摘钉/放弃/结账时去掉本实体上的 SyncHealthPin 来源位（不碰 HealthTakeover 的来源位）。 */
    private static void unlockPin(Pin p) {
        if (p == null) {
            return;
        }
        try {
            LivingEntity le = p.ref.get();
            if (le != null) {
                HealthLockTable.unlock(le, HealthLockTable.SOURCE_SYNC);
            }
            WeakReference<LivingEntity> curRef = p.currentRef;
            LivingEntity cur = curRef == null ? null : curRef.get();
            if (cur != null && cur != le) {
                HealthLockTable.unlock(cur, HealthLockTable.SOURCE_SYNC);
            }
        } catch (Throwable ignored) {
            /* 允许：实体已被 GC 时弱键自动消失 */
        }
    }

    /** 把"刚判死"的目标钉住（血 = value，通常是 0）。 */
    static void pinDead(LivingEntity e, float value) {
        // 【2026-12-14 自伤放行】死亡物品全档位生效：自伤窗口内即使攻击档关闭也允许同步层钉血。
        boolean selfKill = e != null && SelfKillPass.active(e);
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.SyncHealthPin")
                || (!ModeSession.allowed(ModeSession.Scope.ATTACK) && !selfKill) || e == null
                || e.level() == null || e.level().isClientSide()) {
            return;
        }
        try {
            if (!ModeSession.allowed(ModeSession.Scope.ATTACK) && !selfKill) return;
            // 【20261225】对象身份优先：先按对象找旧 Pin 复用（随机 UUID 目标不再每次 pinDead 新建 Pin/占上限）。
            Pin cur = pinOf(e);
            // UUID 稳定性判定：连续两次 getUUID 相同才写 PINS_MAP 与 HealthSeal；随机 UUID 只进对象索引。
            UUID stable = stableUuid(e);
            UUID sealKey = stable != null ? stable : (cur != null ? cur.sealKey : null);
            UUID mapKey = stable != null ? Identity.canonical(stable) : (cur != null ? cur.mapKey : null);
            if (cur == null && objPinSize() >= MAX_PIN) {
                return;
            }
            // 【20261223-5】同一实例同一钉值：保留旧 Pin（tries/born 不再被每次重建清零 ⇒ 放弃逻辑能触发），
            //   且 250ms 内不重复跑 pinNow 全流程（钉血路径每 tick 多次调用，旧实现每次都全套重钉）。
            long pnow = TrustedClock.monoMillis();
            boolean reuse = cur != null && cur.value == value && cur.ref.get() == e;
            if (reuse) {
                // 读锁可能被外部 clearAll 过：复用旧钉时也要补上（已锁则不重复加）。
                if (value <= 0.0F && !HealthLockTable.isZeroLocked(e)) {
                    HealthLockTable.lock(e, HealthLockTable.SOURCE_SYNC);
                }
                if (pnow - cur.lastPinNowMs < 250L) {
                    return;
                }
                cur.lastPinNowMs = pnow;
            } else {
                if (cur != null) {
                    unindexPin(cur);
                    LivingEntity old = cur.ref.get();
                    if (old != null && (old != e || value > 0.0F)) {
                        unlockPin(cur);
                    }
                    if (mapKey == null) {
                        mapKey = cur.mapKey;
                    }
                    if (sealKey == null) {
                        sealKey = cur.sealKey;
                    }
                }
                Pin np = new Pin(e, value, mapKey, sealKey);
                np.lastPinNowMs = pnow;
                synchronized (PINS_OBJ) {
                    PINS_OBJ.put(e, np);
                }
                if (mapKey != null) {
                    PINS_MAP.put(mapKey, np);
                }
                PINS.incrementAndGet();
            }
            // 【20261224】钉到 0 血时把“读口径”也锁住：HookBridge/agent 的读血入口直接返回 0，
            //   原版死亡链与第三方调用点不再读到旧血/假血；摘钉时在 unlockPin/各移除分支解锁。
            if (value <= 0.0F) {
                if (!reuse || !HealthLockTable.isZeroLocked(e)) {
                    HealthLockTable.lock(e, HealthLockTable.SOURCE_SYNC);
                }
            } else {
                HealthLockTable.unlock(e, HealthLockTable.SOURCE_SYNC);
            }
            Pin live = reuse ? cur : pinOf(e);
            if (live != null && live.sealKey != null) {
                HealthSeal.seal(live.sealKey, value);
            }
            pinNow(e, value, true);
        } catch (Throwable ignored) {
        }
    }

    /** 被钉住的条数（判读用；对象索引 ∪ UUID 兼容表去重）。 */
    public static int pinned() {
        return pinCount();
    }

    /** 每 tick（内部自节流）：复核已判死目标的血，顺带守护我方玩家的血。 */
    public static void tick(MinecraftServer server) {
        // 【CR88c 评审修复】安全模式/研究档只观测：血钉复核与玩家血兜底都是写操作，必须让路。
        if (ModeGate.skip("SyncHealthPin.tick")) {
            return;
        }
        long n = TICKS.incrementAndGet();
        try {
            if (n % CHECK_EVERY == 0 && hasAnyPin()) {
                checkDead(server);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (n % PLAYER_EVERY == 0 && server != null) {
                guardPlayers(server);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "血钉=钉" + PINS.get() + "/复" + REPINS.get() + "/完" + DONE.get() + "/护" + PLAYER_FIX.get()
                + "/守" + GUARDED.get() + "/读层假" + READ_LAYER_LIE.get() + "/非法" + NONFINITE.get() + "/弃" + GAVE_UP.get()
                + "｜" + HealthSeal.line() + "｜" + DerivedHealthField.line()
                + "｜" + ReflectCacheKiller.line();
    }

    // ------------------------------------------------------------------ 内部

    private static void checkDead(MinecraftServer server) {
        long now = TrustedClock.monoMillis();
        int done = 0;
        // 【20261225】按对象身份快照遍历（对象索引 ∪ UUID 兼容表）；不再一边遍历 PINS_MAP 一边摘，
        //   随机 UUID 目标的 Pin 只存在于对象索引也能被复核/重钉。
        for (Pin p : pinSnapshot()) {
            if (done >= PER_PASS) {
                break;
            }
            if (p == null) {
                continue;
            }
            if (now - p.born > TTL_MS) {
                unindexPin(p);
                if (p.sealKey != null) {
                    HealthSeal.forget(p.sealKey);
                }
                unlockPin(p);
                continue;
            }
            done++;
            LivingEntity e = resolve(server, p);
            // 【20261225】只按对象身份判离场（直接容器复核）；removed=true 但仍在表里继续钉。
            if (e == null || !worldPresent(e)) {
                unindexPin(p);
                if (p.sealKey != null) {
                    HealthSeal.forget(p.sealKey);
                }
                unlockPin(p);
                DONE.incrementAndGet();
                continue;
            }
            // 【20261224】回查到的实体若换了对象（复活/重建），把同步读锁搬到当前对象上；
            //   旧对象在 unlockPin 时一并摘锁。
            if (p.value <= 0.0F) {
                try {
                    WeakReference<LivingEntity> curRef = p.currentRef;
                    if (curRef == null || curRef.get() != e) {
                        p.currentRef = new WeakReference<>(e);
                    }
                    if (!HealthLockTable.isZeroLocked(e)) {
                        HealthLockTable.lock(e, HealthLockTable.SOURCE_SYNC);
                    }
                } catch (Throwable ignored) {
                    /* 允许：读锁增强失败不影响纠偏 */
                }
            }
            float hp;
            try {
                hp = e.getHealth();
            } catch (Throwable t) {
                continue;
            }
            // 【修1085】★血量非法 ⇒ 放弃血钉★：12-03 局 第三方终端实体 的 getHealth() 被 override
            //   成 Infinity ⇒ `hp > 0.5F` 恒真 ⇒ **每 2 秒重钉一次**，每次都白跑 setter+直写+Unsafe
            //   三路并被压回，刷出 160 条「守护证据」+ 白烧 CPU。改血对这类目标永远无效，
            //   正确解法是移除链 + 断重建源（保活源断链）。这里摘钉、记一次（按类节流）、交出去。
            if (!Float.isFinite(hp)) {
                unindexPin(p);
                if (p.sealKey != null) {
                    HealthSeal.forget(p.sealKey);
                }
                unlockPin(p);
                NONFINITE.incrementAndGet();
                GuardEvents.reportThrottled("hpPinNonFinite:" + e.getClass().getName(),
                        "[修1085 血钉·血量非法] " + e.getClass().getName() + " 的 getHealth 返回 " + hp
                                + " ⇒ 改血无效，已放弃血钉（交给移除链 + 保活源断链）");
                try {
                    OpponentLedger.note(e);
                } catch (Throwable ignored) {
                }
                continue;
            }
            boolean sealBroken = p.sealKey != null && HealthSeal.shouldRepin(p.sealKey, hp);
            if (hp > 0.5F || sealBroken) {
                // 又被改回血 / 封印被改 ⇒ 重钉（实体自身 + 同步数据项），并重封
                pinNow(e, p.value, true);
                if (p.sealKey != null) {
                    HealthSeal.seal(p.sealKey, p.value);
                }
                REPINS.incrementAndGet();
            }
        }
    }

    /** 钉一次：写实体血量 + 写同步数据项（双保险）。 */
    private static boolean authorizedWrite(LivingEntity entity, boolean attackPin) {
        try {
            if (entity == null || entity.level() == null || entity.level().isClientSide()) {
                return false;
            }
            // 【2026-12-14 自伤放行】自伤会话内即使攻击档关闭也允许写同步钉（死亡物品全档位）。
            if (attackPin && SelfKillPass.active(entity)) {
                return true;
            }
            return attackPin ? ModeSession.allowed(ModeSession.Scope.ATTACK)
                             : DefensePolicy.allowsRecoveryWrites();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void pinNow(LivingEntity e, float value, boolean attackPin) {
        EntryProbe.enter("SyncHealthPin.pinNow");
        if (!authorizedWrite(e, attackPin)) return;
        // 【20261225】不再在此调用函数血/SSH 专用写口：所有目标统一走通用同步层/字段探测；
        //   写不穿时由通用死亡覆写剥离 + 读锁兜底处理。
        try {
            SyncSlots.repairPolluted(e);
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.repair", t);
        }
        if (!authorizedWrite(e, attackPin)) return;
        try {
            e.setHealth(value);
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.setHealth", t);
        }
        if (!authorizedWrite(e, attackPin)) return;
        try {
            HealthFieldProbe.pinDataItem(e, value);
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.dataItem", t);
        }
        // 【20261223】不依赖 getHealth 注入/值匹配：按 DATA_HEALTH accessor 精确槽位直写原版存储层
        try {
            HealthFieldProbe.pinHealthSlotExact(e, value);
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.slotExact", t);
        }
        // 【修1083】★写后即验 + 行为指纹直写★：12-02 局 CR88a 实锤——setHealth(0)+同步项钉 0 后
        //   getHealth() 仍读回 20.0（对手守护在 setter/同步层写回）⇒ 「血量=20.0/20.0」贯穿全局。
        //   现在钉完立刻读一次：仍 ≠ value ⇒ 走 HealthFieldProbe.writeHealth（按字段偏移行为指纹
        //   直写，绕开对手可能挂钩的 setter 路径）；再不行就在台账留「血值守护」证据（供掐守护线程链）。
        try {
            float after = e.getHealth();
            if (Math.abs(after - value) > 0.01F) {
                String cn = e.getClass().getName();
                float rawFirst = HealthFieldProbe.healthSlotRawValue(e);
                boolean rawFirstOk = !Float.isNaN(rawFirst) && Math.abs(rawFirst - value) <= 0.01F;
                // 【20261223】原始 DATA_HEALTH 槽位已是目标值、仅 API 读数被改写（getHealth 注入缺失/被替换）
                //   ⇒ 不能算“四路压回”：写血已落到原版存储；单独记“读层假”，不放弃、不误请求剥覆写。
                if (rawFirstOk) {
                    noteReadLayerLie(e, cn, after, value, rawFirst);
                    return;
                }
                boolean hopeless = GAVE_UP_CLASSES.containsKey(cn);
                int n = 0;
                // 【修1130】已判定"改血无效"的类不再跑读陷阱/Unsafe 值匹配（那两条对它恒 0），
                //   只留派生字段直写这一条便宜路径。
                if (!hopeless) {
                    n = HealthFieldProbe.writeHealth(e, value);
                    // 【修1084】直写仍不命中（对手 override getHealth 令探针验证恒假）⇒ Unsafe 硬写：
                    //   读值匹配 + DarkWrite 偏移直写 value 字段，绕开 setter 与 getter 双挂钩。
                    if (n == 0) {
                        n = HealthFieldProbe.hardWriteByValueMatch(e, value);
                    }
                }
                float recheck = e.getHealth();
                // 【修1130】★派生血字段差分直写★：上两条的判据都要求"getHealth 等于探针值/数据项值"，
                //   对手覆写 getHealth 后这个等式恒假 ⇒ 直写命中恒 0（本局 450 次）。
                //   这里改成"写字段 → 看 getHealth 怎么变"的差分标定，反解出该写多少，
                //   镜像血（+1）、伤害账本型（-1）都能落。
                if (Math.abs(recheck - value) > 0.01F) {
                    if (DerivedHealthField.write(e, value)) {
                        recheck = e.getHealth();
                    }
                }
                // 【20261223】双通道判真：原始 DATA_HEALTH 槽位（绕过 getHealth 读数）是否已=目标值
                float rawAfter = HealthFieldProbe.healthSlotRawValue(e);
                boolean rawOk = !Float.isNaN(rawAfter) && Math.abs(rawAfter - value) <= 0.01F;
                if (Math.abs(recheck - value) > 0.01F && rawOk) {
                    // 存储层已成功、只是读层仍假：不算四路压回
                    noteReadLayerLie(e, cn, recheck, value, rawAfter);
                    return;
                }
                if (Math.abs(recheck - value) > 0.01F) {
                    long g = GUARDED.incrementAndGet();
                    int clsTries = bumpClass(cn);
                    int entityTries = bumpEntity(e);
                    boolean liveOverride = TrueHealth.hasLiveOverride(e);
                    String truth = "";
                    try {
                        truth = TrueHealth.probe(e).text();
                    } catch (Throwable ignored) {
                    }
                    // 【修1085】按"类"节流（原来按实体 UUID ⇒ 同一类每 5 秒一条，一局 160 条刷屏）。
                    GuardEvents.reportThrottled("hpPinGuarded:cls:" + cn,
                            "[修1084 血钉·守护证据] 钉血后读回 " + recheck + "（期望 " + value
                                    + "）⇒ setter+直写+硬写+派生字段四路均被压回（直写命中 " + n
                                    + "，累计 " + g + " 次｜本实体 " + entityTries + "｜本类 " + clsTries
                                    + "｜raw槽=" + rawAfter + "｜活类覆写=" + liveOverride + "）"
                                    + "｜类=" + cn + " 目标=" + e.getName().getString()
                                    + "｜真相=" + truth);
                    // 守护证据成立 ⇒ 对手类进点名（agent 侧 Unsafe 点名清理/封印豁免撤销都会用）
                    try {
                        OpponentLedger.note(e);
                    } catch (Throwable ignored) {
                    }
                    // 【20261223】只有活类 getHealth/setHealth/isDeadOrDying/isAlive 仍有 LivingEntity 之下覆写才请求剥；
                    //   声明类全是 LivingEntity 时剥目标类无意义（问题在 LivingEntity 方法体/我方注入被替换）。
                    if (liveOverride) {
                        requestStripDeathOverrides(e, "四路写血均被压回+活类覆写");
                    }
                    // 【修1130】到上限 ⇒ 放弃血钉，留一条字段清单 + 交移除链。
                    if (entityTries >= MAX_TRIES_PER_ENTITY || clsTries >= MAX_TRIES_PER_CLASS) {
                        giveUp(e, cn, entityTries, clsTries);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.verify", t);
        }
    }

    /** 【20261223】读层假次数：原始 DATA_HEALTH 槽已写成目标值，但 getHealth() 仍返回旧值。 */
    public static final AtomicLong READ_LAYER_LIE = new AtomicLong();

    /**
     * 【20261223】读层假：原始 DATA_HEALTH 槽位已写成目标值，但 getHealth() 仍返回旧值（例如我方 getHealth 注入
     * 被第三方整体替换/缺失）。写血已成功落到原版存储，不能计入“四路被压回”；只在活类仍有覆写时请求剥覆写。
     */
    private static void noteReadLayerLie(LivingEntity e, String cn, float apiAfter, float value, float rawAfter) {
        try {
            long g = READ_LAYER_LIE.incrementAndGet();
            boolean liveOverride = TrueHealth.hasLiveOverride(e);
            String truth = TrueHealth.probe(e).text();
            GuardEvents.reportThrottled("hpPinReadLie:cls:" + cn,
                    "[修1084 血钉·读层假] 原始DATA_HEALTH槽=" + rawAfter + "（期望 " + value + "）但 getHealth() 仍读回 "
                            + apiAfter + " ⇒ 写血已落到原版存储，读层被改写/我方 getHealth 注入缺失（累计 " + g
                            + " 次｜活类覆写=" + liveOverride + "）｜类=" + cn + "｜真相=" + truth);
            if (liveOverride) {
                requestStripDeathOverrides(e, "原始槽已=0但活类读血仍覆写");
            }
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.noteReadLayerLie", t);
        }
    }

    /** 【20261223】每个类请求 agent 剥死亡链覆写的节流表（30s 一次；只影响已在跑的类，加载期由 agent 自动剥）。 */
    private static final ConcurrentHashMap<String, Long> STRIP_REQ_AT = new ConcurrentHashMap<>();

    /** 【20261223 · 剑·通用加强】画像表明目标自己覆写了读血/判死 ⇒ 请求 agent 剥掉其死亡链覆写。 */
    public static void maybeStripFromPlan(DamagePlan.Plan plan, net.minecraft.world.entity.Entity target) {
        try {
            if (plan != null && (plan.overridesHealth || plan.overridesDeath)
                    && target instanceof LivingEntity le) {
                // 【20261223】DamagePlan 现在只对 LivingEntity 之下的活类覆写为真；这里再核一遍活声明防缓存/重定义窗口。
                if (TrueHealth.hasLiveOverride(le)) {
                    requestStripDeathOverrides(le, "画像检测到活类血量/判死覆写");
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.maybeStripFromPlan", t);
        }
    }

    /**
     * 【20261223 · 剑·通用加强】四路写血全失败时，请求 agent 剥掉目标类自己的死亡链覆写。
     * 不针对任何 mod/类名：触发条件只有"写血被压回"这一行为证据；类名原样交给 agent 做通用处理。
     */
    public static void requestStripDeathOverrides(LivingEntity e, String why) {
        try {
            if (e == null) {
                return;
            }
            String cn = e.getClass().getName();
            // 【20261225】去掉函数血/SSH 目标的“跳过剥覆写”特例：所有目标统一按行为证据请求剥离。
            // 【20261223】只在活类确有 LivingEntity 之下覆写时才请求；否则打真相并跳过（剥目标类不会改变活方法）。
            java.util.List<Class<?>> owners = TrueHealth.healthOverrideClasses(e);
            if (owners.isEmpty()) {
                GuardEvents.reportThrottled("stripSkip:" + cn,
                        "[剑·通用·跳过] 活类 getHealth/setHealth/isDeadOrDying/isAlive 声明类均不在 LivingEntity 之下"
                                + " ⇒ 剥目标类覆写无意义（若读血仍异常，属 LivingEntity 方法体/我方注入被替换）｜真相="
                                + TrueHealth.probe(e).text());
                return;
            }
            long now = TrustedClock.monoMillis();
            Long last = STRIP_REQ_AT.get(cn);
            if (last != null && now - last.longValue() < 30000L) {
                return;
            }
            if (STRIP_REQ_AT.size() > 256) {
                STRIP_REQ_AT.clear();
            }
            STRIP_REQ_AT.put(cn, Long.valueOf(now));
            java.util.List<String> names = new java.util.ArrayList<String>();
            for (Class<?> k : owners) {
                if (k != null) {
                    names.add(k.getName().replace('.', '/'));
                }
            }
            int n = com.terminalbane.client.AgentBridge.retrofitClasses(names);
            DamagePlan.invalidate(e.getClass());
            for (Class<?> k : owners) {
                DamagePlan.invalidate(k);
            }
            String after = "";
            try {
                after = TrueHealth.probe(e).text();
            } catch (Throwable ignored) {
            }
            GuardEvents.reportThrottled("stripDeathOverrides:" + cn,
                    "[剑·通用] 活类死亡链覆写（证据=" + (why == null ? "?" : why)
                            + "）⇒ 已请求 agent 剥掉覆写：目标=" + cn + "｜请求=" + names
                            + "（retrofit=" + n + "）｜剥后真相=" + after);
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.requestStripDeathOverrides", t);
        }
    }

    /** 【修1130】按类累计一次"三路全压回"。 */
    private static int bumpClass(String cn) {
        try {
            Integer prev = GUARD_BY_CLASS.get(cn);
            int v = (prev == null ? 0 : prev.intValue()) + 1;
            GUARD_BY_CLASS.put(cn, Integer.valueOf(v));
            if (GUARD_BY_CLASS.size() > 512) {
                GUARD_BY_CLASS.clear();
            }
            return v;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 【修1130】给这条钉记一次失败，返回累计次数。 */
    private static int bumpEntity(LivingEntity e) {
        try {
            Pin p = pinOf(e);
            if (p != null) {
                p.tries++;
                return p.tries;
            }
        } catch (Throwable ignored) {
            // 账没了就按 0 算（不影响放弃判据的类级那一半）
        }
        return 0;
    }

    /**
     * 【修1130】放弃血钉：摘钉、整类标记、落一条字段清单。
     *
     * <p>为什么"放弃"是正确动作而不是认输：改血对"读血覆写 + 每 tick 回填"的目标永远无效，
     * 继续钉只会每 5 tick 白烧一轮三路写。放弃后把证据交出去（点名 + 字段清单），
     * 由移除链/保活源断链接手——这也是 2026-12-03 局 {@code 第三方终端实体} 得出的同一条结论。
     */
    private static void giveUp(LivingEntity e, String cn, int entityTries, int clsTries) {
        try {
            UUID id = e.getUUID();
            // 【20261225】对象身份优先摘钉（随机 UUID 目标按 id 摘不到）。
            Pin gone = pinOf(e);
            if (gone != null) {
                unindexPin(gone);
                unlockPin(gone);
                if (gone.sealKey != null) {
                    HealthSeal.forget(gone.sealKey);
                }
            } else if (id != null) {
                HealthSeal.forget(id);
            }
            HealthTakeover.end(e);
            if (gone == null && id != null) {
                HealthTakeover.end(id);
            }
            boolean first = GAVE_UP_CLASSES.put(cn, Boolean.TRUE) == null;
            GAVE_UP.incrementAndGet();
            if (!first) {
                return; // 同类只落一次清单，避免刷屏
            }
            GuardEvents.reportThrottled("hpPinGiveUp:" + cn,
                    "[修1130 血钉·放弃] 类=" + cn + "｜本实体 " + entityTries + " 次 / 本类 " + clsTries
                            + " 次三路全被压回 ⇒ 判定改血无效，摘钉并转移除链"
                            + "｜字段清单=" + DerivedHealthField.dump(e)
                            + "｜派生标定=" + DerivedHealthField.lastNote());
        } catch (Throwable t) {
            SilentWatch.note("SyncHealthPin.giveUp", t);
        }
    }


    /** 【修1083】setter+直写双路均被写回的次数（血值守护存在的证据）。 */
    public static final AtomicLong GUARDED = new AtomicLong();

    /**
     * 【修1130】放弃血钉的次数（同一目标/同一类三路反复被压回，改血确定无效）。
     *
     * <p>为什么必须有这个上限：2026-12-12 局 {@code 外部实体/0x…} 在 63 秒里被钉了
     * <b>450 次</b>，每次白跑 setter+读陷阱+Unsafe 三路写，一次都没落地——纯烧 CPU，
     * 还把"守护证据"刷到 7 条/分钟。改血对这类目标永远无效，正确解法是转移除链 + 断保活源。
     */
    public static final AtomicLong GAVE_UP = new AtomicLong();

    /** 单个目标最多被"三路全压回"多少次就放弃（之后只走派生字段直写，不再跑读陷阱）。 */
    private static final int MAX_TRIES_PER_ENTITY = 12;
    /** 同一个类累计被压回多少次就整类标记"改血无效"（跨实体共享，避免换个实例重新烧一遍）。 */
    private static final int MAX_TRIES_PER_CLASS = 48;

    /** 按类累计的"三路全压回"次数。 */
    private static final Map<String, Integer> GUARD_BY_CLASS = new ConcurrentHashMap<String, Integer>();
    /** 已判定"改血无效"的类（key = 类名）。 */
    private static final Map<String, Boolean> GAVE_UP_CLASSES = new ConcurrentHashMap<String, Boolean>();

    /** 【修1130】该类是否已被判定"改血无效"（只读，给诊断/移除链用）。 */
    public static boolean healthWriteHopeless(String className) {
        return className != null && GAVE_UP_CLASSES.containsKey(className);
    }

    /** 【修1085】因 getHealth 返回 Infinity/NaN 而放弃血钉的次数（说明对手血量不可信）。 */
    public static final AtomicLong NONFINITE = new AtomicLong();

    private static LivingEntity resolve(MinecraftServer server, Pin p) {
        // 【20261225】Pin 里的弱引用优先；当前承载对象（复活/重建）用对象身份校验；
        //   随机 UUID 目标（sealKey==null）不做 UUID/id 查表回退，避免空转/误配。
        LivingEntity e = p.ref.get();
        if (e != null && (!e.isRemoved() || worldPresent(e))) {
            return e;
        }
        WeakReference<LivingEntity> curRef = p.currentRef;
        LivingEntity cur = curRef == null ? null : curRef.get();
        if (cur != null && cur != e && (!cur.isRemoved() || worldPresent(cur))) {
            return cur;
        }
        if (server == null || p.sealKey == null) {
            return null;
        }
        try {
            for (ServerLevel lv : server.getAllLevels()) {
                if (lv == null) {
                    continue;
                }
                Entity byId = lv.getEntity(p.entityId);
                if (byId instanceof LivingEntity le && (!le.isRemoved() || worldPresent(le))) {
                    // 【20261223-4】id 可能被回收/覆写：UUID 必须与钉入时一致，否则宁可当"目标已不在"（摘钉），
                    //   也不能把无关实体钉成 0 血（同链 HealthOnlyAttack.find 已为此加 UUID 复核）。
                    java.util.UUID lu = null;
                    try {
                        lu = le.getUUID();
                    } catch (Throwable ignored) {
                    }
                    if (p.sealKey != null && (p.sealKey.equals(lu)
                            || (p.entityUuid != null && p.entityUuid.equals(lu)))) {
                        return le;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 我方玩家血量兜底：只处理"被归零但没走死亡流程"这一种异常。 */
    private static void guardPlayers(MinecraftServer server) {
        // 【修652】只停玩家防御分支，checkDead 攻击钉血不受防御总闸牵连。
        if (!DefensePolicy.allowsRecoveryWrites() || ModeGate.noIntervention()) {
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p == null || !holdsOurSword(p)) {
                continue;
            }
            try {
                UUID id = p.getUUID();
                float hp = p.getHealth();
                PLAYER_SAMPLE.incrementAndGet();
                if (hp > 0.0F) {
                    PLAYER_LAST.put(id, Float.valueOf(hp));
                    continue;
                }
                // 【修663】旧写法 `if (p.isDeadOrDying() || p.hurtTime > 0) continue;` 是**死代码**：
                //   原版 isDeadOrDying() 等价于 getHealth() <= 0，能走到这里时它恒真 ⇒ 写回永远不发生
                //   （2026-11-04 局自证 护=0）。现在改看 deathTime/hurtTime + 生命周期阶段。
                Float last = PLAYER_LAST.get(id);
                boolean wasPositive = last != null && last.floatValue() > 0.0F;
                // 【修663】OFFLINE（本局还没建会话）也算"不在死亡流程里"；旧写法只认 ACTIVE 会把这类玩家漏掉。
                PlayerLifecycleCoordinator.Phase phase663 = PlayerLifecycleCoordinator.phase(id);
                boolean lifecycleActive = phase663 == PlayerLifecycleCoordinator.Phase.ACTIVE
                        || phase663 == PlayerLifecycleCoordinator.Phase.OFFLINE;
                if (!FakeHolderWardPolicy.shouldRepairHolderHealth(true, wasPositive, hp,
                        p.deathTime, p.hurtTime, lifecycleActive)) {
                    continue;
                }
                pinNow(p, last.floatValue(), false);
                PLAYER_FIX.incrementAndGet();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 是否握着我方那把剑（结构性判据，不看玩家名）。 */
    private static boolean holdsOurSword(ServerPlayer p) {
        try {
            return p.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem
                    || p.getOffhandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem;
        } catch (Throwable t) {
            return false;
        }
    }
}