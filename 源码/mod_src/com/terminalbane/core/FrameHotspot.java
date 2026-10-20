package com.terminalbane.core;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-CS15 · 2026-10-12】**帧热点统计采样器**（回答"帧时间到底花在谁身上"）。
 *
 * <p><b>为什么要它</b>：CS11 的低帧抓栈只给了"某一个瞬间"的栈，而且因为我是把抓栈动作
 * <i>投递到客户端线程</i>执行的，采到的常常是**我自己的抓栈代码**（实证：23:14 那份 dump 的顶部帧
 * 就是 {@code LagLedger.dumpLowFpsSelf:227}）。单点也无法区分"偶发"与"常态"。
 *
 * <p><b>做法</b>：后台守护线程每 {@link #PERIOD_MS} 毫秒用
 * {@link ThreadMXBean#getThreadInfo(long, int)}（**按线程**取样，不像 {@code getAllStackTraces()}
 * 那样停世界）分别采 Render / Server 线程的栈，取第一条"业务帧"（net.minecraft*、com.terminalbane*、
 * org.lwjgl*、net.minecraftforge*、cacio*），跳过采样器自己与 LagLedger 的帧，累计成直方图。
 * 每 {@link #REPORT_MS} 毫秒把窗口内 TOP12 写进
 * {@code /storage/emulated/0/FCL/terminalbane-frames-hotspots.txt} 并在日志打 TOP3 一行，然后清零。
 *
 * <p><b>代价</b>：4 次/秒 × 2 线程的按线程取栈（每线程深度 40）。相对一帧 16–1000ms 可忽略；
 * 且**不会**像 getAllStackTraces 那样造成"诊断自己卡"（那条已经踩过，见 CS12b）。
 */
public final class FrameHotspot {

    private static final long PERIOD_MS = 250L;
    private static final long REPORT_MS = 60_000L;
    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-frames-hotspots.txt";
    private static final int DEPTH = 40;
    private static final int TOPN = 12;

    private static final Map<String, AtomicLong> HITS = new ConcurrentHashMap<String, AtomicLong>();
    private static final AtomicLong SAMPLES = new AtomicLong();
    private static final AtomicLong ROUNDS = new AtomicLong();

    private static volatile boolean started = false;
    private static volatile long windowStart = 0L;
    private static volatile int linesKept = 0;

    private static final String[] BUSINESS = {
            "net.minecraft.", "com.terminalbane.", "org.lwjgl.", "net.minecraftforge.", "cacio.",
            "flashfur.", "net.wzz.", "mio.", "moe.yushi.", "kotlin.", "com.google.", "org.apache."
    };
    /** 【修626-CS23】我方"取证机制帧"：它们本身只是**替调用者抓栈**的工具，
     *  看到它们等于没看到——必须继续往下翻，才能点名"谁让它们抓的栈"。
     *  （实证：{@code BaneModRegistry#snapshotStack} 一直霸榜，却始终不显示是哪个 guard 在调它。） */
    private static final String[] MECH = {
            "com.terminalbane.core.BaneModRegistry#snapshotStack",
            "com.terminalbane.core.BaneModRegistry#readRawStack",
            "com.terminalbane.core.BaneBytecodeGuard#scanTech",
            "com.terminalbane.core.BaneBytecodeGuard#allThreads",
            "com.terminalbane.core.HookBridge#caller",
            "com.terminalbane.core.TracePoint#writerOf",
    };

    /** "正在造栈/正在走 Unsafe"这类帧：只看它没意义，必须再往下找**调用者**。 */
    private static final String[] TRACEY = {
            "java.lang.StackTraceElement", "java.lang.Throwable", "java.lang.Exception",
            "sun.misc.Unsafe", "jdk.internal.misc.Unsafe", "java.lang.Thread"
    };
    /** 采样器自己/取证代码的帧：采到这些就继续往下找（否则量到的全是"测量动作"） */
    private static final String[] SKIP = {
            "com.terminalbane.core.FrameHotspot",
            "com.terminalbane.core.LagLedger",
            "java.lang.Thread", "java.lang.management", "jdk.internal", "sun."
    };

    /** 幂等启动。 */
    public static void start() {
        if (started) {
            return;
        }
        started = true;
        windowStart = TrustedClock.monoMillis();
        Thread t = new Thread(FrameHotspot::loop, "tb-frame-hotspot-Worker");
        t.setDaemon(true);
        try {
            t.setPriority(Thread.MIN_PRIORITY);
        } catch (Throwable ignored) {
            /* 允许：设不了优先级也照常采样 */
        }
        t.start();
    }

    private static void loop() {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        while (true) {
            try {
                Thread.sleep(PERIOD_MS);
                if (PressGuard.active()) {
                    continue;   // 【修626-CS25】内存自保档：纯观测让路（不采样、也不推进报告窗口）
                }
                sample(mx);
                maybeReport();
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable ignored) {
                /* 允许：采样失败绝不能影响游戏 */
            }
        }
    }

    /** 采一轮：分别给 Render / Server 线程取样。 */
    private static void sample(ThreadMXBean mx) {
        long[] ids = mx.getAllThreadIds();
        ThreadInfo[] infos = mx.getThreadInfo(ids, 0);
        long renderId = -1L;
        long serverId = -1L;
        for (ThreadInfo ti : infos) {
            if (ti == null) {
                continue;
            }
            String n = ti.getThreadName();
            if ("Render thread".equals(n) || "Client thread".equals(n)) {
                renderId = ti.getThreadId();
            } else if ("Server thread".equals(n)) {
                serverId = ti.getThreadId();
            }
        }
        take(mx, renderId, "客户端");
        take(mx, serverId, "服务端");
        ROUNDS.incrementAndGet();
    }

    private static void take(ThreadMXBean mx, long id, String side) {
        if (id <= 0L) {
            return;
        }
        ThreadInfo ti = mx.getThreadInfo(id, DEPTH);
        if (ti == null) {
            return;
        }
        StackTraceElement[] st = ti.getStackTrace();
        if (st == null || st.length == 0) {
            return;
        }
        // 【修626-CS21】★一直往下翻到"第一条业务帧"★（最多 10 帧）：
        //   顶部常常是 java.lang.StackTraceElement / DirectMethodHandle / ClassLoader / Unsafe
        //   这类"机制帧"——只看它们等于没看（23:40–00:10 的实证：服务端 43.6% 只显示"DirectMethodHandle"）。
        String above = null;      // 顶部第一条非跳过帧（机制帧）
        String mech = null;       // 【CS23】命中的"我方取证机制帧"（如 snapshotStack）——它才是"谁在取证"的线索
        String business = null;   // 第一条业务帧（真正要问的"谁"）
        int walked = 0;
        for (StackTraceElement f : st) {
            String cls = f.getClassName();
            if (skip(cls)) {
                continue;
            }
            String one = shorten(cls) + "#" + f.getMethodName()
                    + (f.getLineNumber() >= 0 ? ":" + f.getLineNumber() : "");
            if (above == null) {
                above = one;
            }
            if (isMech(cls, f.getMethodName())) {
                if (mech == null) {
                    mech = one;        // 取证机制帧：记录下来，继续往下找真正的调用者
                }
                continue;
            }
            if (isBusiness(cls)) {
                business = cls + "#" + f.getMethodName() + ":" + f.getLineNumber();
                break;
            }
            if (++walked > 10) {
                break;
            }
        }
        String frame;
        String via = mech != null ? mech : above;   // 【CS23】优先显示"我方取证机制帧"，否则显示顶部机制帧
        if (business != null) {
            String bHead = business.substring(0, business.indexOf('#'));
            frame = side + "｜" + business
                    + (via != null && !via.startsWith(shorten(bHead)) ? "   ← 上方=" + via : "");
        } else {
            frame = side + "｜（全是机制帧：" + (via == null ? "?" : via) + "）";
        }
        AtomicLong c = HITS.get(frame);
        if (c == null) {
            AtomicLong fresh = new AtomicLong();
            AtomicLong prev = HITS.putIfAbsent(frame, fresh);
            c = (prev != null) ? prev : fresh;
        }
        c.incrementAndGet();
        SAMPLES.incrementAndGet();
    }

    private static boolean skip(String cls) {
        for (String s : SKIP) {
            if (cls.startsWith(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMech(String cls, String method) {
        String key = cls + "#" + method;
        for (String m : MECH) {
            if (key.startsWith(m)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTracey(String cls) {
        for (String t : TRACEY) {
            if (cls.startsWith(t)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBusiness(String cls) {
        for (String b : BUSINESS) {
            if (cls.startsWith(b)) {
                return true;
            }
        }
        return false;
    }

    private static String shorten(String cls) {
        int i = cls.lastIndexOf('.');
        return i > 0 ? cls.substring(i + 1) : cls;
    }

    /** 窗口 TOP-N（供低帧快照/自证引用）。 */
    public static String top(int n) {
        return render(n, false);
    }

    private static synchronized String render(int n, boolean reset) {
        List<Map.Entry<String, AtomicLong>> list = new ArrayList<Map.Entry<String, AtomicLong>>(HITS.entrySet());
        list.sort(Comparator.comparingLong((Map.Entry<String, AtomicLong> e) -> e.getValue().get()).reversed());
        StringBuilder sb = new StringBuilder();
        long total = SAMPLES.get();
        sb.append("采样=").append(total).append(" 次（每 ").append(PERIOD_MS).append("ms 一轮）");
        int i = 0;
        for (Map.Entry<String, AtomicLong> e : list) {
            if (i >= n) {
                break;
            }
            long v = e.getValue().get();
            sb.append("\n   ").append(String.format("%5.1f%%", total > 0 ? v * 100.0 / total : 0.0))
                    .append("  ×").append(v).append("  ").append(e.getKey());
            i++;
        }
        if (reset) {
            HITS.clear();
            SAMPLES.set(0L);
            windowStart = TrustedClock.monoMillis();
        }
        return sb.toString();
    }

    private static void maybeReport() {
        long now = TrustedClock.monoMillis();
        if (now - windowStart < REPORT_MS) {
            return;
        }
        String body = render(TOPN, true);
        String head = "===== 帧热点（60s 窗口）" + new java.util.Date() + " =====\n";
        StringBuilder out = new StringBuilder(head).append(body).append('\n');
        try (java.io.FileWriter w = new java.io.FileWriter(PATH, true)) {
            w.write(out.toString());
            w.flush();
        } catch (Throwable ignored) {
            /* 允许：写不了就只打日志 */
        }
        String top3 = body.length() > 300 ? body.substring(0, 300) : body;
        try {
            com.terminalbane.TerminalBaneMod.LOGGER.info("[修626-CS15 帧热点/60s] {}", top3.replace('\n', ' '));
        } catch (Throwable ignored) {
            /* 允许：日志失败不影响游戏 */
        }
        // 文件别无限长：超过 400 段就截断（保留最近的）
        if (++linesKept > 400) {
            linesKept = 0;
            try {
                java.io.File f = new java.io.File(PATH);
                java.util.List<String> all = java.nio.file.Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                if (all.size() > 4000) {
                    java.nio.file.Files.write(f.toPath(),
                            all.subList(all.size() - 2000, all.size()), java.nio.charset.StandardCharsets.UTF_8);
                }
            } catch (Throwable ignored) {
                /* 允许：截断失败只影响文件体积 */
            }
        }
    }
}
