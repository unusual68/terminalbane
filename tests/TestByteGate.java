package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-S】离线验证"字节判据"：就绪前 + 不在 VANILLA_WATCH 的原版类，注入 handler 后应也能封。 */
public class TestByteGate {
    public static void main(String[] args) throws Exception {
        BootQuiet.enabled = true;
        System.out.println("就绪状态 done() = " + BootQuiet.done() + "（false = 未就绪）");
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain apk = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        String[] targets = {
                "net/minecraft/world/entity/animal/Cow",       // 不在 VANILLA_WATCH 里
                "net/minecraft/world/entity/LivingEntity"      // 在名单里
        };
        for (String t : targets) {
            byte[] base = TestWardSealHelper.read(args[0], t + ".class");
            byte[] inj = TestWardSealHelper.addHandler(base);
            byte[] out = bt.transform(null, t, null, apk, inj);
            System.out.println((out == null ? "❌ 未改写 " : "✅ 已改写 " + out.length + "B ")
                    + t + " ｜ handler=" + TestWardSealHelper.bodyOf(out == null ? inj : out, "yukari$preventHurt"));
        }
    }
}
