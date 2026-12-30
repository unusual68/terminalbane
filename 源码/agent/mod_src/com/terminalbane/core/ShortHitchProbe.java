package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261226 · 学 某外部实现 的 ClientProbe】短卡顿（25–300ms）触发式渲染线程 burst 采样。
 *
 * <p>TB 已有 {@link FrameHotspot}（250ms 周期常采）、{@link HitchLedger}（≥300ms 才记）与
 * DeepStackProbe（30s 全线程）；25–300ms 的 GUI/帧尖峰既进不了 ledger，也容易跨过 250ms 周期采样。
 * 本类只在单帧 ≥25ms 时启动一次短时采样：4ms×200 次、仅渲染线程、8 层，按“第一条非 JDK/非采样器帧”
 * 聚合 TOP15，并附触发时的 18 层当前栈；平时只有一次 long 比较，不常驻采样。
 *
 * <p>只写诊断文件（{@link StateDir} 私有状态目录）+ 日志；失败/降速全吞掉，不影响帧。
 */
public final class ShortHitchProbe {

    private static final long MIN_MS = 25L;
    private static final long MAX_MS = 300L;
    private static final int SAMPLES = 200;
    private static final long SAMPLE_GAP_MS = 4L;
    private static final int DEPTH = 8;
    private static final int TOPN = 15;
    private static final long COOLDOWN_MS = 10_000L;
    private static final String FILE = "terminalbane-short-hitches.txt";

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final AtomicLong LAST_BURST_MS = new AtomicLong(0L);
    private static final AtomicLong HITS = new AtomicLong(0L);
    private static volatile long lastLogMs;

    private ShortHitchProbe() {
    }

    /** 在渲染线程上调用（HitchLedger 每帧都会调）；durMs <25 或 ≥300 时快速返回。 */
    public static void onFrame(long durMs) {
        try {
            if (durMs < MIN_MS || durMs >= MAX_MS) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - LAST_BURST_MS.get() < COOLDOWN_MS) {
                return;
            }
            if (!RUNNING.compareAndSet(false, true)) {
                return;
            }
            LAST_BURST_MS.set(now);
            HITS.incrementAndGet();
            final long renderTid = Thread.currentThread().getId();
            final String triggerStack = captureStack(18);
            final long triggerMs = durMs;
            Thread t = new Thread(() -> burst(renderTid, triggerMs, triggerStack), "tb-short-hitch-burst");
            t.setDaemon(true);
            try {
                t.setPriority(Thread.MIN_PRIORITY);
            } catch (Throwable ignored) {
                SilentWatch.count("ShortHitchProbe", ignored);
                /* 允许：设不了优先级也照常 */
            }
            t.start();
        } catch (Throwable ignored) {
                SilentWatch.count("ShortHitchProbe", ignored);
            RUNNING.set(false);
        }
    }

    private static void burst(long renderTid, long triggerMs, String triggerStack) {
        Map<String, Integer> hits = new ConcurrentHashMap<String, Integer>();
        int samples = 0;
        try {
            ThreadMXBean mx = ManagementFactory.getThreadMXBean();
            for (int i = 0; i < SAMPLES; i++) {
                try {
                    ThreadInfo ti = mx.getThreadInfo(renderTid, DEPTH);
                    if (ti != null && ti.getStackTrace().length > 0) {
                        samples++;
                        StackTraceElement[] st = ti.getStackTrace();
                        for (int k = 0; k < st.length; k++) {
                            StackTraceElement e = st[k];
                            String cn = e.getClassName();
                            if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                                    || cn.startsWith("com.terminalbane.core.ShortHitchProbe")) {
                                continue;
                            }
                            String key = cn + "." + e.getMethodName() + ":" + e.getLineNumber();
                            Integer old = hits.get(key);
                            hits.put(key, old == null ? 1 : old + 1);
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                SilentWatch.count("ShortHitchProbe", ignored);
                    /* 允许：单次采样失败继续 */
                }
                try {
                    Thread.sleep(SAMPLE_GAP_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } catch (Throwable ignored) {
                SilentWatch.count("ShortHitchProbe", ignored);
            /* 允许：采样失败不影响游戏 */
        } finally {
            RUNNING.set(false);
        }
        try {
            if (samples <= 0 || hits.isEmpty()) {
                return;
            }
            List<Map.Entry<String, Integer>> top = new ArrayList<Map.Entry<String, Integer>>(hits.entrySet());
            top.sort(new Comparator<Map.Entry<String, Integer>>() {
                @Override
                public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                    return Integer.compare(b.getValue(), a.getValue());
                }
            });
            StringBuilder sb = new StringBuilder(768);
            sb.append("[").append(TrustedClock.monoMillis()).append("] 短卡顿 触发帧=").append(triggerMs)
                    .append("ms ｜ 采样=").append(samples).append('/').append(SAMPLES)
                    .append(" ｜ 累计=").append(HITS.get()).append('\n');
            int n = 0;
            for (Map.Entry<String, Integer> e : top) {
                sb.append("      · ").append(e.getValue()).append('/').append(samples).append("  ")
                        .append(e.getKey()).append('\n');
                if (++n >= TOPN) {
                    break;
                }
            }
            if (triggerStack != null && triggerStack.length() > 0) {
                sb.append("   触发时当前栈（最多18层）：\n").append(triggerStack).append('\n');
            }
            String line = sb.toString();
            long now = TrustedClock.monoMillis();
            if (now - lastLogMs >= 10_000L) {
                lastLogMs = now;
                TerminalBaneMod.LOGGER.warn("[20261226 短卡顿] {}", line.replace('\n', ' '));
            }
            try {
                java.io.File f = StateDir.file(FILE);
                if (f != null) {
                    AsyncFileWriter.append(f.getAbsolutePath(), line);
                }
            } catch (Throwable ignored) {
                SilentWatch.count("ShortHitchProbe", ignored);
                /* 允许：文件写失败只影响取证 */
            }
        } catch (Throwable ignored) {
                SilentWatch.count("ShortHitchProbe", ignored);
            /* 允许 */
        }
    }

    private static String captureStack(int max) {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            StringBuilder sb = new StringBuilder(512);
            int n = 0;
            for (int i = 0; i < st.length && n < max; i++) {
                StackTraceElement e = st[i];
                String cn = e.getClassName();
                if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("com.terminalbane.core.ShortHitchProbe")) {
                    continue;
                }
                sb.append("      at ").append(cn).append('.').append(e.getMethodName())
                        .append(':').append(e.getLineNumber()).append('\n');
                n++;
            }
            return sb.toString();
        } catch (Throwable t) {
            SilentWatch.count("ShortHitchProbe", t);
            return "";
        }
    }

    public static long hits() {
        return HITS.get();
    }
}
