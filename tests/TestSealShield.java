package com.terminalbane.agent;
import org.objectweb.asm.*;
import java.security.*;
import java.security.cert.Certificate;
/** 【修626-BF】回归：整类封印时必须**留下**初始化/注册方法（m_8099_ 等），但仍封掉行为方法。 */
public class TestSealShield {
    /** 注入两个空方法：一个禁封名（m_8099_）、一个该封名（yukari$preventHurt）。 */
    static byte[] injectTwo(byte[] le) {
        ClassReader cr = new ClassReader(le);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override public void visitEnd() {
                MethodVisitor a = cv.visitMethod(Opcodes.ACC_PRIVATE, "registerAbilities", "()V", null, null);
                a.visitCode(); a.visitInsn(Opcodes.RETURN); a.visitMaxs(0, 1); a.visitEnd();
                MethodVisitor b2 = cv.visitMethod(Opcodes.ACC_PRIVATE, "yukari$preventHurt", "()V", null, null);
                b2.visitCode(); b2.visitInsn(Opcodes.NOP); b2.visitInsn(Opcodes.NOP); b2.visitInsn(Opcodes.RETURN); b2.visitMaxs(0, 1); b2.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }
    public static void main(String[] a) throws Exception {
        byte[] cow = TestWardSealHelper.read(a[0], "net/minecraft/world/entity/LivingEntity.class");
        byte[] injected = injectTwo(cow);
        AgentConfig cfg = new AgentConfig(); cfg.enabled = true;
        cfg.sealMethods.add("registerAbilities");        // 禁封名：必须被"禁封名单"挡下
        cfg.sealMethods.add("yukari$*");       // 对照：该封的必须封
        NeverTouch.load(cfg);
        ProtectionDomain pd = new ProtectionDomain(
                new CodeSource(new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        byte[] out = new BaneTransformer(cfg).transform(null, "net/minecraft/world/entity/LivingEntity", null, pd, injected);
        String beforeAb = TestWardSealHelper.bodyOf(injected, "registerAbilities");
        String afterAb  = out == null ? "（未改写）" : TestWardSealHelper.bodyOf(out, "registerAbilities");
        String afterHandler = out == null ? "（未改写）" : TestWardSealHelper.bodyOf(out, "yukari$preventHurt");
        System.out.println("改写发生 = " + (out != null));
        System.out.println("registerAbilities 封印前 = " + beforeAb);
        System.out.println("registerAbilities 封印后 = " + afterAb + "  ⇒ 保持不变（期望 true）：" + beforeAb.equals(afterAb));
        System.out.println("yukari$preventHurt 封印后 = " + afterHandler + "  ⇒ 被哑火(只剩 RETURN)："
                + (afterHandler != null && afterHandler.trim().equals("[2 ()V] 177")));
        System.out.println("禁封计数 = " + SealShield.summary());
    }
}
