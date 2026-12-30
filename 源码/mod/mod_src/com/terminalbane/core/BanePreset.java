package com.terminalbane.core;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/**
 * 【O2 · 2026-10-19】**四套预设**：把散落的 60+ 剑开关收成“一个按钮切一套”。
 *
 * <p>背景：剑相关的行为被 60 多个键控制，实战/研究/极限之间要改十几个键，很容易“以为开了其实没开”。
 * 预设是**显式的、可逆的**：每次切换都会把关键值写成一组确定值并落盘；切完可以在界面上逐项再改。
 *
 * <p>注意：预设只动“行为档位”，不动“对手名单/封印规则”等研究数据。
 */
public final class BanePreset {

    public static final int RESEARCH = 0;
    public static final int COMBAT = 1;
    public static final int LIMIT = 2;
    public static final int SHIELD = 3;

    private BanePreset() {
    }

    public static String label(int preset) {
        switch (preset) {
            case RESEARCH:
                return "研究档";
            case LIMIT:
                return "极限档";
            case SHIELD:
                return "护盾档";
            case COMBAT:
            default:
                return "实战档";
        }
    }

    /**
     * 应用预设（只改剑的行为键，立刻落盘）。
     *
     * @return 人话结果，供界面/聊天栏显示
     */
    public static String apply(int preset) {
        // 【CR85s】预设一律把「左键攻击方式」拉回全链处决：改血是诊断档，不该被预设悄悄带进实战
        BaneConfig.setLeftClickMode(BaneConfig.LeftClickMode.EXECUTE);
        switch (preset) {
            case RESEARCH: {
                // 研究：剑只当普通武器，能正常死/正常挨打，用来做 A/B 对照
                BaneConfig.labMode = true;
                BaneConfig.damageMode = 2;
                BaneConfig.swordStall = true;
                BaneConfig.leftClickKill = false;
                BaneConfig.attackRange = 16.0D;
                BaneConfig.swordYaHoldPurgeRadius = 32.0D;
                BaneConfig.swordPurgeBudgetMs = 2;
                BaneConfig.swordTierDamage = 20.0D; // 【P3】研究档：把面板拉回“普通剑”，A/B 才干净
                break;
            }
            case SHIELD: {
                // 护盾档：会掉血、可被打穿，但保留处决/补剑/自检
                BaneConfig.labMode = false;
                BaneConfig.damageMode = 1;
                BaneConfig.leftClickKill = true;
                BaneConfig.attackRange = 16.0D;
                BaneConfig.specialRange = 64.0D;
                BaneConfig.sweepLimit = 64;
                BaneConfig.swordYaHoldPurgeRadius = 32.0D;
                BaneConfig.swordPurgeBudgetMs = 2;
                BaneConfig.swordSwingBroadcastRange = 16.0D;
                BaneConfig.swordSwingBroadcastMax = 8;
                BaneConfig.swordPactSeconds = 15.0D;
                BaneConfig.swordTierDamage = 20.0D;
                BaneConfig.shieldPoints = 80.0D;
                break;
            }
            case LIMIT: {
                // 极限：保留金身，但把范围/预算拉满（显式选择，不是默认）
                BaneConfig.labMode = false;
                BaneConfig.damageMode = 0;
                BaneConfig.leftClickKill = true;
                BaneConfig.attackRange = 64.0D;
                BaneConfig.specialRange = 128.0D;
                BaneConfig.sweepLimit = 256;
                BaneConfig.swordYaHoldPurgeRadius = 256.0D;
                BaneConfig.swordPurgeBudgetMs = 4;
                BaneConfig.swordSwingBroadcastRange = 64.0D;
                BaneConfig.swordSwingBroadcastMax = 32;
                BaneConfig.swordPactSeconds = 40.0D;
                BaneConfig.swordTierDamage = 999.0D;
                BaneConfig.shieldPoints = 240.0D;
                break;
            }
            case COMBAT:
            default: {
                // 实战：护盾 + 收窄后的范围预算（2026-10-21 默认档也不再金身/999）
                BaneConfig.labMode = false;
                BaneConfig.damageMode = 1;
                BaneConfig.leftClickKill = true;
                BaneConfig.attackRange = 16.0D;
                BaneConfig.specialRange = 64.0D;
                BaneConfig.sweepLimit = 64;
                BaneConfig.swordYaHoldPurgeRadius = 32.0D;
                BaneConfig.swordPurgeBudgetMs = 2;
                BaneConfig.swordSwingBroadcastRange = 16.0D;
                BaneConfig.swordSwingBroadcastMax = 8;
                BaneConfig.swordPactSeconds = 15.0D;
                BaneConfig.swordTierDamage = 20.0D;
                BaneConfig.shieldPoints = 80.0D;
                break;
            }
        }
        // 【2026-10-21】预设必须可逆：研究档关掉“万能工具/越界广播/剑契”，
        //   切回实战/护盾/极限时恢复；否则研究档会污染下一次 A/B，或反过来留着一个不完整的实战档。
        BaneConfig.swordOmniTool = preset != RESEARCH;
        BaneConfig.swordOverflowAttributes = preset != RESEARCH;
        BaneConfig.swordPressBack = preset != RESEARCH;
        BaneConfig.swordSwingBroadcast = preset != RESEARCH;
        BaneConfig.swordPact = preset != RESEARCH;
        BaneConfig.swordPactSticky = preset != RESEARCH; // 【CR85】研究档不保留本局绑定，A/B 才干净
        BaneConfig.swordInteractKill = preset != RESEARCH; // 【CR85】研究档右键只走原版交互
        BaneConfig.swordStall = preset != RESEARCH;
        // 【2026-10-21 · 评审 P0-2】预设必须能恢复攻击总闸：用户先“攻击=关”再切实战/护盾，不能被 combatMaster 卡住。
        //   研究档仍由 labMode 统一让路，所以这里也置 true（避免预设之后“攻击开/关”显示自相矛盾）。
        BaneConfig.combatMaster = true;
        try {
            BaneConfig.save();
        } catch (Throwable ignored) {
            /* 允许：落盘失败时内存值已生效（下次保存会补） */
        }
        String msg = "[预设] 已切到「" + label(preset) + "」："
                + "防御档=" + (BaneConfig.damageMode == 0 ? "金身" : BaneConfig.damageMode == 1 ? "护盾池" : "关")
                + "，对照模式=" + (BaneConfig.labMode ? "开" : "关")
                + "，攻击距离=" + (int) BaneConfig.attackRange
                + "，全清半径=" + (int) BaneConfig.swordYaHoldPurgeRadius;
        try {
            ActionLedger.record("preset", msg);
        } catch (Throwable ignored) {
            /* 允许：台账失败不影响切换 */
        }
        return msg;
    }

    /** 带聊天栏提示的版本（界面按钮用）。 */
    public static void applyAndTell(Player player, int preset) {
        String msg = apply(preset);
        try {
            if (player != null) {
                player.displayClientMessage(Component.literal("§b[终端禁令]§r " + msg), false);
            }
        } catch (Throwable ignored) {
            /* 允许：提示失败不影响切换 */
        }
        try {
            GuardEvents.reportThrottled("preset" + preset, msg);
        } catch (Throwable ignored) {
            /* 允许：事件提示失败不影响切换 */
        }
    }
}
