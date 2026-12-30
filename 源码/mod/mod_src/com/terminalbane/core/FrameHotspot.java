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
    /** 【修967】找不到 Render/Server 线程的轮数（采样=0 时用来区分"没跑"和"跑了但没匹配到"）。 */
    private static final AtomicLong NAME_MISS = new AtomicLong();

    private static volatile boolean started = false;
    private static volatile long windowStart = 0L;
    private static volatile int linesKept = 0;
    /** 【2026-12-17】MXBean 采样失败计数 + fallback 上次时间。实测 12-16 局 `轮=0｜采样=0`
     *  ⇒ ThreadMXBean 路径在本机（Android/FCL）每轮都抛异常被 loop 吞掉，归因完全失效。 */
    private static final AtomicLong MX_FAILS = new AtomicLong();
    private static volatile long lastFallbackMs = 0L;
    /** 【修1291】自保档里"降速采样"的轮数（不再等于"没跑"；轮=0 时看这个区分）。 */
    private static final AtomicLong SKIPPED = new AtomicLong();

    /** 固定"基础业务"前缀（框架/我方/标准库）。外部模组前缀由 {@link #businessPrefixes()} **动态发现**。 */
    private static final String[] BUSINESS_BASE = {
            "net.minecraft.", "com.terminalbane.", "org.lwjgl.", "net.minecraftforge.", "cacio.",
            "mio.", "kotlin.", "com.google.", "org.apache."
    };

    /** 【修915】动态发现"第三方模组前缀"：从已加载的 mod 目录 jar 名 → 包名前缀，带缓存。 */
    private static volatile String[] DISCOVERED = new String[0];

    private static String[] businessPrefixes() {
        String[] d = DISCOVERED;
        if (d.length == 0) {
            try {
                java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<String>();
                java.io.File dir = new java.io.File(
                        "/sdcard/FCL/.minecraft/versions/1.20.1-Forge580/mods");
                java.io.File[] jars = dir.listFiles((x, n) -> n != null && n.endsWith(".jar"));
                if (jars != null) {
                    for (java.io.File j : jars) {
                        String nm = j.getName().toLowerCase(java.util.Locale.ROOT);
                        int cut = nm.indexOf('-');
                        String root = cut > 0 ? nm.substring(0, cut) : nm.replace(".jar", "");
                        root = root.replaceAll("[^a-z0-9_.]", "");
                        if (root.length() >= 4) {
                            out.add(root + ".");
                        }
                    }
                }
                DISCOVERED = out.toArray(new String[0]);
                d = DISCOVERED;
            } catch (Throwable ignored) {
                d = new String[0];
            }
        }
        String[] merged = new String[BUSINESS_BASE.length + d.length];
        System.arraycopy(BUSINESS_BASE, 0, merged, 0, BUSINESS_BASE.length);
        System.arraycopy(d, 0, merged, BUSINESS_BASE.length, d.length);
        return merged;
    }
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

    /** 幂等启动（synchronized：避免两次并发调用各起一个采样线程）。 */
    /** 【修1291】每 tick 可调的热路径入口：已启动时只是一次 volatile 读，不进 synchronized。 */
    public static void ensureStarted() {
        if (!started) {
            start();
        }
    }

    public static synchronized void start() {
        if (started) {
            return;
        }
        windowStart = TrustedClock.monoMillis();
        // 【修1120】★先建线程、成功了再置 started★。
        //   旧顺序 `started = true` 在 `new Thread(...)` **之前** ⇒ 建世界时的堆峰值一旦在这里抛 OOM
        //   （或 SecurityException），标志位永远停在 true，而线程根本不存在 ⇒ 之后每次 start() 直接
        //   早退、再也不会重试。12-12 局实证：8 次「卡顿溯源」全部 `轮=0｜采样=0`，就是这个哑火。
        //   现在失败会把标志位还原，下一轮 tick 还能再试。
        try {
            Thread t = new Thread(FrameHotspot::loop, "tb-frame-hotspot-Worker");
            t.setDaemon(true);
            try {
                t.setPriority(Thread.MIN_PRIORITY);
            } catch (Throwable ignored) {
                /* 允许：设不了优先级也照常采样 */
            }
            t.start();
            started = true;
        } catch (Throwable t) {
            started = false;
            SilentWatch.count("FrameHotspot.start", t);
        }
    }

    private static void loop() {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        while (true) {
            try {
                Thread.sleep(PERIOD_MS);
                // 【修1291】★自保档不再"完全停采样"★
                //   12-17 14:55–14:59 局实证：堆长期 40~80% 反复穿过 70% 阈值 ⇒ PressGuard 每轮
                //   `continue` ⇒ `轮=0｜采样=0`，而这一局恰恰有 5 次 2~7 秒的 `Can't keep up`
                //   —— 最需要归因的时候，归因器自己在睡觉。
                //   现在：自保档里只停"最贵的那条兜底"（getAllStackTraces 会停世界），
                //   MXBean 路径降速到 ~1s 一轮继续采。
                boolean pressed = PressGuard.active();
                if (pressed) {
                    SKIPPED.incrementAndGet();
                    try {
                        Thread.sleep(750L);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
                sample(mx, !pressed);
                maybeReport();
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable ignored) {
                /* 允许：采样失败绝不能影响游戏 */
            }
        }
    }

    /** 采一轮：分别给 Render / Server 线程取样（MXBean 失败时兜底为 getAllStackTraces，每 ≥1s 一次）。 */
    private static void sample(ThreadMXBean mx, boolean allowFallback) {
        try {
            sampleMx(mx);
            ROUNDS.incrementAndGet();
        } catch (Throwable t) {
            long n = MX_FAILS.incrementAndGet();
            if (n == 1L || n % 40L == 0L) {
                try {
                    com.terminalbane.TerminalBaneMod.LOGGER.warn(
                            "[帧热点] ThreadMXBean 采样失败（第 {} 次）⇒ 改走 getAllStackTraces 兜底：{}: {}",
                            Long.valueOf(n), t.getClass().getName(), String.valueOf(t.getMessage()));
                } catch (Throwable ignored) {
                }
            }
            if (allowFallback) {
                fallbackSample();
            }
            ROUNDS.incrementAndGet();
        }
    }

    /** 【2026-12-17】兜底：每 ≥1s 抓一次全线程栈（会短暂停世界，故比 250ms 轮慢 4 倍）。 */
    private static void fallbackSample() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastFallbackMs < 1000L) {
                return;
            }
            lastFallbackMs = now;
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            if (all == null) {
                return;
            }
            for (Map.Entry<Thread, StackTraceElement[]> en : all.entrySet()) {
                Thread th = en.getKey();
                if (th == null) {
                    continue;
                }
                String n = th.getName();
                if (n == null) {
                    continue;
                }
                String ln = n.toLowerCase(java.util.Locale.ROOT);
                if (ln.equals("render thread") || ln.equals("client thread")) {
                    record("客户端", en.getValue());
                } else if (ln.equals("server thread")) {
                    record("服务端", en.getValue());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void sampleMx(ThreadMXBean mx) {
        long[] ids = mx.getAllThreadIds();
        ThreadInfo[] infos = mx.getThreadInfo(ids, 0);
        long renderId = -1L;
        long serverId = -1L;
        for (ThreadInfo ti : infos) {
            if (ti == null) {
                continue;
            }
            String n = ti.getThreadName();
            if (n == null) {
                continue;
            }
            // 【修967】线程名匹配放宽：FCL/不同启动器下渲染线程可能叫 "Render Thread" / "Client thread"，
            //   精确等值匹配会让采样器**一次都采不到**（本局实证：HitchLedger 每份都写"采样=0 次"）。
            String ln = n.toLowerCase(java.util.Locale.ROOT);
            if (ln.equals("render thread") || ln.equals("client thread")) {
                renderId = ti.getThreadId();
            } else if (ln.equals("server thread")) {
                serverId = ti.getThreadId();
            }
        }
        if (renderId <= 0L && serverId <= 0L) {
            NAME_MISS.incrementAndGet();
        }
        take(mx, renderId, "客户端");
        take(mx, serverId, "服务端");
    }

    private static void take(ThreadMXBean mx, long id, String side) {
        if (id <= 0L) {
            return;
        }
        ThreadInfo ti = mx.getThreadInfo(id, DEPTH);
        if (ti != null) {
            record(side, ti.getStackTrace());
        }
    }

    /** 把一组线程栈记入直方图（MXBean 与 fallback 共用）。 */
    private static void record(String side, StackTraceElement[] st) {
        if (st == null || st.length == 0) {
            return;
        }
        // 【修626-CS21】★一直往下翻到"第一条业务帧"★（最多 10 帧）：
        //   顶部常常是 java.lang.StackTraceElement / DirectMethodHandle / ClassLoader / Unsafe
        //   这类"机制帧"——只看它们等于没看（23:40–00:10 的实证：服务端 43.6% 只显示"DirectMethodHandle"）。
        String above = null;      // 顶部第一条非跳过帧（机制帧）
        String above2 = null;     // 【修1294】第二个非跳过帧
        String mech = null;       // 【CS23】命中的"我方取证机制帧"（如 snapshotStack）——它才是"谁在取证"的线索
        String business = null;   // 第一条业务帧（真正要问的"谁"）
        String caller = null;     // 【修1294】顶部是 JDK 帧时，第一帧非 JDK 帧才是真正的调用者
        String topCls = null;     // 【修1294】顶部第一帧的原始类名（shorten 之后只剩简单名，不能拿来判 JDK）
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
                topCls = cls;
            } else if (above2 == null) {
                above2 = one;
            }
            if (isMech(cls, f.getMethodName())) {
                if (mech == null) {
                    mech = one;        // 取证机制帧：记录下来，继续往下找真正的调用者
                }
                continue;
            }
            // 【修1294】旧实现把 java.* 当业务前缀，顶层 JDK 帧（System#getProperty / Pattern 等）
            //   一进来就被 isBusiness 命中并 break，上面的 ← 调用者 分支永远走不到；
            //   现在 JDK 帧只当机制帧跳过，第一帧非 JDK 帧即调用者（不再往上追到外层框架）。
            if (above != null && isJdkClass(topCls)) {
                if (isJdkClass(cls)) {
                    continue;
                }
                caller = one;
                if (isBusiness(cls)) {
                    business = cls + "#" + f.getMethodName() + ":" + f.getLineNumber();
                }
                break;
            }
            if (caller == null && !isJdkClass(cls)) {
                caller = one;
            }
            if (!isJdkClass(cls) && isBusiness(cls)) {
                business = cls + "#" + f.getMethodName() + ":" + f.getLineNumber();
                break;
            }
            if (!isJdkClass(cls) && ++walked > 10) {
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
            // 【修1294】顶部是 JDK/机制帧时，把**第二个非跳过帧**（真正的调用者）一起打出来：
            //   12-17 19:3x 局的 TOP1 是 `java.lang.System#getProperty`（客户端 10~12%、服务端 7~8%），
            //   但只有这一帧根本不知道是谁在调（我方？某状态模组？shenqi？）⇒ 归因等于没用。
            String tail = "";
            String call = isJdkClass(topCls) ? caller : above2;
            if (call != null && above != null) {
                String c = isJdkClass(topCls) ? "   ← 调用者=" : "   ← 次帧=";
                tail = c + call;
            }
            frame = side + "｜（全是机制帧：" + (via == null ? "?" : via) + "）" + tail;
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

    /** 【修1294】JDK/机制类判据（这些帧本身不说明"谁在调"）。 */
    private static boolean isJdkClass(String one) {
        if (one == null) {
            return false;
        }
        return one.startsWith("java.") || one.startsWith("javax.")
                || one.startsWith("jdk.") || one.startsWith("sun.")
                || one.startsWith("com.sun.");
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
        for (String b : businessPrefixes()) {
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

    /**
     * 【日志审查修复 · 2026-12-01】已采样的样本数（供调用方判断"归因是否真的生效"）。
     * <p>实机证据：堆 85%（≥ PressGuard 的 70% 阈值）⇒ 采样线程每轮都 {@code continue}，
     * 于是 {@code 采样=0 次｜轮=0}，而同一行的结论仍写「尖峰不是我方周期任务造成」。
     * 零样本推不出任何结论 —— 调用方必须自己看这个数。
     */
    public static long samples() {
        return SAMPLES.get();
    }

    /** 已完成的采样轮数（同上，0 表示采样器被自保档冻住或从未启动）。 */
    public static long rounds() {
        return ROUNDS.get();
    }

    /** 【修1291】自保档里"降速采样"的轮数（>0 而轮=0 ⇒ 采样器在跑，只是被内存自保降速）。 */
    public static long skipped() {
        return SKIPPED.get();
    }

    private static synchronized String render(int n, boolean reset) {
        List<Map.Entry<String, AtomicLong>> list = new ArrayList<Map.Entry<String, AtomicLong>>(HITS.entrySet());
        list.sort(Comparator.comparingLong((Map.Entry<String, AtomicLong> e) -> e.getValue().get()).reversed());
        StringBuilder sb = new StringBuilder();
        long total = SAMPLES.get();
        sb.append("采样=").append(total).append(" 次（每 ").append(PERIOD_MS).append("ms 一轮）")
                .append("｜轮=").append(ROUNDS.get())
                .append("｜未匹配线程名=").append(NAME_MISS.get());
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
