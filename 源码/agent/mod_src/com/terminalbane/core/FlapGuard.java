package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修366-W32 · 自愈抖动检测（flapping）】（红队第十一轮 W32）
 *
 * <p>推演结论：搜 {@code flap}／抖动／反复，全工程只有 {@code BusGuard} 一处**文字**提示
 * "疑似有程序在反复拔总线"，加 {@code SaveProbe}（level.dat 高频写）、{@code LifeSourceTrace}（保活源）
 * ⇒ **通用的"我方修复 → 立刻又被改回"检测：零命中**。
 *
 * <p>后果：对手 1 tick 改一次、我方 2 秒修一次 ⇒ 我们**"修成功"了**，
 * 但玩家体验**还是坏的**，而台账上一切"正常" —— 这是自愈链最本质的盲点。
 *
 * <p>刀法（**零侵入**：用现成计数，不动任何守卫）：{@link GuardPulse#audit} 每 30 秒对账时，
 * 把关键计数交给本类采样；**同一计数在 30 秒窗口内被触发 ≥ 5 次** ⇒ 判「修了又被改回」
 * ⇒ 强告警 `[修366-W32 自愈抖动]`（含次数与累计抖动数）。
 */
public final class FlapGuard {

    /** 30 秒窗口内的触发次数阈值（超过即判抖动）。 */
    private static final long THRESHOLD = 5L;
    private static final AtomicLong FLAPS = new AtomicLong();
    private static volatile String lastNote = "";
    /** name → {上次的值, 该点抖动次数}。 */
    private static final Map<String, long[]> LAST = new ConcurrentHashMap<String, long[]>();

    private FlapGuard() {
    }

    /** 【修374】「活性 / 周期性」计数白名单（子串匹配）：这些计数**设计上就会定期 +1**
     *  （探针心跳每 ~5 秒一次…）⇒ 它们根本不是「修了又被改回」，交给 FlapGuard 只会误报。 */
    static final String[] LIVENESS_WORDS = {"心跳", "周期", "采样", "补显", "绘制", "渲染帧", "探针"};

    /** 由 {@link GuardPulse#audit} 每轮（30 秒）对每个关键计数调用。 */
    public static void sample(String name, long value) {
        try {
            if (name == null) {
                return;
            }
            // 【修374】活性/周期计数不参与抖动判定（本局实测：「探针心跳」每 30 秒必然 ≥5 次 ⇒ 100% 误报）
            for (int i = 0; i < LIVENESS_WORDS.length; i++) {
                if (name.contains(LIVENESS_WORDS[i])) {
                    return;
                }
            }
            long[] st = LAST.get(name);
            if (st == null) {
                LAST.put(name, new long[]{value, 0L});
                return;
            }
            long delta = value - st[0];
            st[0] = value;
            if (delta >= THRESHOLD) {
                st[1]++;
                FLAPS.incrementAndGet();
                lastNote = name + " 在 30 秒内被触发 " + delta + " 次";
                GuardEvents.reportThrottled("flap366",
                        "[修366-W32 自愈抖动] " + lastNote + "（累计抖动 " + FLAPS.get()
                                + " 次）⇒ 说明「修了又被改回」：对手在持续对抗，我方只是打平（台账上看似正常）");
            }
        } catch (Throwable t) {
            SilentWatch.note("FlapGuard.sample", t);
        }
    }

    /** 抖动累计次数。 */
    public static long flaps() {
        return FLAPS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = FLAPS.get();
            if (n == 0L) {
                return "自愈抖动=0";
            }
            return "自愈抖动=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "自愈抖动=?";
        }
    }
}