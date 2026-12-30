package com.terminalbane.agent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修463 · 重转换风暴对等反制（学它 17:11:22 那一手的反面）】。
 *
 * <p>实战实证（2026-09-27 17:11:22）：对手开了 {@code 动态封装ALLCLASS + 反射拦截} 后，**1 秒内**对我方
 * agent 类发起 **230+ 次重定义/重转换**。我们**全部挡住了**（自我基线 257 次、自保护 196 次），
 * 但代价是：每一次都要「读 agent jar 基准字节 → 逐字节比较 → 还原」，**CPU/内存被吃**
 * —— 本局最终是堆内存 91% 结束的（它的唯一战果）。
 *
 * <p>本类是"阀门"：把"能不能扛住"变成"要不要按最省的方式扛住"。
 * <ul>
 *   <li><b>风暴检测</b>：1 秒窗口内"第三方对我方类的重定义/重转换尝试" ≥ {@link #THRESHOLD} 次 ⇒ 进入风暴模式；</li>
 *   <li><b>限流动作</b>：风暴期间**直接拒绝**（抛 {@code IllegalClassFormatException}）并**跳过昂贵的 jar 比较**
 *       —— 拒绝本身就等于"类保持我们的字节"，安全性不降、开销降到最低；</li>
 *   <li><b>自动退出</b>：风暴开始 10 秒后（且窗口内次数已回落）自动退出，恢复常规"比较+还原"路径；</li>
 *   <li><b>台账</b>：进入/退出/被拒次数/省掉的比较次数，全部可见（{@code [修463 重转换风暴] …}）。</li>
 * </ul>
 * 纪律：只影响"我方类在重载期被第三方改写"这一条路；我们自己的 retransform（{@code selfTransform()} 标记）不受影响。
 */
public final class StormGate {

    /** 统计窗口。 */
    private static final long WINDOW_MS = 1000L;
    /** 窗口内达到这么多次 ⇒ 判为风暴。 */
    private static final int THRESHOLD = 30;
    /** 风暴最短持续（之后若回落则退出）。 */
    private static final long MIN_STORM_MS = 10000L;

    /** 累计尝试次数（第三方对我方类的重定义/重转换）。 */
    public static final AtomicLong ATTEMPTS = new AtomicLong();
    /** 累计拒绝次数（风暴期直接拒）。 */
    public static final AtomicLong REJECTS = new AtomicLong();
    /** 进入风暴次数。 */
    public static final AtomicLong STORMS = new AtomicLong();
    /** 省掉的"读 jar + 逐字节比较"次数。 */
    public static final AtomicLong HEAVY_SKIPPED = new AtomicLong();

    private static volatile long winStart = 0L;
    private static volatile int winCount = 0;
    private static volatile boolean storm = false;
    private static volatile long stormStart = 0L;
    private static volatile int peakWin = 0;
    /** 【修468】累计量窗口（5 分钟）与阈值：防止“慢而久”的改写把内存磨光。 */
    private static final long TOTAL_WINDOW_MS = 300000L;
    private static final int TOTAL_THRESHOLD = 500;
    private static volatile long totalStart = 0L;
    private static volatile int totalCount = 0;

    private StormGate() {
    }

    /** 每来一次"第三方对我方类的重定义/重转换"就调一次。 */
    public static synchronized void noteAttempt() {
        long now = TrustedClock.monoMillis();
        if (now - winStart > WINDOW_MS) {
            if (storm && now - stormStart > MIN_STORM_MS && winCount < THRESHOLD) {
                storm = false;
                AgentLog.info("[修463 重转换风暴] 已退出限流（峰值 " + peakWin + " 次/秒；累计风暴 "
                        + STORMS.get() + " 次，拒绝 " + REJECTS.get() + " 次，省掉比较 "
                        + HEAVY_SKIPPED.get() + " 次）");
            }
            winStart = now;
            winCount = 0;
        }
        winCount++;
        if (winCount > peakWin) {
            peakWin = winCount;
        }
        ATTEMPTS.incrementAndGet();
        // 【修468】累计量判据（与“每秒”判据并行）
        if (totalStart == 0L || now - totalStart > TOTAL_WINDOW_MS) {
            if (totalStart != 0L && totalCount > 0) {
                AgentLog.info("[修463 重转换风暴] 5 分钟窗口结束：累计 " + totalCount + " 次");
            }
            totalStart = now;
            totalCount = 0;
        }
        totalCount++;
        if (!storm && totalCount >= TOTAL_THRESHOLD) {
            storm = true;
            stormStart = now;
            STORMS.incrementAndGet();
            AgentLog.warn("[修463 重转换风暴] **5 分钟累计 " + totalCount + " 次**（≥"
                    + TOTAL_THRESHOLD + "）⇒ 进入限流（“慢而久”型：每秒不快、但持续在改）");
        }
        if (!storm && winCount >= THRESHOLD) {
            storm = true;
            stormStart = now;
            STORMS.incrementAndGet();
            AgentLog.warn("[修463 重转换风暴] 1 秒内 " + winCount + " 次对我方类的重定义/重转换 ⇒ **进入限流**："
                    + "改为直接拒绝 + 跳过逐字节比较（安全等价，开销最小）；10s 内未回落则继续限流");
        }
    }

    /** 风暴模式是否生效。 */
    public static boolean stormActive() {
        return storm;
    }

    /** 记一次"风暴期直接拒绝"。 */
    public static void noteReject() {
        REJECTS.incrementAndGet();
    }

    /** 记一次"省掉了昂贵的 jar 比较"。 */
    public static void noteHeavySkipped() {
        HEAVY_SKIPPED.incrementAndGet();
    }

    /** 自证行片段。 */
    public static String line() {
        return "风暴闸=" + (storm ? "限流中" : "常态") + "/峰" + peakWin + "次秒/拒" + REJECTS.get()
                + "/省比" + HEAVY_SKIPPED.get() + "/风暴" + STORMS.get();
    }
}