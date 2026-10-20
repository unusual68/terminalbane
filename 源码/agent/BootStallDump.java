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

    private static final String OUT = "/storage/emulated/0/FCL/tb-stall-threads.txt";
/** 【修483】取证线程自证小文件（只看它就能判“线程到底跑没跑”）。 */
    private static final String WITNESS = "/storage/emulated/0/FCL/tb-stall-dump-alive.txt";
    /** 【修484 · 车21】第二落点（应用私有 tmp 目录）：主落盘静默失败时兜底。 */
    private static final String FALLBACK = fallbackPath();
    /** 【修484 · 车21】自证落盘失败计数。 */
    private static final java.util.concurrent.atomic.AtomicLong WITNESS_FAILS =
            new java.util.concurrent.atomic.AtomicLong();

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
                    int dumps = 0;
                    long last = 0L;
                    long lastProg = 0L;
                    witness("RUN 取证线程已启动 ts=" + System.currentTimeMillis());
                    try {
                        while (dumps < 16 && !LifeSourceTargets.gameReady()) {
                            try {
                                Thread.sleep(3000L);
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
                                witness("TICK el=" + (el / 1000L) + "s dumps=" + dumps
                                        + " 就绪=" + BootQuiet.done() + " ts=" + System.currentTimeMillis());
                            }
                            // 【车45AL · 修522】取证窗口延长：前 5 份每 12s（18/30/42/54/66s），之后每 60s 一份，最多 12 份
                            //   （≈ 到启动后 8 分钟）——45AJ/45AK 两局都是在 60s 之后才卡住的，旧窗口
                            //   （只到 66s）取不到任何栈，白丢证据。
                            long gap = dumps < 5 ? 12000L : 60000L;
                            if (el < 18000L || el - last < gap) {
                                continue;
                            }
                            last = el;
                            dump(++dumps, el);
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
        PrintWriter w = null;
        try {
            w = new PrintWriter(new FileOutputStream(OUT, n > 1));
            // 【修483】先写头 + 立刻 flush：后面取栈若卡住（VM 到不了安全点），盘上也留下“停滞已发生”的证
            w.println("==== 【修482】停滞快照 #" + n + " @ "
                    + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())
                    + "（就绪前已 " + (el / 1000L) + "s）====");
            w.flush();
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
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
                AgentLog.warn("[修484 落盘自证] 取证自证主落盘失败（第 " + n + " 次）⇒ 第二落点"
                        + (ok2 ? "已写：" : "也失败：") + FALLBACK);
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
        } catch (Throwable ignored) {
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