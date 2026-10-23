package com.terminalbane.client;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【D14 探针 · 2026-10-22】第一人称手持渲染的**分段计数**（治「只探不修、吞点说不清」）。
 *
 * <p>实机背景：玩家手持剑时手上仍然空，RenderHandEvent 却能触发（item=bane_sword）⇒ 吞点被判定在
 * renderStatic / transform 之后，但一直**没有观测手段**证明到底停在哪一段。
 *
 * <p>本类把 ItemInHandRenderer.renderArmWithItem 的**进入/完成**各记一次：
 * <ul>
 *   <li>entered=0：连 ItemInHandRenderer 都没进 ⇒ 吞点在 renderHandsWithItems 入口之前；</li>
 *   <li>entered>0 且 completed<entered：进了但没走完 ⇒ 吞点在方法内部（异常/提前 return）；</li>
 *   <li>entered≈completed：渲染确实跑完了 ⇒ 吞点在更外层（framebuffer/合成/其它模组的 RenderType 包裹）。</li>
 * </ul>
 * 只在 clientHooks 开时计数；每 10 秒最多打一条摘要（不刷屏）。
 */
public final class HandRenderProbe {

    public static final AtomicLong ENTERED = new AtomicLong();
    public static final AtomicLong COMPLETED = new AtomicLong();
    /** 进入时手上确实是剑（bane_sword）的次数。 */
    public static final AtomicLong SWORD_ENTERED = new AtomicLong();
    /** 进入时手上不是剑的次数。 */
    public static final AtomicLong OTHER_ENTERED = new AtomicLong();

    private static volatile long lastReportMs;

    private HandRenderProbe() {
    }

    /** mixin 在方法 HEAD 调用。 */
    public static void enter(String itemPath) {
        try {
            ENTERED.incrementAndGet();
            if (itemPath != null && itemPath.contains("bane_sword")) {
                SWORD_ENTERED.incrementAndGet();
            } else {
                OTHER_ENTERED.incrementAndGet();
            }
        } catch (Throwable ignored) {
            // 允许：探针绝不能影响渲染
        }
    }

    /** mixin 在方法 RETURN 调用。 */
    public static void complete() {
        try {
            COMPLETED.incrementAndGet();
        } catch (Throwable ignored) {
            // 允许：探针绝不能影响渲染
        }
    }

    /** 一行摘要（自检/诊断用）。 */
    public static String line() {
        return "手持探针：进" + ENTERED.get() + "/完" + COMPLETED.get()
                + "（剑" + SWORD_ENTERED.get() + "/其它" + OTHER_ENTERED.get() + "）"
                + "｜星空层提交=" + com.terminalbane.client.cosmic.BaneCosmicModel.submitted();
    }

    /** 每 10 秒最多一条（由手持探针事件里调用）。 */
    public static void reportIfDue(long nowMs) {
        try {
            if (nowMs - lastReportMs < 10_000L) {
                return;
            }
            if (ENTERED.get() == 0L) {
                return;   // 还没进过：由外层探针负责说「根本没进」
            }
            lastReportMs = nowMs;
            com.terminalbane.core.GuardEvents.reportThrottled("hand:stage", "[D14 手持分段] " + line());
        } catch (Throwable ignored) {
            // 允许：诊断失败不影响渲染
        }
    }
}
