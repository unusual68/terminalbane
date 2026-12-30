package com.terminalbane.agent;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修458 · 取长补短之三：线程守卫（通用做法的线程扫杀，反过来用）】。
 *
 * <p>对手实证（解析结论）：{@code 外部线程清理器} **每轮扫所有线程 + Thread.stop()/suspend() 杀"敌方线程"**，
 * 并会造**隐藏线程 / 隐藏类**。我们的线程一旦被杀，表现就是"某个功能突然不动了"，而且**没有任何证据**。
 *
 * <p>本类做三件事：
 * <ol>
 *   <li><b>监督重启</b>（{@link #runLoop}）：我方守卫线程用"监督者"方式起 ——
 *       线程体抛**任何** Throwable（含 {@link ThreadDeath}，即被 {@code Thread.stop} 干掉）
 *       ⇒ 记台账 + 指数退避后**自动重启**；</li>
 *   <li><b>消失点名</b>：每 20s 扫描全线程栈，凡栈里有 {@code com.terminalbane.} 帧的线程都登记；
 *       某个登记过的线程 45s 内再没出现 ⇒ 台账点名"疑似被 Thread.stop/suspend 干掉"；</li>
 *   <li><b>隐藏线程审计</b>：栈**不可读**（空栈）或无名的存活线程 ⇒ 计数 + 点名（对手的隐藏线程特征）。</li>
 * </ol>
 * 纪律：只读线程信息、只重启我们自己的线程；绝不调用 {@code Thread.stop} 之类（我们不学它那半）。
 */
public final class ThreadGuard {

    /** 监督重启次数。 */
    public static final AtomicLong RESTARTS = new AtomicLong();
    /** 线程异常退出（含 ThreadDeath）次数。 */
    public static final AtomicLong DEATHS = new AtomicLong();
    /** 我方线程"消失"点名次数。 */
    public static final AtomicLong MISSING = new AtomicLong();
    /** 隐藏/无栈线程计数。 */
    public static final AtomicLong HIDDEN = new AtomicLong();
    /** 巡检轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long TICK_MS = 20000L;
    private static final long GONE_MS = 45000L;
    private static volatile boolean started = false;

    /** 【车45EE ·修595】线程对象 → 最近一次被我方栈帧证实的时刻（按**对象**跟踪，免疫改名）。 */
    private static final Map<Thread, long[]> SEEN = new LinkedHashMap<Thread, long[]>();
    /** 【车45EE ·修595】自然结束（非被杀）而被静默摘除的线程数。 */
    public static final AtomicLong ENDED = new AtomicLong();

    /** 【修626-B】上一轮扫描时刻（单调钟）：用来识别「我方这一轮扫描自己被冻住」。 */

    /** 【接手轮 · 复核 P2-7】轮次计数（就绪后降频用，见 tick 开头）。 */
    private static final java.util.concurrent.atomic.AtomicInteger ROUND =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final AtomicLong LAST_SCAN = new AtomicLong(0);
    /** 【修626-I · 2026-10-11】隐藏/无名线程在册表：线程 id → {首次见到时刻, 已点名标志}。
     *  以前只 `HIDDEN++` 计数（栈都读不出来的线程，是对手"隐藏线程"的典型特征）⇒ 事后查不出是谁。
     *  现在：连续在册 ≥60s 就**点名**（写共享动作台账 + agent 日志），并在自证行/停摆处置里带上摘要。 */
    private static final Map<Long, long[]> HIDDEN_SEEN = new LinkedHashMap<Long, long[]>();
    /** 隐藏线程点名次数。 */
    public static final AtomicLong HIDDEN_NAMED = new AtomicLong();
    /** 在册上限（防对手刷海量隐藏线程把表撑爆）。 */
    private static final int HIDDEN_MAX = 64;

    private ThreadGuard() {
    }

    public static void start() {
        if (started) {
            return;
        }
        started = true;
        runLoop("threadguard", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        tick();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        AgentLog.info("[修458 线程守卫] 已接线（监督重启 + 消失点名 + 隐藏线程审计，每 20s）");
    }

    /**
     * 监督启动一个**常驻线程体**：body 正常返回或抛任何 Throwable（含 ThreadDeath）
     * ⇒ 记台账 + 指数退避后重启。
     */
    public static void runLoop(final String name, final Runnable body) {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    int fails = 0;
                    while (true) {
                        try {
                            body.run();
                            // 正常返回：视为"循环体结束"，同样重启（常驻线程不该退出）
                        } catch (ThreadDeath td) {
                            DEATHS.incrementAndGet();
                            AgentLog.warn("[修458 线程守卫] 线程 " + name
                                    + " 被 Thread.stop 干掉（ThreadDeath）⇒ 稍后重启（累计 DEATHS="
                                    + DEATHS.get() + "）");
                            // 注意：**不**把它继续往上抛 —— 否则监督者自己也会死、重启就成空话。
                        } catch (Throwable th) {
                            DEATHS.incrementAndGet();
                            AgentLog.warn("[修458 线程守卫] 线程 " + name + " 异常退出：" + th
                                    + " ⇒ 稍后重启（累计 DEATHS=" + DEATHS.get() + "）");
                            ErrWatch.report("threadGuard-" + name, th);
                        }
                        RESTARTS.incrementAndGet();
                        fails++;
                        long back = 1000L * (1L << Math.min(fails, 5));
                        if (back > 30000L) {
                            back = 30000L;
                        }
                        try {
                            Thread.sleep(back);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "TB-Worker-" + name);
            t.setDaemon(true);
            t.start();
        } catch (Throwable th) {
            ErrWatch.report("threadGuardRunLoop", th);
        }
    }

    private static void tick() {
        ROUNDS.incrementAndGet();
        // 【修468】顺带推进“熔断分批还原”（不新起高频线程）
        try {
            Tripwire.drainIfPending();
        } catch (Throwable ignored) {
        }
        // 【车45X · B】装模期**一律不扫**：本 tick 要做 Thread.getAllStackTraces()（native 重活），
        //   且在"线程群生/死"高峰期会与主线程建线程抢 ThreadGroup 锁（第45W4 dump：main BLOCKED at
        //   ThreadGroup.addUnstarted，本守卫在 threadTerminated/activeCount 同锁排队）⇒ 就绪前直接返回。
        if (BootQuiet.enabled && !BootQuiet.done()) {
            return;
        }
        // 【接手轮 · 复核 P2-7】就绪后降频：`Thread.getAllStackTraces()` 是**全局 dump 级**重活
        //   （抓每个线程的栈），20s 一次在手机上不划算 ⇒ 就绪后每 3 轮做一次（≈60s）。
        //   ★关键：跳过时**必须推进 LAST_SCAN**★ —— 否则下面"两轮间隔 > GONE_MS=60s ⇒ 判饥饿"
        //   会把"我们自己跳过"误记成"扫描被冻住"，然后整体滚动时间戳 ⇒ **漏报真正的线程消失**。
        long nowSkip = TrustedClock.monoMillis();
        if (BootQuiet.enabled && BootQuiet.done() && (ROUND.incrementAndGet() % 3) != 0) {
            LAST_SCAN.set(nowSkip);
            return;
        }
        Map<Thread, StackTraceElement[]> all;
        try {
            all = StackSample.top(160, 8);
        } catch (Throwable t) {
            return;
        }
        long now = TrustedClock.monoMillis();
        // 【修626-B】扫描自身被冻住 ⇒ 本轮不做「消失」判定。
        //   实测形态（2026-10-10）：一恢复就成批刷「已 60022ms 未出现」，连 Server thread、
        //   我方 worker 都在名单里 —— 那不是被对手 stop/suspend，是我们自己这 60 秒压根没在扫
        //   （App 被系统冻结/后台，单调钟照走）。旧判据只看"每个线程上次被我方帧证实的时刻"，
        //   于是把"我方扫描缺席"误记成"对手杀线程"。这里改用"两轮扫描之间的间隔"判饥饿，
        //   饥饿时把在册时间戳整体滚到 now，并只记一条（不动 MISSING 计数）。
        long prevScan = LAST_SCAN.getAndSet(now);
        boolean starved = prevScan > 0 && (now - prevScan) > GONE_MS;
        if (starved) {
            for (Map.Entry<Thread, long[]> en0 : SEEN.entrySet()) {
                en0.getValue()[0] = now;
            }
            AgentLog.throttled("tg-starved", "[修458 线程守卫] 上轮扫描被冻住 " + (now - prevScan)
                    + "ms（App 冻结/长暂停）⇒ 本轮不做「消失」判定");
        }
        Set<Thread> aliveThreads = new HashSet<Thread>();
        // 【本轮修复】本次采样实际抓到的线程（不论其栈底是否还命中我方帧）。
        Set<Thread> presentThreads = all.keySet();
        int nameless = 0;
        for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
            Thread th = e.getKey();
            if (th == null) {
                continue;
            }
            String nm = th.getName();
            StackTraceElement[] st = e.getValue();
            if (nm == null || nm.length() == 0) {
                nameless++;
            }
            if (st == null || st.length == 0) {
                // 栈读不出来：原生/隐藏线程（对手"隐藏线程"的典型特征）
                HIDDEN.incrementAndGet();
                noteHidden(th, now, nm, true);
                continue;
            }
            if (nm == null || nm.length() == 0) {
                // 无名存活线程（同样是对手隐藏线程的特征）
                noteHidden(th, now, nm, false);
            }
            // 【修626-A】归属判据：只看**栈底（线程入口）**是不是我方代码。
            //   旧判据是"栈里出现任意 com.terminalbane. 帧"——太松：对手线程只要**路过**我方代码
            //   （实测：examplemod 的 SSThread 会走进我方 API）就被永久登记成"我方线程"，
            //   之后它按对手自己的节奏起落，就刷出「我方线程「SSThread」已 …ms 未出现 ⇒
            //   疑似被对手 Thread.stop/suspend 干掉」这种**归错对象**的告警
            //   （2026-10-10 agent.log 157 条里就混着它，连带 Server thread 一起）。
            //   我方线程都是用 runLoop(...) 起的，入口帧恒为 com.terminalbane.agent.*.run ⇒ 栈底稳定可判。
            boolean ours = false;
            int from = Math.max(0, st.length - 4);
            for (int i = st.length - 1; i >= from; i--) {
                String cn = st[i] == null ? null : st[i].getClassName();
                if (cn != null && cn.startsWith("com.terminalbane.")) {
                    ours = true;
                    break;
                }
            }
            if (ours) {
                aliveThreads.add(th);
                long[] rec = SEEN.get(th);
                if (rec == null) {
                    SEEN.put(th, new long[]{now});
                } else {
                    rec[0] = now;
                }
            }
        }
        if (nameless > 0) {
            AgentLog.throttled("tg-nameless", "[修458 线程守卫] 检出无名存活线程 " + nameless
                    + " 条（疑对手隐藏线程）");
        }
        // 消失点名（【车45EE ·修595】活着的才算“消失”；自然结束的静默摘除）
        for (java.util.Iterator<Map.Entry<Thread, long[]>> it = SEEN.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Thread, long[]> e = it.next();
            Thread th = e.getKey();
            long last = e.getValue()[0];
            if (presentThreads.contains(th)) {
                // 【本轮修复】线程仍在本次采样里 ⇒ 它没有消失（只是栈底不再命中我方帧——Render thread /
                //   Server thread / SSThread 等常驻线程会这样）。旧版直接按“未出现”告警，每 60s 误报一轮，
                //   17:06 局 25 次全是误报。这里更新在册时间并跳过。
                e.getValue()[0] = now;
                continue;
            }
            if (aliveThreads.contains(th)) {
                continue;
            }
            if (!th.isAlive()) {
                ENDED.incrementAndGet();
                it.remove();
                continue;
            }
            if (!starved && now - last > GONE_MS) {
                MISSING.incrementAndGet();
                String nm2 = th.getName();
                AgentLog.warn("[修458 线程守卫] 我方线程「" + nm2 + "」已 "
                        + (now - last) + "ms 未出现 ⇒ 疑似被对手 Thread.stop/suspend 干掉（累计 "
                        + MISSING.get() + " 次）；若它由本守卫创建会已自动重启"
                        + "｜入口=" + entryOf(th));
                e.getValue()[0] = now; // 复位，避免每轮刷屏
            }
        }
    }

    // 【接手轮 · 2026-10-17 · 修误报】★三档判据★
    //   事故：本局把 `Signal Dispatcher`、`Notification Thread` 报成"对手隐藏线程特征" ——
    //   它们是**JDK 自带**线程（天生无栈），把它们当对手看 ⇒ 排查停机时被带偏（错误证据比没有证据更糟）。
    //   而真正的对手线程名是有特征可认的：对手 jar 里 `守护线程管理器` 起的线程名含
    //   `External-Guardian`（实测字符串，见其类常量）。
    /** JDK 自带线程名（**完全跳过**，连在册都不进）。 */
    private static final String[] JDK_NAMES = {
            "Signal Dispatcher", "Notification Thread", "Reference Handler", "Finalizer",
            "Common-Cleaner", "Attach Listener", "Monitor Ctrl-Break", "DestroyJavaVM",
            "main", "Render thread", "Server thread", "Service Thread", "Sweeper thread",
            "VM Thread", "VM Periodic Task Thread", "C1 CompilerThread", "C2 CompilerThread",
            "C1 CompilerThread0", "C2 CompilerThread0",
    };
    /** JDK 自带线程名**前缀**。 */
    private static final String[] JDK_PREFIXES = {
            "GC Thread", "GC ", "Cleaner-", "process reaper", "ForkJoinPool.commonPool",
            "Common-Cleaner", "Reference Handler", "Attach Listener",
    };

    /** 是不是 JDK 自带线程（按名字）。 */
    static boolean jdkThread(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        for (String n : JDK_NAMES) {
            if (n.equals(name)) {
                return true;
            }
        }
        for (String p : JDK_PREFIXES) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** 是不是"通用名"（`Thread-12` / `pool-3-thread-1` / `Timer-0`）：**可能是任何库创建的**，
     *  所以仍然点名，但**不许**说成"对手特征"（否则就是编造证据）。 */
    static boolean genericThread(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (name.startsWith("Thread-")) return digitsEnd(name, 7) == name.length();
        if (name.startsWith("Timer-")) return digitsEnd(name, 6) == name.length();
        if (name.startsWith("pool-")) {
            int end = digitsEnd(name, 5);
            return end >= 0 && name.startsWith("-thread-", end) && digitsEnd(name, end + 8) == name.length();
        }
        if (name.startsWith("TP-")) {
            int end = digitsEnd(name, 3);
            return end >= 0 && name.startsWith("-", end) && digitsEnd(name, end + 1) == name.length();
        }
        return false;
    }

    // 与默认正则 \\d+ 一致：至少一个 ASCII 数字，不解析数值（长编号也有效）。
    private static int digitsEnd(String name, int start) {
        int pos = start;
        while (pos < name.length() && name.charAt(pos) >= '0' && name.charAt(pos) <= '9') pos++;
        return pos == start ? -1 : pos;
    }

    /** 不再按第三方线程名特征判定；保留接口供上层调用，恒 false。 */
    static boolean opponentThread(String name) {
        return false;
    }

    /** 被跳过的 JDK 线程数（自证：这个白名单真的在干活）。 */
    public static final AtomicLong JDK_SKIPPED = new AtomicLong();

    /** 【修626-I】隐藏/无名线程在册与点名：连续在册 ≥60s ⇒ 点名（台账 + 日志）。 */
    private static void noteHidden(Thread th, long now, String nm, boolean noStack) {
        try {
            // ★先排 JDK 自带线程★（它们天生无栈，是误报的最大来源）
            if (jdkThread(nm)) {
                JDK_SKIPPED.incrementAndGet();
                return;
            }
            long id = th.getId();
            long[] rec = HIDDEN_SEEN.get(Long.valueOf(id));
            if (rec == null) {
                if (HIDDEN_SEEN.size() >= HIDDEN_MAX) {
                    java.util.Iterator<Map.Entry<Long, long[]>> it = HIDDEN_SEEN.entrySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                HIDDEN_SEEN.put(Long.valueOf(id), new long[]{now, 0L});
                return;
            }
            if (rec[1] != 0L) {
                return; // 已点名过
            }
            if (now - rec[0] >= 60000L) {
                rec[1] = 1L;
                HIDDEN_NAMED.incrementAndGet();
                boolean foe = opponentThread(nm);
                boolean generic = genericThread(nm);
                String detail = (nm == null || nm.length() == 0 ? "(无名)" : nm)
                        + "|id=" + id + "|daemon=" + th.isDaemon() + "|prio=" + th.getPriority()
                        + "|group=" + (th.getThreadGroup() == null ? "?" : th.getThreadGroup().getName())
                        + (noStack ? "|栈不可读" : "|无名有栈");
                ActionLedger.record("hiddenThread", detail);
                // 【接手轮 · 修误报】按证据强度如实分级：确证对手 / 通用名（无法归属）/ 其余（可疑）
                String verdict = foe ? "★已确认：外部守护线程"
                        : generic ? "通用线程名（无法归属，可能是任何库创建）"
                        : "可疑（无栈且非 JDK/通用名）";
                AgentLog.warn("[修626-I 隐藏线程点名] 存活 ≥60s 的" + (noStack ? "无栈" : "无名")
                        + "线程：" + detail + "｜判定=" + verdict);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修626-I】隐藏线程摘要（自证行/停摆处置用）。 */
    public static String hiddenSummary() {
        try {
            return "隐藏在册=" + HIDDEN_SEEN.size() + "/点名" + HIDDEN_NAMED.get()
                    + "/跳过JDK线程" + JDK_SKIPPED.get();
        } catch (Throwable ignored) {
            return "隐藏在册=?";
        }
    }

    /** 【修626-A】取线程入口帧类名（排障用：一眼看出它到底是谁家的线程）。 */
    private static String entryOf(Thread th) {
        try {
            StackTraceElement[] st = th.getStackTrace();
            if (st == null || st.length == 0) {
                return "(读不到)";
            }
            for (int i = st.length - 1, n = 0; i >= 0 && n < 3; i--, n++) {
                if (st[i] != null && st[i].getClassName() != null) {
                    return st[i].getClassName();
                }
            }
        } catch (Throwable ignored) {
        }
        return "(未知)";
    }

    /** 自证行片段。 */
    public static String line() {
        return "线程守卫=" + RESTARTS.get() + "/死" + DEATHS.get() + "/失" + MISSING.get()
                + "/隐" + HIDDEN.get() + "/终" + ENDED.get() + "/巡" + ROUNDS.get()
                + "/" + hiddenSummary();
    }
}