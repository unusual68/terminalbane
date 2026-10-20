package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修448-E · 停摆"让路"】。
 *
 * <p><b>为什么</b>：体检发现 `[修434 停摆归因]` 的"对症动作"一直是 **0 次** —— 归因出
 * 「第三方扫栈」（pig2 的 `Thread-57` 每轮抓所有线程栈 / super-steve 的 `SSThread` 10ms 循环）之后，
 * 我们什么也不做，于是它继续和我们的巡检抢 CPU（12 fps 基线）。
 *
 * <p><b>做法</b>：归因出「第三方扫栈」时，我们**主动让路**一小段（默认 30 秒）：
 * 期间 {@link GuardTicker} 的巡检跳过本轮（只保留致命链），让第三方把它的"扫栈/重建"轮次跑完，
 * 避免"它扫栈 + 我们扫实体"叠在一起把主线程挤死。让路是**有上限**的（每 60 秒最多一次）。
 */
public final class Relief {

    /** 让路窗口（毫秒）。 */
    private static final long WINDOW_MS = 30_000L;
    /** 两次让路之间的最小间隔（毫秒）——防"被对手用扫栈当武器无限榨干我方巡检"。 */
    private static final long MIN_GAP_MS = 60_000L;

    private static volatile long untilMs = 0L;
    private static volatile long lastEnterMs = 0L;

    /** 让路次数。 */
    public static final AtomicLong ENTERED = new AtomicLong();
    /** 因让路而被跳过的巡检轮数。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private Relief() {
    }

    /** 开始让路（返回是否真的生效=进入新窗口）。 */
    public static boolean enter(long ms) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastEnterMs < MIN_GAP_MS) {
                return false;
            }
            lastEnterMs = now;
            untilMs = now + Math.max(1000L, ms <= 0L ? WINDOW_MS : ms);
            ENTERED.incrementAndGet();
            GuardEvents.reportThrottled("relief448",
                    "[修448-E 让路] 归因=第三方扫栈 ⇒ 我方巡检让路 " + WINDOW_MS + "ms（避免与对手扫栈/重建叠加挤死主线程）");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前是否处于让路窗口。 */
    public static boolean active() {
        try {
            return TrustedClock.monoMillis() < untilMs;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 记一次"因让路跳过"。 */
    public static void noteSkip() {
        SKIPPED.incrementAndGet();
    }

    /** 自证行片段。 */
    public static String line() {
        return "让路=" + ENTERED.get() + "/跳" + SKIPPED.get();
    }
}