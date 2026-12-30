package com.terminalbane.core;

/**
 * 【修728】**归零兽退场判据**：潜行右键只在“空手、且最近没有打过它”时才算退场。
 *
 * <h2>为什么（本局实证，2026-11-16 15:16:30）</h2>
 * 用户用对手模组之剑/狐狸剑的右键攻击打归零兽时，服务端会走原版交互链
 * {@code ServerGamePacketListenerImpl.handleInteract → Player.interactOn → AnnihilationBeast.mobInteract}。
 * 旧判据只看“真实玩家 + 潜行 + 主人”，于是**武器右键 = 我们自己的退场指令**：
 * 日志出现 {@code ACTIVE 移除（dismissed=true trusted=true）}，随后
 * {@code /say @e} 直接没有这只兽 —— 不是对手删掉的，是我们自己删的。
 *
 * <p>判据收成两条可执行事实：① 双手都必须为空（武器右键时手里有武器）；
 * ② 最近 3 秒没有打过它（防“刚砍完一刀又潜行右键”的复合操作）。
 * 第三方直接调用 {@code mobInteract} 仍由调用栈判据拦。
 */
public final class BeastDismissGate {

    /** 退场冷却：最近一次对它动手后 3 秒内不允许交互退场。 */
    public static final long QUIET_MS = 3000L;

    private BeastDismissGate() {
    }

    /**
     * @param 外部模组 调用栈里是否有第三方模组
     * @param sneaking   玩家是否潜行
     * @param mainEmpty  主手是否空
     * @param offEmpty   副手是否空
     * @param sinceOwnerDamageMs 距离最近一次“主人对它动手”的毫秒数；没打过传 Long.MAX_VALUE
     */
    public static boolean allow(boolean thirdParty, boolean sneaking, boolean mainEmpty, boolean offEmpty,
                                long sinceOwnerDamageMs) {
        if (thirdParty || !sneaking || !mainEmpty || !offEmpty) {
            return false;
        }
        return sinceOwnerDamageMs >= QUIET_MS;
    }

    /** 给日志/解释用：为什么这次潜行右键没有退场。 */
    public static String reason(boolean thirdParty, boolean sneaking, boolean mainEmpty, boolean offEmpty,
                                long sinceOwnerDamageMs) {
        if (thirdParty) {
            return "第三方调用栈";
        }
        if (!sneaking) {
            return "未潜行";
        }
        if (!mainEmpty || !offEmpty) {
            return "手里有物品（武器右键不当作退场）";
        }
        if (sinceOwnerDamageMs < QUIET_MS) {
            return "刚对它动过手（" + sinceOwnerDamageMs + "ms < " + QUIET_MS + "ms）";
        }
        return "允许退场";
    }
}
