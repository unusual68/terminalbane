package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-Q】离线验证：模拟"玩家在用幻想境界物品"（修451 豁免生效）时，显式封印是否仍能落地。 */
public class TestSealOverride {
    public static void main(String[] args) throws Exception {
        byte[] mixin = TestWardSealHelper.read(args[0],
                "net/minecraft/FantasyBoundary/mixin/yukari/LivingEntityMixin.class");
        // 模拟实机场景：玩家身上带着幻想境界的物品 ⇒ mod 上报命名空间 ⇒ 修451 自动豁免
        HeldExempt.set("fantasy_boundary");
        String cls = "net/minecraft/FantasyBoundary/mixin/yukari/LivingEntityMixin";
        System.out.println("未登记显式名单时 SealGate.block = " + SealGate.block(cls, mixin));
        SealGate.setExplicit(java.util.Arrays.asList("net/minecraft/FantasyBoundary/mixin"));
        System.out.println("登记显式名单后 SealGate.block = " + SealGate.block(cls, mixin));
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        cfg.sealClasses.add("net/minecraft/FantasyBoundary/mixin");
        ProtectionDomain pd = new ProtectionDomain(
                new CodeSource(new java.net.URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/x.jar"),
                        (Certificate[]) null), null);
        byte[] out = new BaneTransformer(cfg).transform(null, cls, null, pd, mixin);
        System.out.println("transform 返回 = " + (out == null ? "null（未改写）" : out.length + " 字节"));
        byte[] t = (out == null) ? mixin : out;
        System.out.println("preventHurt 方法体 = " + TestWardSealHelper.bodyOf(t, "yukari$preventHurt"));
    }
}
