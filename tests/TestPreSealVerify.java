package com.terminalbane.agent;

import org.objectweb.asm.*;

/** 【修626-AQ】离线验证：合法/依赖缺失 ⇒ 放行；真·非法字节 ⇒ 否决。 */
public class TestPreSealVerify {
    public static void main(String[] args) throws Exception {
        AgentConfig cfg = new AgentConfig();
        cfg.preSealVerify = true;
        ClassLoader cl = TestPreSealVerify.class.getClassLoader();

        byte[] cow = TestWardSealHelper.read(args[0], "net/minecraft/world/entity/animal/Cow.class");
        System.out.println("① 合法但依赖不在本测试加载器（Cow）⇒ ok = "
                + PreSealVerify.ok(cfg, cl, "net/minecraft/world/entity/animal/Cow", cow)
                + "（应 true：解析不到**不算**字节错误）");

        byte[] bad = badClass();
        System.out.println("② 真·非法字节（int 当引用返回）⇒ ok = "
                + PreSealVerify.ok(cfg, cl, "com/bad/Broken628", bad) + "（应 false）");
        System.out.println("③ 再查一次（命中缓存）⇒ ok = "
                + PreSealVerify.ok(cfg, cl, "com/bad/Broken628", bad) + "（应仍 false）");
        System.out.println(PreSealVerify.summary());
    }

    private static byte[] badClass() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "com/bad/Broken628", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "m", "()Ljava/lang/String;", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.ICONST_0);          // ★ int 当引用返回 ⇒ VerifyError
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }
}
