package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-S】离线验证"世界未就绪（就绪前加载）"时封印能否落地。 */
public class TestPrereadySeal {
    public static void main(String[] args) throws Exception {
        BootQuiet.enabled = true;
        System.out.println("BootQuiet.done() = " + BootQuiet.done() + "（应为 false = 未就绪）");
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        cfg.sealClasses.add("net/minecraft/FantasyBoundary/mixin");
        BaneTransformer bt = new BaneTransformer(cfg);
        SealGate.setExplicit(cfg.sealClasses);
        HeldExempt.set("fantasy_boundary");   // 模拟玩家在用（修451 场景；总闸已关）
        System.out.println("heldExempt = " + cfg.heldExempt + "（应 false = 已取消）");

        // ① 对手的 mixin 类（来自 mods/）
        byte[] mixin = TestWardSealHelper.read(args[0],
                "net/minecraft/FantasyBoundary/mixin/yukari/LivingEntityMixin.class");
        ProtectionDomain modsPd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/x.jar"),
                (Certificate[]) null), null);
        byte[] out1 = bt.transform(null, "net/minecraft/FantasyBoundary/mixin/yukari/LivingEntityMixin", null, modsPd, mixin);
        System.out.println("① mixin 类：transform=" + (out1 == null ? "null" : out1.length + "B")
                + " preventHurt=" + TestWardSealHelper.bodyOf(out1 == null ? mixin : out1, "yukari$preventHurt"));

        // ② 原版宿主类（给 LivingEntity 注入假 handler；来源=游戏 jar ⇒ 非 mods）
        byte[] le = TestWardSealHelper.injectedLivingEntity(args[1]);
        ProtectionDomain apkPd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        byte[] out2 = bt.transform(null, "net/minecraft/world/entity/LivingEntity", null, apkPd, le);
        System.out.println("② 原版宿主：transform=" + (out2 == null ? "null（未改写）" : out2.length + "B")
                + " preventHurt=" + TestWardSealHelper.bodyOf(out2 == null ? le : out2, "yukari$preventHurt"));
    }
}
