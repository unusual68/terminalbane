package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修654 · 2026-10-30】服务端 tick 的**分项耗时自证**。
 *
 * <h3>为什么需要</h3>
 * 本局（02:08–02:18，agent 67ef93d9 / mod f6774dcd）实测：tick 均值中位 50ms、p90 74ms，
 * 38% 的 5s 采样均值 >55ms —— 已经顶在 20TPS 的上限。但现有 QoS 只统计 5 个"自证类"，
 * 日志里看不出这 50ms 到底花在 BaneBytecodeGuard / BusGuard / GuardTicker / FieldRollback …
 * 哪一段上。没有分项数字就只能靠猜，而本项目的历史证明"靠猜"会改错地方。
 *
 * <h3>成本</h3>
 * 每段两次 {@code System.nanoTime()}（约 25ns）+ 一次 map 查表，40 段/tick ≈ 2–3µs/tick，
 * 相对 50ms 可以忽略。累计表按标签固定（约 40 个），不会无限增长。
 *
 * <h3>输出</h3>
 * 每 60 秒一行：{@code [修654 分项耗时] GuardTicker=812ms(峰41)/60s | …}。
 * <b>总耗时按 60s 窗口折算成 ms</b>，便于直接对比"这一分钟有多少毫秒花在它身上"。
 */
public final class Prof {

    private static final int WINDOW_MS = 60_000;
    /**
     * 每行输出多少项。
     *
     * <p>【修1120】6 → 16。12-12 局实证：单段最慢 920ms，但 TOP6 加起来只有约 450ms，
     * 剩下的时间**没有名字** ⇒ 看日志只能知道"慢"，永远查不出"谁慢"。
     * 标签表本身是固定约 40 个键，多打 10 行不增加统计开销，只在每分钟那一行多几百字节。
     */
    private static final int TOP = 20;

    /** 标签 → [累计ns, 次数, 峰值ns]。 */
    private static final Map<String, long[]> ACC = new ConcurrentHashMap<String, long[]>();
    private static final AtomicLong WINDOW_START = new AtomicLong(System.nanoTime());
    private static final AtomicLong LAST_EMIT = new AtomicLong(System.nanoTime());
    private static volatile String lastLine = "-";

    private Prof() {
    }

    /** 开始一段计时；配合 {@link #end(String, long)}。 */
    public static long begin() {
        return System.nanoTime();
    }

    /** 结束一段计时并累计；label 为 null/空则忽略。 */
    /** 【修899 · 车A/C4】单子系统超预算（默认 300ms）的累计次数。 */
    public static final long BUDGET_NS = 300L * 1_000_000L;
    private static final java.util.concurrent.atomic.AtomicLong BREACH =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String lastBreach = "-";

    /** 超预算次数（进自检行；配 tools/perf-budget-audit.py 做门禁）。 */
    public static long breaches() {
        return BREACH.get();
    }

    public static String breachLine() {
        return "超预算=" + BREACH.get() + "（" + lastBreach + "）";
    }

    public static void end(String label, long t0) {
        if (label == null || label.isEmpty() || t0 <= 0L) {
            return;
        }
        try {
            long ns = System.nanoTime() - t0;
            if (ns > BUDGET_NS) {
                BREACH.incrementAndGet();
                lastBreach = label + "=" + (ns / 1_000_000L) + "ms";
            }
            if (ns < 0L) {
                return;
            }
            long[] a = ACC.get(label);
            if (a == null) {
                a = new long[3];
                long[] prev = ACC.putIfAbsent(label, a);
                if (prev != null) {
                    a = prev;
                }
            }
            synchronized (a) {
                a[0] += ns;
                a[1]++;
                if (ns > a[2]) {
                    a[2] = ns;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：计时失败绝不能影响主链 */
        }
    }

    /**
     * 每 60 秒输出一次并清零；返回本次是否输出（调用方可据此决定是否写日志）。
     * <p>不在这里直接写日志：调用方在服务端线程上，能带上自己的上下文。
     */
    public static boolean dueAndReset() {
        try {
            long now = System.nanoTime();
            if (now - LAST_EMIT.get() < WINDOW_MS * 1_000_000L) {
                return false;
            }
            if (!LAST_EMIT.compareAndSet(LAST_EMIT.get(), now)) {
                return false;
            }
            lastLine = buildLine();
            for (long[] a : ACC.values()) {
                synchronized (a) {
                    a[0] = 0L;
                    a[1] = 0L;
                    a[2] = 0L;
                }
            }
            WINDOW_START.set(now);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 最近一次输出的一行（自检/界面可读）。 */
    public static String line() {
        return lastLine;
    }

    private static String buildLine() {
        java.util.List<Map.Entry<String, long[]>> list =
                new java.util.ArrayList<Map.Entry<String, long[]>>(ACC.entrySet());
        list.sort((x, y) -> Long.compare(totalOf(y.getValue()), totalOf(x.getValue())));
        // 【修899 · 车A/C4】把"超预算"计数直接打进这一行 ⇒ tools/perf-budget-audit.py 能当门禁用
        StringBuilder sb = new StringBuilder("[修654 分项耗时] 本分钟｜超预算")
                .append(BREACH.get()).append("次（阈值").append(BUDGET_NS / 1_000_000L).append("ms）");
        int n = 0;
        long all = 0L;
        for (Map.Entry<String, long[]> e : list) {
            all += totalOf(e.getValue());
        }
        sb.append("合计=").append(all / 1_000_000L).append("ms");
        for (Map.Entry<String, long[]> e : list) {
            if (n++ >= TOP) {
                break;
            }
            long[] v = e.getValue();
            sb.append("｜").append(e.getKey()).append('=')
                    .append(totalOf(v) / 1_000_000L).append("ms(峰")
                    .append(peakOf(v) / 1_000_000L).append("ms/")
                    .append(countOf(v)).append("次)");
        }
        if (list.isEmpty()) {
            sb.append("（无样本）");
        }
        return sb.toString();
    }

    private static long totalOf(long[] a) {
        synchronized (a) {
            return a[0];
        }
    }

    private static long countOf(long[] a) {
        synchronized (a) {
            return a[1];
        }
    }

    private static long peakOf(long[] a) {
        synchronized (a) {
            return a[2];
        }
    }

    /** 测试用：某标签累计次数。 */
    static long countFor(String label) {
        long[] a = label == null ? null : ACC.get(label);
        return a == null ? 0L : countOf(a);
    }

    /** 测试用：某标签累计纳秒。 */
    static long totalNsFor(String label) {
        long[] a = label == null ? null : ACC.get(label);
        return a == null ? 0L : totalOf(a);
    }

    /** 测试用：清空累计。 */
    public static void reset() {
        ACC.clear();
        LAST_EMIT.set(0L);
        WINDOW_START.set(System.nanoTime());
        lastLine = "-";
    }
}
