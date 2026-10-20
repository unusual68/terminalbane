package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-AA】离线验证反向点名：配置里不写前缀，看能否反查到点名 jar 并当场封印。 */
public class TestReverse {
    public static void main(String[] args) throws Exception {
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.modsDir = "/tmp/mods";                       // 含 x.jar（= 对手 jar 的副本）
        System.out.println("配置里的封印规则（应为空）=" + cfg.sealMethods);
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain apk = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        byte[] le = TestWardSealHelper.injectedLivingEntityTwo(args[0]);   // 注入两个 yukari$ handler
        byte[] out = bt.transform(null, "net/minecraft/world/entity/LivingEntity", null, apk, le);
        System.out.println("transform=" + (out == null ? "null（未改写）" : out.length + "B"));
        System.out.println("handler 方法体=" + TestWardSealHelper.bodyOf(out == null ? le : out, "yukari$preventHurt")
                + "   （3 172 = ICONST_0;IRETURN = 已封成空壳）");
        System.out.println("学习后的规则=" + cfg.sealMethods);
        System.out.println(InjectReverse.summary());
    }
}
