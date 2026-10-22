package com.terminalbane.agent;

import org.objectweb.asm.*;

/** 【修626-AQ】离线验证：合法/依赖缺失 ⇒ 放行；真·非法字节 ⇒ 否决。 */
public class TestPreSealVerify {
    public static void main(String[] args) throws Exception {
        AgentConfig cfg = new AgentConfig();
        cfg.preSealVerify = true;
        ClassLoader cl = TestPreSealVerify.class.getClassLoader();

        byte[] cow = TestWardSealHelper.read(args[0], "net/minecraft/world/entity/animal/Cow.class");
        boolean ok1 = PreSealVerify.ok(cfg, cl, "net/minecraft/world/entity/animal/Cow", cow);
        System.out.println("① 合法但依赖不在本测试加载器（Cow）⇒ ok = " + ok1
                + "（应 true：解析不到**不算**字节错误）");

        byte[] bad = badClass();
        boolean ok2 = PreSealVerify.ok(cfg, cl, "com/bad/Broken628", bad);
        System.out.println("② 真·非法字节（int 当引用返回）⇒ ok = " + ok2 + "（应 false）");
        boolean ok3 = PreSealVerify.ok(cfg, cl, "com/bad/Broken628", bad);
        System.out.println("③ 再查一次（命中缓存）⇒ ok = " + ok3 + "（应仍 false）");
        // 【2026-10-21 · 评审 P1-1】★多方法反例★：合法方法 a() 在前、非法方法 m() 在后。
        //   旧实现只解析第一个方法就 break ⇒ 这里会误判 true；新实现必须 false。
        byte[] multi = badMultiClass();
        boolean ok4 = PreSealVerify.ok(cfg, cl, "com/bad/BrokenMulti628", multi);
        System.out.println("④ 多方法：a() 合法 + m() 非法 ⇒ ok = " + ok4 + "（应 false）");
        System.out.println(PreSealVerify.summary());
        if (!ok1 || ok2 || ok3 || ok4) {
            System.out.println("FAIL: PreSealVerify 结果不符合预期");
            System.exit(1);
        }
        System.out.println("PASS: PreSealVerify 4/4");
    }

    private static byte[] badMultiClass() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "com/bad/BrokenMulti628", null, "java/lang/Object", null);
        MethodVisitor a = cw.visitMethod(Opcodes.ACC_PUBLIC, "a", "()V", null, null);
        a.visitCode();
        a.visitInsn(Opcodes.RETURN);
        a.visitMaxs(0, 1);
        a.visitEnd();
        MethodVisitor m = cw.visitMethod(Opcodes.ACC_PUBLIC, "m", "()Ljava/lang/String;", null, null);
        m.visitCode();
        m.visitInsn(Opcodes.ICONST_0);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(1, 1);
        m.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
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
