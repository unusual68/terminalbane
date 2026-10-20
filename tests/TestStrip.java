package com.terminalbane.agent;

import org.objectweb.asm.*;
import java.util.*;

/** 【修626-W D1】离线验证：剥掉 Yukari 的死亡链覆写，且构造函数/tick 完好。 */
public class TestStrip {
    public static void main(String[] args) throws Exception {
        byte[] in = TestWardSealHelper.read(args[0], "net/minecraft/FantasyBoundary/entity/yukari/Yukari.class");
        List<String> before = names(in);
        System.out.println("原始：" + before.size() + " 个方法");
        byte[] out = OverrideStripper.strip("net/minecraft/FantasyBoundary/entity/yukari/Yukari", in);
        System.out.println("剥离结果：" + (out == null ? "null（没删到）" : out.length + "B"));
        List<String> after = names(out == null ? in : out);
        int gone = 0;
        for (String w : OverrideStripper.DEATH_CHAIN) {
            boolean still = after.contains(w);
            if (!still) gone++;
            System.out.println((still ? "❌ 仍在 " : "✅ 已删 ") + w);
        }
        System.out.println("共删 " + gone + "/" + OverrideStripper.DEATH_CHAIN.length
                + "｜构造器仍在：" + after.contains("<init>")
                + "｜tick 仍在：" + after.contains("m_8119_")
                + "｜剩余方法 " + after.size());
    }

    private static List<String> names(byte[] b) {
        final List<String> l = new ArrayList<String>();
        new ClassReader(b).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                l.add(n);
                return null;
            }
        }, ClassReader.SKIP_CODE);
        return l;
    }
}
