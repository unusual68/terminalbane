package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-U】离线验证：就绪前 —— ①点名对手的类 ⇒ 已处理；②无关第三方类 ⇒ 仍推迟（安全策略不倒退）。 */
public class TestPreReady {
    public static void main(String[] args) throws Exception {
        BootQuiet.enabled = true;
        LifeSourceTargets.setReadyFlag("/storage/emulated/0/FCL/tb_never_ready_626u");  // 强制"世界未就绪"
        System.out.println("就绪状态 done() = " + BootQuiet.done() + "（false = 未就绪）");
        String cls = args[1];
        byte[] bytes = TestWardSealHelper.read(args[0], cls + ".class");
        ProtectionDomain modsPd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/x.jar"),
                (Certificate[]) null), null);

        AgentConfig cfgA = new AgentConfig();
        cfgA.enabled = true;
        cfgA.sealClasses.add("net/minecraft/FantasyBoundary/util");   // 命中我方规则 = 防线目标
        byte[] outA = new BaneTransformer(cfgA).transform(null, cls, null, modsPd, bytes);
        System.out.println("① 命中我方规则（防线目标）⇒ transform=" + (outA == null ? "null（被推迟 ✗）" : outA.length + "B（已处理 ✓）"));

        try { Thread.sleep(2300L); } catch (Throwable ignored) {}   // 越过 gameReady 的 2s 缓存窗口
        AgentConfig cfgB = new AgentConfig();
        cfgB.enabled = true;   // 无任何规则命中
        byte[] outB = new BaneTransformer(cfgB).transform(null, cls, null, modsPd, bytes);
        System.out.println("② 无规则命中（无关第三方）⇒ transform=" + (outB == null ? "null（仍推迟 ✓ 安全策略保持）" : outB.length + "B（被改写 ✗ 策略倒退）"));
    }
}
