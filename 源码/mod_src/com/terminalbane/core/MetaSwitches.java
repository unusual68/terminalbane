package com.terminalbane.core;

/**
 * 【2026-10-20 · O5 配置收敛】六个元开关 —— 首屏只放“总闸”，高级键仍在各自页面。
 *
 * <p>背景：mod 侧 290 个键 / 49 页 / 440 选项，实战前要改十几个键；预设只覆盖了一部分。
 * 这里把最常用的六组做成可逆的总闸：
 * <ul>
 *   <li>攻击：左键 / 挥剑自瞄 / 连锁 / 死卡；</li>
 *   <li>范围：64/128/256 与 16/32/64 两档；</li>
 *   <li>防御：防御总闸 / 金身 / 免死 / 补剑 / 护剑 / 剑契；</li>
 *   <li>世界修复：平台 / 救援 / 虚空放行；</li>
 *   <li>观测：guardPulse / 世界读取 / 世界生成告警；</li>
 *   <li>实验：研究档（labMode）与安全模式（safeMode）的快捷入口在页面按钮里。</li>
 * </ul>
 *
 * <p>只改已有键、不新增键；切换后由界面统一 save。任何一项都可以在各自页面再细调。
 */
public final class MetaSwitches {

    private MetaSwitches() {
    }

    public static boolean combat() {
        return BaneConfig.leftClickKill && BaneConfig.swordSweep
                && BaneConfig.chainKill && BaneConfig.deathCard;
    }

    public static void combat(boolean on) {
        BaneConfig.leftClickKill = on;
        BaneConfig.swordSweep = on;
        BaneConfig.chainKill = on;
        BaneConfig.deathCard = on;
    }

    public static boolean range() {
        return BaneConfig.attackRange >= 48.0D && BaneConfig.specialRange >= 96.0D
                && BaneConfig.sweepLimit >= 128;
    }

    public static void range(boolean on) {
        if (on) {
            BaneConfig.attackRange = 64.0D;
            BaneConfig.specialRange = 128.0D;
            BaneConfig.sweepLimit = 256;
            BaneConfig.swordYaHoldPurgeRadius = 64.0D;
        } else {
            BaneConfig.attackRange = 16.0D;
            BaneConfig.specialRange = 32.0D;
            BaneConfig.sweepLimit = 64;
            BaneConfig.swordYaHoldPurgeRadius = 16.0D;
        }
    }

    public static boolean defense() {
        return BaneConfig.defenseEnabled && BaneConfig.immuneDamage && BaneConfig.immuneDeath
                && BaneConfig.swordRefill && BaneConfig.swordGuard && BaneConfig.swordPact;
    }

    public static void defense(boolean on) {
        BaneConfig.defenseEnabled = on;
        BaneConfig.immuneDamage = on;
        BaneConfig.immuneDeath = on;
        BaneConfig.swordRefill = on;
        BaneConfig.swordGuard = on;
        BaneConfig.swordPact = on;
    }

    public static boolean worldRepair() {
        return BaneConfig.voidPlatformFix && BaneConfig.voidRescue && BaneConfig.voidDescent;
    }

    public static void worldRepair(boolean on) {
        BaneConfig.voidPlatformFix = on;
        BaneConfig.voidRescue = on;
        BaneConfig.voidDescent = on;
    }

    public static boolean diagnostics() {
        return BaneConfig.guardPulseReport && BaneConfig.worldReadGuard && BaneConfig.worldGenGuard;
    }

    public static void diagnostics(boolean on) {
        BaneConfig.guardPulseReport = on;
        BaneConfig.worldReadGuard = on;
        BaneConfig.worldGenGuard = on;
    }

    /** 给首屏/自检用的一行状态。 */
    public static String line() {
        try {
            return "总闸：攻击=" + yn(combat()) + " 范围=" + yn(range()) + " 防御=" + yn(defense())
                    + " 世界修复=" + yn(worldRepair()) + " 观测=" + yn(diagnostics())
                    + "｜" + (BaneConfig.safeMode ? "安全模式" : BaneConfig.labMode ? "研究档" : "实战");
        } catch (Throwable t) {
            return "总闸：读取失败";
        }
    }

    private static String yn(boolean b) {
        return b ? "开" : "关";
    }
}
