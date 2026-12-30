package com.terminalbane.core;

/**
 * 【修790】护体判据的**唯一实现**（纯逻辑，不引任何 MC 类 ⇒ 可在容器里单测）。
 *
 * <p>为什么要有这个类：同一条语义（"持剑 / 魂绑 / 换手宽限"）原来散在
 * {@code BaneGuard.protectedNow}、{@link HolderWard#deathActive}、{@code DeathItemGuard}、
 * {@code PlayerLifecyclePolicy} 四处，代码注释自己写过"两处必须同时成立，只补一处等于没补"——
 * 那是历史事故（护体静默失效）的根源。现在判据收敛到这里，其它地方只调它。
 *
 * <p>本轮只做**行为等价**的提取，不改语义：
 * <ul>
 *   <li>{@link #decide}：魂绑<b>或</b>（最近持剑时刻在宽限内）—— 原来 {@code deathActive} 里的这段；</li>
 *   <li>宽限下限 500ms（原来 {@code Math.max(500L, wardHoldGraceMs)}）。</li>
 * </ul>
 */
public final class WardPolicy {

    /** 宽限下限（毫秒）：配置写 0 或负数时也不能把"换手空窗"完全暴露。 */
    public static final long MIN_GRACE_MS = 500L;

    private WardPolicy() {
    }

    /**
     * 完整护体判据（含**剑契**）：{@code BaneGuard.protectedNow} 的"魂绑 / 剑契 / 最近持剑宽限"三选一。
     *
     * @param soulbound  本局曾拥有我方剑
     * @param pactActive 剑契仍生效（{@code SwordPact.active}）
     * @param lastHoldMs 最后一次确认持剑的时刻
     * @param nowMs      当前单调时钟
     * @param graceMs    宽限（{@code protectedNow} 用固定 10_000ms）
     */
    public static boolean decideFull(boolean soulbound, boolean pactActive, Long lastHoldMs,
                                     long nowMs, int graceMs) {
        if (soulbound || pactActive) {
            return true;
        }
        if (lastHoldMs == null) {
            return false;
        }
        long grace = Math.max(MIN_GRACE_MS, graceMs);
        return nowMs - lastHoldMs.longValue() <= grace;
    }

    /**
     * 护体判据。
     *
     * @param soulbound   本局是否曾拥有我方剑（{@code SwordSoulbound.isBound}）
     * @param lastHoldMs  最后一次处于金身状态的时刻；null = 从未
     * @param nowMs       当前单调时钟
     * @param graceMs     配置的宽限（{@code BaneConfig.wardHoldGraceMs}）
     * @return true = 仍受护体（免死闸放行的前提）
     */
    public static boolean decide(boolean soulbound, Long lastHoldMs, long nowMs, int graceMs) {
        if (soulbound) {
            return true;
        }
        if (lastHoldMs == null) {
            return false;
        }
        long grace = Math.max(MIN_GRACE_MS, graceMs);
        return nowMs - lastHoldMs.longValue() <= grace;
    }
}
