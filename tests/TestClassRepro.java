package com.terminalbane.agent;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 通用离线复现：用设备上的真实配置变换任意第三方类，导出结果供 javap 复核。
 *  用法：TestClassRepro &lt;live.properties&gt; &lt;jar&gt; &lt;a/b/C&gt; */
public class TestClassRepro {
    public static void main(String[] args) throws Exception {
        // 【修626-CS】离线复现**不许碰设备**：台账/状态/日志全部改到 /tmp（容器里能直接写设备真实目录）
        String tmp = System.getProperty("tb.ledgerDir", "/tmp/tb-state");
        System.setProperty("tb.ledgerDir", tmp);
        System.setProperty("tb.stateDir", System.getProperty("tb.stateDir", tmp));
        new java.io.File(tmp).mkdirs();
        BootQuiet.markReady("offline-test");   // 【修626-CS】打开就绪门，否则第三方类会被修626/修469推迟（transform ⇒ null）
        AgentConfig cfg = AgentConfig.load(args[0]);
        cfg.enabled = true;
        try { cfg.logFile = tmp + "/agent.log"; } catch (Throwable ignored) { }
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/x.jar"),
                (Certificate[]) null), null);
        String cls = args[2];
        byte[] in = TestWardSealHelper.read(args[1], cls + ".class");
        byte[] out = bt.transform(null, cls, null, pd, in);
        System.out.println("transform ⇒ " + (out == null ? "null（未改写）" : out.length + " 字节（已改写）"));
        System.out.println("takeSealed626 = " + BytecodeEditor.takeSealed626());
        System.out.println("【修626-CS6】" + BytecodeEditor.callFixSummary());
        byte[] t = (out == null) ? in : out;
        String file = "/tmp/out_" + cls.replace('/', '_') + ".class";
        Files.write(Path.of(file), t);
        System.out.println("已写出 " + file);
    }
}
