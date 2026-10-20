package com.terminalbane.agent;
import org.objectweb.asm.*;
import java.security.*;
import java.security.cert.Certificate;
/** 【修626-BH · 3】验证：点名对手允许封"引用返回"方法；非对手仍不封（保命默认不变）。 */
public class TestRefSeal {
    static byte[] injectRef(byte[] le) {
        ClassReader cr = new ClassReader(le);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override public void visitEnd() {
                MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PRIVATE, "yukari$getBackup",
                        "()Ljava/util/List;", null, null);
                mv.visitCode(); mv.visitInsn(Opcodes.ACONST_NULL); mv.visitInsn(Opcodes.ARETURN);
                mv.visitMaxs(1, 1); mv.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }
    static String run(String name, boolean drillMatch) throws Exception {
        byte[] le = TestWardSealHelper.read(System.getProperty("srgjar"),
                "net/minecraft/world/entity/LivingEntity.class");
        byte[] injected = injectRef(le);
        AgentConfig cfg = new AgentConfig(); cfg.enabled = true; cfg.sealMethods.add("yukari$*");
        NeverTouch.load(cfg);
        ProtectionDomain pd = new ProtectionDomain(
                new CodeSource(new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        byte[] out = new BaneTransformer(cfg).transform(null, name, null, pd, injected);
        if (out == null) return "未改写";
        String body = TestWardSealHelper.bodyOf(out, "yukari$getBackup");
        boolean ok = PreSealVerify.ok(cfg, TestRefSeal.class.getClassLoader(), name, out);
        return "改写后方法体=" + body + " ｜ 封印前校验(JVM)=" + (ok ? "通过" : "否决");
    }
    public static void main(String[] a) throws Exception {
        System.setProperty("srgjar", a[0]);
        System.out.println("① 点名对手类（幻想境界）⇒ " + run("net.minecraft.FantasyBoundary.util.YukariList", true));
        System.out.println("② 原版类（非对手）⇒ " + run("net.minecraft.world.entity.LivingEntity", false));
    }
}
