package com.terminalbane.agent;

import org.objectweb.asm.*;
import java.util.*;

/** 【修626-AM】离线验证：把对手的重建机类**改名**，指纹能否认出来；原版类不应误命中。 */
public class TestFingerprint {
    public static void main(String[] args) throws Exception {
        String target = "net/minecraft/FantasyBoundary/util/ServerTickHandler";
        byte[] orig = TestWardSealHelper.read(args[0], target + ".class");
        List<String> names = new ArrayList<String>();
        new ClassReader(orig).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                names.add("整类:" + n);   // 模拟"我们整类封印时留下的方法名留痕"
                return null;
            }
        }, ClassReader.SKIP_CODE);
        System.out.println("记录指纹（来自 " + target + " 的方法名）=" + names);
        Fingerprints.record(names);

        byte[] renamed = rename(orig, "com/unknown/Restorer626");
        System.out.println("改名类（com.unknown.Restorer626）指纹命中 = "
                + Fingerprints.matches("com/unknown/Restorer626", renamed));

        String[] controls = {"net/minecraft/world/entity/LivingEntity", "net/minecraft/world/entity/animal/Cow"};
        for (String c : controls) {
            byte[] b = TestWardSealHelper.read(args[1], c + ".class");
            System.out.println("对照 " + c + " 命中 = " + Fingerprints.matches(c, b) + "（应为 false）");
        }
    }

    private static byte[] rename(byte[] in, String newName) {
        ClassReader cr = new ClassReader(in);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public void visit(int v, int acc, String name, String sig, String sup, String[] itf) {
                super.visit(v, acc, newName, sig, sup, itf);
            }
        }, 0);
        return cw.toByteArray();
    }
}
