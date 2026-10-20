package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-Q】离线验证：把对手的 mixin 类（LivingEntityMixin）按封印名单整类封印后，注入的 handler 是否变空壳。 */
public class TestMixinSeal {
    public static void main(String[] args) throws Exception {
        String jar = args[0];
        byte[] mixin = TestWardSealHelper.read(jar, "net/minecraft/FantasyBoundary/mixin/yukari/LivingEntityMixin.class");
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        cfg.sealClasses.add("net/minecraft/FantasyBoundary/mixin");
        System.out.println("封印类名 = " + cfg.sealClasses);
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain pd = new ProtectionDomain(
                new CodeSource(new java.net.URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/x.jar"),
                        (Certificate[]) null), null);
        byte[] out = bt.transform(null, "net/minecraft/FantasyBoundary/mixin/yukari/LivingEntityMixin", null, pd, mixin);
        System.out.println("transform 返回 = " + (out == null ? "null" : out.length + " 字节"));
        byte[] t = (out == null) ? mixin : out;
        System.out.println("preventHurt 方法体 = " + TestWardSealHelper.bodyOf(t, "yukari$preventHurt"));
        System.out.println("preventDie  方法体 = " + TestWardSealHelper.bodyOf(t, "yukari$preventDie"));
    }
}
