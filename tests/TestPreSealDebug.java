package com.terminalbane.agent;

import java.lang.invoke.*;
import java.lang.reflect.*;

/** 排查：为什么 PreSealVerify.ok 没把 VerifyError 逼出来。 */
public class TestPreSealDebug {
    public static void main(String[] a) throws Exception {
        AgentConfig cfg = new AgentConfig();
        cfg.preSealVerify = true;
        byte[] bad = badClass();
        System.out.println("ok() = " + PreSealVerify.ok(cfg, TestPreSealDebug.class.getClassLoader(), "com/bad/Broken629", bad));

        // 内联复现（与 ok() 同样的步骤）
        ClassLoader parent = TestPreSealDebug.class.getClassLoader();
        ClassLoader iso = new ClassLoader(parent) {
            Class<?> define(String n, byte[] x) { return defineClass(n, x, 0, x.length); }
        };
        Class<?> c;
        try {
            Method m = iso.getClass().getDeclaredMethod("define", String.class, byte[].class);
            m.setAccessible(true);
            c = (Class<?>) m.invoke(iso, "com.bad.Broken629", bad);
            System.out.println("内联 define 成功: " + c);
        } catch (Throwable t) {
            System.out.println("内联 define 抛: " + chain(t));
            return;
        }
        for (Method m2 : c.getDeclaredMethods()) {
            MethodType mt = MethodType.methodType(m2.getReturnType(), m2.getParameterTypes());
            System.out.println("  解析 " + m2.getName() + mt + " static=" + Modifier.isStatic(m2.getModifiers()));
            try {
                MethodHandles.publicLookup().findVirtual(c, m2.getName(), mt);
                System.out.println("  ⇒ 通过（未触发校验）");
            } catch (Throwable t) {
                System.out.println("  ⇒ 抛: " + chain(t));
            }
        }
    }

    private static String chain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        Throwable x = t;
        for (int i = 0; i < 6 && x != null; i++) { sb.append(x.getClass().getName()).append(" ← "); x = x.getCause(); }
        return sb.toString();
    }

    private static byte[] badClass() {
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC, "com/bad/Broken629", null, "java/lang/Object", null);
        org.objectweb.asm.MethodVisitor mv = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "m", "()Ljava/lang/String;", null, null);
        mv.visitCode(); mv.visitInsn(org.objectweb.asm.Opcodes.ICONST_0); mv.visitInsn(org.objectweb.asm.Opcodes.ARETURN); mv.visitMaxs(1, 1); mv.visitEnd(); cw.visitEnd();
        return cw.toByteArray();
    }
}
