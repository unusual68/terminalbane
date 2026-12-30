package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;

import java.io.File;
import java.io.FileWriter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EY · 修615】<b>卡顿归因台账</b>（专治“进世界后好卡”这类**没有指向**的卡）。
 *
 * <p>背景（2026-10-03 15:27~15:29 那局）：用户报“进世界后好卡”，而日志里**我方一条重链都没动**
 * （类型清场/深清/批量清理全 0），能拿到的只有两处零散证据：
 * <ul>
 *   <li>`Can't keep up! Running 2030ms / 2084ms`（服务端一次丢 40~41 tick）；</li>
 *   <li>agent 侧 `[修387-W35] 墙钟前跳 60037ms（第 2 次）`⇒ 基于墙钟的节流/超时判据此刻不可信。</li>
 * </ul>
 * 这两个都说明：**卡在哪、卡多久、我方有没有份**，我们现在只能靠猜。本类把这三件事钉死：
 * <ol>
 *   <li><b>tick 间隔</b>：每个服务端 tick 记一次间隔（用 {@link TrustedClock#monoMillis()}，与墙钟跳变无关）；
 *       统计窗口峰值 / 均值，间隔 &gt; {@code SPIKE_MS}(500ms) 记一次「卡顿」；</li>
 *   <li><b>帧率 / 堆</b>：每 5 秒采一次客户端 FPS（反射读 {@code Minecraft.fps}，双名兜底）与堆占用%；</li>
 *   <li><b>现场（≥1 秒的卡）</b>：附上我方当前「巡检簇耗时 TOP5」（{@link Qos#line()}）＋线程数/线程名摘要，
 *       30 秒最多抓一次 ⇒ 下次卡顿能直接回答“是不是我们的巡检/补课干的”。</li>
 * </ol>
 *
 * <p>落盘：{@code /storage/emulated/0/FCL/terminalbane-lag-ledger.txt}，追加写、超过 400 行轮转（保留后半）。
 * 开关：{@code lagLedger}（默认开）。自证：{@code 卡顿=峰Xms/侦N/帧Y}。
 * 纪律：全部 try/catch；只在服务端 tick 上跑，最坏情况下开销是两次 {@code monoMillis()} 相减。
 */
public final class LagLedger {

    /** 记为「卡顿」的 tick 间隔阈值（毫秒）。 */
    private static final long SPIKE_MS = 500L;
    /** 抓现场的阈值（≥1 秒才算真卡）。 */
    private static final long FORENSIC_MS = 1000L;
    /** 现场节流：30 秒最多一份。 */
    private static final long FORENSIC_GAP_MS = 30_000L;
    /** 台账文件。 */
    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-lag-ledger.txt";
    /** 轮转阈值（行）。 */
    private static final int MAX_LINES = 400;

    /** 卡顿（>500ms）累计次数。 */
    public static final AtomicLong SPIKES = new AtomicLong();
    /** 真卡（≥1s）累计次数。 */
    public static final AtomicLong HARD = new AtomicLong();
    /** 采样轮数（每 5 秒一轮）。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static long lastTickMs = 0L;
    private static long winStart = 0L;
    private static long winPeak = 0L;
    private static long winSum = 0L;

    // 【CR86a · 2026-10-24】给「一局一行」的 SessionDigest 提供的**只读**出口。
    //   为什么不让外部改：这两个是**指标**不是开关；只许读。
    /** 最近统计窗口的 tick 间隔峰值（ms）。 */
    public static long peakMs() {
        return winPeak;
    }

    /** 本局累计卡顿次数（tick 间隔 > 500ms 的次数）。 */
    public static long spikeCount() {
        return SPIKES.get();
    }

    /** 【CR87b】最近统计窗口的 tick 平均间隔（ms）——和 peakMs 一起进"本局体检"。 */
    public static long avgMs() {
        return winN > 0 ? (winSum / winN) : 0L;
    }

    /** 【CR87b】最近统计窗口的样本数（0 = 还没跑满一个窗口）。 */
    public static int sampleCount() {
        return winN;
    }
    private static int winN = 0;
    private static long lastFps = -1L;
    private static long lastForensicMs = 0L;
    // ================= 【修626-CS11 · 2026-10-12】低帧自动抓栈 =================
    /** 为什么要有：0–2 FPS 时客户端 tick 仍每 ~0.5s 一次 ⇒ 修624 的"停摆 ≥10s"永不触发
     *  ⇒ 卡成幻灯片时反而抓不到栈。这里按**帧率**触发：FPS<5 持续 15s（且已在世界里）就抓一次。 */
    private static final long LOWFPS = 5L;
    private static final long LOWFPS_HOLD_MS = 15_000L;
    private static final long LOWFPS_GAP_MS = 90_000L;
    private static long lowSince = 0L;
    private static long lastLowDump = 0L;
    public static final AtomicLong LOWDUMPS = new AtomicLong();

    private LagLedger() {
    }

    /** 服务端 tick 调用（每 tick 一次，零分配）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.lagLedger) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (winStart == 0L) {
                winStart = now;
            }
            if (lastTickMs != 0L) {
                long gap = now - lastTickMs;
                if (gap > 0L) {
                    // 【2026-10-21】硬预算：tick 卡顿 >2s 立即进入 15s 降载，先保 tick
                    com.terminalbane.core.LoadShed.noteTickLag(gap);
                    winN++;
                    winSum += gap;
                    if (gap > winPeak) {
                        winPeak = gap;
                    }
                    if (gap > SPIKE_MS) {
                        SPIKES.incrementAndGet();
                        if (gap >= FORENSIC_MS) {
                            HARD.incrementAndGet();
                            forensic(gap, now);
                        }
                    }
                }
            }
            lastTickMs = now;
            if (now - winStart >= 5000L) {
                flush();
                winStart = now;
                winPeak = 0L;
                winSum = 0L;
                winN = 0;
            }
            // 现场也顺带每 5s 刷新一次客户端 FPS（只在 flush 时读，见 flush）
        } catch (Throwable ignored) {
        }
    }

    /** 【修615】相位门：让几个周期巡检**错峰**跑，避免同一拍叠成尖峰（period 内只放行一次）。 */
    public static boolean due(long periodMs, long offsetMs) {
        try {
            if (periodMs <= 0L) {
                return true;
            }
            long t = TrustedClock.monoMillis() + offsetMs;
            return (t % periodMs) < 200L; // 服务端 20 tick/s ⇒ 200ms 窗口内必命中一次
        } catch (Throwable t2) {
            return true;
        }
    }

    /** 每 5 秒落一行台账。 */
    private static void flush() {
        // 【修1291】★先把采样器拉起来★：它原来在下面 appendLine 之后才 start()，
        //   而这整段被一个大 try 包着——任何一个取数（readFps/heapPercent/HitchLedger）抛异常，
        //   start() 就永远走不到。实机 12-17 局：flush 从 11-21 起就没写成功过 ⇒ 帧热点"轮=0｜采样=0"。
        try {
            FrameHotspot.start();
        } catch (Throwable ignored) {
            /* 允许：启动失败下一轮再试 */
        }
        try {
            ROUNDS.incrementAndGet();
            long avg = winN > 0 ? (winSum / winN) : 0L;
            long fps = -1L;
            long heapPct = -1L;
            try {
                fps = readFps();
            } catch (Throwable ignored) {
                /* 允许：读不到 fps 照常写台账 */
            }
            try {
                heapPct = heapPercent();
            } catch (Throwable ignored) {
                /* 允许：读不到堆照常写台账 */
            }
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(TrustedClock.monoMillis()).append("] tick 峰=").append(winPeak)
                    .append("ms 均=").append(avg).append("ms 样本=").append(winN)
                    .append(" ｜ 帧率=").append(fps < 0 ? "?" : fps)
                    .append(" ｜ 堆=").append(heapPct).append('%')
                    .append(" ｜ 卡顿累计=").append(SPIKES.get()).append("(真卡").append(HARD.get()).append(")");
            if (winPeak > SPIKE_MS) {
                sb.append(" ｜ 最近巡检TOP5=").append(trim(Qos.line(), 200));
            }
            com.terminalbane.core.HitchLedger.begin("台账写盘");
            appendLine(sb.toString());
            com.terminalbane.core.HitchLedger.end("台账写盘");
            FrameHotspot.start();   // 【修626-CS15】幂等启动帧热点采样器
            PressGuard.observe(heapPct);   // 【修626-CS25】堆高 ⇒ 进入内存自保档（暂停我方纯观测）
            lowFpsWatch(fps, heapPct);
        } catch (Throwable ignored) {
        }
    }

    /** 【修626-CS11】低帧看门狗：帧率持续 <5 ⇒ 抓一次全线程栈（含 Render thread 顶部帧），每 90s 最多一次。 */
    private static void lowFpsWatch(long fps, long heapPct) {
        try {
            if (ClientReflect.level() == null || fps < 0) {
                lowSince = 0L;      // 不在世界里（加载/建世界）不算
                return;
            }
            long now = TrustedClock.monoMillis();
            if (fps >= LOWFPS) {
                lowSince = 0L;
                return;
            }
            if (lowSince == 0L) {
                lowSince = now;
                return;
            }
            long held = now - lowSince;
            if (held < LOWFPS_HOLD_MS || now - lastLowDump < LOWFPS_GAP_MS) {
                return;
            }
            lastLowDump = now;
            // 【修626-CS12b】★不再 Thread.getAllStackTraces()★：它会暂停所有线程（71 线程时实测造成 ~770ms 尖峰，
            //   等于"诊断自己制造卡顿"）。改成投递到**客户端线程**上抓它自己的栈——零全局停顿、数据更准。
            final long f0 = fps;
            final long h0 = held;
            final long hp0 = heapPct;
            ClientReflect.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        String p2 = dumpLowFpsSelf(f0, h0, hp0);
                        LOWDUMPS.incrementAndGet();
                        com.terminalbane.TerminalBaneMod.LOGGER.warn(
                                "[修626-CS11 低帧抓栈] 帧率={} 已持续 {}s ⇒ 快照 {}｜客户端线程顶部帧：{}",
                                f0, h0 / 1000L, p2, lastTopFrame);
                    } catch (Throwable ignored) {
                        /* 允许：抓栈失败不影响游戏 */
                    }
                }
            });
        } catch (Throwable ignored) {
            /* 允许：抓栈失败绝不能影响游戏（本类只做观测） */
        }
    }

    /** 取 Render thread 的顶部业务帧（跳过 java.base 的框架）。 */
    private static String topFrameOfRenderThread() {
        try {
            for (java.util.Map.Entry<Thread, StackTraceElement[]> e : ThreadStackSampler.capture(96, 24).entrySet()) {
                if (!"Render thread".equals(e.getKey().getName())) {
                    continue;
                }
                for (StackTraceElement f : e.getValue()) {
                    String c = f.getClassName();
                    if (c.startsWith("net.minecraft") || c.startsWith("com.terminalbane")
                            || c.startsWith("net.minecraftforge") || c.contains("cacio")
                            || c.startsWith("org.lwjgl")) {
                        return c + "#" + f.getMethodName() + ":" + f.getLineNumber();
                    }
                }
                return "（无业务帧：见快照）";
            }
        } catch (Throwable ignored) {
            /* 允许：取顶部帧只是给日志加一行提示，取不到就打"取不到" */
        }
        return "（取不到）";
    }

    /** 客户端线程顶部帧（自抓时填，供日志一行）。 */
    private static volatile String lastTopFrame = "-";

    /** 【修626-CS12b】在**客户端线程自身**上抓栈写文件（零全局停顿）。 */
    private static String dumpLowFpsSelf(long fps, long heldMs, long heapPct) {
        String path = "/storage/emulated/0/FCL/terminalbane-lowfps-dump-"
                + System.currentTimeMillis() + ".txt";
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("===== 【修626-CS11 低帧快照·客户端线程自抓】").append(new java.util.Date())
                    .append("｜帧率=").append(fps).append(" 持续=").append(heldMs / 1000L).append("s")
                    .append("｜堆=").append(heapPct).append("%｜我方巡检TOP5=").append(Qos.line()).append("\n");
            StackTraceElement[] st = new Throwable().getStackTrace();
            String top = "-";
            for (StackTraceElement f : st) {
                String c = f.getClassName();
                if (c.startsWith("net.minecraft") || c.startsWith("com.terminalbane")
                        || c.startsWith("org.lwjgl") || c.contains("cacio") || c.startsWith("net.minecraftforge")) {
                    top = c + "#" + f.getMethodName() + ":" + f.getLineNumber();
                    break;
                }
            }
            lastTopFrame = top;
            sb.append("线程=").append(Thread.currentThread().getName()).append("｜顶部业务帧=").append(top).append('\n');
            // 【修626-CS15】附上采样器的**分布**（单点栈常采到"测量动作"自己，分布才是答案）
            sb.append("== 帧热点分布（本窗口累计，采样器 FrameHotspot）==\n")
                    .append(FrameHotspot.top(12)).append("\n\n");
            appendStack(sb, st, 60);
            // 顺带记一条线程清单（只读 state/name，不做全局抓栈）
            try {
                // ★用 Thread.enumerate（廉价，不抓栈、不停世界）；此前这里误用了 getAllStackTraces().keySet()
                Thread[] arr = new Thread[256];
                int n = Thread.enumerate(arr);
                sb.append("\n（可见线程数=").append(n).append("；只列名字/状态，不抓它们的栈）\n");
                for (int i = 0; i < n && i < 40; i++) {
                    Thread t = arr[i];
                    if (t == null) {
                        continue;
                    }
                    sb.append("  ").append(t.getName()).append(" state=").append(t.getState()).append('\n');
                }
            } catch (Throwable ignored) {
                /* 允许：线程清单只是附加信息 */
            }
            String out = sb.toString();
            if (out.length() > 200_000) {
                out = out.substring(0, 200_000) + "\n…（截断）\n";
            }
            try (FileWriter w = new FileWriter(path, false)) {
                w.write(out);
                w.flush();
            }
            return path;
        } catch (Throwable t) {
            return "(写失败:" + t.getClass().getSimpleName() + ")";
        }
    }

    private static void appendStack(StringBuilder sb, StackTraceElement[] st, int max) {
        int n = 0;
        for (StackTraceElement f : st) {
            if (n++ >= max) {
                sb.append("    …\n");
                break;
            }
            sb.append("    at ").append(f.getClassName()).append('.').append(f.getMethodName())
                    .append('(').append(f.getFileName()).append(':').append(f.getLineNumber()).append(")\n");
        }
    }

    /** 真卡（≥1s）现场：附我方巡检 TOP5 与线程摘要（30 秒最多一份）。 */
    static void forensic(long gap, long now) {
        try {
            if (now - lastForensicMs < FORENSIC_GAP_MS) {
                return;
            }
            lastForensicMs = now;
            StringBuilder sb = new StringBuilder();
            sb.append("!! [卡顿现场] 间隔=").append(gap).append("ms")
                    .append(" ｜ 帧率=").append(readFps())
                    .append(" ｜ 堆=").append(heapPercent()).append('%')
                    .append(" ｜ 线程数=").append(Thread.activeCount());
            // 【perf653】不再 Thread.getAllStackTraces()（全线程逐个 getStackTrace，本仓库实测
            //   71 线程时约 770ms 的全局安全点风暴——诊断自己把卡顿放大）。只抓原判据要的
            //   Server/Render/terminalbane/tb-* 中最多 5 个线程，栈顶信息与原来同源。
            for (ThreadStackSampler.Sample smp : ThreadStackSampler.sample(
                    5, "Server", "Render", "terminalbane", "tb-")) {
                sb.append("\n    · ").append(smp.threadName).append(" :: ").append(smp.topFrame);
            }
            sb.append("\n    我方巡检TOP5=").append(trim(Qos.line(), 240));
            appendLine(sb.toString());
        } catch (Throwable ignored) {
        }
    }

    /** 【perf653】FPS 字段缓存：原来每次 flush/forensic 都 Class.forName + getDeclaredField。 */
    private static volatile java.lang.reflect.Field FPS_FIELD;
    private static volatile boolean fpsFieldTried;

    /** 反射读客户端 FPS（mojmap `fps` / SRG `f_91021_`；拿不到返回 -1）。 */
    private static long readFps() {
        try {
            Object mc = ClientReflect.mc();
            if (mc == null) {
                return -1L;
            }
            java.lang.reflect.Field f = FPS_FIELD;
            if (f == null && !fpsFieldTried) {
                Class<?> mcClass;
                try {
                    mcClass = Class.forName("net.minecraft.client.Minecraft", false,
                            LagLedger.class.getClassLoader());
                } catch (Throwable notClient) {
                    return lastFps; // 专用服/类还没加载：下次再试，别把 -1 永久钉死
                }
                fpsFieldTried = true; // 类已在了：字段名两种都试过，找不到就不再反复反射
                for (String n : new String[]{"fps", "f_91021_"}) {
                    try {
                        java.lang.reflect.Field cand = mcClass.getDeclaredField(n);
                        cand.setAccessible(true);
                        FPS_FIELD = cand;
                        f = cand;
                        break;
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (f != null) {
                Object v = f.get(mc);
                if (v instanceof Integer) {
                    return lastFps = ((Integer) v).longValue();
                }
            }
        } catch (Throwable ignored) {
        }
        return lastFps;
    }

    /** 堆占用百分比（拿不到给 -1）。 */
    private static long heapPercent() {
        try {
            Runtime r = Runtime.getRuntime();
            long max = r.maxMemory();
            if (max <= 0L) {
                return -1L;
            }
            return (r.totalMemory() - r.freeMemory()) * 100L / max;
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 追加一行（超 400 行时保留后半，防无限增长）。 */
    private static void appendLine(String line) {
        // 【修626-CS32】★不再在游戏线程上写文件★：CS29 的卡顿溯源实测本路径在服务端 tick 里
        //   耗时 10–646ms（热点：GuardTicker#tick ← FileOutputStream#open0）。现只入队，
        //   落盘与压缩交给 tb-filewriter-Worker 后台守护线程。
        try {
            com.terminalbane.core.AsyncFileWriter.append(PATH, line);
        } catch (Throwable ignored) {
            /* 允许：入队失败就放弃这一行（绝不影响 tick） */
        }
    }

    private static String trim(String s, int n) {
        try {
            if (s == null) {
                return "";
            }
            return s.length() <= n ? s : s.substring(0, n) + "…";
        } catch (Throwable t) {
            return "";
        }
    }

    // ==================================================================================
    // 【车45EZ · 修616】客户端帧率归因（专治“帧率低但找不到是谁”）
    // ----------------------------------------------------------------------------------
    // 现场（2026-10-03 那局台账）：tick 均≈50ms（服务端正常）、我方巡检 TOP5 几乎全 0，
    // 但**帧率 1~30** ⇒ 难受的是客户端渲染侧。本方法每 5s 采一次帧率与客户端实体数，
    // 连续 3 次帧率<20 ⇒ 写一行「!! [帧率现场]」（60s 节流），带上实体数/手持物/GUI/我方渲染钩子计数，
    // 下次“卡”就能直接分辨是**内容量**还是**我们自己的渲染钩子**。
    // ==================================================================================

    private static long lastClientSample = 0L;
    private static long lastFpsDump = 0L;
    private static final AtomicLong LOW_FPS = new AtomicLong();

    /** 客户端 tick 调用（内部 5s 节流）。 */
    public static void clientSample() {
        try {
            if (!BaneConfig.lagLedger) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastClientSample < 5000L) {
                return;
            }
            lastClientSample = now;
            long fps = readFps();
            int entities = ClientReflect.clientEntityCount();
            String held = ClientReflect.heldItemName();
            String gui = ClientReflect.screenName();
            boolean low = fps >= 0L && fps < 20L;
            if (low) {
                LOW_FPS.incrementAndGet();
            } else {
                LOW_FPS.set(0L);
            }
            if (low && LOW_FPS.get() >= 3L && now - lastFpsDump > 60_000L) {
                lastFpsDump = now;
                appendLine("!! [帧率现场] 帧率=" + fps + " 客户端实体=" + entities
                        + " 堆=" + heapPercent() + "% 手持=" + held + " GUI=" + gui
                        + " ｜ 我方渲染闸拦=" + com.terminalbane.core.HookBridge.renderBlockedCount()
                        + " ｜ 巡检TOP5=" + trim(Qos.line(), 200));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "卡顿=峰" + winPeak + "ms/侦" + SPIKES.get() + "/真" + HARD.get() + "/帧" + lastFps;
    }
}
