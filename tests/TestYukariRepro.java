package com.terminalbane.agent;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/**
 * 离线复现 2026-10-12 11:36 / 18:36 两次实机崩溃：
 *
 * <pre>
 * NPE: Cannot invoke "java.util.Set.isEmpty()" because the return value of
 *      "net.minecraft.FantasyBoundary.util.YukariList.getTrackedBackup()" is null
 *   at net.minecraft.FantasyBoundary.item.YukariSummonerItem.m_7373_(YukariSummonerItem.java:54)
 * </pre>
 *
 * 用法：java ... com.terminalbane.agent.TestYukariRepro &lt;live.properties&gt; &lt;fantasyboundary.jar&gt;
 * 判据：getTrackedBackup 的真实方法体是否被改成「恒返回 null」；以及 takeSealed626() 里
 *      是否**把没真正封印的方法也记成已封**（台账虚报）。
 */
public class TestYukariRepro {

    private static final String CLS = "net/minecraft/FantasyBoundary/util/YukariList";
    private static final String[] METHODS = {
            "register", "unregister", "updateBackup", "getTrackedBackup", "hasBackupForUUID"
    };

    public static void main(String[] args) throws Exception {
        // 【修626-CS】离线复现**不许碰设备**：台账/状态/日志全部改到 /tmp（容器里能直接写设备真实目录）
        String tmp = System.getProperty("tb.ledgerDir", "/tmp/tb-state");
        System.setProperty("tb.ledgerDir", tmp);
        System.setProperty("tb.stateDir", System.getProperty("tb.stateDir", tmp));
        new java.io.File(tmp).mkdirs();
        AgentConfig cfg = AgentConfig.load(args[0]);
        cfg.enabled = true;
        try { cfg.logFile = tmp + "/agent.log"; } catch (Throwable ignored) { }
        System.out.println("配置：sealClasses=" + cfg.sealClasses);
        System.out.println("配置：refSealOpponents=" + cfg.refSealOpponents
                + "｜sealMethods=" + cfg.sealMethods);
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/FantasyBoundary.jar"),
                (Certificate[]) null), null);
        byte[] in = TestWardSealHelper.read(args[1], CLS + ".class");
        byte[] out = bt.transform(null, CLS, null, pd, in);
        System.out.println("transform ⇒ " + (out == null ? "null（未改写）" : out.length + " 字节（已改写）"));
        System.out.println("（台账已在上面由 [修626-P 前缀封印] 行打印；这里再取一次应为空）" + BytecodeEditor.takeSealed626());
        byte[] t = (out == null) ? in : out;
        System.out.println("---- 实际方法体（BIPUSH 之类 = 恒返回默认值）----");
        for (String m : METHODS) {
            System.out.println("  " + m + " ⇒ " + TestWardSealHelper.bodyOf(t, m));
        }
        Files.write(Path.of("/tmp/yukari_out.class"), t);
        System.out.println("（已写出 /tmp/yukari_out.class 供 javap 复核）");
        // 【修626-CS 回归判据】引用/容器类返回的方法**绝不能**被改成 aconst_null; areturn
        String body = TestWardSealHelper.bodyOf(t, "getTrackedBackup");
        if (body.contains("1 176") || body.trim().equals("1")) {
            System.out.println("❌ FAIL：getTrackedBackup 被封成 aconst_null; areturn ⇒ 消费方必 NPE");
            System.exit(1);
        }
        System.out.println("✅ PASS：getTrackedBackup 未被封（容器类返回值保护生效）");
    }
}
