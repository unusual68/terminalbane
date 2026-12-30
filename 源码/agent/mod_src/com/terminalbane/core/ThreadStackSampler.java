package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【perf653】定点线程栈采样器：只抓「点名前缀」的少数线程，替代
 * {@code Thread.getAllStackTraces()} 的全线程快照。
 *
 * <p><b>为什么需要</b>：{@code Thread.getAllStackTraces()} 会对**所有**线程逐个
 * {@code getStackTrace()}；在 60~70 线程的实机上，每次都是一次全局安全点风暴
 * （本仓库 2026-10 的 CS12b 实测约 770ms）。LagLedger 的 ≥1s 卡顿现场本来就在
 * 卡顿中，再用它抓全线程栈 = 诊断自己把卡顿放大一倍。
 *
 * <p><b>语义</b>：LagLedger 只需要「Server thread / Render thread / 我方 worker 的栈顶」
 * 来回答“卡在哪”。这里按原 {@code forensic()} 完全相同的名称前缀筛选，最多取
 * {@code max} 个；顺序不保证（原实现遍历 HashMap 也不保证）。不改变任何判定。
 *
 * <p><b>成本</b>：{@code Thread.enumerate} 只读线程表；随后仅对命中的 ≤max 个线程
 * 调 {@code getStackTrace()}。改前 O(全部线程)，改后 O(max)。
 */
public final class ThreadStackSampler {

    /** 最近一次采样实际抓了几个线程的栈（自证/测试用）。 */
    private static final AtomicLong LAST_CAPTURED = new AtomicLong();
    /** 采样轮数（自证）。 */
    private static final AtomicLong ROUNDS = new AtomicLong();

    private ThreadStackSampler() {
    }

    /** 一条采样结果：线程名 + 栈顶帧。 */
    public static final class Sample {
        public final String threadName;
        public final String topFrame;

        Sample(String threadName, String topFrame) {
            this.threadName = threadName;
            this.topFrame = topFrame;
        }
    }

    /**
     * 采样名称匹配任一前缀的线程，最多 {@code max} 条。
     *
     * @param max      最多抓几个线程的栈（≤0 返回空）
     * @param prefixes 线程名前缀；null/空元素忽略
     */
    public static List<Sample> sample(int max, String... prefixes) {
        List<Sample> out = new ArrayList<Sample>();
        if (max <= 0 || prefixes == null || prefixes.length == 0) {
            LAST_CAPTURED.set(0L);
            return out;
        }
        ROUNDS.incrementAndGet();
        try {
            Thread[] arr = new Thread[Math.max(16, Thread.activeCount() + 16)];
            int n;
            // Thread.enumerate 在数组不够时会静默截断；返回数 == 长度就扩容重来。
            while ((n = Thread.enumerate(arr)) == arr.length) {
                arr = new Thread[arr.length * 2];
            }
            int captured = 0;
            for (int i = 0; i < n && captured < max; i++) {
                Thread t = arr[i];
                if (t == null || t.getName() == null) {
                    continue;
                }
                if (!matches(t.getName(), prefixes)) {
                    continue;
                }
                try {
                    StackTraceElement[] st = t.getStackTrace();
                    if (st == null || st.length == 0) {
                        continue;
                    }
                    out.add(new Sample(t.getName(), String.valueOf(st[0])));
                    captured++;
                } catch (Throwable ignored) {
                    /* 允许：单个线程抓不到就跳过，不能连累整次取证 */
                }
            }
            LAST_CAPTURED.set(captured);
        } catch (Throwable ignored) {
            LAST_CAPTURED.set(0L);
        }
        return out;
    }

    private static boolean matches(String name, String[] prefixes) {
        for (String p : prefixes) {
            if (p != null && !p.isEmpty() && name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** 最近一次采样实际抓取的线程数（≤ max；测试/自证用）。 */
    public static long lastCaptured() {
        return LAST_CAPTURED.get();
    }

    /** 累计采样轮数。 */
    public static long rounds() {
        return ROUNDS.get();
    }

    /**
     * 【修1101 · 审查 P1-5】按线程取样，返回与原 {@code Thread.getAllStackTraces()}
     * **同形状**的 Map（调用方零改动），但只抓前 {@code maxThreads} 个线程、每个 {@code depth} 帧。
     *
     * <p>用 {@link java.lang.management.ThreadMXBean#getThreadInfo(long, int)}（逐线程，
     * 不是全局 dump）；MXBean 不可用时退回 {@code t.getStackTrace()} 截断。
     */
    public static java.util.Map<Thread, StackTraceElement[]> capture(int maxThreads, int depth) {
        java.util.Map<Thread, StackTraceElement[]> out =
                new java.util.LinkedHashMap<Thread, StackTraceElement[]>();
        int max = maxThreads > 0 ? maxThreads : 96;
        int dep = depth > 0 ? depth : 24;
        java.lang.management.ThreadMXBean mx = null;
        try {
            mx = java.lang.management.ManagementFactory.getThreadMXBean();
        } catch (Throwable ignored) {
            SilentWatch.count("ThreadStackSampler.mx");
        }
        try {
            Thread[] arr = new Thread[Math.max(32, Thread.activeCount() + 16)];
            int n;
            while ((n = Thread.enumerate(arr)) == arr.length) {
                if (arr.length >= 1024) {
                    break;
                }
                arr = new Thread[arr.length * 2];
            }
            int captured = 0;
            for (int i = 0; i < n && out.size() < max; i++) {
                Thread t = arr[i];
                if (t == null) {
                    continue;
                }
                StackTraceElement[] st = null;
                if (mx != null) {
                    try {
                        java.lang.management.ThreadInfo info = mx.getThreadInfo(t.getId(), dep);
                        if (info != null) {
                            st = info.getStackTrace();
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("ThreadStackSampler.info");
                    }
                }
                if (st == null) {
                    try {
                        StackTraceElement[] raw = t.getStackTrace();
                        if (raw != null) {
                            if (raw.length <= dep) {
                                st = raw;
                            } else {
                                st = new StackTraceElement[dep];
                                System.arraycopy(raw, 0, st, 0, dep);
                            }
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("ThreadStackSampler.raw");
                    }
                }
                out.put(t, st == null ? new StackTraceElement[0] : st);
                captured++;
            }
            LAST_CAPTURED.set(captured);
        } catch (Throwable ignored) {
            LAST_CAPTURED.set(0L);
        }
        return out;
    }
}
