package com.terminalbane.agent;

import org.objectweb.asm.*;
import java.io.InputStream;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 【修626-P】离线复现：给 LivingEntity 注入一个 `yukari$preventHurt` handler，看我们的变换器封不封它。 */
public class TestWardSeal {
    public static void main(String[] args) throws Exception {
        byte[] le = read(args[0], "net/minecraft/world/entity/LivingEntity.class");
        System.out.println("LivingEntity 原始字节 = " + le.length);
        byte[] injected = addHandler(le);
        System.out.println("注入假 handler 后 = " + injected.length);
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        System.out.println("sealMethods = " + cfg.sealMethods);
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain pd = new ProtectionDomain(
                new CodeSource(new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        byte[] out = bt.transform(null, "net/minecraft/world/entity/LivingEntity", null, pd, injected);
        System.out.println("transform 返回 = " + (out == null ? "null（未改写）" : (out.length + " 字节")));
        java.util.List<String> sealed = BytecodeEditor.takeSealed626();
        System.out.println("前缀封印记录 = " + sealed);
        byte[] target = (out == null) ? injected : out;
        System.out.println("handler 方法体现状 = " + bodyOf(target, "yukari$preventHurt"));
    }

    private static byte[] addHandler(byte[] le) {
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

    private static String bodyOf(byte[] clazz, final String want) {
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

    private static byte[] read(String jar, String entry) throws Exception {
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
