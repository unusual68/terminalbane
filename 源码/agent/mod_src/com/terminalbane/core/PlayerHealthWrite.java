package com.terminalbane.core;

/**
/**
 * 玩家写血守卫的通用判定核心：第三方只能把玩家血量往上写/持平且不超过上限；
 * 往下写（含 0/NaN/Infinity）一律拦截，统一走原版受伤/死亡链。不按任何模组命名空间放行。
 */
public final class PlayerHealthWrite {

    private PlayerHealthWrite() {
    }

    /** 一行归因（写进守卫台账/告警用）。 */
    public static String describe(String caller, float current, float requested) {
        return "玩家写血·拦截（调用者=" + (caller == null ? "?" : caller)
                + " 当前=" + current + " 请求=" + requested + "）";
    }

    /**
     * 【修1109】「有效回血/持平」= 任何第三方都可以放行的写。
     *
     * <p><b>病</b>（12-05 局实锤）：外部工具 的防御 procedure 每 tick 写玩家
     * {@code setHealth(20)}（当前 1.0 时也在写），旧守卫只认 外部模组 前缀 ⇒ 全部拦下，
     * 于是客户端血量卡在 1.0 永远回不来；同时 10 秒窗口拦 800~1200 次，
     * 每次都要扫调用栈（{@code SpillGate.外部模组Caller}），直接把服务端拖到
     * {@code Can't keep up 12.8s}。
     *
     * <p><b>判据</b>：写血只有两个方向。
     * <ul>
     *   <li>往下写 ⇒ 可能是伤害/处决 ⇒ 必须走原版 {@code hurt} 链（拦）；</li>
     *   <li>往上写 / 持平且值为有限正数、不超过血量上限 ⇒ 只能是回血/同步，
     *       对「防秒杀」没有威胁 ⇒ 放行（也顺手省掉一次栈扫描）。</li>
     * </ul>
     *
     * <p>上限取 {@code max(当前, maxHealth)+1}：允许 mod 把血补到上限；
     * 非有限值（NaN/Infinity）与超过 1e6 的写仍然拦（防"血量钉在天上"骗死亡判定）。
     */
    public static boolean benignUpward(float current, float requested, float maxHealth) {
        if (!Float.isFinite(requested) || requested <= 0.0F) {
            return false;                    // 0/负数/NaN/Infinity：不是回血
        }
        if (!Float.isFinite(current)) {
            return false;                    // 当前值已坏：交给原判定（fail-closed）
        }
        float cap = 1.0E6F;
        if (Float.isFinite(maxHealth) && maxHealth > 0.0F && maxHealth < cap) {
            cap = Math.max(maxHealth, current) + 1.0F;
        }
        return requested >= current && requested <= cap;
    }
}
