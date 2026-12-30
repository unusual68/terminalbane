package com.terminalbane.core;

/**
 * 【修899 · 车C/C2】**攻击失败 → 防御升级**（60 秒临时加护）。
 *
 * <p>耦合点：{@link KillRecheck} 回访发现"打不死/复活"时调用 {@link #boost(long)}；
 * {@link HolderWard#deathActive} 会读 {@link #active()}，在有效期内额外提供免死。
 * 语义：对手有反制手段 ⇒ 我们这一刀已经暴露了自己，接下来 60 秒先稳住不死，再换招。
 */
public final class DefenseBoost {

    private static volatile long untilMs = 0L;
    private static final java.util.concurrent.atomic.AtomicLong BOOSTED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String reason = "-";

    private DefenseBoost() {
    }

    /** 加护一段时间（毫秒），可重入（取更晚的到期时间）。 */
    public static void boost(long ms, String why) {
        try {
            long until = TrustedClock.monoMillis() + Math.max(1000L, ms);
            if (until > untilMs) {
                untilMs = until;
                reason = why == null ? "-" : why;
                BOOSTED.incrementAndGet();
                GuardEvents.reportThrottled("defBoost:" + BOOSTED.get(),
                        "[修899 攻防互馈] 击杀失败 ⇒ 防御加护 " + (ms / 1000L) + " 秒｜原因=" + reason);
            }
        } catch (Throwable t) {
            SilentWatch.note("DefenseBoost.boost", t);
        }
    }

    public static boolean active() {
        try {
            return TrustedClock.monoMillis() < untilMs;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String line() {
        return "加护=" + (active() ? "开(" + reason + ")" : "关") + "/累计" + BOOSTED.get();
    }
}
