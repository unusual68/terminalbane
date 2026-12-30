package com.terminalbane.core;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修429 · 取长补短】agent 侧「心跳停摆」的对照、抢救与取证。
 *
 * <p><b>为什么要有它</b>：我方关键后台线程被"停住"时（心跳文件不再增长、agent 日志停写），
 * 我们所有探测器都跑在那些线程上 ⇒ 没人报警、也没有证据。本类跑在 **mod 侧 tick** 上
 * （Render/Server 线程，对手的结构判据不碰它们），是"活得更久的观察位"。
 *
 * <p><b>【修484 · 车21】四刀（2026-09-27 22:52 局实证后）</b>
 * <ol>
 *   <li><b>转储降伤</b>：旧实现（含归因用的 {@code ownTops()} / {@code stackScavengerPresent()}）
 *       每 10 秒在 **tick 线程**上跑一次 {@code Thread.getAllStackTraces()} —— 那是**全局安全点**，
 *       实测把服务端拖到 {@code Can't keep up! Running 2338ms / 4772ms}（帧率一顿一顺的直接来源）。
 *       现在一律改走**线程组枚举 + 逐线程 {@code getStackTrace()}**，且**只对我方线程抓栈**。</li>
 *   <li><b>归因修正</b>：旧判据把"有人抓全线程栈"记为「第三方扫栈」，而那个抓栈的正是**我们自己的转储线程**
 *       ⇒ 误判后选择了"不 resume、不动手"。现在判据排除我方线程（含 {@code tb-dump}），并新增**硬判据**：
 *       {@code hb.txt} 静默超时 ⇒「心跳落盘冻住」（本局 hb 169 秒一行不落，就该判这个）。</li>
 *   <li><b>沉默即抢救</b>：判出"挂起/冻住"⇒ ①试 {@code Thread.resume()}（JDK17 基本不可用，只记账）
 *       ②反射调用 agent 侧 {@code StallRescue.restartAll()} —— **新起一条线程不受旧线程被挂起影响**。
 *       ③mod 侧把 {@code hb.txt} 的"续命行"（{@code src=mod}）自己写上，保证停摆期间仍有心跳证据。</li>
 *   <li><b>落盘自证</b>：转储写完**回读校验**（长度不增长 ⇒ 记 {@code DUMP_IO_FAIL}），并把我方
 *       {@code LastGasp.WRITE_FAILS} / {@code BootStallDump.WITNESS_FAILS} 读进表头 ⇒ "写不进去"不再隐形。</li>
 * </ol>
 *
 * <p>诚实边界：① agent 未加载（无 {@code -javaagent}）⇒ 只记「未加载」，什么都不做；
 * ② 对手若改成"杀线程"，重启与 resume 都只是兜底（那时靠转储与计数定性）；
 * ③ 全部包 try/catch，绝不因为探测器本身影响游戏。
 */
public final class AgentSilenceWatch {

    /** 判定为"心跳停摆"的阈值（ms）。 */
    private static final long SILENT_MS = 30_000L;
    /** 检查节流（ms）。 */
    private static final long CHECK_MS = 10_000L;
    /** 【修484 · 车21】心跳文件静默超过该值 ⇒ 判「心跳落盘冻住」（我方线程被冻的硬判据）。 */
    private static final long HB_STALE_MS = 25_000L;

    /** 心跳停摆次数。 */
    public static final AtomicLong SILENT = new AtomicLong();
    /** 【修484】执行过 resume 尝试的线程条目数（累计；JDK17 下多为"不可用"）。 */
    public static final AtomicLong RESUMED = new AtomicLong();
    /** 【修484】成功请 agent 侧重启关键线程的次数。 */
    public static final AtomicLong RESCUED = new AtomicLong();
    /** 落盘转储份数。 */
    public static final AtomicLong DUMPS = new AtomicLong();
    /** 【修484】转储落盘回读校验失败次数。 */
    public static final AtomicLong DUMP_IO_FAIL = new AtomicLong();
    /** 【修484】mod 侧代笔心跳（停摆期续命行）次数。 */
    public static final AtomicLong MOD_HB = new AtomicLong();

    private static volatile long lastBeats = -1L;
    private static volatile long lastChangeMs;
    private static volatile long lastCheckMs;
    private static volatile long lastReportMs;
    private static volatile String lastNote = "";

    // ---------------- 【修434 · 停摆分层归因】 ----------------
    /** 归因：疑似"被挂起 / 心跳落盘冻住"。 */
    public static final AtomicLong SUSPECT_SUSPEND = new AtomicLong();
    /** 归因：疑似"IO 卡"（我方线程栈在文件/zip 读写）。 */
    public static final AtomicLong SUSPECT_IO = new AtomicLong();
    /** 归因：疑似"transformer 掉线"（agent 自检报未命中）。 */
    public static final AtomicLong SUSPECT_XF = new AtomicLong();
    /** 【修438/484】归因：疑似"第三方全局扫栈"（**已排除我方线程**后仍有人抓栈 ⇒ 全局停顿）。 */
    public static final AtomicLong SUSPECT_SCAN = new AtomicLong();
    /** 【修438】dump 间隔（ms）与每局上限（防"停摆→dump→更卡→再停摆"）。 */
    private static final long DUMP_MIN_INTERVAL_MS = 60_000L;
    private static final int DUMP_MAX_PER_SESSION = 3;
    private static volatile long lastDumpMs;
    /** 上一次检查时我方线程的"状态+栈顶"指纹（用于判"栈完全不动"）。 */
    private static volatile java.util.Map<Long, String> prevTops = java.util.Collections.emptyMap();
    /** 最近一次归因结论。 */
    private static volatile String lastCause = "";
    /** 【修484】最近一次抢救动作说明。 */
    private static volatile String lastRescueNote = "";
    /** 【修675】后台检查线程只起一次（绝不在渲染线程上抓栈）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean WORKER_STARTED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private AgentSilenceWatch() {
    }

    /**
     * 由 mod 侧 tick 调用（内部 10 秒节流）。
     *
     * <p>【修675】★必须离开渲染线程★：本方法会调 {@link #ownTops()} → {@code t.getStackTrace()}，
     * 而 {@code getStackTrace()} 会**让目标线程安全点停下并抓全栈**（JVM 内部是
     * {@code Thread.dumpThreads} 那条 native 路径）。2026-11-08 23:35 局的线程转储里，
     * 13 份快照中有 **2 份渲染线程正卡在这里**：
     * <pre>
     *   Thread.dumpThreads → getStackTrace → AgentSilenceWatch.stackOf:198
     *     → ownTops:430 → tick:99 → ClientEvents.onClientTick:190
     * </pre>
     * 它被 ClientEvents 每 tick 调，等于**每帧在渲染线程上抓一次别人的栈** ⇒ 帧率掉到 0。
     * 现在：检查逻辑整体挪到一条独立后台线程（不在渲染线程跑），tick 只做一次廉价的时间比较。
     */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastCheckMs < CHECK_MS) {
                return;
            }
            // 【修675】只做"到点了没"的廉价判断，真正的抓栈/归因丢给后台线程
            if (!WORKER_STARTED.compareAndSet(false, true)) {
                return;
            }
            Thread w = new Thread(new Runnable() {
                @Override
                public void run() {
                    workerLoop();
                }
            }, "tb-silencewatch");
            w.setDaemon(true);
            w.setPriority(Thread.MIN_PRIORITY);
            w.start();
        } catch (Throwable ignored) {
            /* 允许：起不了后台线程就退回"完全不检查"（绝不留在渲染线程上抓栈） */
        }
    }

    /** 【修675】后台轮询：每 {@link #CHECK_MS} 跑一次真正的检查。 */
    private static void workerLoop() {
        while (true) {
            try {
                Thread.sleep(CHECK_MS);
            } catch (InterruptedException e) {
                return;
            }
            try {
                checkOnce();
            } catch (Throwable t) {
                SilentWatch.note("AgentSilenceWatch.worker", t);
            }
        }
    }

    /** 【675】一整套检查（原来 tick() 的主体；现在只在后台线程跑）。 */
    private static void checkOnce() {
        try {
            long now = TrustedClock.monoMillis();
            lastCheckMs = now;
            // 【20261223-5】不再每个检查周期都抓我方线程栈：实测 t.getStackTrace() 会触发 safepoint，
            //   5 条我方线程一轮"抓栈取证"合计 174ms（低帧 dump：119+26+21+8+0），每 10 秒一次直接
            //   造成帧率周期性骤降。改为**只在确认心跳停摆时**才抓（正常局零抓栈）。
            long beats = readBeats();
            if (beats < 0L) {
                lastBeats = -1L; // agent 未加载 / 版本旧
                lastChangeMs = now;
                prevTops = null;
                return;
            }
            if (beats != lastBeats) {
                lastBeats = beats;
                lastChangeMs = now;
                prevTops = null;   // 心跳恢复：清空旧指纹，下次停摆重新建基线
                return;
            }
            // 【修1100】★判死期 beats 不涨是设计，不是停摆★
            //   12-03 局：agent 18:54 已判死并行期改写不可用，之后每 30s 只做探测；
            //   mod 侧仍每 60s 报一次"心跳停摆/归因=transformer掉线"（21 次），
            //   既误导排查，又会触发不必要的转储与"抢救"。判死期直接按预期处理。
            if (com.terminalbane.core.AgentSealRequest.rtDeadNow()) {
                lastChangeMs = now;
                if (now - lastReportMs > 300_000L) {
                    lastReportMs = now;
                    GuardEvents.reportThrottled("silence429rtdead",
                            "[修1100 停摆归因] agent 运行期改写已判死（修1097）⇒ beats 不涨属预期，"
                                    + "不再算停摆/转储（只保留 5 分钟恢复探测）");
                }
                return;
            }
            if (now - lastChangeMs < SILENT_MS) {
                return;
            }
            // —— 心跳停摆：**先分层归因**，再按归因下药 + 取证 ——
            lastChangeMs = now;
            long n = SILENT.incrementAndGet();
            // 【20261223-5】只在真停摆时抓栈：本次快照与上次停摆快照对比判"冻住"；正常局完全不抓。
            java.util.Map<Long, String> wasTops = prevTops;
            java.util.Map<Long, String> curTops = ownTopsNow();
            prevTops = curTops;
            String cause = diagnose(wasTops, curTops);
            lastCause = cause;
            // 【修448-E】归因=第三方扫栈 ⇒ 我方巡检让路 30s
            try {
                if ("第三方扫栈".equals(cause)) {
                    com.terminalbane.core.Relief.enter(30000L);
                }
            } catch (Throwable ignored) {
            }
            int action = 0;
            if (cause.startsWith("挂起") || "未知".equals(cause)) {
                // 【修626-CS28 · 2026-10-13】★加载期只归因、不动手★
                //   实证（一局）：09:33:05（正处在进世界/类加载+变换风暴）agent 心跳停摆 30s，
                //   归因=挂起 ⇒ 触发 31 次"抢救动作"（resume×30 + 重启 agent 线程）。但：
                //     · 这种停摆是**类加载/变换风暴期的必然现象**（心跳线程被 CPU/GC 挤饿），不是"冻住"；
                //     · resume 在 JDK17 基本不可用，重启线程也治不了饥饿 ⇒ **无收益、反而在关键期添负载**。
                //   故：只有"已经在世界里"（mc.level != null）才动手；加载/标题界面前只记归因。
                // 【CR75】反射桥：core 不再符号引用 Minecraft
                boolean inWorld = ClientReflect.inWorld();
                if (inWorld) {
                    // 【修484 · 车21】判出"冻住"就**动手**：resume（多数不可用）+ 请 agent 侧重启关键线程
                    action = rescueOurThreads();
                    MOD_HB.incrementAndGet();
                } else {
                    action = -1;   // -1 = 加载期不动手（日志会写明）
                }
            }
            int d = requestDump(cause);
            lastNote = "beats=" + beats + "（停摆第 " + n + " 次｜归因=" + cause
                    + (action == -1 ? "｜加载期：只归因不动手（心跳停摆=类加载/变换风暴期的必然现象）"
                            : (action == 0 ? "｜未动 resume" : "｜抢救动作 " + action + "（" + lastRescueNote + "）"))
                    + "）";
            if (now - lastReportMs > 60_000L) {
                lastReportMs = now;
                GuardEvents.reportThrottled("silence429",
                        "[修434 停摆归因] agent 心跳停摆（beats 30 秒不涨）⇒ 归因=" + cause
                                + "｜对症动作 " + action + " 次｜转储 " + d + " 份｜" + lastNote
                                + "｜累计 挂起" + SUSPECT_SUSPEND.get() + "/IO" + SUSPECT_IO.get()
                                + "/掉线" + SUSPECT_XF.get() + "/扫栈" + SUSPECT_SCAN.get());
            }
        } catch (Throwable ignored) {
        }
    }

    // ================================================================ 【修484 · 车21】无 STW 的线程枚举

    /**
     * 【修484 · 车21】**不再用 {@code Thread.getAllStackTraces()}**（那是 native 全局 dump ⇒ 全 JVM 安全点，
     * 实测把服务端拖出 2~5 秒 tick 停顿）。改用**线程组枚举**：不触发任何全局动作。
     */
    private static List<Thread> liveThreads() {
        List<Thread> out = new ArrayList<Thread>();
        try {
            ThreadGroup g = Thread.currentThread().getThreadGroup();
            ThreadGroup root = g;
            while (root != null && root.getParent() != null) {
                root = root.getParent();
            }
            int n = root.activeCount() + 16;
            Thread[] arr = new Thread[n];
            int got = root.enumerate(arr, true);
            for (int i = 0; i < got; i++) {
                if (arr[i] != null) {
                    out.add(arr[i]);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 【修484】逐线程取栈（只对这一条取，代价远小于全局 dumpThreads）。
     *
     * <p>【修715】**抓栈限频**：11-15 09:5x 局低帧 dump 里“抓栈取证(127ms/276ms)”是我方自伤——
     * {@code ownTops()} 每个检查周期对**每条我方线程**抓一次栈。这里把“栈顶指纹”的刷新压到
     * {@link #OWN_TOPS_MIN_MS} 一次（默认 10 秒）；低帧 dump 的逐线程明细仍走 {@link #dumpStackOf}（不限频）。
     */
    private static final long OWN_TOPS_MIN_MS = 10_000L;
    private static volatile long LAST_OWN_TOPS_MS = 0L;
    private static volatile java.util.Map<Long, String> LAST_OWN_TOPS =
            java.util.Collections.emptyMap();

    private static StackTraceElement[] stackOf(Thread t) {
        com.terminalbane.core.HitchLedger.begin("抓栈取证");
        try {
            if (t == null) {
                return null;
            }
            try {
                return t.getStackTrace();
            } catch (Throwable ignored) {
                return null;
            }
        } finally {
            com.terminalbane.core.HitchLedger.end("抓栈取证");
        }
    }

    /** 【修715】低帧 dump 专用：不限频（一次性转储必须完整）。 */
    private static StackTraceElement[] dumpStackOf(Thread t) {
        return stackOf(t);
    }

    // ---------------- 【车45DL · 修583】agent 类 / 字段句柄缓存（只解析一次；失败保持重试） ----------------

    private static final java.util.concurrent.ConcurrentHashMap<String, Class<?>> AGENT_CLASSES =
            new java.util.concurrent.ConcurrentHashMap<String, Class<?>>();
    private static final java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Field> AGENT_FIELDS =
            new java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Field>();
    /** StallRescue#restartAll 方法句柄（成功即缓存）。 */
    private static volatile java.lang.reflect.Method STALL_RESTART;

    private static Class<?> agentClass(String simple) {
        Class<?> c = AGENT_CLASSES.get(simple);
        if (c != null) {
            return c;
        }
        try {
            c = Class.forName("com.terminalbane.agent." + simple, false, ClassLoader.getSystemClassLoader());
            AGENT_CLASSES.put(simple, c);
        } catch (Throwable t) {
            c = null;
        }
        return c;
    }

    private static java.lang.reflect.Field agentField(String simple, String field) {
        String key = simple + "#" + field;
        java.lang.reflect.Field f = AGENT_FIELDS.get(key);
        if (f != null) {
            return f;
        }
        Class<?> c = agentClass(simple);
        if (c == null) {
            return null;
        }
        try {
            f = c.getField(field);
            AGENT_FIELDS.put(key, f);
        } catch (Throwable t) {
            f = null;
        }
        return f;
    }

    /** 读 agent 侧心跳计数（读不到 ⇒ -1）。【车45DL · 修583】类/字段句柄缓存化。 */
    private static long readBeats() {
        try {
            java.lang.reflect.Field f = agentField("Heartbeat", "beats");
            if (f == null) {
                return -1L;
            }
            Object v = f.get(null);
            return v instanceof Number ? ((Number) v).longValue() : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 【修484】心跳文件静默多久了（ms；读不到 ⇒ -1）。 */
    private static long hbStaleMs() {
        try {
            File f = new File("/storage/emulated/0/FCL/terminalbane-hb.txt");
            long lm = f.lastModified();
            if (lm <= 0L) {
                return -1L;
            }
            return System.currentTimeMillis() - lm;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 【修484】读 agent 侧"主落盘失败"计数（读不到 ⇒ -1）。 */
    private static long agentWriteFails() {
        return readAgentCounter("LastGasp", "WRITE_FAILS");
    }

    /** 【修484】读 agent 侧"取证自证落盘失败"计数（读不到 ⇒ -1）。 */
    private static long agentWitnessFails() {
        return readAgentCounter("BootStallDump", "WITNESS_FAILS");
    }

    private static long readAgentCounter(String simple, String field) {
        try {
            java.lang.reflect.Field f = agentField(simple, field);
            if (f == null) {
                return -1L;
            }
            Object v = f.get(null);
            return v instanceof Number ? ((Number) v).longValue() : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /**
     * 【修484 · 车21】抢救：①对每条我方线程试 {@code resume()}（JDK17 下多为不可用，只记账）
     * ②反射请 agent 侧的 {@code StallRescue.restartAll()} **重启**心跳/取证线程
     * （新起线程不受旧线程被挂起影响 —— 这是"唤醒不了"时的正解）。
     */
    private static int rescueOurThreads() {
        int n = 0;
        int noop = 0;
        for (Thread t : liveThreads()) {
            if (t == null || !isOurThread(t.getName())) {
                continue;
            }
            try {
                t.resume(); // 被 suspend 的会被唤醒；未挂起 ⇒ no-op；JDK17 多数直接抛 Unsupported
                n++;
            } catch (Throwable ignored) {
                noop++;
            }
        }
        if (n > 0) {
            RESUMED.addAndGet(n);
        }
        boolean restarted = restartAgentThreads();
        if (restarted) {
            RESCUED.incrementAndGet();
        }
        lastRescueNote = "resume可用" + n + "/不可用" + noop + "｜重启agent线程" + (restarted ? "成" : "败");
        return n + (restarted ? 1 : 0);
    }

    /** 【修484】反射调用 agent 侧 {@code StallRescue.restartAll()}（拼类名 ⇒ 不直接符号引用，agent 不在场也不报错）。【车45DL · 修583】方法句柄缓存。 */
    private static boolean restartAgentThreads() {
        try {
            java.lang.reflect.Method m = STALL_RESTART;
            if (m == null) {
                Class<?> c = agentClass("StallRescue");
                if (c == null) {
                    return false;
                }
                m = c.getMethod("restartAll");
                STALL_RESTART = m;
            }
            m.invoke(null);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 落盘线程转储（证据）。【修484】只用线程组枚举 + 逐线程取栈；写完回读校验。 */
    private static int dumpThreads(String cause) {
        try {
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
            File f = new File("/storage/emulated/0/FCL/terminalbane-silence-dump-" + ts + ".txt");
            long before = f.exists() ? f.length() : 0L;
            PrintWriter w = new PrintWriter(new FileWriter(f, true));
            try {
                w.println("# 【修429 取证】agent 心跳停摆 ⇒ 线程转储（由 mod 侧观察位落盘）");
                w.println("# 【修484 · 车21】本份**不用 Thread.getAllStackTraces()**（全局安全点会拖垮 tick）；"
                        + "只对我方线程抓栈，其它线程只记名/状态");
                w.println("# 时间=" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())
                        + " ｜ beats=" + lastBeats + " ｜ 停摆次数=" + SILENT.get()
                        + " ｜ 【修434】归因=" + (cause == null ? "未知" : cause)
                        + "（挂起" + SUSPECT_SUSPEND.get() + "/IO" + SUSPECT_IO.get()
                        + "/掉线" + SUSPECT_XF.get() + "/扫栈" + SUSPECT_SCAN.get() + "）"
                        + " ｜ hb.txt静默=" + (hbStaleMs() / 1000L) + "s"
                        + " ｜ 落盘失败(agent主/agent自证/mod转储)=" + agentWriteFails() + "/"
                        + agentWitnessFails() + "/" + DUMP_IO_FAIL.get()
                        + " ｜ 抢救=" + RESCUED.get() + "次" + (lastRescueNote.isEmpty() ? "" : "（" + lastRescueNote + "）"));
                w.println("# ---- 我方线程（抓栈）----");
                for (Thread t : liveThreads()) {
                    if (t == null || !isOurThread(t.getName())) {
                        continue;
                    }
                    writeOne(w, t, true);
                }
                w.println();
                w.println("# ---- 其它线程（只记名/状态，不抓栈）----");
                for (Thread t : liveThreads()) {
                    if (t == null || isOurThread(t.getName())) {
                        continue;
                    }
                    writeOne(w, t, false);
                }
            } finally {
                w.close();
            }
            long after = f.exists() ? f.length() : 0L;
            if (after <= before) {
                DUMP_IO_FAIL.incrementAndGet();
                return 0;
            }
            DUMPS.incrementAndGet();
            return 1;
        } catch (Throwable t) {
            DUMP_IO_FAIL.incrementAndGet();
            return 0;
        }
    }

    private static void writeOne(PrintWriter w, Thread t, boolean withStack) {
        try {
            w.println();
            w.println("\"" + t.getName() + "\" id=" + t.getId()
                    + " state=" + t.getState() + " daemon=" + t.isDaemon()
                    + " prio=" + t.getPriority()
                    + " alive=" + t.isAlive() + " interrupted=" + t.isInterrupted());
            if (!withStack) {
                return;
            }
            StackTraceElement[] st = dumpStackOf(t);
            if (st != null) {
                for (StackTraceElement s : st) {
                    w.println("    at " + s);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ================================================================ 【修434 · 停摆分层归因】

    /** 【20261223-5】停摆归因专用：强制抓一次我方线程栈（正常心跳期不调用）。 */
    private static java.util.Map<Long, String> ownTopsNow() {
        LAST_OWN_TOPS_MS = 0L;
        return ownTops();
    }

    /** 我方线程的"状态 + 栈顶"指纹（只取我方线程，且**不再用全局 STW**）。 */
    private static java.util.Map<Long, String> ownTops() {
        // 【修715】栈顶指纹 10 秒一刷：原来每个检查周期对每条我方线程抓栈（低帧 dump 里单次 276ms）
        long nowTops = com.terminalbane.core.TrustedClock.monoMillis();
        if (nowTops - LAST_OWN_TOPS_MS < OWN_TOPS_MIN_MS) {
            return LAST_OWN_TOPS;
        }
        LAST_OWN_TOPS_MS = nowTops;
        java.util.HashMap<Long, String> out = new java.util.HashMap<Long, String>();
        try {
            for (Thread t : liveThreads()) {
                if (t == null || !isOurThread(t.getName())) {
                    continue;
                }
                StackTraceElement[] st = stackOf(t);
                String top = (st == null || st.length == 0) ? "-" : String.valueOf(st[0]);
                out.put(t.getId(), t.getState() + "|" + top);
            }
        } catch (Throwable ignored) {
        }
        LAST_OWN_TOPS = out;
        return out;
    }

    private static boolean isOurThread(String nm) {
        return nm != null && (nm.contains("tb-") || nm.contains("TerminalBane") || nm.contains("terminalbane"));
    }

    /**
     * 分层归因：{@code transformer掉线} / {@code 挂起（心跳落盘冻住）} / {@code IO卡} / {@code 第三方扫栈} / {@code 挂起} / {@code 未知}。
     *
     * <p>【修484 · 车21】判据改动：
     * <ol>
     *   <li>agent 自检报"未命中" ⇒ <b>transformer 掉线</b>；</li>
     *   <li><b>新增硬判据</b>：{@code hb.txt} 静默 &gt; 25s 且 beats 不涨 ⇒ <b>挂起（心跳落盘冻住）</b>
     *       —— 这是本局的真实形态（hb 169 秒一行不落），旧逻辑却判成了"第三方扫栈"；</li>
     *   <li>我方线程栈顶命中文件/压缩包 IO 族 ⇒ <b>IO 卡</b>；</li>
     *   <li>**非我方**线程栈里有人在抓全线程栈 ⇒ <b>第三方扫栈</b>（旧判据没排除我方，
     *       结果把自家 {@code tb-dump} 当成对手 ⇒ 误判+不动手）；</li>
     *   <li>我方线程的"状态+栈顶"与上一次检查完全一致 ⇒ <b>挂起</b>；</li>
     *   <li>都不满足 ⇒ 未知（仍然取证+抢救）。</li>
     * </ol>
     */
    private static String diagnose(java.util.Map<Long, String> was, java.util.Map<Long, String> cur) {
        try {
            if (readSelfTest() == 1) {
                SUSPECT_XF.incrementAndGet();
                return "transformer掉线";
            }
            long stale = hbStaleMs();
            if (stale >= HB_STALE_MS) {
                SUSPECT_SUSPEND.incrementAndGet();
                return "挂起（心跳落盘冻住" + (stale / 1000L) + "s）";
            }
            for (String sig : cur.values()) {
                if (sig == null) {
                    continue;
                }
                if (sig.contains("java.io.") || sig.contains("UnixFileSystem") || sig.contains("ZipFile")
                        || sig.contains("JarFile") || sig.contains("RandomAccessFile")
                        || sig.contains("java.nio.") || sig.contains("FileInputStream")
                        || sig.contains("FileChannel") || sig.contains("Channels")) {
                    SUSPECT_IO.incrementAndGet();
                    return "IO卡";
                }
            }
            if (stackScavengerPresent()) {
                SUSPECT_SCAN.incrementAndGet();
                return "第三方扫栈";
            }
            int frozen = 0;
            for (java.util.Map.Entry<Long, String> e : cur.entrySet()) {
                String before = was == null ? null : was.get(e.getKey());
                if (before != null && before.equals(e.getValue()) && e.getValue() != null) {
                    frozen++;
                }
            }
            if (frozen > 0) {
                SUSPECT_SUSPEND.incrementAndGet();
                return "挂起";
            }
        } catch (Throwable ignored) {
        }
        return "未知";
    }

    /**
     * 【修438/484】把 dump 挪到**独立线程** + 限频（真正的抓栈在 {@code tb-dump} 线程里做）。
     * 同一局最多 3 份、间隔 ≥60 秒 ⇒ 不再"停摆→dump→更卡→再停摆"。
     *
     * @return 发起成功返回 1
     */
    private static int requestDump(String cause) {
        try {
            if (DUMPS.get() >= DUMP_MAX_PER_SESSION) {
                return 0;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastDumpMs < DUMP_MIN_INTERVAL_MS) {
                return 0;
            }
            lastDumpMs = now;
            final String c = cause;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        dumpThreads(c);
                    } catch (Throwable ignored) {
                    }
                }
            }, "tb-dump");
            t.setDaemon(true);
            t.start();
            return 1;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 【修438/484】场上是否有"**非我方**线程正在抓全线程栈"（{@code Thread.getStackTrace} /
     * {@code dumpThreads} / {@code getAllStackTraces}）。
     *
     * <p>判据结构性、不点名：只看栈帧。**已排除我方线程**（本局教训：那个抓栈的就是我们自己的
     * {@code tb-dump}/{@code ownTops}，被误判成对手 ⇒ 归因错、还不动手）。
     */
    private static boolean stackScavengerPresent() {
        try {
            Thread self = Thread.currentThread();
            for (Thread t : liveThreads()) {
                if (t == null || t == self || isOurThread(t.getName())) {
                    continue;
                }
                StackTraceElement[] st = stackOf(t);
                if (st == null) {
                    continue;
                }
                for (int i = 0; i < Math.min(6, st.length); i++) {
                    String f = String.valueOf(st[i]);
                    if (f.contains("Thread.getStackTrace") || f.contains("Thread.dumpThreads")
                            || f.contains("Thread.getAllStackTraces")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 读 agent 侧心跳自检结果（-1=读不到/没跑过；0=正常；1=未命中）。【车45DL · 修583】句柄缓存化。 */
    private static int readSelfTest() {
        try {
            java.lang.reflect.Field f = agentField("Heartbeat", "lastSelfTest");
            if (f == null) {
                return -1;
            }
            Object v = f.get(null);
            return v instanceof Number ? ((Number) v).intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 读 agent 侧"自检未命中"累计（掉线次数）。【车45DL · 修583】句柄缓存化。 */
    private static long readSelfMiss() {
        try {
            java.lang.reflect.Field f = agentField("Heartbeat", "selfMiss");
            if (f == null) {
                return -1L;
            }
            Object v = f.get(null);
            if (v instanceof java.util.concurrent.atomic.AtomicLong) {
                return ((java.util.concurrent.atomic.AtomicLong) v).get();
            }
            return v instanceof Number ? ((Number) v).longValue() : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 归因一行（进摘要）。 */
    public static String causeLine() {
        if (lastCause.isEmpty() && SUSPECT_SUSPEND.get() == 0L && SUSPECT_IO.get() == 0L
                && SUSPECT_XF.get() == 0L) {
            return "";
        }
        return "｜归因=" + (lastCause.isEmpty() ? "未知" : lastCause)
                + "（挂起" + SUSPECT_SUSPEND.get() + "/IO" + SUSPECT_IO.get()
                + "/掉线" + SUSPECT_XF.get() + "/扫栈" + SUSPECT_SCAN.get()
                + "｜自检缺 " + readSelfMiss() + "｜落盘失败 " + agentWriteFails() + "/"
                + agentWitnessFails() + "/" + DUMP_IO_FAIL.get() + "）";
    }

    /** 一行摘要（进自证行）。 */
    public static String summary() {
        long s = SILENT.get();
        if (s == 0L && RESUMED.get() == 0L && RESCUED.get() == 0L) {
            return "agent沉默=0";
        }
        return "agent沉默=" + s + "（resume可用 " + RESUMED.get() + " 次｜重启agent线程 " + RESCUED.get()
                + " 次｜转储 " + DUMPS.get() + " 份"
                + (lastNote.isEmpty() ? "" : "｜" + lastNote) + causeLine() + "）";
    }
}