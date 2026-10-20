package com.terminalbane.agent;

import java.util.*;
import java.util.zip.*;
import java.security.*;
import java.security.cert.Certificate;

/** 【修626-CS10】量"进世界"的真实代价：用**设备当前配置**逐类跑一遍变换，算 ms/类 并外推到 4 万类。 */
public class TestPerfLive {

    public static void main(String[] args) throws Exception {
        BootQuiet.markReady("offline-perf");
        AgentConfig cfg = AgentConfig.load(args[0]);
        cfg.enabled = true;
        System.out.println("配置=" + args[0] + "｜调用点修复=" + cfg.callFixes.size()
                + "｜interfereRules=" + cfg.interfereRules + "｜封印规则=" + cfg.sealClasses.size() + "类/"
                + cfg.sealMethods.size() + "方法｜sealTargets=" + cfg.sealTargets.size());

        List<String> names = new ArrayList<String>();
        List<byte[]> cs = new ArrayList<byte[]>();
        ZipFile zf = new ZipFile(args[1]);
        try {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && cs.size() < 200) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.endsWith(".class") || !n.startsWith("net/minecraft/")) continue;
                if (e.getSize() <= 0 || e.getSize() > 400_000) continue;
                names.add(n.substring(0, n.length() - 6));
                cs.add(TestWardSealHelper.read(args[1], n));
            }
        } finally {
            zf.close();
        }
        // 原版模块的保护域（与实机一致：非 /mods/）
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/1.20.1-Forge580.jar"),
                (Certificate[]) null), null, TestPerfLive.class.getClassLoader(), null);

        BaneTransformer bt = new BaneTransformer(cfg);
        for (int i = 0; i < 20 && i < cs.size(); i++) bt.transform(null, names.get(i), null, pd, cs.get(i)); // 预热

        long t0 = System.nanoTime();
        int modified = 0;
        for (int i = 0; i < cs.size(); i++) {
            byte[] out = bt.transform(null, names.get(i), null, pd, cs.get(i));
            if (out != null && out != cs.get(i)) modified++;
        }
        double ms = (System.nanoTime() - t0) / 1e6;
        System.out.printf("类数=%d｜被改写=%d｜总耗时=%.0fms ⇒ %.3f ms/类 ⇒ 4 万类约 %.0f 秒%n",
                cs.size(), modified, ms, ms / cs.size(), ms / cs.size() * 40000 / 1000.0);
        System.out.println(BytecodeEditor.callFixSummary());
    }
}
