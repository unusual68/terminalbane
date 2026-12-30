package com.terminalbane.agent;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 【修1101 · 审查 P1-5】**按线程取样**，替代 {@code Thread.getAllStackTraces()}。
 *
 * <p><b>为什么要它</b>：{@code getAllStackTraces()} 会对**所有**线程逐个抓栈，
 * 在 60~70 线程的实机上是一次全局安全点风暴（本仓库实测 ~770ms 尖峰），
 * 而我们的取证线程本身就在"怀疑世界卡住"时运行 —— 诊断自己把卡顿放大一倍，
 * 还会被自家 StallRescue 误判成"世界停摆"。
 *
 * <p><b>做法</b>：{@code Thread.enumerate} 只读线程表（廉价），最多取
 * {@code maxThreads} 个线程，再逐个用 {@link ThreadMXBean#getThreadInfo(long, int)}
 * 抓 {@code depth} 帧（ART/HotSpot 都支持）。仍然返回与原 API 相同的
 * {@code Map<Thread, StackTraceElement[]>}，调用方零改动。
 *
 * <p>取不到（MXBean 不可用/线程已死）时退回 {@code t.getStackTrace()} 并截断，
 * 保证"取证不出空"。
 */
final class StackSample {

    private StackSample() {
    }

    /**
     * @param maxThreads 最多取多少个线程（≤0 时按 64）
     * @param depth      每个线程最多保留多少帧（≤0 时按 12）
     */
    static Map<Thread, StackTraceElement[]> top(int maxThreads, int depth) {
        Map<Thread, StackTraceElement[]> out = new LinkedHashMap<Thread, StackTraceElement[]>();
        int max = maxThreads > 0 ? maxThreads : 64;
        int dep = depth > 0 ? depth : 12;
        ThreadMXBean mx = null;
        try {
            mx = ManagementFactory.getThreadMXBean();
        } catch (Throwable ignored) {
            AgentLog.count("silent:stackSample");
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
            for (int i = 0; i < n && out.size() < max; i++) {
                Thread t = arr[i];
                if (t == null) {
                    continue;
                }
                StackTraceElement[] st = null;
                if (mx != null) {
                    try {
                        ThreadInfo info = mx.getThreadInfo(t.getId(), dep);
                        if (info != null) {
                            st = info.getStackTrace();
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:stackSample");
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
                        AgentLog.count("silent:stackSample");
                    }
                }
                out.put(t, st == null ? new StackTraceElement[0] : st);
            }
        } catch (Throwable t) {
            AgentLog.count("silent:stackSample");
        }
        return out;
    }
}
