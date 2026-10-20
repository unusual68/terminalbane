package com.terminalbane.agent;
import java.security.*;
import java.security.cert.Certificate;
/** 【修626-BF】回归②：**整类封印**宿主类时，m_8099_(defineSynchedData) 必须被留下（实机崩溃场景）。 */
public class TestSealShield2 {
    public static void main(String[] a) throws Exception {
        byte[] le = TestWardSealHelper.read(a[0], "net/minecraft/world/entity/LivingEntity.class");
        String before = TestWardSealHelper.bodyOf(le, "m_8099_");
        AgentConfig cfg = new AgentConfig(); cfg.enabled = true;
        cfg.sealClasses.add("net/minecraft/world/entity/LivingEntity");   // 整类封印
        NeverTouch.load(cfg);
        SealGate.setExplicit(cfg.sealClasses);                            // 走"显式点名"通道
        ProtectionDomain pd = new ProtectionDomain(
                new CodeSource(new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        byte[] out = new BaneTransformer(cfg).transform(null, "net/minecraft/world/entity/LivingEntity", null, pd, le);
        String after8099 = out == null ? "（未改写）" : TestWardSealHelper.bodyOf(out, "m_8099_");
        String afterTick = out == null ? "（未改写）" : TestWardSealHelper.bodyOf(out, "m_8119_");
        String beforeTick = TestWardSealHelper.bodyOf(le, "m_8119_");
        System.out.println("改写发生 = " + (out != null));
        System.out.println("m_8099_ 保持不变（期望 true）：" + before.equals(after8099));
        System.out.println("m_8119_（tick）被改（期望 true）：" + !beforeTick.equals(afterTick));
        System.out.println("禁封计数 = " + SealShield.summary());
    }
}
