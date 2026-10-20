package com.terminalbane.agent;

import org.objectweb.asm.*;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 测试辅助：给 LivingEntity 注入假 handler / 读方法体 / 读 jar 条目。 */
public class TestWardSealHelper {
    public static byte[] injectedLivingEntity(String srgJar) throws Exception {
        return addHandler(read(srgJar, "net/minecraft/world/entity/LivingEntity.class"));
    }
    /** 【修626-AC】注入两个 handler（模拟真实 mixin 在一个宿主类上挂多个 handler）。 */
    public static byte[] injectedLivingEntityTwo(String srgJar) throws Exception {
        byte[] one = read(srgJar, "net/minecraft/world/entity/LivingEntity.class");
        org.objectweb.asm.ClassReader cr = new org.objectweb.asm.ClassReader(one);
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cr.accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, cw) {
            @Override
            public void visitEnd() {
                org.objectweb.asm.MethodVisitor a = cv.visitMethod(org.objectweb.asm.Opcodes.ACC_PRIVATE,
                        "yukari$preventHurt",
                        "(Lnet/minecraft/world/damagesource/DamageSource;F)Z", null, null);
                a.visitCode();
                a.visitInsn(org.objectweb.asm.Opcodes.ICONST_1);
                a.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
                a.visitMaxs(1, 3);
                a.visitEnd();
                org.objectweb.asm.MethodVisitor b = cv.visitMethod(org.objectweb.asm.Opcodes.ACC_PRIVATE,
                        "yukari$preventDie",
                        "(Lnet/minecraft/world/damagesource/DamageSource;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V",
                        null, null);
                b.visitCode();
                b.visitInsn(org.objectweb.asm.Opcodes.RETURN);
                b.visitMaxs(0, 3);
                b.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }

    public static byte[] addHandler(byte[] le) {
        ClassReader cr = new ClassReader(le);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public void visitEnd() {
                MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PRIVATE, "yukari$preventHurt",
                        "(Lnet/minecraft/world/damagesource/DamageSource;F)Z", null, null);
                mv.visitCode();
                mv.visitInsn(Opcodes.ICONST_1);
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitMaxs(1, 3);
                mv.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }

    public static String bodyOf(byte[] clazz, final String want) {
        final StringBuilder sb = new StringBuilder();
        new ClassReader(clazz).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int acc, String name, String desc, String sig, String[] ex) {
                if (!want.equals(name)) {
                    return null;
                }
                sb.append("[").append(acc).append(" ").append(desc).append("] ");
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitInsn(int op) { sb.append(op).append(' '); }
                    @Override public void visitIntInsn(int op, int v) { sb.append(op).append('/').append(v).append(' '); }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return sb.length() == 0 ? "（没找到该方法）" : sb.toString();
    }

    public static byte[] read(String jar, String entry) throws Exception {
        ZipFile zf = new ZipFile(jar);
        try {
            ZipEntry ze = zf.getEntry(entry);
            InputStream in = zf.getInputStream(ze);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            return bos.toByteArray();
        } finally {
            zf.close();
        }
    }

}
