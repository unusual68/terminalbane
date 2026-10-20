package com.terminalbane.agent;
import java.security.*; import java.security.cert.Certificate; import java.util.*; import java.util.zip.*;
public class TestPerfD {
    public static void main(String[] a) throws Exception {
        List<byte[]> cs = new ArrayList<byte[]>();
        ZipFile zf = new ZipFile(a[0]);
        try { Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && cs.size() < 150) { ZipEntry e = en.nextElement(); String n = e.getName();
                if (!n.endsWith(".class") || !n.startsWith("net/minecraft/")) continue;
                if (e.getSize() <= 0 || e.getSize() > 400_000) continue;
                cs.add(TestWardSealHelper.read(a[0], n)); } } finally { zf.close(); }
        for (boolean verify : new boolean[]{false, true}) {
            AgentConfig cfg = new AgentConfig(); cfg.enabled = true; cfg.preSealVerify = verify;
            cfg.sealMethods.add("yukari$*"); cfg.sealClasses.add("net/minecraft/world/entity/animal/Cow");
            BaneTransformer bt = new BaneTransformer(cfg);
            ProtectionDomain pd = new ProtectionDomain(new CodeSource(new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
            long t0 = System.nanoTime(); long sealed = 0;
            for (byte[] b : cs) { byte[] o = bt.transform(null, "net/minecraft/world/entity/animal/Cow", null, pd, b); if (o != null) sealed++; }
            double ms = (System.nanoTime() - t0) / 1e6;
            System.out.printf("preSealVerify=%-5s ⇒ %.0f ms / %d 类（改写 %d 个）｜%.2f ms/类%n", verify, ms, cs.size(), sealed, ms / cs.size());
        }
    }
}
