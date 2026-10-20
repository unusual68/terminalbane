package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EM · 修602】<b>一键隐忍档</b>——短时降低我方探针/写盘/痕迹密度 ＋「证据断点」提示。
 *
 * <p>生效面（全部只降“我方痕迹”，不动防线行为）：
 * <ul>
 *   <li>GuardPulse 周期对账 30s→120s（探针密度）；</li>
 *   <li>SuspectsFile 去重窗口 60s→180s（写盘密度）；</li>
 *   <li>GuardTicker 若干非核心巡检暂缓（Qos.quiet() 统一让路）；</li>
 *   <li>开始/结束各留一行「证据断点」（台账/聊天），便于事后对时间轴。</li>
 * </ul>
 *
 * <p>由「闸门」页「一键隐忍（10 分钟）」按钮触发；无配置键（一次性动作）。
 */
public final class StealthMode {

    public static final AtomicLong ACTIVATIONS = new AtomicLong();

    private static volatile long until;
    private static volatile long lastNoteMs;

    private StealthMode() {
    }

    /** 开一档隐忍（分钟）。返回给聊天栏的提示。 */
    public static String activate(int minutes) {
        try {
            // 【修603】调用者验证：只认本域（拦“借刀软降级”）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.StealthMode")) {
                CallerGuard.report("StealthMode.activate", "");
                return "[隐忍] 拒绝：非本域调用";
            }
            long now = TrustedClock.monoMillis();
            long base = Math.max(until, now);
            int m = Math.max(1, Math.min(60, minutes));
            until = base + m * 60000L;
            ACTIVATIONS.incrementAndGet();
            GuardEvents.reportThrottled("stealth602",
                    "【车45EM 隐忍档】证据断点：隐忍开始（" + m + " 分钟）——探针 30s→120s / 写盘 60s→180s / 部分巡检暂缓；核心链照跑");
            return "[隐忍] 已开启（" + m + " 分钟）。证据断点已记；到期自动结束";
        } catch (Throwable t) {
            return "[隐忍] 开启失败";
        }
    }

    /** 是否隐忍中（到期自动结束并留结束断点）。 */
    public static boolean active() {
        try {
            long u = until;
            if (u <= 0L) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now < u) {
                return true;
            }
            until = 0L;
            if (now - lastNoteMs > 5000L) {
                lastNoteMs = now;
                GuardEvents.reportThrottled("stealth602e",
                        "【车45EM 隐忍档】证据断点：隐忍结束（自动）");
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        try {
            long u = until;
            if (u <= 0L) {
                return "隐忍=关";
            }
            long left = Math.max(0L, u - TrustedClock.monoMillis());
            return "隐忍=剩" + ((left + 59999L) / 60000L) + "分";
        } catch (Throwable t) {
            return "隐忍=?";
        }
    }
}
