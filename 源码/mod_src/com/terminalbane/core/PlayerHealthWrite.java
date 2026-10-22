package com.terminalbane.core;

/**
 * 【CR85e · HMB 写血兼容改「方向性放行」】玩家写血守卫的**判定核心**（纯逻辑，可单测）。
 *
 * <p><b>要治的病</b>：{@code LivingEntityHealthGateMixin} 原来对 {@code com.hnhn.hmb.*} 是
 * **按包名前缀全放**。后果有两面：
 * <ul>
 *   <li>好的一面：对手的剑用 {@code setHealth} 做"效果"，全拦会让它看起来完全没效果（测试失去意义）；</li>
 *   <li>坏的一面：那把钥匙同时能<b>秒杀我们自己</b> —— {@code setHealth(0)} 也是"包名前缀对得上"。</li>
 * </ul>
 *
 * <p><b>现在的判据（方向性）</b>：
 * <ol>
 *   <li>调用者不在 HMB 命名空间（或兼容开关关着）⇒ <b>拦</b>（与以前一致）；</li>
 *   <li>调用者在 HMB 命名空间：<b>新值 ≥ 当前值</b>（往上写 / 持平）⇒ <b>放行</b>（"效果/回血"那一类）；</li>
 *   <li>调用者在 HMB 命名空间但<b>往下写</b>（含 0、含 NaN）⇒ <b>拦</b>（那是伤害/处决，必须走原版 hurt 链）。</li>
 * </ol>
 *
 * <p>这样 {@code hmbAttackCompat} 不再是"全放"：它只买到**升高血量**这一种权限。
 */
public final class PlayerHealthWrite {

    /** HMB 的命名空间前缀（唯一被兼容的对手）。 */
    public static final String HMB_PREFIX = "com.hnhn.hmb.";

    /** 判定结果。 */
    public enum Verdict {
        /** 放行这次写（只对 HMB 的"往上写"）。 */
        ALLOW,
        /** 取消这次写（其余全部）。 */
        BLOCK
    }

    private PlayerHealthWrite() {
    }

    /**
     * @param compat   {@code BaneConfig.hmbAttackCompat}
     * @param caller   直接第三方调用者（{@code SpillGate.thirdPartyCaller()}，可为 null）
     * @param current  目标当前血量
     * @param requested 请求写入的新血量
     */
    public static Verdict decide(boolean compat, String caller, float current, float requested) {
        if (!compat || caller == null || !caller.startsWith(HMB_PREFIX)) {
            return Verdict.BLOCK;
        }
        if (Float.isNaN(requested) || Float.isInfinite(requested)) {
            return Verdict.BLOCK; // NaN 比较恒 false，必须显式拦（NaN 写进血量 = 实体隐形/永不死）
        }
        if (Float.isNaN(current)) {
            return Verdict.ALLOW; // 当前值已经坏了：允许对手把它写成合法值（这本身是修，不是杀）
        }
        return requested >= current ? Verdict.ALLOW : Verdict.BLOCK;
    }

    /** 一行归因（写进守卫台账/告警用）。 */
    public static String describe(Verdict v, String caller, float current, float requested) {
        return "HMB写血·" + (v == Verdict.ALLOW ? "放行" : "拦截")
                + "（调用者=" + (caller == null ? "?" : caller)
                + " 当前=" + current + " 请求=" + requested + "）";
    }
}
