package com.terminalbane.agent;
import java.util.*; import java.util.zip.*; import org.objectweb.asm.*;
/** 直接量"封印前校验(D)"的单价：对改写后的字节逐个做隔离加载+链接校验。 */
public class TestPerfD2 {
    public static void main(String[] a) throws Exception {
        List<byte[]> mods = new ArrayList<byte[]>();
        ZipFile zf = new ZipFile(a[0]);
        try { Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && mods.size() < 120) { ZipEntry e = en.nextElement(); String n = e.getName();
                if (!n.endsWith(".class") || !n.startsWith("net/minecraft/")) continue;
                if (e.getSize() <= 0 || e.getSize() > 300_000) continue;
                byte[] b = TestWardSealHelper.read(a[0], n);
                ClassReader cr = new ClassReader(b); ClassWriter cw = new ClassWriter(0);
                cr.accept(cw, 0);            // 等价于"改写后"的合法字节
                mods.add(cw.toByteArray()); } } finally { zf.close(); }
        AgentConfig cfg = new AgentConfig(); cfg.preSealVerify = true;
        ClassLoader cl = TestPerfD2.class.getClassLoader();
        // 预热
        for (int i = 0; i < 20 && i < mods.size(); i++) PreSealVerify.ok(cfg, cl, "warm/" + i, mods.get(i));
        long t0 = System.nanoTime(); int n = 0;
        for (int i = 0; i < mods.size(); i++) { PreSealVerify.ok(cfg, cl, "c/" + i, mods.get(i)); n++; }
        double ms = (System.nanoTime() - t0) / 1e6;
        System.out.printf("D(封印前校验) 单价：%.2f ms/类（样本 %d，总 %.0f ms）%n", ms / Math.max(1, n), n, ms);
    }
}
