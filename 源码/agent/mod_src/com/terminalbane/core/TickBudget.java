package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修820】全局 tick 预算（欠了很久的那笔债）。
 *
 * <p>问题：`GuardLimits` 只有**单次**上限（单 tick 位移超 16 就不动），没有**累计**预算。
 * 对手用位移/实体洪水把我们拖到每 tick 都要跑一遍修正，CPU 被吃光，tick 就停了
 * （修735 那次实测 122 秒），玩家直接掉线。
 *
 * <p>做法：以 1 秒为窗口，把所有守护的耗时累加起来（埋点在 {@link GuardProfiler#record}，
 * **一处覆盖全部**），超过 {@link #MAX_NS_PER_SEC}（默认 500ms，即半秒 CPU）就判"超预算"。
 * 超预算时由 `GuardTicker` **降频最肥的巡检**（不是关闭，是不再每秒跑），并记一条告警。
 *
 * <p>为什么不自动关能力：降频可逆、关闭不可逆。预算的目的是"别把自己拖死"，不是"自断手脚"。
 */
public final class TickBudget {

    private static final long WINDOW_NS = 1_000_000_000L;
    /** 每秒允许的守护总耗时（纳秒）。500ms = 半个核心。 */
    public static final long MAX_NS_PER_SEC = 500_000_000L;

    private static final AtomicLong WINDOW_NS_TOTAL = new AtomicLong();
    private static volatile long windowStartNs = System.nanoTime();
    private static volatile boolean overBudget;
    private static volatile long lastWarnMs;
    public static final AtomicLong OVER_ROUNDS = new AtomicLong();
    public static final AtomicLong LAST_SETTLE_NS = new AtomicLong();

    private TickBudget() {
    }

    /** 累加一次守护耗时（由 GuardProfiler 调，全覆盖）。 */
    public static void add(long ns) {
        if (ns > 0) {
            WINDOW_NS_TOTAL.addAndGet(ns);
        }
    }

    /**
     * 每秒结算一次。
     *
     * @return true = 刚好结算（调用方可据此决定降频）
     */
    public static boolean settle() {
        try {
            long now = System.nanoTime();
            if (now - windowStartNs < WINDOW_NS) {
                return false;
            }
            long used = WINDOW_NS_TOTAL.getAndSet(0L);
            windowStartNs = now;
            LAST_SETTLE_NS.set(used);
            boolean over = used > MAX_NS_PER_SEC;
            overBudget = over;
            if (over) {
                OVER_ROUNDS.incrementAndGet();
                long nowMs = TrustedClock.monoMillis();
                if (nowMs - lastWarnMs > 10000L) {
                    lastWarnMs = nowMs;
                    String detail = "守护每秒耗时 " + (used / 1_000_000L) + "ms 超预算（上限 "
                            + (MAX_NS_PER_SEC / 1_000_000L) + "ms）⇒ 最肥巡检已降频";
                    ActionLedger.record("修820 超预算", detail);
                    GuardEvents.reportThrottled("budget", "【修820】" + detail);
                }
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("TickBudget.settle", t);
            return false;
        }
    }

    /** 当前是否超预算（GuardTicker 据此降频）。 */
    public static boolean over() {
        return overBudget;
    }

    public static String line() {
        return (overBudget ? "超预算" : "正常")
                + " ｜ 上秒 " + (LAST_SETTLE_NS.get() / 1_000_000L) + "ms"
                + " / 上限 " + (MAX_NS_PER_SEC / 1_000_000L) + "ms"
                + " ｜ 超 " + OVER_ROUNDS.get() + " 次";
    }
}
