package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-V】离线验证 A1 封印对账单 + A2 防线自检。 */
public class TestSealAudit {
    public static void main(String[] args) throws Exception {
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        cfg.sealClasses.add("net/minecraft/FantasyBoundary/util");
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/x.jar"),
                (Certificate[]) null), null);
        String[] todo = {
                "net/minecraft/FantasyBoundary/util/ServerTickHandler",
                "net/minecraft/FantasyBoundary/util/YukariBackup",
                "net/minecraft/FantasyBoundary/mixin/yukari/LivingEntityMixin"   // 不在名单里 ⇒ 应出现在"未封到/未见到"
        };
        for (String cls : todo) {
            byte[] b = TestWardSealHelper.read(args[0], cls + ".class");
            byte[] out = bt.transform(null, cls, null, pd, b);
            System.out.println("  " + cls + " ⇒ " + (out == null ? "未改写" : out.length + "B"));
        }
        System.out.println();
        System.out.println(SealAudit.report(cfg));
        System.out.println(SealAudit.selfCheck(cfg));
    }
}
