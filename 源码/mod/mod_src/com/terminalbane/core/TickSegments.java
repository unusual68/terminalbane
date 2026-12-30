package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1043】**分段预算 + 断点续做**（纯逻辑，可离线真值表）。
 *
 * <p>21:04 局 5 次硬停摆（2920/4084/2989/6027/2315ms）栈顶全是 {@code EntityPurge.onServerTick}：
 * 它把 ~40 个子系统串在**一个 tick** 里，任何一个慢了整 tick 就停摆。
 *
 * <p>本类给"可延后的重活"一条轮转队列：每 tick 由调用方给预算（EntityPurge 为 5ms），从**上次断点**继续跑；
 * 预算到期只把后续段标 STOP（本 tick 不执行），断点保留到下一 tick 继续（**不是每 tick 从头**）；
 * 全部段跑完一轮后光标归零。安全关键段不走本类（调用方每 tick 无条件执行）。
 *
 * <p>语义（gate 返回）：
 * <ul>
 *   <li>{@link #RUN}：执行本段；</li>
 *   <li>{@link #SKIP}：本 tick 已过/上次断点在后面 ⇒ 不执行（不算截断）；</li>
 *   <li>{@link #STOP}：预算到期 ⇒ 不执行；断点=本段，下一 tick 从这里续做。</li>
 * </ul>
 */
public final class TickSegments {

    public static final int RUN = 0;
    public static final int SKIP = 1;
    public static final int STOP = 2;

    private static volatile long deadline;
    private static volatile int cursor;
    /** 首次截断即锁定本轮。-1 表示仍可调度，cursor 始终指向下一次要做的段。 */
    private static volatile int lastTruncated = -1;
    /** 单段硬上限：超过 15ms 就熔断（原版 tick 上限 50ms，留余量给安全关键段）。 */
    private static final long SLOW_SEGMENT_NS = 15L * 1_000_000L;
    private static final AtomicLong SLOW_SEGMENTS = new AtomicLong();
    private static final AtomicLong TRUNCATIONS = new AtomicLong();
    private static final AtomicLong RUNS = new AtomicLong();

    private TickSegments() {
    }

    /** 开一个新 tick（预算 ≤8ms；cursor 保留 = 断点续做）。 */
    public static void begin(int budgetMs) {
        deadline = TimeBudget.deadline(budgetMs);
        lastTruncated = -1;
    }

    /**
     * 【修1216】段内耗时记账：gate() 只能在段**之间**查预算，段本身跑满 100ms 仍会放行；
     * 这里在段**结束后**核对实际耗时，超过 15ms 就把本 tick 剩余段全部截断，
     * 断点放到该段之后，下一 tick 从这里续做。
     */
    public static void noteSegmentCost(int seg, int count, long startedNs) {
        long cost = System.nanoTime() - startedNs;
        if (cost <= SLOW_SEGMENT_NS) {
            return;
        }
        // 本段已执行；下一轮从它的后继开始，而非重放慢段。
        cursor = (seg + 1) % Math.max(1, count);
        lastTruncated = seg;
        SLOW_SEGMENTS.incrementAndGet();
        TRUNCATIONS.incrementAndGet();
        GuardEvents.reportThrottled("slowSegment:" + seg,
                "[修1216 段内熔断] 第" + (seg + 1) + "段单独耗时 " + (cost / 1_000_000L)
                        + "ms（上限 15ms）⇒ 本 tick 后续可延后段全停，下 tick 从第"
                        + (cursor + 1) + "段续做（累计 " + SLOW_SEGMENTS.get() + " 次）");
    }

    /** 本 tick 的段门：RUN 才执行；STOP 表示"预算截断，本 tick 后面的段都别做"。 */
    public static int gate(int seg, int count) {
        try {
            if (count <= 0) {
                return SKIP;
            }
            if (lastTruncated >= 0) {
                // 调用方仍会经过后续的 gate；不能反复计数或把断点推到末段。
                return STOP;
            }
            int cur = cursor % count;
            if (seg < cur) {
                return SKIP;   // 上一 tick 已过（轮转断点之后）
            }
            if (TimeBudget.expired(deadline)) {
                lastTruncated = seg;
                cursor = seg % count;
                TRUNCATIONS.incrementAndGet();
                return STOP;
            }
            RUNS.incrementAndGet();
            cursor = (seg + 1) % count;
            return RUN;
        } catch (Throwable t) {
            SilentWatch.note("TickSegments.gate", t);
            return SKIP;
        }
    }

    /** 本 tick 是否被预算截断（修809 自证用）。 */
    public static boolean truncated() {
        return lastTruncated >= 0L;
    }

    /** 被截断的段号（-1=没截断）。 */
    public static int lastTruncatedSeg() {
        return lastTruncated;
    }

    /** 自证行："预算截断=第N段/下tick续做"。 */
    public static String line() {
        if (lastTruncated < 0L) {
            return "预算截断=无";
        }
        return "预算截断=第" + (lastTruncated + 1) + "段/下tick从第" + (cursor + 1)
                + "段续做（累计" + TRUNCATIONS.get() + "次）";
    }

    public static long runs() {
        return RUNS.get();
    }

    public static long truncations() {
        return TRUNCATIONS.get();
    }

    /** 测试/诊断用：当前断点（下一 tick 起点）。 */
    public static int cursor() {
        return cursor;
    }

    /** 测试用：强制重置状态（生产不在热路径调用）。 */
    public static void reset() {
        deadline = 0L;
        cursor = 0;
        lastTruncated = -1;
    }
}
