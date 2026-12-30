package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修809】tick 停摆归因（对标对手的 {@code TickSourceLocator}）。
 *
 * <p>我方原来只有 {@link TickSentry} 能说"tick 停了"，说不出"停在哪"。修735 那次实测对手把服务端
 * tick 拖停 122 秒，事后只能靠猜。
 *
 * <p>做法：{@code GuardTicker} 每 tick 算间隔，超过阈值时抓一份**当时现场**：
 * 服务端线程栈顶（谁在跑）、{@link GuardProfiler} 的 top3（哪个守护最贵）、实体数。
 * 只记账，不干预 —— 归因信息本身就能定位问题。
 */
public final class TickAttributor {

    /** 判定为"停摆"的间隔阈值（毫秒）。正常 tick 50ms，卡到 2s 已经明显异常。 */
    public static final long STALL_MS = 2000L;
    /** 同一分钟内只记一条（防刷屏）。 */
    private static final long THROTTLE_MS = 60000L;

    public static final AtomicLong STALLS = new AtomicLong();
    public static final AtomicLong SAMPLES = new AtomicLong();
    private static volatile long lastNoteMs;

    private TickAttributor() {
    }

    /**
     * 记录一次 tick 间隔；≥ {@link #STALL_MS} 时抓现场。
     *
     * @param gapMs 距上一次 tick 的毫秒数
     */
    public static void sample(long gapMs) {
        // 【修1101】旧口径（只看"上次本段跑到现在多久"）会把两件事误报成停摆：
        //   ① 单机开菜单/切世界：服务端本来就不 tick；
        //   ② 【修1043】分段轮转：段 18（GuardTicker）被断点续做跳过 N 个 tick，lastTickMs 一直不更新。
        // 12-03 22:21 局就出现了「停摆 309412ms」但同一分钟服务端还在跑命令/在打 tick 预算。
        // 现在以**服务端 tickCount 增量**为准：没拿到增量（-1）才退回旧口径。
        sample(gapMs, -1, false);
    }

    /**
     * 【修1101】带交叉验证的采样。
     *
     * @param gapMs     距本段上次执行完的毫秒数（可能包含"本段被轮转跳过"的时间）
     * @param tickDelta 距本段上次执行时，{@code MinecraftServer.getTickCount()} 的增量；-1=未知
     * @param paused    采样时刻是否处于单机暂停/世界加载
     */
    public static void sample(long gapMs, int tickDelta, boolean paused) {
        try {
            if (gapMs < STALL_MS) {
                return;
            }
            if (paused) {
                return;   // 单机暂停/加载：服务端不 tick 是预期行为，不记、不报
            }
            SAMPLES.incrementAndGet();
            long now = TrustedClock.monoMillis();
            // 【修1101】服务端确实在推进 ⇒ 这不是"停摆"，是"本段没轮到"。
            //   只留一条低噪记录（同 key 60 秒），不出现在停摆统计里。
            if (tickDelta > 1) {
                if (now - lastNoteMs >= THROTTLE_MS) {
                    lastNoteMs = now;
                    GuardEvents.reportThrottled("tickGapSkip",
                            "[修1101 段空档] 本段 " + gapMs + "ms 未执行（服务端照常推进 "
                                    + tickDelta + " tick）⇒ 修1043 轮转跳过，非停摆");
                }
                return;
            }
            if (now - lastNoteMs < THROTTLE_MS) {
                // 【修1100】大停顿不再被 60 秒节流整段吞掉。
                //   12-03 局：19:00:00 停 8491ms、19:00:24 停 9366ms，都落在 18:59:53 那条的
                //   60 秒节流窗口里 ⇒ 日志里完全没有这两次（只剩原版 Can't keep up）。
                //   完整归因仍每 60 秒一条；这里补一条"无栈"短记录（GuardEvents 自己做 10 秒降噪）。
                if (gapMs >= 5000L) {
                    GuardEvents.reportThrottled("tickStallShort",
                            "[修809 tick 停摆] " + gapMs + "ms（大停顿；详细栈归因已按 60 秒节流，"
                                    + "本条只保证不丢事件）");
                }
                return;
            }
            lastNoteMs = now;
            STALLS.incrementAndGet();

            StringBuilder sb = new StringBuilder();
            sb.append("tick 停摆 ").append(gapMs).append("ms");
            if (tickDelta >= 0) {
                sb.append("（tickCount 增量=").append(tickDelta).append("）");
            }

            // 1) 服务端线程此刻在跑什么（栈顶 6 帧，去掉我们自己）
            try {
                StackTraceElement[] st = Thread.currentThread().getStackTrace();
                sb.append(" ｜ 线程栈：");
                int shown = 0;
                for (StackTraceElement e : st) {
                    String cn = e.getClassName();
                    if (cn.startsWith("com.terminalbane.core.TickAttributor")
                            || cn.startsWith("com.terminalbane.core.GuardTicker")
                            || cn.startsWith("java.lang.Thread")) {
                        continue;
                    }
                    sb.append(cn).append('#').append(e.getMethodName()).append(" <- ");
                    if (++shown >= 6) {
                        break;
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：栈取样失败不影响归因记录 */
            }

            // 2) 哪个守护最贵
            try {
                sb.append(" ｜ 最贵守护：").append(GuardProfiler.summary());
            } catch (Throwable ignored) {
                /* 允许：同上 */
            }

            ActionLedger.record("修809 tick停摆", sb.toString());
            // 【修1101】行宽 160 → 320：12-03 局两次 25 秒停摆只留下 3 帧、且在第 3 帧被截断
            //   （`… EntityPurge#lambda$…` 后面没了），看不到 GuardTicker 内部到底停在哪一段。
            GuardEvents.reportThrottled("tickStall",
                    "【修809】" + sb.substring(0, Math.min(320, sb.length())));
        } catch (Throwable t) {
            SilentWatch.note("TickAttributor.sample", t);
        }
    }

    /** 一行状态。 */
    public static String line() {
        return "停摆 " + STALLS.get() + " 次 ｜ 采样 " + SAMPLES.get() + " 次（阈值 " + STALL_MS + "ms）";
    }
}
