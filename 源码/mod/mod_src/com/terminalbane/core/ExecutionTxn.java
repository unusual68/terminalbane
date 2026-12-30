package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261226 · 攻击事务/租约/战斗黑匣子】把“一次挥剑”从散落的多个子系统调用，收束成一个带生命周期的逻辑事务。
 *
 * <h2>它做什么</h2>
 * <ul>
 *   <li><b>合并重试</b>：同一对象（对象身份，不是随机 UUID）在 TTL 内的重复命中进入同一个事务，只累加
 *       {@code 尝试/合并}，不新开处决链；失败目标仍会重试，但账目与复核归同一条链。</li>
 *   <li><b>短期租约</b>：事务存活期间视为目标处于处决租约（{@link #underLease(Entity)}）；后续的
 *       续命/事件/黑匣子组件可以读到同一身份，而不必各建一套表。</li>
 *   <li><b>1/5/20 tick 复核</b>：每次尝试结束后用直接容器判据 + 真值 alive() 复核；客户端/皮囊先消失不算成功。
 *       复核失败写动作台账并提示失败原因，不自动重打（下一次用户出手或既有重试机制再处理）。</li>
 *   <li><b>战斗黑匣子</b>：每个事务最终写一行到 {@code terminalbane-actions.log}（ActionLedger/EventStream）：
 *       目标身份、真值类/id、解析依据、来源、尝试/合并次数、复核结果、耗时。</li>
 * </ul>
 *
 * <p>纪律：只观测/合并，不改变处决链的准入、伤害或移除逻辑；任何异常都吞掉并计数，绝不能因为事务层让剑失效。
 * 若 {@code BaneConfig.executionTxn=false}，{@link #begin} 直接返回 null（完全退回旧行为）。
 */
public final class ExecutionTxn {

    private static final int MAX_TXNS = 256;
    private static final int STAGES = 3;
    private static final int[] STAGE_TICKS = {1, 5, 20};
    private static final long[] STAGE_MS = {50L, 250L, 1000L};
    /** 复核窗口上限：即使服务端 tick 很慢/暂停，也要在 30 秒后给出终局。 */
    private static final long VERIFY_HARD_CAP_MS = 30_000L;

    private static final AtomicLong SEQ = new AtomicLong();
    public static final AtomicLong TXNS_STARTED = new AtomicLong();
    public static final AtomicLong TXNS_COMMITTED = new AtomicLong();
    public static final AtomicLong TXNS_FAILED = new AtomicLong();
    public static final AtomicLong TXNS_REVIVED = new AtomicLong();
    public static final AtomicLong ATTEMPTS = new AtomicLong();
    public static final AtomicLong MERGED = new AtomicLong();
    private static final AtomicLong VERIFY_MS = new AtomicLong();
    private static volatile String lastLine = "-";

    private static final Map<String, Txn> ACTIVE = new ConcurrentHashMap<String, Txn>();
    /** 当前线程正在执行的顶层事务；内层 BaneCore.execute / HealthOnlyAttack 调用不再开新事务。 */
    private static final ThreadLocal<Txn> CURRENT = new ThreadLocal<Txn>();

    private ExecutionTxn() {
    }

    /** 事务句柄：只有 owner=true 的那一层负责 finish；嵌套调用拿到 null，不负责关闭。 */
    public static final class Scope {
        final Txn txn;

        Scope(Txn txn) {
            this.txn = txn;
        }

        public long id() {
            return txn == null ? -1L : txn.id;
        }

        /** 由最外层入口在 finally 中调用；ok 是本次处决链返回值（不是最终真值结论，最终以 1/5/20 tick 复核为准）。 */
        public void finish(boolean ok) {
            if (txn != null) {
                ExecutionTxn.finish(txn, ok);
            }
        }
    }

    private static final class Txn {
        final String key;
        final long id;
        final WeakReference<Entity> target;
        volatile WeakReference<Object> truth;
        final TargetRef ref;
        final String firstSource;
        volatile String lastSource;
        final long startedMs;
        volatile int attempts;
        volatile int merged;
        volatile long lastAttemptMs;
        volatile boolean lastOk;
        volatile boolean executing;
        volatile long retryUntilMs;
        volatile long verifyUntilMs;
        volatile long[] dueTick = {-1L, -1L, -1L};
        volatile long[] dueMs = {-1L, -1L, -1L};
        volatile int nextVerify;
        volatile int[] verifyState = {-2, -2, -2}; // -2=未采样，0=仍在，1=已离场
        volatile boolean finalEmitted;
        volatile String outcome = "-";
        volatile long finishedAtMs;

        Txn(String key, long id, Entity target, TargetRef ref, Object truth, String source, long now, long retryTtl) {
            this.key = key;
            this.id = id;
            this.target = new WeakReference<Entity>(target);
            this.truth = truth == null ? null : new WeakReference<Object>(truth);
            this.ref = ref;
            this.firstSource = source == null ? "execute" : source;
            this.lastSource = this.firstSource;
            this.startedMs = now;
            this.lastAttemptMs = now;
            this.attempts = 1;
            this.retryUntilMs = now + retryTtl;
            this.verifyUntilMs = now + Math.max(retryTtl, VERIFY_HARD_CAP_MS);
        }
    }

    /**
     * 进入一次处决。返回非 null 表示本次调用拥有该事务，必须在 finally 中 {@link Scope#finish(boolean)}；
     * 返回 null 表示事务层关闭/嵌套调用/目标为空，按旧路径继续即可。
     */
    public static Scope begin(Entity target, Player attacker, String source) {
        try {
            if (target == null || !BaneConfig.executionTxn) {
                return null;
            }
            try {
                if (target.level() == null || target.level().isClientSide()) {
                    return null; // 只对服务端实体建事务：客户端/幽灵不写战斗黑匣子
                }
            } catch (Throwable ignored) {
                /* 允许：读不到 level 时按旧路径走 */
            }
            if (CURRENT.get() != null) {
                return null; // 内层（如 BaneCore.execute -> HealthOnlyAttack.changeHealth）不再开第二层
            }
            long now = TrustedClock.monoMillis();
            long retryTtl = BaneConfig.executionTxnTtlMs;
            if (retryTtl < 1000L) {
                retryTtl = 1000L;
            }
            if (retryTtl > 30000L) {
                retryTtl = 30000L;
            }
            String key = target.getClass().getName() + "#" + System.identityHashCode(target);
            Txn t = ACTIVE.get(key);
            if (t != null && t.target.get() != target && t.target.get() != null && now < t.retryUntilMs) {
                // identityHashCode 碰撞且旧对象仍强存活：视为不同对象，另开键（避免把两个目标合并）。
                key = key + "!" + Long.toHexString(SEQ.incrementAndGet());
                t = null;
            }
            if (t != null && t.executing) {
                return null; // 同对象正在执行（非同线程重入）：不叠第二层
            }
            TruthResolver.Report report = TruthResolver.resolve(target);
            Object truth = report == null ? null : report.truth;
            if (t != null && now < t.retryUntilMs && !t.executing) {
                // 同一对象的后续命中：并入已有事务；刷新复核窗口，但历史尝试/合并计数保留。
                t.attempts++;
                t.merged++;
                t.lastAttemptMs = now;
                t.lastSource = source == null ? t.firstSource : source;
                t.retryUntilMs = now + retryTtl;
                if (now + VERIFY_HARD_CAP_MS > t.verifyUntilMs) {
                    t.verifyUntilMs = now + VERIFY_HARD_CAP_MS;
                }
                if (truth != null) {
                    t.truth = new WeakReference<Object>(truth);
                }
                resetVerification(t);
                t.executing = true;
                ATTEMPTS.incrementAndGet();
                MERGED.incrementAndGet();
                CURRENT.set(t);
                return new Scope(t);
            }
            if (t != null) {
                ACTIVE.remove(key, t);
            }
            prune(now);
            if (ACTIVE.size() >= MAX_TXNS) {
                evictOne();
            }
            TargetRef ref = TargetRef.capture(target, report);
            t = new Txn(key, SEQ.incrementAndGet(), target, ref, truth, source, now, retryTtl);
            t.executing = true;
            ACTIVE.put(key, t);
            TXNS_STARTED.incrementAndGet();
            ATTEMPTS.incrementAndGet();
            CURRENT.set(t);
            return new Scope(t);
        } catch (Throwable th) {
            SilentWatch.note("ExecutionTxn.begin", th);
            return null;
        }
    }

    private static void resetVerification(Txn t) {
        t.dueTick = new long[]{-1L, -1L, -1L};
        t.dueMs = new long[]{-1L, -1L, -1L};
        t.nextVerify = 0;
        t.verifyState = new int[]{-2, -2, -2};
        t.finalEmitted = false;
        t.outcome = "-";
    }

    private static void finish(Txn t, boolean ok) {
        try {
            if (CURRENT.get() == t) {
                CURRENT.remove();
            }
            t.executing = false;
            t.lastOk = ok;
            t.lastAttemptMs = TrustedClock.monoMillis();
            Entity e = t.target.get();
            MinecraftServer server = null;
            try {
                if (e != null && e.level() != null) {
                    server = e.level().getServer();
                }
            } catch (Throwable ignored) {
                /* 允许：取不到 server 时走墙钟复核 */
            }
            long now = TrustedClock.monoMillis();
            long baseTick = server == null ? -1L : server.getTickCount();
            long[] dt = new long[STAGES];
            long[] dm = new long[STAGES];
            for (int i = 0; i < STAGES; i++) {
                if (baseTick >= 0L) {
                    dt[i] = baseTick + STAGE_TICKS[i];
                    dm[i] = -1L;
                } else {
                    dt[i] = -1L;
                    dm[i] = now + STAGE_MS[i];
                }
            }
            t.dueTick = dt;
            t.dueMs = dm;
            t.nextVerify = 0;
            t.verifyState = new int[]{-2, -2, -2};
            t.finalEmitted = false;
            t.verifyUntilMs = now + Math.max(VERIFY_HARD_CAP_MS, (t.retryUntilMs > now ? t.retryUntilMs - now : 0L));
        } catch (Throwable th) {
            SilentWatch.note("ExecutionTxn.finish", th);
        }
    }

    /**
     * 由 GuardTicker 每 tick 调用（服务端线程）。只处理到点的事务；常规情况下队列很小。
     */
    public static void tick(MinecraftServer server) {
        if (server == null || ACTIVE.isEmpty()) {
            return;
        }
        long t0 = System.nanoTime();
        try {
            long now = TrustedClock.monoMillis();
            long tick = server.getTickCount();
            ArrayList<Txn> snapshot = new ArrayList<Txn>(ACTIVE.values());
            for (Txn t : snapshot) {
                if (t == null || t.executing) {
                    continue;
                }
                try {
                    if (t.nextVerify < STAGES) {
                        while (t.nextVerify < STAGES && t.verifyState[t.nextVerify] == -2) {
                            int i = t.nextVerify;
                            if (!due(t, i, tick, now)) {
                                break;
                            }
                            boolean gone = verifyGone(t);
                            int[] vs = t.verifyState;
                            vs[i] = gone ? 1 : 0;
                            t.verifyState = vs;
                            t.nextVerify = i + 1;
                        }
                    }
                    if (t.nextVerify >= STAGES && !t.finalEmitted) {
                        emit(t, now);
                        t.finalEmitted = true;
                    }
                    if (now >= t.verifyUntilMs || (t.finalEmitted && now >= t.retryUntilMs)) {
                        ACTIVE.remove(t.key, t);
                    }
                } catch (Throwable ex) {
                    SilentWatch.note("ExecutionTxn.tickOne", ex);
                }
            }
        } catch (Throwable th) {
            SilentWatch.note("ExecutionTxn.tick", th);
        } finally {
            long dt = System.nanoTime() - t0;
            VERIFY_MS.addAndGet(dt / 1_000_000L);
            if (dt > 2_000_000L) {
                SilentWatch.count("ExecutionTxn.tickSlow");
            }
        }
    }

    private static boolean due(Txn t, int i, long tick, long now) {
        try {
            long dt = t.dueTick[i];
            if (dt >= 0L && tick > 0L) {
                return tick >= dt;
            }
            long dm = t.dueMs[i];
            return dm >= 0L && now >= dm;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 复核判据：对象已不在任何直接容器/tick 表/实体表，且真值 alive() 不再为真。异常按仍在（fail-closed）。 */
    private static boolean verifyGone(Txn t) {
        Entity e = null;
        Object truth = null;
        try {
            e = t.target.get();
            truth = t.truth == null ? null : t.truth.get();
            if (e == null) {
                return truth == null || !TruthResolver.truthAliveForVerify(truth);
            }
            if (BaneCore.stillInLevel(e)) {
                return false;
            }
            return truth == null || !TruthResolver.truthAliveForVerify(truth);
        } catch (Throwable th) {
            SilentWatch.note("ExecutionTxn.verifyGone", th);
            return false;
        }
    }

    private static void emit(Txn t, long now) {
        try {
            int[] vs = t.verifyState;
            boolean lastGone = vs[STAGES - 1] == 1;
            boolean allGone = true;
            for (int i = 0; i < STAGES; i++) {
                if (vs[i] != 1) {
                    allGone = false;
                }
            }
            boolean revived = vs[0] == 1 && lastGone == false;
            String verdict;
            if (allGone) {
                verdict = "COMMITTED";
                t.outcome = verdict;
                TXNS_COMMITTED.incrementAndGet();
            } else if (lastGone) {
                verdict = "COMMITTED_DELAYED";
                t.outcome = verdict;
                TXNS_COMMITTED.incrementAndGet();
            } else {
                verdict = "FAILED_PRESENT";
                t.outcome = verdict;
                TXNS_FAILED.incrementAndGet();
            }
            if (revived) {
                TXNS_REVIVED.incrementAndGet();
            }
            StringBuilder samples = new StringBuilder();
            for (int i = 0; i < STAGES; i++) {
                if (i > 0) {
                    samples.append(',');
                }
                samples.append(STAGE_TICKS[i]).append(':');
                samples.append(vs[i] == 1 ? "离场" : vs[i] == 0 ? "仍在" : "未采");
            }
            String line = "txn=#" + t.id + "｜" + t.ref.line()
                    + "｜来源=" + t.firstSource + (t.lastSource != null && !t.lastSource.equals(t.firstSource) ? "→" + t.lastSource : "")
                    + "｜尝试=" + t.attempts + "/合并=" + t.merged
                    + "｜入口返回=" + (t.lastOk ? "true" : "false")
                    + "｜结果=" + verdict
                    + "｜复核=" + samples
                    + "｜耗时=" + Math.max(0L, now - t.startedMs) + "ms";
            lastLine = line;
            ActionLedger.record("战斗事务", line);
            if (!"COMMITTED".equals(verdict)) {
                GuardEvents.reportThrottled("execTxnFail:" + t.key,
                        "[战斗事务] " + line + "（未通过 1/5/20 tick 复核，不自动重放）");
            }
        } catch (Throwable th) {
            SilentWatch.note("ExecutionTxn.emit", th);
        }
    }

    private static void prune(long now) {
        try {
            for (Map.Entry<String, Txn> en : ACTIVE.entrySet()) {
                Txn t = en.getValue();
                if (t == null) {
                    ACTIVE.remove(en.getKey());
                } else if (now >= t.verifyUntilMs || (t.finalEmitted && now >= t.retryUntilMs)) {
                    ACTIVE.remove(en.getKey(), t);
                } else if (t.target.get() == null && now >= t.retryUntilMs) {
                    ACTIVE.remove(en.getKey(), t);
                }
            }
        } catch (Throwable th) {
            SilentWatch.note("ExecutionTxn.prune", th);
        }
    }

    private static void evictOne() {
        try {
            String oldestKey = null;
            long oldest = Long.MAX_VALUE;
            for (Map.Entry<String, Txn> en : ACTIVE.entrySet()) {
                Txn t = en.getValue();
                if (t != null && t.id < oldest) {
                    oldest = t.id;
                    oldestKey = en.getKey();
                }
            }
            if (oldestKey != null) {
                Txn removed = ACTIVE.remove(oldestKey);
                if (removed != null && !removed.finalEmitted) {
                    // 被容量淘汰也必须留下终局凭据。
                    emit(removed, TrustedClock.monoMillis());
                }
            }
        } catch (Throwable th) {
            SilentWatch.note("ExecutionTxn.evictOne", th);
        }
    }

    /** 该对象当前是否处于处决事务/租约里（给续命、事件、黑匣子等组件共享身份）。 */
    public static boolean underLease(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            Txn t = ACTIVE.get(target.getClass().getName() + "#" + System.identityHashCode(target));
            return t != null && t.target.get() == target && TrustedClock.monoMillis() < t.verifyUntilMs;
        } catch (Throwable th) {
            return false;
        }
    }

    /** 当前活跃事务数（诊断用）。 */
    public static int activeCount() {
        return ACTIVE.size();
    }

    /** 自证行。 */
    public static String line() {
        return "事务=启动" + TXNS_STARTED.get() + "/提交" + TXNS_COMMITTED.get()
                + "/未过" + TXNS_FAILED.get() + "/复活" + TXNS_REVIVED.get()
                + "/尝试" + ATTEMPTS.get() + "/合并" + MERGED.get()
                + "/在册" + ACTIVE.size() + "｜最后=" + lastLine;
    }

    /** 测试/换局清理。 */
    public static void clearAll() {
        try {
            ACTIVE.clear();
            CURRENT.remove();
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }
}
