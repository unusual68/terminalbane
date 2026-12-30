package com.terminalbane.core;

/**
 * 【修993】遭遇战闸（通用做法：{@code 外部战斗状态}）：
 * **重手段只在"刚交过手"的窗口里生效**，平时零干预。
 *
 * <p>为什么：类型清场/永久封杀/换类这类动作一旦在"非战斗态"触发，误伤的是全场生物
 * （历史事故：修622 猪类型被连坐、修623 猪放不出来、修984 半幽灵永久封杀）。
 *
 * <p>开关 {@code heavyOnlyInEncounter} 默认 **false**（保持现状）；打开后只有最近 10 秒内被
 * 我们攻击过的目标所在流程才允许触发重手段。本类只回答"允不允许"，不自己动手。
 */
public final class Encounter {

    private static final long WINDOW_MS = 10_000L;
    private static volatile long lastHitMs = 0L;
    private static final java.util.concurrent.atomic.AtomicLong BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();

    private Encounter() {
    }

    /** 每次真正出手（顶层 execute / 左键命中）调一次。 */
    public static void markHit() {
        lastHitMs = TrustedClock.monoMillis();
    }

    /** 是否处于遭遇战窗口内。 */
    public static boolean active() {
        return TrustedClock.monoMillis() - lastHitMs <= WINDOW_MS;
    }

    /** 重手段是否放行（开关关着 ⇒ 永远放行）。 */
    public static boolean heavyAllowed() {
        try {
            if (!BaneConfig.heavyOnlyInEncounter) {
                return true;
            }
            if (active()) {
                return true;
            }
            BLOCKED.incrementAndGet();
            return false;
        } catch (Throwable t) {
            return true;   // 判定失败按放行（宁漏勿误伤自家逻辑）
        }
    }

    public static String line() {
        return "遭遇闸=" + (active() ? "战中" : "平时") + "/拦" + BLOCKED.get();
    }
}
