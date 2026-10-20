package com.terminalbane.agent;

import java.security.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.zip.*;

/** 【修626-AC】对照基准：逐个关闭我方特性，找出启动期真正的开销。 */
public class TestPerf2 {
    public static void main(String[] args) throws Exception {
        List<byte[]> cs = new ArrayList<byte[]>();
        ZipFile zf = new ZipFile(args[0]);
        try {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && cs.size() < 200) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.endsWith(".class") || !n.startsWith("net/minecraft/")) continue;
                if (e.getSize() <= 0 || e.getSize() > 400_000) continue;
                cs.add(TestWardSealHelper.read(args[0], n));
            }
        } finally { zf.close(); }
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        run("A 全关（enabled=false）", cs, pd, 0);
        run("B 仅 enabled=true", cs, pd, 1);
        run("C + 反向点名", cs, pd, 2);
        run("D + 前缀封印规则", cs, pd, 3);
        run("E 全开（含点名范围）", cs, pd, 4);
    }

    private static void run(String label, List<byte[]> cs, ProtectionDomain pd, int level) throws Exception {
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = level >= 1;
        cfg.autoSealInjected = level >= 2;
        cfg.stripOverridesAuto = level >= 4;
        cfg.preReadyDefense = level >= 4;
        if (level >= 3) cfg.sealMethods.add("yukari$*");
        if (level < 4) { cfg.onlyDrillScope = false; cfg.mixinGuard = false; cfg.autoScope = false; }
        BaneTransformer bt = new BaneTransformer(cfg);
        long t0 = System.nanoTime();
        for (byte[] b : cs) bt.transform(null, "net/minecraft/world/entity/animal/Cow", null, pd, b);
        double ms = (System.nanoTime() - t0) / 1e6;
        System.out.printf("%-22s %8.1f ms  (%.3f ms/类)%n", label, ms, ms / cs.size());
    }
}
