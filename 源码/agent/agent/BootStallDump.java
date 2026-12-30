package com.terminalbane.agent;

import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Map;

/** 【修482 · 车19】启动停滞取证：若在“游戏就绪”之前长时间停住，就把**全线程栈**落盘。
 *
 *  <p>输出：`/storage/emulated/0/FCL/tb-stall-threads.txt`（追加；最多 16 份快照）。
 *  <p>判据：启动已 >18s 且 **真实世界未就绪**（`LifeSourceTargets.gameReady()`）。前 5 份每 ≥12s 一份，
 *  其后每 ≥60s 一份，最多 16 份（≈ 启动后 12 分钟）。
 *  <p>【车45AM · 修524】退出门从 `BootQuiet.done()` 改成 `LifeSourceTargets.gameReady()`：
 *  45AL 局实证——`BootQuiet` 在 **36s** 就因「MC 类标记被加载」而判定就绪（此时还在装模期），
 *  取证线程当即 `EXIT dumps=2` ⇒ 60s 之后的卡点**一份栈都没留下**。
 *
 *  <p><b>【修483 · 车20】自证（本车教训）</b>：车19 装机后跑了一局，`tb-stall-threads.txt` **没落盘**。
 *  外部能查到的只有：`[修482] 已接线` 打过、进程活到 45s、同一目录写盘是通的 ⇒ **线程静默死掉这件事
 *  在外部完全不可见**（无法区分“没跑起来”/“跑了但被吞”/“落盘失败”）。
 *  现在补三件：①线程启动即写一行自证（独立小文件 `tb-stall-dump-alive.txt`，不受主日志轮转影响）；
 *  ②`InterruptedException`/任何异常**不再静默吞**（写自证 + AgentLog + ErrWatch）；
 *  ③落盘先写头并 flush（即使随后取栈卡住，盘上也留有“停滞已发生”的证），落盘失败也写自证。
 */
public final class BootStallDump {

    // 【修1050】审查 P2-12：停滞快照迁私有状态目录（快照里有我们自己的线程名/栈，公共目录等于把侦察结果送给对手）
    private static final String OUT = StateDir.file("tb-stall-threads.txt").getAbsolutePath();
/** 【修483】取证线程自证小文件（只看它就能判“线程到底跑没跑”）。 */
    private static final String WITNESS = StateDir.file("tb-stall-dump-alive.txt").getAbsolutePath();
    /** 【修896】已落盘份数（跨线程/跨重启共享）。 */
    private static final java.util.concurrent.atomic.AtomicInteger DUMPS =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 【修484 · 车21】第二落点（应用私有 tmp 目录）：主落盘静默失败时兜底。 */
    private static final String FALLBACK = fallbackPath();
    /** 【修484 · 车21】自证落盘失败计数。 */
    private static final java.util.concurrent.atomic.AtomicLong WITNESS_FAILS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1108】最近一次自证落盘失败原因（OOM 专项标注；复用 LastGasp.describeErr）。 */
    private static volatile String LAST_ERR;

    private static String fallbackPath() {
        try {
            String d = System.getProperty("java.io.tmpdir");
            if (d != null && d.length() > 0) {
                return new java.io.File(d, "tb-stall-dump-alive.txt").getAbsolutePath();
            }
        } catch (Throwable ignored) {
        }
        return "/data/local/tmp/tb-stall-dump-alive.txt";
    }

    private static final long START = System.currentTimeMillis();

    private BootStallDump() {
    }

    public static void start() {
        try {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    // 【修896】★份数必须跨线程静态★：停摆抢救会重启本线程（修484 hb+dump+），
                    //   计数一归零就又能 dump 2 份 ⇒ 19:20 那局 3 份、17:23 那局 5 份。
                    int dumps = DUMPS.get();
                    long last = 0L;
                    long lastProg = 0L;
                    witness("RUN 取证线程已启动 ts=" + System.currentTimeMillis());
                    try {
                        // 【修895 · 日志/IO 降噪】启动期最多 2 份快照（原来 6 份）：
                        //   17:23 那局一次启动落了 5 份 × 38 线程全栈，tb-stall-dump-alive.txt 涨到 431KB，
                        //   而且就在同一张 sdcard 上边加载边写 ⇒ 越卡越写、越写越卡。
                        //   真要查"就绪后卡住"，看就绪后的窗口（本循环本就只在 !gameReady 时跑）。
                        while (dumps < 2 && !LifeSourceTargets.gameReady()) {
                            try {
                                Thread.sleep(10000L);
                            } catch (InterruptedException ie) {
                                // 【修483】有人打断我方线程 ⇒ 必须留证（车19 的静默 catch 把这里吃掉了）
                                witness("INTERRUPTED 被中断退出 ts=" + System.currentTimeMillis());
                                AgentLog.warn("[修483 停滞取证] 取证线程被中断 ⇒ 退出（谁在打断我方线程？）");
                                return;
                            }
                            long el = System.currentTimeMillis() - START;
                            // 【修484 · 车21】进度自证：每 ~12 秒落一行 —— 这样"线程被冻住"与"线程没跑起来"
                            //  能一眼分开（本局教训：只有一行 RUN，之后整局无声，无法区分）
                            if (el - lastProg >= 12000L) {
                                lastProg = el;
                                // 【修1108】TICK 行带内存快照：突死后「最后一条 TICK」就是死因定量证据
                                witness("TICK el=" + (el / 1000L) + "s dumps=" + dumps
                                        + " 就绪=" + BootQuiet.done()
                                        + " heap=" + MemorySentry.currentPct() + "%"
                                        + " ts=" + System.currentTimeMillis());
                            }
                            // 【车45AL · 修522】取证窗口延长：前 5 份每 12s（18/30/42/54/66s），之后每 60s 一份，最多 12 份
                            //   （≈ 到启动后 8 分钟）——45AJ/45AK 两局都是在 60s 之后才卡住的，旧窗口
                            //   （只到 66s）取不到任何栈，白丢证据。
                            // 【修895】原来 5×12s + 60s 一份；现在只留 18s / +30s 两枪
                            long gap = 30000L;
                            if (el < 18000L || el - last < gap) {
                                continue;
                            }
                            last = el;
                            dumps = DUMPS.incrementAndGet();
                            dump(dumps, el);
                        }
                        witness("EXIT dumps=" + dumps + " 就绪=" + LifeSourceTargets.gameReady()
                                + " ts=" + System.currentTimeMillis());
                    } catch (Throwable t) {
                        witness("THROW " + t + " ts=" + System.currentTimeMillis());
                        AgentLog.warn("[修483 停滞取证] 取证线程异常退出：" + t);
                        try {
                            ErrWatch.report("startupStallDumpThread", t);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "tb-stalldump");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修482 停滞取证] 已接线：就绪前停住 >18s ⇒ 落盘全线程栈（" + OUT + "）");
        } catch (Throwable ignored) {
        }
    }

    private static void dump(int n, long el) {
        // 【修1108 内存防线】堆 ≥80% 时跳过全线程栈：getAllStackTraces 是重分配操作，
        //   12-04 21:58 局的死亡窗口恰逢快照执行（el=30s 第一枪）＋随后心跳落盘双失败（OOM 旁证）
        //   —— 取证不能成为压垮骆驼的最后一根稻草。跳过时留一行内存证据。
        int hp = MemorySentry.currentPct();
        if (hp >= 80) {
            witness("SKIP-OOMRISK 快照#" + n + " heap=" + hp + "%（≥80% 防取证诱发 OOM）"
                    + " ts=" + System.currentTimeMillis());
            AgentLog.warn("[修1108 停滞取证] 堆占用 " + hp + "% ≥80% ⇒ 跳过全线程栈快照（防取证诱发 OOM）");
            return;
        }
        PrintWriter w = null;
        try {
            w = new PrintWriter(new FileOutputStream(OUT, n > 1));
            // 【修483】先写头 + 立刻 flush：后面取栈若卡住（VM 到不了安全点），盘上也留下“停滞已发生”的证
            w.println("==== 【修482】停滞快照 #" + n + " @ "
                    + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())
                    + "（就绪前已 " + (el / 1000L) + "s）====");
            w.flush();
            Map<Thread, StackTraceElement[]> all = StackSample.top(128, 16);
            Thread main = null;
            for (Thread t : all.keySet()) {
                if ("main".equals(t.getName())) {
                    main = t;
                }
            }
            if (main != null) {
                print(w, main, all.get(main));
            }
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                if (e.getKey() == main) {
                    continue;
                }
                print(w, e.getKey(), e.getValue());
            }
            w.flush();
            // 【修1320】全量栈仍留在私有目录；另外把关键线程栈摘要写进可公开读取的 agent 日志，
            //   下次再遇到装模期停摆/死锁不需要私有 dump 也能定位（只看 main / modloading-worker / hidden / stall / render）。
            try {
                for (Map.Entry<Thread, StackTraceElement[]> te : all.entrySet()) {
                    Thread t = te.getKey();
                    if (t == null) {
                        continue;
                    }
                    String tn = String.valueOf(t.getName());
                    String tl = tn.toLowerCase(java.util.Locale.ROOT);
                    boolean key = "main".equals(tn) || tl.startsWith("modloading-worker")
                            || tl.contains("hidden") || tl.contains("stall") || tl.contains("render thread");
                    if (!key) {
                        continue;
                    }
                    StackTraceElement[] st = te.getValue();
                    StringBuilder sb = new StringBuilder();
                    sb.append(tn).append(" [").append(t.getState()).append("]");
                    if (st != null) {
                        for (int i = 0; i < st.length && i < 14; i++) {
                            sb.append(" ← ").append(st[i].getClassName()).append('#')
                                    .append(st[i].getMethodName()).append(':').append(st[i].getLineNumber());
                        }
                    }
                    AgentLog.warn("[修482 停滞栈] 快照#" + n + " " + sb);
                }
                java.lang.management.ThreadMXBean mx = java.lang.management.ManagementFactory.getThreadMXBean();
                if (mx != null && mx.isSynchronizerUsageSupported()) {
                    long[] dead = mx.findDeadlockedThreads();
                    if (dead != null && dead.length > 0) {
                        AgentLog.warn("[修482 死锁] 快照#" + n + " findDeadlockedThreads="
                                + java.util.Arrays.toString(dead));
                    }
                }
            } catch (Throwable ignoredDiag) {
                /* 诊断摘要失败不影响快照 */
            }
            AgentLog.warn("[修482 停滞取证] 快照 #" + n + " 已落盘（线程 " + all.size() + "）");
            witness("DUMP #" + n + " threads=" + all.size() + " ts=" + System.currentTimeMillis());
        } catch (Throwable t) {
            // 【修483】落盘失败必须可见（否则“没落盘”和“没跑”分不开）
            witness("DUMPFAIL #" + n + " " + t + " ts=" + System.currentTimeMillis());
            AgentLog.warn("[修483 停滞取证] 快照 #" + n + " 落盘失败：" + t);
            try {
                ErrWatch.report("startupStallDump", t);
            } catch (Throwable ignored) {
            }
        } finally {
            if (w != null) {
                w.close();
            }
        }
    }

    /** 【修483】取证线程存活自证（独立小文件，不受主日志轮转影响）。
     *  <p>【修484 · 车21】**写完回读校验**：本局该文件只留下 RUN 一行就再无动静，而线程状态正常
     *  ⇒ 怀疑"落盘静默失败"。现在校验不过就改写到第二落点并计数（AgentLog 首报）。
     */
    private static void witness(String line) {
        if (witnessOnce(WITNESS, line)) {
            return;
        }
        long n = WITNESS_FAILS.incrementAndGet();
        boolean ok2 = witnessOnce(FALLBACK, line);
        if (n <= 3) {
            try {
                // 【修1108】带上失败原因（OOM 时主/备双败=内存旁证，与 LastGasp 同款口径）
                AgentLog.warn("[修484 落盘自证] 取证自证主落盘失败（第 " + n + " 次）⇒ 第二落点"
                        + (ok2 ? "已写：" : "也失败：") + FALLBACK
                        + "｜原因：" + LAST_ERR);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【修484】写一行到指定文件并回读校验（长度必须增长）；返回是否成功。 */
    private static boolean witnessOnce(String path, String line) {
        try {
            java.io.File f = new java.io.File(path);
            long before = f.exists() ? f.length() : 0L;
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
            try {
                out.write((line + "\n").getBytes("UTF-8"));
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            return f.length() > before;
        } catch (Throwable t) {
            LAST_ERR = LastGasp.describeErr(t);
            return false;
        }
    }

    private static void print(PrintWriter w, Thread t, StackTraceElement[] st) {
        w.println("---- [" + t.getName() + "] daemon=" + t.isDaemon() + " state=" + t.getState()
                + " prio=" + t.getPriority());
        if (st == null) {
            w.println("    (无栈)");
            return;
        }
        for (int i = 0; i < st.length; i++) {
            w.println("    at " + st[i]);
        }
    }
}