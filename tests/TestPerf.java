package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.*;
import java.util.zip.*;

/** 【修626-AC】性能对照：优化后的变换（字节级扫描）vs 旧做法（整类转 String 再 indexOf）。 */
public class TestPerf {
    public static void main(String[] args) throws Exception {
        List<byte[]> classes = new ArrayList<byte[]>();
        ZipFile zf = new ZipFile(args[0]);
        try {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && classes.size() < 200) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.endsWith(".class") || !n.startsWith("net/minecraft/")) continue;
                if (e.getSize() <= 0 || e.getSize() > 400_000) continue;
                byte[] b = TestWardSealHelper.read(args[0], n);
                classes.add(b);
            }
        } finally { zf.close(); }
        System.out.println("样本类数=" + classes.size());

        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        cfg.modsDir = "/tmp/mods";
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);

        long t0 = System.nanoTime();
        int n = 0;
        for (byte[] b : classes) {
            bt.transform(null, "net/minecraft/world/entity/animal/Cow", null, pd, b);
            n++;
        }
        long t1 = System.nanoTime();
        double newMs = (t1 - t0) / 1e6;

        // 旧做法：每类都 new String(整类) + indexOf
        long t2 = System.nanoTime();
        int hits = 0;
        for (byte[] b : classes) {
            String hay = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (hay.indexOf("yukari$") >= 0) hits++;
        }
        long t3 = System.nanoTime();
        double oldMs = (t3 - t2) / 1e6;

        System.out.printf("优化后 transform：%.1f ms（%.3f ms/类）%n", newMs, newMs / Math.max(1, n));
        System.out.printf("旧做法（整类转 String）：%.1f ms（%.3f ms/类）%n", oldMs, oldMs / Math.max(1, n));
        System.out.printf("=> 单类省（正数=优化后更快） %.3f ms；按 4 万个类估算，省（正数=优化后更快） %.1f 秒%n",
            (oldMs - newMs) / Math.max(1, n), (oldMs - newMs) / Math.max(1, n) * 40000 / 1000.0);
    }
}
