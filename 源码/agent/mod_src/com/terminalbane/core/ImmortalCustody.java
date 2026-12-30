package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【修1038】**不死实体收容状态机**（篡改型生物 / 篡改型Boss / 第三方终端）——跨 tick 持久推进。
 *
 * <p>03:xx 局落地失败复盘：旧版把"停 tick 扫描 → purge → 写移除 → 核验"塞进**一次 20ms 预算**里，
 * 停 tick 的反射扫描把预算吃光 ⇒ 后面每一步从未执行，每秒从头再来一次（[防] 刷屏、实体一直留着）。
 *
 * <p>本版改成**每目标一个持久 {@link Job}**，阶段跨 tick 续做（预算截断只暂停当前阶段，不放弃整轮）：
 * <ol>
 *   <li><b>PURGE（≤30ms）</b>：按对象身份从 byId/byUuid/分区/ChunkMap/代理内层删键（{@link ObjectIdentityPurge}）；</li>
 *   <li><b>REMOVE（≤2ms）</b>：直写 removalReason + 移除包（不依赖被覆写的 remove/setRemoved/isRemoved）；</li>
 *   <li><b>VERIFY（≤10ms）</b>：{@link ObjectIdentityPurge#verifyGoneFast} 通过即**收容成功**——
 *       tick 表残留不算失败；</li>
 *   <li><b>TICK（≤5ms，仅失败后偶尔做）</b>：按对象身份从 EntityTickList/navigatingMobs 删
 *       （删不净不影响成功判据）。通用化后不再有前置 suppress mixin 的性能捷径。</li>
 * </ol>
 *
 * <p>诊断纪律：{@code [防]} 收容行只在**阶段变化 / 成功 / 每 5 秒**打一条（旧版 1 行/秒刷屏）；
 * 剑命中不死类时由 {@code BaneSwordItem} 打一条 {@code [攻]} 步骤链（入口→收容阶段→世界核验），
 * 收容卡点用 {@link #stageName(int)} 明示。
 */
public final class ImmortalCustody {

    /** 状态推进节流：每 250ms 推进一次（跨 tick 续做；一局里通常 1~3 轮完成）。 */
    private static final long SCAN_MS = 250L;
    /** 单次 tickServer 推进的总预算（ms）：预算到期只暂停，Job 保留。 */
    private static final int PASS_BUDGET_MS = 40;
    /** 剑命中时同步推进的预算（ms）：让用户下一帧就能看到结果。 */
    private static final int SYNC_BUDGET_MS = 60;
    /** 单 stage 预算。 */
    private static final int PURGE_MS = 30;
    private static final int REMOVE_MS = 3;
    private static final int VERIFY_MS = 12;
    private static final int TICK_MS = 5;
    /** 每个目标的 Job 上限（防对手刷身份把 map 撑爆）。 */
    private static final int MAX_JOBS = 128;
    /** [防] 收容行最小间隔（ms）。 */
    private static final long PRINT_MS = 5000L;
    /** 【P0-3】收容成功后的观察窗采样（相对成功时刻；至少 2–3 轮确认无回挂再撤）。 */
    private static final long[] WATCH_SAMPLES_MS = {1000L, 3000L, 5000L};
    private static final int MAX_WATCH = 128;
    private static final int MAX_WATCH_EXTENSIONS = 3;
    /** 【20261227 回挂风暴】同组重扫最小间隔：预算不足/回挂未清完时再次扫描的退避下限。 */
    private static final long WATCH_RESCAN_MIN_MS = 500L;
    /** 同组回挂退避上限（按回挂轮次线性退避，封顶 4s）。 */
    private static final long WATCH_RESCAN_MAX_MS = 4000L;
    /** 单组观察窗最长存活：到点仍持续回挂则清 Watch + 冷却（含预算不足的续扫轮，防无限循环）。 */
    private static final long WATCH_MAX_LIFE_MS = 30_000L;
    /** 超过回挂上限后，同组冷却期内不再重建 Watch（防 beginWatch 反复新建导致无限循环）。 */
    private static final long WATCH_SUPPRESS_MS = 60_000L;
    private static final int MAX_WATCH_SUPPRESS = 256;
    private static final int MAX_LINKED = 48;
    /** 【本轮修复】单次 tickWatches 里最多同步再收容的残影数（其余留到下一轮；防止 37+ 残影 × 40ms 把服务端拖死）。 */
    private static final int MAX_REENTRY_HITS = 4;

    /** 阶段常量（顺序即推进顺序；核验通过即成功，不必走 TICK）。 */
    public static final int STAGE_PURGE = 0;
    public static final int STAGE_REMOVE = 1;
    public static final int STAGE_VERIFY = 2;
    public static final int STAGE_TICK = 3;

    public static final AtomicLong SCANS = new AtomicLong();
    public static final AtomicLong KILLED = new AtomicLong();
    public static final AtomicLong FAILED = new AtomicLong();
    public static final AtomicLong BUS_RESTORES = new AtomicLong();
    public static final AtomicLong STAGES = new AtomicLong();
    public static final AtomicLong WATCHED = new AtomicLong();
    public static final AtomicLong WATCH_CLEAN = new AtomicLong();
    public static final AtomicLong WATCH_REENTRIES = new AtomicLong();
    public static final AtomicLong LINKED_PURGED = new AtomicLong();
    private static final AtomicLong SEQ = new AtomicLong();

    /** 每个目标一个持久 Job（键=对象身份哈希：篡改型Boss的 UUID 每次调用都随机，绝不能用 UUID 当键）。 */
    private static final class Job {
        /** 【修1102 · 审查 P2】第一轮先停 tick（原来是 purge）：
         *  purge 把实体从容器摘掉后，它本 tick 仍可能被 tick 逻辑重新塞回 EntityTickList，
         *  于是第一轮日志常见「摘空/0处」，要等到第 3 轮才补停 tick。
         *  先停 tick ⇒ 摘除结果不会被立刻覆盖，多数目标第一轮就能过核验。 */
        int stage = STAGE_TICK;
        int cycles;
        long lastRunMs;
        /** 【20261224 性能】连续无进展轮数：卡住的收容目标按 250→500→750→1000ms 退避。 */
        int failRounds;
        int printedStage = -1;
        long lastPrintMs;
        String detail = "-";
        boolean barNoted;
        boolean linkedCaptured;
        List<Entity> linked = new ArrayList<Entity>();
        long seq = SEQ.incrementAndGet();

        String line() {
            return stageName(stage) + "｜" + detail + "｜轮=" + cycles;
        }
    }

    private static final Map<Integer, Job> JOBS = new ConcurrentHashMap<Integer, Job>();

    /** 【P0-3】收容成功后的观察窗：按类/UUID/id 复查回挂，回挂则自动再收容并延长。 */
    private static final class Watch {
        Entity target;
        ServerLevel level;
        /** 【20261227 去重】组键=维度+类+(classWide ? '*' : UUID)；同组只保留一个 Watch。 */
        String key;
        long startedMs;
        int nextIndex;
        int extensions;
        int samples;
        int reentries;
        /** 【20261227】同组回挂轮次（退避用）、下一次允许重扫的时刻与建组时刻（寿命上限）。 */
        int reentryBursts;
        long nextScanMs;
        long bornMs;
        String className;
        String rootPkg;
        String displayName;
        UUID uuid;
        int entityId;
        boolean classWide;
        long seq = SEQ.incrementAndGet();

        String line() {
            return "观察=" + samples + "/" + WATCH_SAMPLES_MS.length + "｜回挂=" + reentries
                    + "｜延长=" + extensions;
        }
    }

    /** 【20261227 回挂风暴】按组去重：旧版按 target 身份建 Watch，111 个残影 ⇒ 111 个 Watch，
     *  每个 Watch 都做一次全表 findServerResidues 并再收容 4 个 ⇒ O(n²) 回挂风暴与线程/实体膨胀。
     *  现在键=维度+类+(classWide ? 类 : 类+UUID)，同一组残影只建一个 Watch、每轮只扫一次。 */
    private static final Map<String, Watch> WATCHES = new ConcurrentHashMap<String, Watch>();
    /** 达到回挂上限后被抑制重建的组（key → 冷却截止 ms）；有界（>MAX_WATCH_SUPPRESS 时清过期/整表）。 */
    private static final Map<String, Long> WATCH_SUPPRESSED_UNTIL = new ConcurrentHashMap<String, Long>();
    public static final AtomicLong WATCH_SUPPRESSED = new AtomicLong();
    private static volatile long lastScanMs;
    private static volatile String last = "-";

    private ImmortalCustody() {
    }

    public static String stageName(int stage) {
        switch (stage) {
            case STAGE_PURGE:
                return "purge";
            case STAGE_REMOVE:
                return "移除";
            case STAGE_VERIFY:
                return "世界核验";
            case STAGE_TICK:
                return "停tick";
            default:
                return "?";
        }
    }

    /**
     * 【20261222 · 规则合规】是否“难杀实体”：只看**实际行为/状态**，不点名第三方类。
     * 已抹除/已建立中和会话，或检测到静态自愈表、复活标志、自愈方法的模组实体 ⇒ true。
     */
    public static boolean isImmortal(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (KillStateTable.isErased(e) || NeutralizeSession.isErasedEntity(e)
                    || NeutralizeSession.shouldHide(e)) {
                return true;
            }
            String cn = e.getClass().getName();
            String root = NeutralizeSession.rootPackageOf(cn);
            return !root.isEmpty() && NeutralizeSession.detectSelfHealing(e.getClass(), root);
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.isImmortal", t);
            return false;
        }
    }

    public static ImmortalClass.Kind kindOf(Entity e) {
        try {
            return isImmortal(e) ? ImmortalClass.Kind.SELF_HEALING : ImmortalClass.Kind.NONE;
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.kindOf", t);
            return ImmortalClass.Kind.NONE;
        }
    }

    /** 通用总开关：所有行为判定为自愈/难杀的实体统一由 immortalCustody 控制。 */
    public static boolean allowed(ImmortalClass.Kind kind) {
        try {
            return kind == ImmortalClass.Kind.SELF_HEALING && BaneConfig.immortalCustody;
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.allowed", t);
            return false;
        }
    }

    /**
     * 【修1038/修1230】该类的 tick 是否已被前置抑制跑过（跑过 ⇒ 跳过昂贵停 tick 扫描）。
     * 通用化后不再依赖任何点名第三方类的 suppress mixin：统一走完整扫描，
     * 功能等价（只是不做这个性能优化），因此恒 false。
     */
    public static boolean tickSuppressed(ImmortalClass.Kind kind) {
        return false;
    }

    /** 由 GuardTicker 每 tick 驱动：每 250ms 推进一次（跨 tick 续做）。 */
    public static void tickServer(MinecraftServer server) {
        try {
            if (server == null || !server.isRunning() || server.isStopped() || !server.isSameThread()) {
                return;
            }
            restoreBusIfNeeded();
            // 【20261222】服务端会话级事件闸门：周期摘活跃自愈根包的 Tick/Render/GUI/Boss 监听
            long _gtPurge = Prof.begin();
            try {
                NeutralizeSession.purgeServerListeners();
            } catch (Throwable ignored) {
            } finally {
                Prof.end("GT:ListenerPurge", _gtPurge);
            }
            // 【20261223】回响式全局开关对账（软空壳/Mixin 抹除/全局事件闸门/全局调用剥除）
            long _gtEcho = Prof.begin();
            try {
                EchoSwitches.tick();
            } catch (Throwable ignored) {
            } finally {
                Prof.end("GT:EchoSwitches", _gtEcho);
            }
            long now = TrustedClock.monoMillis();
            if (now - lastScanMs < SCAN_MS) {
                return;
            }
            lastScanMs = now;
            SCANS.incrementAndGet();
            if (JOBS.size() > MAX_JOBS) {
                JOBS.clear();
            }
            // 【本轮修复】一次扫描（约 250ms 一次）给 ImmortalCustody 的总预算：旧版每个目标各拿 40ms，
            //   残影多时一帧能跑 1.5s+；17:22 局甚至用 26–37s 把服务端线程卡成平线。预算到期只暂停，Job 保留。
            long passDeadline = TimeBudget.deadline(PASS_BUDGET_MS);
            for (ServerLevel lv : server.getAllLevels()) {
                if (TimeBudget.expired(passDeadline)) {
                    TimeBudget.trip("ImmortalCustody.pass");
                    break;
                }
                for (Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                    if (TimeBudget.expired(passDeadline)) {
                        TimeBudget.trip("ImmortalCustody.pass");
                        break;
                    }
                    boolean sessionTarget = false;
                    try {
                        sessionTarget = NeutralizeSession.isErasedEntity(e);
                    } catch (Throwable ignored) {
                    }
                    if (!isImmortal(e) && !sessionTarget) {
                        // 【修1101 · 审查 P0-1】agent 交接过来的漂移类：不走战斗语义，直接按不死类收容。
                        //   只受 immortalCustody 总开关约束，避免公开目录的名单变成"任意实体处决器"。
                        if (!(AgentDriftHandoff.isHandoff(e.getClass().getName()) && BaneConfig.immortalCustody)) {
                            continue;
                        }
                    }
                    ImmortalClass.Kind kind = kindOf(e);
                    if (kind != ImmortalClass.Kind.NONE && !allowed(kind)) {
                        continue;   // 已知不死类仍按各自开关；handoff 未知类走上面的总开关
                    }
                    try {
                        int key = System.identityHashCode(e);
                        Job job = JOBS.get(key);
                        if (job == null) {
                            job = new Job();
                            JOBS.put(key, job);
                        }
                        // 【20261224 性能】有进展的目标维持 250ms；同一 stage 连续失败则 250→500→750→1000ms
                        //   退避（治收容不掉的顽固实体每 250ms 吃 40ms 预算）。剑命中同步路径 handleNow 不受影响。
                        long waitMs = SCAN_MS * (1L + Math.min(job.failRounds, 3));
                        if (now - job.lastRunMs < waitMs) {
                            continue;
                        }
                        job.lastRunMs = now;
                        int stageBefore = job.stage;
                        boolean ok = runStages(job, lv, e, passDeadline);
                        printStage(job, e, ok, false);
                        if (ok) {
                            JOBS.remove(key);
                            KILLED.incrementAndGet();
                        } else {
                            if (job.stage != stageBefore) {
                                job.failRounds = 0;
                            } else if (job.failRounds < 3) {
                                job.failRounds++;
                            }
                            FAILED.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        SilentWatch.note("ImmortalCustody.target", t);
                    }
                }
            }
            tickWatches(now, passDeadline);
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.tickServer", t);
        }
    }

    /** 按总 deadline 夹紧单 stage 预算（返回 0 表示已到期，本 stage 不做）。 */
    private static int budgetFor(int wantMs, long deadline) {
        try {
            if (deadline <= 0L) {
                return wantMs;
            }
            long rem = TimeBudget.remainingMs(deadline);
            if (rem <= 0L) {
                return 0;
            }
            return (int) Math.max(1L, Math.min((long) wantMs, rem));
        } catch (Throwable t) {
            return wantMs;
        }
    }

    /** 剑命中不死类：同步推进一次（≤60ms），让玩家下一帧就看到结果/卡点。 */
    public static boolean handleNow(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            boolean known = isImmortal(target);
            // 【修1101】agent 交接过来的漂移类：剑命中时也立即推进收容（受总开关约束）
            boolean handoff = !known && BaneConfig.immortalCustody
                    && AgentDriftHandoff.isHandoff(target.getClass().getName());
            if (!known && !handoff) {
                return false;
            }
            ImmortalClass.Kind kind = kindOf(target);
            if (known && !allowed(kind)) {
                return false;
            }
            if (!(target.level() instanceof ServerLevel lv)) {
                return false;
            }
            // 【修1038】已经核验过的不再重复建 Job（收容成功后 ErasedState 会挡后续链，但剑仍可能点它）
            if (ObjectIdentityPurge.verifyGoneFast(lv, target)) {
                return true;
            }
            int key = System.identityHashCode(target);
            Job job = JOBS.get(key);
            if (job == null) {
                job = new Job();
                JOBS.put(key, job);
            }
            boolean ok = runStages(job, lv, target, TimeBudget.deadline(SYNC_BUDGET_MS));
            printStage(job, target, ok, true);
            if (ok) {
                JOBS.remove(key);
                KILLED.incrementAndGet();
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.handleNow", t);
            return false;
        }
    }

    /**
     * 【修1106】对"读血/判死被覆写"的行为特征硬目标（外部模组 等）走分阶段收容。
     * 与 {@link #handleNow} 的区别：不看类名点名表，改看 {@link DamagePlan#hardRead} 行为判据，
     * 只收非玩家、已过准入的目标；受 immortalCustody 开关约束。
     */
    public static boolean custodyHardRead(Entity target) {
        try {
            if (!BaneConfig.immortalCustody || target == null
                    || (target instanceof net.minecraft.world.entity.player.Player
                        && !SelfKillPass.active(target) && !AttackScope.isAttackTarget(target))
                    || !(target.level() instanceof ServerLevel lv)) {
                return false;
            }
            if (!DamagePlan.hardRead(target)) {
                return false;
            }
            if (ObjectIdentityPurge.verifyGoneFast(lv, target)) {
                return true;
            }
            int key = System.identityHashCode(target);
            Job job = JOBS.get(key);
            if (job == null) {
                job = new Job();
                JOBS.put(key, job);
            }
            boolean ok = runStages(job, lv, target, TimeBudget.deadline(SYNC_BUDGET_MS));
            printStage(job, target, ok, true);
            if (ok) {
                JOBS.remove(key);
                KILLED.incrementAndGet();
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.custodyHardRead", t);
            return false;
        }
    }

    /** 兼容旧调用（BaneCore 早期分支用）：等价于 handleNow。 */
    public static boolean attempt(ServerLevel level, Entity target) {
        return handleNow(target);
    }

    /** 世界身份核验（收容成功判据；不把 tick 表残留当失败）。 */
    public static boolean verifyGone(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            if (!(target.level() instanceof ServerLevel lv)) {
                return false;
            }
            return ObjectIdentityPurge.verifyGoneFast(lv, target);
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.verifyGone", t);
            return false;
        }
    }

    /** 状态机推进：每次只做当前阶段；预算到期只暂停（Job 保留，下一轮继续）。 */
    private static boolean runStages(Job job, ServerLevel level, Entity target, long deadline) {
        try {
            ImmortalClass.Kind kind = kindOf(target);
            for (int guard = 0; guard < 8; guard++) {
                if (TimeBudget.expired(deadline)) {
                    TimeBudget.trip("ImmortalCustody." + stageName(job.stage));
                    return false;   // 状态保留：下一轮从当前 stage 续做
                }
                STAGES.incrementAndGet();
                switch (job.stage) {
                    case STAGE_PURGE: {
                        // 【本轮修复】PURGE 用总 deadline 夹紧（旧版永远给 30ms，外层 40ms 总预算形同虚设）。
                        int purgeMs = budgetFor(PURGE_MS, deadline);
                        if (purgeMs <= 0) {
                            return false;
                        }
                        ensureLinked(job, level, target);
                        ObjectIdentityPurge.Result r = ObjectIdentityPurge.strip(level, target, purgeMs);
                        job.detail = "purge=" + r.line();
                        job.stage = STAGE_REMOVE;
                        break;
                    }
                    case STAGE_REMOVE: {
                        long dl = TimeBudget.deadline(REMOVE_MS);
                        // 【修1039】血条清理：移除阶段就登记（失败也尝试）
                        if (!job.barNoted) {
                            job.barNoted = true;
                            try {
                                BossBarPurge.noteDead(target);
                            } catch (Throwable t) {
                                SilentWatch.note("ImmortalCustody.barPurge", t);
                            }
                        }
                        ObjectIdentityPurge.stripLevelShallow(level, target);
                        try {
                            Suppressor.forceRemovedReason(target);
                            RemovalPacket.broadcast(level, target);
                        } catch (Throwable t) {
                            SilentWatch.note("ImmortalCustody.remove", t);
                        }
                        job.detail = "移除包=✓";
                        job.stage = STAGE_VERIFY;
                        if (TimeBudget.expired(dl)) {
                            TimeBudget.trip("ImmortalCustody.remove");
                        }
                        break;
                    }
                    case STAGE_VERIFY: {
                        long dl = TimeBudget.deadline(VERIFY_MS);
                        boolean gone = ObjectIdentityPurge.verifyGoneFast(level, target);
                        job.cycles++;
                        if (gone) {
                            job.detail = "世界核验=通过（第 " + job.cycles + " 轮）";
                            success(level, target, kind, job);
                            last = target.getClass().getSimpleName() + " ⇒ " + job.line();
                            return true;
                        }
                        job.detail = "世界核验=不通过（第 " + job.cycles + " 轮）";
                        // 失败：先继续 purge（对象身份删键可分批），每 3 轮补一次停 tick
                        job.stage = (job.cycles % 3 == 0) ? STAGE_TICK : STAGE_PURGE;
                        if (TimeBudget.expired(dl)) {
                            TimeBudget.trip("ImmortalCustody.verify");
                        }
                        break;
                    }
                    case STAGE_TICK: {
                        if (tickSuppressed(kind)) {
                            job.detail = "tick已抑制(suppress mixin APPLIED)";
                        } else {
                            long dl = TimeBudget.deadline(TICK_MS);
                            int tickMs = budgetFor(TICK_MS, deadline);
                            boolean ok = tickMs > 0 && ObjectIdentityPurge.stopTickFast(level, target, tickMs);
                            job.detail = "停tick=" + (ok ? "✓" : "✗") + "（tick残留不算失败）";
                            if (TimeBudget.expired(dl)) {
                                TimeBudget.trip("ImmortalCustody.tick");
                            }
                        }
                        job.stage = STAGE_PURGE;
                        break;
                    }
                    default:
                        job.stage = STAGE_PURGE;
                        break;
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.runStages", t);
            job.detail = "异常:" + t.getClass().getSimpleName();
            return false;
        }
    }

    private static void success(ServerLevel level, Entity target, ImmortalClass.Kind kind, Job job) {
        try {
            GhostRegistry.rememberGhost(target);
            // 【修1039】收容成功再补一次血条清理（防序列化残留/第三方重加）
            BossBarPurge.noteDead(target);
            ErasedState.mark(target);
            // 【20261222 · P0-2】收容成功=强证据：该自愈类记入 24h 自愈类灭绝（/tbk unban 可清）
            NeutralizeSession.confirmSelfHealingClass(target);
            HardBan.add(target, "修1038 不死收容 " + ImmortalClass.kindName(kind));
            HardBan.addSpot(target, "修1038 不死收容 " + ImmortalClass.kindName(kind));
            // 【P0-3】同一次收容把部件/召唤物/血条/阶段状态一并清掉
            purgeLinked(level, target, job);
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.success", t);
        }
        try {
            ActionLedger.record("immortalCustody", target.getClass().getName() + " ⇒ " + job.line());
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.successLedger", t);
        }
        try {
            // 【P0-1】收容成功也纳入客户端延时复核
            KillVerifier.postCheck(target, "custody", true);
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.postCheck", t);
        }
        try {
            // 【P0-3】不立即撤柜：至少观察 1s/3s/5s 无回挂再撤（回挂自动再收容并延长）
            beginWatch(level, target);
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.beginWatch", t);
        }
    }

    /** 【P0-3】抓取部件/召唤物/受控实体（同一收容毕业清）。 */
    private static void ensureLinked(Job job, ServerLevel level, Entity target) {
        try {
            if (job.linkedCaptured || job.linked.size() >= MAX_LINKED) {
                return;
            }
            job.linkedCaptured = true;
            java.util.Set<Entity> seen = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<Entity, Boolean>());
            for (Entity e : PartGraph.expand(target)) {
                addLinked(job, seen, target, e);
            }
            String root = NeutralizeSession.rootPackageOf(target.getClass().getName());
            for (Entity e : StoragePurger.copyAll(level.getAllEntities())) {
                if (job.linked.size() >= MAX_LINKED) {
                    break;
                }
                if (e == null || e == target || e instanceof net.minecraft.world.entity.player.Player) {
                    continue;
                }
                if (seen.contains(e)) {
                    continue;
                }
                if (ownedBy(e, target)) {
                    addLinked(job, seen, target, e);
                    continue;
                }
                if (root != null && !root.isEmpty()) {
                    String cn = e.getClass().getName();
                    if (cn.startsWith(root + ".")) {
                        String sn = e.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
                        if (sn.contains("summon") || sn.contains("minion") || sn.contains("servant")
                                || sn.contains("familiar") || sn.contains("clone")
                                || sn.contains("wither") || sn.contains("shield")
                                || sn.contains("barrier") || sn.contains("part")) {
                            try {
                                if (e.distanceToSqr(target) <= 48.0D * 48.0D) {
                                    addLinked(job, seen, target, e);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.ensureLinked", t);
        }
    }

    private static void addLinked(Job job, java.util.Set<Entity> seen, Entity target, Entity e) {
        if (e == null || e == target || e instanceof net.minecraft.world.entity.player.Player
                || job.linked.size() >= MAX_LINKED) {
            return;
        }
        if (seen.add(e)) {
            job.linked.add(e);
        }
    }

    /** 目标对 e 是否具所有权/控制关系（owner/ownerUUID/master/controller 字段/方法）。 */
    private static boolean ownedBy(Entity e, Entity target) {
        try {
            UUID tid = Identity.canonical(target.getUUID());
            for (Class<?> c = e.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (m.getParameterCount() != 0) {
                        continue;
                    }
                    String n = m.getName().toLowerCase(java.util.Locale.ROOT);
                    if (!(n.contains("owner") || n.contains("master") || n.contains("controller")
                            || n.contains("leader"))) {
                        continue;
                    }
                    try {
                        m.setAccessible(true);
                        Object v = m.invoke(e);
                        if (v == target) {
                            return true;
                        }
                        if (v instanceof Entity ve && tid != null
                                && tid.equals(Identity.canonical(ve.getUUID()))) {
                            return true;
                        }
                        if (v instanceof UUID vu && tid != null && tid.equals(Identity.canonical(vu))) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                    if (!(n.contains("owner") || n.contains("master") || n.contains("controller")
                            || n.contains("leader"))) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(e);
                        if (v == target) {
                            return true;
                        }
                        if (v instanceof Entity ve && tid != null
                                && tid.equals(Identity.canonical(ve.getUUID()))) {
                            return true;
                        }
                        if (v instanceof UUID vu && tid != null && tid.equals(Identity.canonical(vu))) {
                            return true;
                        }
                        if (v != null) {
                            for (java.lang.reflect.Method gm : v.getClass().getMethods()) {
                                if (gm.getParameterCount() == 0 && gm.getReturnType() == Entity.class) {
                                    try {
                                        gm.setAccessible(true);
                                        if (gm.invoke(v) == target) {
                                            return true;
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【P0-3】毕业清：主体+部件+召唤物+血条+阶段状态。 */
    private static void purgeLinked(ServerLevel level, Entity target, Job job) {
        int n = 0;
        try {
            List<Entity> all = new ArrayList<Entity>(job.linked);
            all.add(target);
            java.util.Set<Entity> seen = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<Entity, Boolean>());
            for (Entity e : all) {
                if (e == null || e instanceof net.minecraft.world.entity.player.Player) {
                    continue;
                }
                for (Entity part : PartGraph.expand(e)) {
                    if (part == null || part instanceof net.minecraft.world.entity.player.Player
                            || !seen.add(part)) {
                        continue;
                    }
                    try {
                        BossBarPurge.noteDead(part);
                    } catch (Throwable ignored) {
                    }
                    try {
                        GhostRegistry.rememberGhost(part);
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (part != target) {
                            ErasedState.mark(part);
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        ObjectIdentityPurge.stripLevelShallow(level, part);
                        Suppressor.forceRemovedReason(part);
                        RemovalPacket.broadcast(level, part);
                        n++;
                    } catch (Throwable t) {
                        SilentWatch.note("ImmortalCustody.purgeLinked", t);
                    }
                }
            }
            if (n > 0) {
                LINKED_PURGED.addAndGet(n);
                ActionLedger.record("immortalLinked", target.getClass().getName()
                        + " 同案清理部件/召唤物=" + n);
                GuardEvents.reportThrottled("immortalLinked:" + target.getClass().getName(),
                        "【P0-3】收容同时清理部件/召唤物/血条：" + target.getClass().getName()
                                + " 共 " + n + " 个");
            }
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.purgeLinked", t);
        }
    }

    /** 【P0-3】开启成功后的观察窗。 */
    private static void beginWatch(ServerLevel level, Entity target) {
        try {
            if (level == null || target == null) {
                return;
            }
            String className = target.getClass().getName();
            String rootPkg = NeutralizeSession.rootPackageOf(className);
            String displayName = null;
            try {
                displayName = target.getName().getString();
            } catch (Throwable ignored) {
            }
            UUID uuid = null;
            try {
                uuid = Identity.canonical(target.getUUID());
            } catch (Throwable ignored) {
            }
            int entityId = -1;
            try {
                entityId = target.getId();
            } catch (Throwable ignored) {
            }
            boolean classWide = NeutralizeSession.isClassWide(className);
            String dim = dimensionKey(level);
            String key = watchKey(dim, className, uuid, entityId, classWide);
            long now = TrustedClock.monoMillis();
            Watch existing = WATCHES.get(key);
            if (existing == null && !classWide) {
                // 【20261227】同类的 classWide 组已存在时并入它（类别状态可能在两次收容间翻转），避免同组双 Watch。
                existing = WATCHES.get(watchKey(dim, className, uuid, entityId, true));
            }
            if (existing != null) {
                // 【20261227 去重】同组只更新代表目标；不新建 Watch、不重置 nextIndex/extensions
                //   （旧版每次收容成功都新建 Watch：extensions 归零 + 观察窗重来 ⇒ 回挂可无限循环）。
                existing.level = level;
                existing.target = target;
                if (displayName != null) {
                    existing.displayName = displayName;
                }
                return;
            }
            Long suppressedUntil = WATCH_SUPPRESSED_UNTIL.get(key);
            if (suppressedUntil != null) {
                if (now < suppressedUntil.longValue()) {
                    WATCH_SUPPRESSED.incrementAndGet();
                    return;   // 冷却期内不再重建（防止同一组回挂反复重建 Watch）
                }
                WATCH_SUPPRESSED_UNTIL.remove(key);
            }
            if (WATCHES.size() >= MAX_WATCH) {
                evictOldestWatch();   // 【20261227】不整表清空（旧版 clear 会瞬间丢掉所有观察状态）
            }
            Watch w = new Watch();
            w.key = key;
            w.level = level;
            w.target = target;
            w.startedMs = now;
            w.bornMs = now;
            w.className = className;
            w.rootPkg = rootPkg;
            w.displayName = displayName;
            w.uuid = uuid;
            w.entityId = entityId;
            w.classWide = classWide;
            WATCHES.put(key, w);
            WATCHED.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.beginWatch", t);
        }
    }

    /** 【20261227】观察组键：同维度同类的 classWide 目标合并为一个组；否则按 类+UUID（无 UUID 用 entityId）。 */
    static String watchKey(String dim, String className, UUID uuid, int entityId, boolean classWide) {
        String cls = className == null ? "-" : className;
        String d = dim == null ? "?" : dim;
        if (classWide) {
            return "C|" + d + "|" + cls;
        }
        if (uuid != null) {
            return "U|" + d + "|" + cls + "|" + uuid;
        }
        if (entityId >= 0) {
            return "I|" + d + "|" + cls + "|" + entityId;
        }
        return "X|" + d + "|" + cls;
    }

    /** 【20261227】同组回挂退避：1s 起按回挂轮次线性增长，封顶 4s（有限重试，不再每 250ms 重扫全表）。 */
    static long watchBackoffMs(int bursts) {
        int b = bursts < 1 ? 1 : bursts;
        long ms = 1000L * b;
        return Math.min(ms, WATCH_RESCAN_MAX_MS);
    }

    private static String dimensionKey(ServerLevel level) {
        try {
            return level.dimension().location().toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /** 【20261227】WATCHES 达到上限时只清最旧一个（旧版直接 clear 全表，会瞬间丢掉所有观察状态）。 */
    private static void evictOldestWatch() {
        String oldestKey = null;
        long oldestSeq = Long.MAX_VALUE;
        for (Map.Entry<String, Watch> en : WATCHES.entrySet()) {
            Watch x = en.getValue();
            if (x != null && x.seq < oldestSeq) {
                oldestSeq = x.seq;
                oldestKey = en.getKey();
            }
        }
        if (oldestKey != null) {
            WATCHES.remove(oldestKey);
        }
    }

    /** 【20261227】记录抑制窗口（有界：只保留冷却中的键）。 */
    private static void suppressWatch(String key, long now) {
        if (key == null) {
            return;
        }
        try {
            if (WATCH_SUPPRESSED_UNTIL.size() > MAX_WATCH_SUPPRESS) {
                for (Map.Entry<String, Long> en : WATCH_SUPPRESSED_UNTIL.entrySet()) {
                    Long until = en.getValue();
                    if (until == null || until.longValue() <= now) {
                        WATCH_SUPPRESSED_UNTIL.remove(en.getKey());
                    }
                }
                if (WATCH_SUPPRESSED_UNTIL.size() > MAX_WATCH_SUPPRESS) {
                    WATCH_SUPPRESSED_UNTIL.clear();
                }
            }
            WATCH_SUPPRESSED_UNTIL.put(key, Long.valueOf(now + WATCH_SUPPRESS_MS));
        } catch (Throwable ignored) {
        }
    }

    /** 【20261227】同组回挂到上限/寿命 ⇒ 清 Watch、记冷却并留一条抑制日志（不记“观察窗通过”）。 */
    private static void dropWatchWithSuppress(Watch w, long now) {
        WATCHES.remove(w.key, w);
        suppressWatch(w.key, now);
        WATCH_SUPPRESSED.incrementAndGet();
        ActionLedger.record("custodyWatchSuppressed", w.className
                + " 回挂=" + w.reentries + " 延长=" + w.extensions
                + " ⇒ 已达上限（" + MAX_WATCH_EXTENSIONS + " 次延长/" + (WATCH_MAX_LIFE_MS / 1000L)
                + "s），清 Watch 并抑制重建 " + (WATCH_SUPPRESS_MS / 1000L) + "s");
        GuardEvents.reportThrottled("custodyWatchCap:" + w.className,
                "【P0-3】观察窗回挂超过上限（" + w.className + "）：已清 Watch 并抑制重建 "
                        + (WATCH_SUPPRESS_MS / 1000L) + "s");
    }

    /** 【P0-3】观察窗推进：按 1s/3s/5s 复查；发现回挂自动再收容并延长（同组有限次 + 退避）。 */
    private static void tickWatches(long now, long deadline) {
        if (WATCHES.isEmpty()) {
            return;
        }
        List<Watch> snap = new ArrayList<Watch>(WATCHES.values());
        for (Watch w : snap) {
            try {
                if (w == null || w.level == null || w.key == null) {
                    continue;
                }
                if (TimeBudget.expired(deadline)) {
                    TimeBudget.trip("ImmortalCustody.watch");
                    return;
                }
                // 【20261227】同组已合并/移除 ⇒ 本快照项作废；每个组在本轮最多只查一次 findServerResidues。
                if (WATCHES.get(w.key) != w) {
                    continue;
                }
                if (WATCH_SAMPLES_MS.length == 0) {
                    WATCHES.remove(w.key, w);
                    continue;
                }
                if (w.nextIndex >= WATCH_SAMPLES_MS.length) {
                    WATCHES.remove(w.key, w);
                    WATCH_CLEAN.incrementAndGet();
                    continue;
                }
                if (now < w.nextScanMs) {
                    continue;   // 【20261227】同组退避未到：不重扫全表
                }
                long due = w.startedMs + WATCH_SAMPLES_MS[w.nextIndex];
                if (now < due) {
                    continue;
                }
                w.samples++;
                // 【20261227】一个组一轮只做一次全表残影查询（旧版每个残影 Watch 各查一次 ⇒ O(n²)）。
                List<Entity> hits = NeutralizeSession.findServerResidues(
                        w.level, w.className, w.uuid, w.entityId, w.classWide);
                boolean targetGone = ObjectIdentityPurge.verifyGoneFast(w.level, w.target);
                if (hits.isEmpty() && !targetGone && w.target != null) {
                    hits.add(w.target);
                }
                if (!hits.isEmpty()) {
                    w.reentries++;
                    WATCH_REENTRIES.incrementAndGet();
                    w.reentryBursts++;
                    ActionLedger.record("FAIL_SERVER_RESURRECT", "观察窗发现回挂："
                            + w.className + " 延时=" + WATCH_SAMPLES_MS[w.nextIndex]
                            + "ms 残影=" + hits.size() + " ⇒ 自动再收容");
                    GuardEvents.reportThrottled("custodyReentry:" + w.className,
                            "【P0-3】收容后回挂（" + w.className + "）⇒ 已自动再收容"
                                    + "（第 " + w.reentries + " 次）");
                    // 【本轮修复】再收容必须共用本 tick 的总 deadline + 单轮上限；旧版对 37–39 个残影各开
                    //   40ms 新预算、逐个 runStages（含 stillPresent 无界深扫）⇒ 17:22 局服务端 26–37s 不 tick。
                    boolean deferred = false;
                    int processed = 0;
                    for (Entity e : hits) {
                        if (e == null || e instanceof net.minecraft.world.entity.player.Player) {
                            continue;
                        }
                        if (TimeBudget.expired(deadline) || processed >= MAX_REENTRY_HITS) {
                            deferred = true;
                            break;
                        }
                        processed++;
                        try {
                            Job re = new Job();
                            runStages(re, w.level, e, deadline);
                        } catch (Throwable t) {
                            SilentWatch.note("ImmortalCustody.watchReentry", t);
                        }
                    }
                    if (deferred) {
                        // 预算/单轮上限已到：不推进观察窗、不延长次数；同组至少退避 500ms 再重扫。
                        // 但寿命到点仍持续回挂 ⇒ 清 Watch + 冷却，避免 111 残影以“每次续收 4 个”的方式无限循环。
                        if (now - w.bornMs > WATCH_MAX_LIFE_MS) {
                            dropWatchWithSuppress(w, now);
                            continue;
                        }
                        w.nextScanMs = now + WATCH_RESCAN_MIN_MS;
                        TimeBudget.trip("ImmortalCustody.watchReentry");
                        continue;
                    }
                    // 再收容期间 success() 可能已把本组 Watch 合并/移除；仅在仍存活时推进。
                    if (WATCHES.get(w.key) != w) {
                        continue;
                    }
                    if (w.extensions < MAX_WATCH_EXTENSIONS && now - w.bornMs <= WATCH_MAX_LIFE_MS) {
                        w.extensions++;
                        w.startedMs = now;
                        w.nextIndex = 0;
                        w.nextScanMs = now + watchBackoffMs(w.reentryBursts);
                        continue;
                    }
                    // 【20261227】超过回挂上限/寿命：清 Watch + 冷却期抑制重建，并留一条抑制日志（旧版在此
                    //   fallthrough 记为“观察窗通过”且每次收容又新建 Watch ⇒ 无限循环）。
                    dropWatchWithSuppress(w, now);
                    continue;
                } else {
                    ActionLedger.record("custodyWatch", w.className + " " + w.line());
                }
                w.nextIndex++;
                if (w.nextIndex >= WATCH_SAMPLES_MS.length) {
                    WATCHES.remove(w.key, w);
                    WATCH_CLEAN.incrementAndGet();
                    ActionLedger.record("custodyWatchClean", w.className
                            + " 观察窗通过（1s/3s/5s 无回挂）" + w.line());
                }
            } catch (Throwable t) {
                SilentWatch.note("ImmortalCustody.tickWatches", t);
            }
        }
    }

    /**
     * 【20261222】收容成功聊天行节流：同一目标类 30 秒最多进聊天栏 1 条。
     * <p>为什么：自愈目标被反复收容（78ms 级重建）时，旧版每次成功都走 {@code [防]} 聊天行
     * （仅 2.5 秒键节流）⇒ 聊天栏每 2~3 秒刷一条“收容成功”，用户观感像“还在被攻击”。
     * 收容仍照常执行与记账；节流窗口内的成功只写日志（{@link GuardEvents} 10 秒折叠）。
     */
    private static final long OK_CHAT_MS = 30_000L;
    private static final Map<String, Long> OK_CHAT_LAST = new ConcurrentHashMap<String, Long>();

    /** [防] 收容行：成功按类 30 秒 1 条；失败**最多 1 行/5 秒**（行内带当前阶段，够定位卡点，不刷屏）。 */
    private static void printStage(Job job, Entity target, boolean ok, boolean sync) {
        try {
            long now = TrustedClock.monoMillis();
            if (!ok && job.lastPrintMs > 0L && now - job.lastPrintMs < PRINT_MS) {
                return;
            }
            String detail = "阶段=" + job.line() + (sync ? "｜来源=剑命中" : "")
                    // 【修1114】说清"看不见 ≠ 杀掉了"：连续 3 轮没摘净 ⇒ 它还在世界里，只是渲染被屏蔽
                    + (!ok && job.cycles >= 3 ? "｜⚠ 目标仍在世界里（只是渲染被屏蔽，别当成杀掉了）" : "");
            if (ok) {
                String cls = target == null ? "-" : target.getClass().getName();
                Long last = OK_CHAT_LAST.get(cls);
                if (last != null && now - last.longValue() < OK_CHAT_MS) {
                    GuardEvents.reportThrottled("custodyOkChat:" + cls,
                            "[防] 收容成功（聊天已降频）：" + detail);
                    return;
                }
                if (OK_CHAT_LAST.size() > 128) {
                    OK_CHAT_LAST.clear();
                }
                OK_CHAT_LAST.put(cls, Long.valueOf(now));
            }
            job.printedStage = job.stage;
            job.lastPrintMs = now;
            CombatDiag.custody(target, ok, detail);
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.printStage", t);
        }
    }

    /** 【20261227 热修】总线写者全根扫描限频：总线每 tick 被换时旧版每 tick 都扫，成本高。 */
    private static volatile long lastBusWriterScanMs = 0L;

    /** 总线止损：当前 EVENT_BUS 不是 Forge 真 EventBus 类 ⇒ 立即写回（含 ChaosEventBus 子类冒名）。 */
    public static void restoreBusIfNeeded() {
        try {
            Object current = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            String n = current == null ? "null" : current.getClass().getName();
            if ("net.minecraftforge.eventbus.EventBus".equals(n)) {
                return;
            }
            // 【20261222 · P0-1c】总线被换 ⇒ 扫活跃自愈根包里谁在写 EVENT_BUS（方法级断源，不只写回）
            // 【20261227 热修】全根扫描每 5 秒最多一次；写回本身仍每 tick 执行（只做引用比较/写字段，便宜）。
            long nowScan = TrustedClock.monoMillis();
            if (nowScan - lastBusWriterScanMs >= 5000L) {
                lastBusWriterScanMs = nowScan;
                try {
                    KeepAliveSever.scanFieldWritersAllRoots(
                            "net/minecraftforge/common/MinecraftForge#EVENT_BUS", "事件总线被换走(服务端)");
                } catch (Throwable ignored) {
                }
            }
            if (BusGuard.restoreBusNow()) {
                BUS_RESTORES.incrementAndGet();
                GuardEvents.reportThrottled("immortalBusRestore1037",
                        "【修1038】事件总线被 " + n + " 换走 ⇒ 已写回真总线（第 " + BUS_RESTORES.get() + " 次）");
            }
        } catch (Throwable t) {
            SilentWatch.note("ImmortalCustody.restoreBus", t);
        }
    }

    /** 调试/自证：当前 Jobs 数。 */
    public static int jobCount() {
        return JOBS.size();
    }

    public static String line() {
        return "不死收容=扫" + SCANS.get() + "/成" + KILLED.get() + "/续" + FAILED.get()
                + "/阶段" + STAGES.get() + "/任务" + JOBS.size() + "/总线回写" + BUS_RESTORES.get()
                + "/观察" + WATCHED.get() + "/净" + WATCH_CLEAN.get() + "/回挂" + WATCH_REENTRIES.get()
                + "/抑" + WATCH_SUPPRESSED.get()
                + "/同案清" + LINKED_PURGED.get() + "（" + last + "）";
    }
}
