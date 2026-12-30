package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;

/**
 * 【第32轮修218】**资源哨兵**（攻防推演 v2 第 ④ 条口子的补法·下）。
 * <p>
 * 攻方手法（最朴素也最有效）：它不需要打赢我们的判定，只要让**我们的判定跑不完** ——
 * tick 里塞重活、无界线程、大数组、递归、OOM ⇒ **同船沉没**。
 * <p>
 * 反制：按 tick 间隔做**粗粒度体检**（不需要任何游戏 API）：
 * <ol>
 *   <li>连续 {@code TRIP_N} 次 tick 间隔 ≥ {@code SLOW_MS}（默认 2 秒）⇒ 判定"服务器被拖慢"；</li>
 *   <li>触发 → **自动降级重手段**（把重阶梯往后推 {@code DEGRADE_MS}，保命优先于清场）；</li>
 *   <li>同时记录**线程数 / 堆占用**（只在触发时读一次，避免每 tick 开销）。</li>
 * </ol>
 * 一句话：**打不赢就先活下来**。
 */
public final class ResourceSentinel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-ResSentry");

    /** tick 间隔超过它就算"慢"。 */
    private static final long SLOW_MS = 2000L;
    /** 连续这么多次 ⇒ 触发降级。 */
    private static final int TRIP_N = 3;
    /** 每次降级把重手段推后多久。 【修966】10s → 3s：tick 慢一拍就把手段推后 10 秒，
     *  实测感受是"卡一下之后十几秒打不死东西"，而哨兵本身只是防"判定跑不完"。 */
    private static final long DEGRADE_MS = 3_000L;
    /** 播报最小间隔。 */
    private static final long LOG_MIN_MS = 5_000L;

    private static long lastTick = 0L;
    private static long lastLog = 0L;
    private static int slowStreak = 0;
    private static int trips = 0;
    private static long lastDelta = 0L;

    private ResourceSentinel() {
    }

    /** 由 {@link GuardTicker#tick} 每 tick 调用（只做减法与比较，开销可忽略）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.resourceSentry || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (lastTick <= 0L) {
                lastTick = now;
                return;
            }
            long delta = now - lastTick;
            lastTick = now;
            lastDelta = delta;
            if (delta < SLOW_MS) {
                slowStreak = 0;
                return;
            }
            slowStreak++;
            if (slowStreak < TRIP_N) {
                return;
            }
            slowStreak = 0;
            trips++;
            // 【修1113】自适应降级：12-06 23:48 局 tick 一次停了 60 秒，而这里固定只降 3 秒 ——
            //   3 秒后我们的重手段（实体遍历/血量读取）又全开，等于在别人的递归环上继续加油。
            //   现在按这次 tick 的实际间隔决定停手时长：越卡停越久（保命优先于清场）。
            long degrade = degradeFor(delta);
            Suppressor.heavyBackoff(degrade);
            if (now - lastLog > LOG_MIN_MS) {
                lastLog = now;
                long maxMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L);
                long usedMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L);
                int threads = Thread.activeCount();
                LOG.warn("[TerminalBane] 【资源哨兵】tick 连续超时（本次 {} ms）→ 已自动降级重手段 {} 秒"
                                + "（线程 {}｜堆 {}MB/{}MB）——保命优先于清场",
                        delta, degrade / 1000L, threads, usedMb, maxMb);
                GuardEvents.reportThrottled("resSentry",
                        "【资源哨兵】tick 超时 → 已自动降级重手段 " + (degrade / 1000L) + " 秒（保命优先）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修1113】停手时长：tick 越卡停得越久（3s / 10s / 30s / 60s 四档）。 */
    private static long degradeFor(long delta) {
        if (delta >= 30000L) {
            return 60000L;
        }
        if (delta >= 10000L) {
            return 30000L;
        }
        if (delta >= 5000L) {
            return 10000L;
        }
        return DEGRADE_MS;
    }

    /** 体检 / 统计一行。 */
    public static String summaryLine() {
        try {
            return "降级×" + trips + "｜最近 tick=" + lastDelta + "ms";
        } catch (Throwable ignored) {
            return "不可用";
        }
    }
}