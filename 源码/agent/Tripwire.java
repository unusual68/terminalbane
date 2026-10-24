package com.terminalbane.agent;

/**
 * 【第32轮修243 e5】熔断器：检出"动态 attach 二次 agent / 我方类被反复改写"这类 L1 级攻击痕迹时，
 * 触发<b>线程栈留证 + 自我基线全量还原</b>（攻防 #8：attach 二次 agent 可重获 Instrumentation ⇒ redefine 任意类含我方）。
 * <p>触发源（只认可观察痕迹）：① 动态 attach 入口类（{@code com.sun.tools.attach*} / {@code sun.tools.attach*}）被加载
 * —— 这是挂二次 agent 的<b>必要入口</b>；② 我方类字节反复被改写（修177 完整性还原计数达 3）。
 * <p>诚实边界：<b>JVM 无 API 枚举他人 transformer</b> ⇒ 看不见"新 transformer 注册"本身，本闸是检测+自愈不是阻断；
 * agentmain 二次进入 / 心跳 delta&gt;1 只记账不熔断（证据弱：可能是我方自愈重挂的副作用）。
 */
public final class Tripwire {
    private static final java.util.concurrent.atomic.AtomicBoolean TRIPPED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private Tripwire() {
    }

    public static boolean tripped() {
        return TRIPPED.get();
    }

    /** 熔断（只触发一次）：留证 + 自我基线全量还原。 */
    public static void trip(String reason) {
        try {
            if (!TRIPPED.compareAndSet(false, true)) {
                return; // 只熔断一次（防刷屏 / 防反复 retransform 抖动）
            }
            AgentLog.warn("[熔断] " + reason + " ⇒ 线程栈留证 + 自我基线全量还原（修243 e5）");
            dumpTrip(reason);
            fullSelfRestore();
        } catch (Throwable ignored) {
        }
    }

    /** 留证：全线程栈写 /storage/emulated/0/FCL/terminalbane-trip.txt。 */
    private static void dumpTrip(String reason) {
        java.io.Writer w = null;
        try {
            java.util.Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            StringBuilder sb = new StringBuilder();
            sb.append("# TerminalBane 熔断留证\n# 原因=").append(reason).append("\n");
            sb.append("# 时间=").append(new java.util.Date()).append(" 线程数=").append(all.size()).append("\n");
            for (java.util.Map.Entry<Thread, StackTraceElement[]> en : all.entrySet()) {
                Thread th = en.getKey();
                sb.append("\n\"").append(th.getName()).append("\" state=").append(th.getState()).append("\n");
                StackTraceElement[] st = en.getValue();
                int n = st == null ? 0 : Math.min(12, st.length);
                for (int i = 0; i < n; i++) {
                    sb.append("    at ").append(st[i]).append("\n");
                }
            }
            w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(
                    new java.io.File("/storage/emulated/0/FCL/terminalbane-trip.txt")), "UTF-8");
            w.write(sb.toString());
        } catch (Throwable ignored) {
        } finally {
            try {
                if (w != null) {
                    w.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【修468】分批还原：待处理队列 + 上次批时间（每批 ≤16、批间 ≥10s）。 */
    private static final java.util.List<String> PENDING = new java.util.ArrayList<String>();
    private static volatile long bulkLastMs = 0L;
    private static final int BATCH = 16;
    private static final long BATCH_GAP_MS = 10000L;

    /**
     * 【修468 · 削峰】自我基线还原改为**分批**：
     * 原实现一次性 retransform 我方全部 agent 类（实测 112 个、只成功 16）⇒ 单次开销巨大、直接把堆顶爆。
     * 现在：①先**重挂 transformer**（比全量重转换便宜得多）；②其余进队列，每批 ≤16、批间 ≥10s，
     * 由 {@link ThreadGuard} 的巡检顺带推进（不新起高频线程）。
     */
    private static void fullSelfRestore() {
        try {
            java.lang.instrument.Instrumentation in = TBAgent.instRef();
            if (in == null) {
                return;
            }
            // ① 先重挂 transformer（最便宜、覆盖面最大的一步）
            try {
                TransformerEvictor.ensureLast(in, TBAgent.proxyTransformer());
                AgentLog.info("[修468 削峰] 已先重挂我方 transformer（batched 之前的便宜一步）");
            } catch (Throwable ignored) {
            }
            java.util.List<String> names = new java.util.ArrayList<String>();
            for (Class<?> c : in.getAllLoadedClasses()) {
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不该进"我方待重载名单"
                    continue;
                }
                String n = c.getName();
                if (n.startsWith("com.terminalbane.agent.") && in.isModifiableClass(c)) {
                    names.add(n.replace('.', '/'));
                }
            }
            if (names.isEmpty()) {
                return;
            }
            synchronized (PENDING) {
                PENDING.clear();
                PENDING.addAll(names);
            }
            bulkLastMs = 0L;
            AgentLog.warn("[修468 削峰] 自我基线还原改为**分批**：候选 " + names.size()
                    + " 个（每批 ≤" + BATCH + "，批间 ≥" + (BATCH_GAP_MS / 1000L) + "s，由巡检推进）");
        } catch (Throwable t) {
            ErrWatch.report("tripFullSelfRestore", t);
        }
    }

    /** 由 ThreadGuard 的巡检调用：到点就推进一批（排空则什么也不做）。 */
    public static void drainIfPending() {
        try {
            int remain;
            synchronized (PENDING) {
                remain = PENDING.size();
            }
            if (remain <= 0) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (bulkLastMs != 0L && now - bulkLastMs < BATCH_GAP_MS) {
                return;
            }
            bulkLastMs = now;
            java.util.List<String> batch = new java.util.ArrayList<String>();
            synchronized (PENDING) {
                while (!PENDING.isEmpty() && batch.size() < BATCH) {
                    batch.add(PENDING.remove(0));
                }
                remain = PENDING.size();
            }
            if (batch.isEmpty()) {
                return;
            }
            int ok = TBAgent.retrofitClassesByNames(batch);
            AgentLog.warn("[熔断·分批] 本批 " + batch.size() + " 个（成功 " + ok + "）；剩余 " + remain);
            if (remain <= 0) {
                AgentLog.info("[熔断·分批] 分批还原已排空");
            }
        } catch (Throwable t) {
            ErrWatch.report("bulkRestoreBatch", t);
        }
    }

}