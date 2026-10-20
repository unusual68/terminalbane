package com.terminalbane.agent;

/** 【接手轮 · 2026-10-17 · 红队加固①】对手特征段抽取（纯判据，离线可跑）。 */
public class TestOpponentTokens {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String what, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("  PASS " + what); }
        else { fail++; System.out.println("  FAIL " + what + " :: " + detail); }
    }

    public static void main(String[] args) {
        // 实机对手：net.minecraft.FantasyBoundary.* ⇒ 特征段 FantasyBoundary
        check("认得伪装包的特征段",
                "FantasyBoundary".equals(OpponentJars.tokenOf("net/minecraft/FantasyBoundary/entity/yukari/Yukari")),
                String.valueOf(OpponentJars.tokenOf("net/minecraft/FantasyBoundary/entity/yukari/Yukari")));
        check("同包代理类也认",
                "FantasyBoundary".equals(OpponentJars.tokenOf("net/minecraft/FantasyBoundary/util/proxy/ProxyInt2ObjectMap")),
                String.valueOf(OpponentJars.tokenOf("net/minecraft/FantasyBoundary/util/proxy/ProxyInt2ObjectMap")));

        // ★绝不能把原版当对手★（否则整个原版会被"全返回"，游戏直接废）
        check("原版 net/minecraft/world/* 不学", OpponentJars.tokenOf("net/minecraft/world/entity/Entity") == null,
                String.valueOf(OpponentJars.tokenOf("net/minecraft/world/entity/Entity")));
        check("原版 net/minecraft/client/* 不学", OpponentJars.tokenOf("net/minecraft/client/Minecraft") == null,
                String.valueOf(OpponentJars.tokenOf("net/minecraft/client/Minecraft")));
        check("原版 net/minecraft/server/* 不学", OpponentJars.tokenOf("net/minecraft/server/MinecraftServer") == null,
                String.valueOf(OpponentJars.tokenOf("net/minecraft/server/MinecraftServer")));
        check("Sponge 框架根段不学", OpponentJars.tokenOf("org/spongepowered/asm/launch/MixinBootstrap") == null,
                String.valueOf(OpponentJars.tokenOf("org/spongepowered/asm/launch/MixinBootstrap")));
        check("非框架前缀不在这里学", OpponentJars.tokenOf("com/erchien/endlesschaos/Content/ModRender") == null,
                String.valueOf(OpponentJars.tokenOf("com/erchien/endlesschaos/Content/ModRender")));

        // 边界
        check("段太短不算", OpponentJars.tokenOf("net/minecraft/ab/C") == null,
                String.valueOf(OpponentJars.tokenOf("net/minecraft/ab/C")));
        // 内部类的 `$` 在**类名**段、不在包段 ⇒ 包段 FantasyBoundary 仍应被认出
        check("内部类不影响特征段", "FantasyBoundary".equals(OpponentJars.tokenOf("net/minecraft/FantasyBoundary/X$Y")),
                String.valueOf(OpponentJars.tokenOf("net/minecraft/FantasyBoundary/X$Y")));
        check("三字母段不算（子串匹配会误伤）", OpponentJars.tokenOf("net/minecraft/asm/Xyz") == null,
                String.valueOf(OpponentJars.tokenOf("net/minecraft/asm/Xyz")));
        check("null/空串安全", OpponentJars.tokenOf(null) == null && OpponentJars.tokenOf("") == null, "n/a");

        System.out.println("== 对手特征段：通过 " + pass + " / 失败 " + fail + " ==");
        System.exit(fail == 0 ? 0 : 1);
    }
}
