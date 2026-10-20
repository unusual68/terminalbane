package com.terminalbane.agent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修436 · 现场定因】<b>"被改 ↔ 还原"拉锯闸</b>（治**掉帧**）。
 *
 * <p><b>为什么要它</b>（02:44 那局判读）：那一局 agent 侧
 * `[修395-W48 体级diff]` **132 条**、`[反注入]` **156 条** —— 即同一个（批）第三方类被反复改写、
 * 我们又反复 `retransform` 顶回。**每次 retransform 都会让 JVM 重新定义类并对相关调用点去优化（deopt）**，
 * 在像机（aarch64/Android）上代价尤其大 ⇒ 用户体感就是「**游戏帧数低**」。
 *
 * <p><b>做法</b>（只限速、不改判据）：
 * <ol>
 *   <li><b>同类退避</b>：同一个类在 {@link #MIN_INTERVAL_MS}（默认 10 秒）内**只还原一次**；期间再被改 ⇒ 只记账、跳过；</li>
 *   <li><b>全局预算</b>：每分钟最多 {@link #BUDGET} 次还原/自愈（默认 60）；超预算的**排队等到下一分钟**；</li>
 *   <li>两个阈值都可用系统属性覆盖：{@code -Dterminalbane.restoreIntervalMs=…}、{@code -Dterminalbane.restoreBudgetPerMinute=…}。</li>
 * </ol>
 *
 * <p>含义：**防线不降级**（该拦的还是拦：一次性改写会被正常顶回；只有"反复来回拉锯"才被限速），
 * 但把"来回刷 retransform"的代价压下来 ⇒ 帧数回来。
 *
 * <p>计数：{@code 拉锯闸=放N/跳M}（节流日志里也带这个数）。
 */
public final class ChurnGuard {

    /** 放行的还原/自愈次数。 */
    public static final AtomicLong ALLOWED = new AtomicLong();
    /** 因退避或预算被跳过的次数。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private static final Map<String, Long> LAST = new ConcurrentHashMap<>();
    private static final long MIN_INTERVAL_MS =
            Long.getLong("terminalbane.restoreIntervalMs", 10_000L);
    private static final int BUDGET =
            Integer.getInteger("terminalbane.restoreBudgetPerMinute", 60);
    private static final AtomicLong WINDOW_START = new AtomicLong(TrustedClock.monoMillis());
    private static final AtomicLong IN_WINDOW = new AtomicLong();
    private static volatile long lastLog;

    private ChurnGuard() {
    }

    /**
     * 这次"还原/自愈"现在允许做吗？
     *
     * @param dot 类名（点或斜杠都行）
     */
    public static boolean allow(String dot) {
        if (dot == null || dot.isEmpty()) {
            return true;
        }
        try {
            long now = TrustedClock.monoMillis();
            // ① 全局预算（按分钟滚动）
            long ws = WINDOW_START.get();
            if (now - ws >= 60_000L) {
                WINDOW_START.set(now);
                IN_WINDOW.set(0L);
            }
            if (IN_WINDOW.get() >= (long) BUDGET) {
                SKIPPED.incrementAndGet();
                logThrottled("预算已满", dot);
                return false;
            }
            // ② 同类退避
            Long last = LAST.get(dot);
            if (last != null && now - last.longValue() < MIN_INTERVAL_MS) {
                SKIPPED.incrementAndGet();
                logThrottled("同类退避", dot);
                return false;
            }
            LAST.put(dot, Long.valueOf(now));
            IN_WINDOW.incrementAndGet();
            ALLOWED.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return true; // 出错就不限速（防线优先）
        }
    }

    private static void logThrottled(String why, String dot) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastLog > 60_000L) {
                lastLog = now;
                AgentLog.info("[修436 拉锯闸] " + why + "：本次跳过还原/自愈（放行 " + ALLOWED.get()
                        + "｜跳过 " + SKIPPED.get() + "｜最近 " + dot.replace('/', '.')
                        + "｜阈值 同类" + (MIN_INTERVAL_MS / 1000L) + "s / 预算" + BUDGET + "每分钟）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（判读用）。 */
    public static String line() {
        return "拉锯闸=放" + ALLOWED.get() + "/跳" + SKIPPED.get();
    }
}