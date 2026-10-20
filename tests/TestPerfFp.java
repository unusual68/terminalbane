package com.terminalbane.agent;
import java.util.*; import java.util.zip.*;
/** 量"指纹追封"的单价：Fingerprints.matches 对每个类都会跑一次 ASM 解析。 */
public class TestPerfFp {
    public static void main(String[] a) throws Exception {
        List<byte[]> cs = new ArrayList<byte[]>();
        ZipFile zf = new ZipFile(a[0]);
        try { Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements() && cs.size() < 300) { ZipEntry e = en.nextElement(); String n = e.getName();
                if (!n.endsWith(".class") || !n.startsWith("net/minecraft/")) continue;
                if (e.getSize() <= 0 || e.getSize() > 300_000) continue;
                cs.add(TestWardSealHelper.read(a[0], n)); } } finally { zf.close(); }
        Fingerprints.record(java.util.Arrays.asList("整类:checkYukariStatus", "整类:killYukariEnemy",
                "整类:killAllEntities", "整类:restoreProxy"));
        for (int i = 0; i < 30 && i < cs.size(); i++) Fingerprints.matches("warm" + i, cs.get(i));
        long t0 = System.nanoTime(); int n = 0;
        for (int i = 0; i < cs.size(); i++) { Fingerprints.matches("net/minecraft/world/entity/animal/Cow", cs.get(i)); n++; }
        double ms = (System.nanoTime() - t0) / 1e6;
        System.out.printf("指纹匹配单价：%.3f ms/类 ⇒ 4 万个类约 %.0f 秒%n", ms / n, ms / n * 40000 / 1000.0);
    }
}
