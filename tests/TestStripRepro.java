package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 离线核对 D1「剥覆写」是否**虚报**：对真实的 YukariList（无任何 LivingEntity 覆写）跑一遍。 */
public class TestStripRepro {
    public static void main(String[] args) throws Exception {
        // 【修626-CS】离线复现**不许碰设备**：台账/状态/日志全部改到 /tmp（容器里能直接写设备真实目录）
        String tmp = System.getProperty("tb.ledgerDir", "/tmp/tb-state");
        System.setProperty("tb.ledgerDir", tmp);
        System.setProperty("tb.stateDir", System.getProperty("tb.stateDir", tmp));
        new java.io.File(tmp).mkdirs();
        AgentConfig cfg = AgentConfig.load(args[0]);
        cfg.enabled = true;
        try { cfg.logFile = tmp + "/agent.log"; } catch (Throwable ignored) { }
        String cls = "net/minecraft/FantasyBoundary/util/YukariList";
        byte[] in = TestWardSealHelper.read(args[1], cls + ".class");
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///mods/FantasyBoundary.jar"), (Certificate[]) null), null);
        System.out.println("wanted(cfg, cls, bytes) = " + OverrideStripper.wanted(cfg, cls, in));
        byte[] out = OverrideStripper.strip(cls, in);
        System.out.println("strip 返回 = " + (out == null ? "null（没删任何方法）" : out.length + " 字节"));
        // 数一下原类里到底有没有那些"死亡链"方法
        org.objectweb.asm.ClassReader cr = new org.objectweb.asm.ClassReader(in);
        final StringBuilder sb = new StringBuilder();
        cr.accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
            @Override
            public org.objectweb.asm.MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                sb.append(n).append(d).append(' ');
                return null;
            }
        }, 0);
        System.out.println("该类实际方法 = " + sb);
    }
}
