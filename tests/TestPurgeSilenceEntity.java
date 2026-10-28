package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 【修639 · 2026-10-28】修330 判据**不得封实体类本身** —— 治「生物放出来看不见」。
 *
 * <h3>实机事故（10-28 15:09 局，用户实测）</h3>
 * 用户报：「模组生物放出来看不见，`/say @e` 搜索不到，`/forge entity list` 能搜索到」。
 * agent 日志同一时刻 15 个类被 `[修330 攻击/清实体链即时封印]` 整类封印，
 * 其中 **11 个是 net.mcreator.ultimateskeletons 的实体**。
 *
 * <h3>根因：判据在整类字节上 contains，分不清「调用」与「被调用」</h3>
 * 任何 `LivingEntity` 子类都必然覆写/调用 `setRemoved` 与 `setHealth`
 * ⇒ 判据实际等于「所有第三方生物类」。整类封印后 tick/渲染/同步全 no-op ⇒ 看不见；
 * 存活/移除判定恒为默认值 ⇒ `/say @e` 搜不到，而 `/forge entity list` 走另一张表 ⇒ 还能搜到。
 *
 * <h3>为什么不用现成测试资产</h3>
 * 第一版拿 `fsb.jar` 的 `Yukari.class` 当"真实实体"，但它字节里**没有**移除面 token
 * ⇒ 旧判据本来就不封它 ⇒ 变异测试（去掉修复）**仍然全绿**，等于没测。
 * 所以这里用 ASM 按**事故形态精确造**：父类 LivingEntity、覆写 setRemoved + hurt。
 */
public final class TestPurgeSilenceEntity {

    private static int pass;
    private static int fail;

    private static void check(String what, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("  ✗ " + what);
        }
    }

    public static void main(String[] args) throws Exception {
        byte[] entity = monsterEntityBytes();
        if (entity == null) {
            fail++;
            System.out.println("  ✗ 无法构造实体类替身（这一条没测到，不能算通过）");
        } else {
            String txt = new String(entity, "ISO-8859-1");
            check("实体类替身确实含移除面 token（前置条件）", txt.contains("m_142467_"));
            check("实体类替身确实含击杀面 token（前置条件）", txt.contains("m_6469_"));
            check("实体类替身父类是原版实体（结构性）", PurgeSilence.isEntityClassBytes(entity));
            String reason = PurgeSilence.instantReason(
                    "net/mcreator/ultimateskeletons/entity/Titangodentity", entity);
            check("★端到端：真实形状的实体类不被修330 封印（reason=" + reason + "）", reason == null);
        }

        byte[] helper = cleanerBytes();
        check("★反面对照：清场 helper 仍被判为命中（否则等于把防线关了）",
                helper != null && PurgeSilence.instantReason("some/pkg/EntityCleaner", helper) != null);
        check("非实体类（父类 Object）不被判为实体类",
                helper != null && !PurgeSilence.isEntityClassBytes(helper));

        System.out.println("== 修330 判据：" + (fail == 0 ? "通过" : "失败") + " "
                + pass + " / 失败 " + fail + " ==");
        if (fail != 0) {
            System.exit(1);
        }
    }

    /** 按事故形态造实体类：父类 LivingEntity，覆写 m_142467_ 与 m_6469_。 */
    private static byte[] monsterEntityBytes() {
        try {
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
            cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC,
                    "net/mcreator/ultimateskeletons/entity/Titangodentity", null,
                    "net/minecraft/world/entity/LivingEntity", null);
            org.objectweb.asm.MethodVisitor m1 = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC, "m_142467_", "()V", null, null);
            m1.visitCode();
            m1.visitInsn(org.objectweb.asm.Opcodes.RETURN);
            m1.visitMaxs(0, 1);
            m1.visitEnd();
            org.objectweb.asm.MethodVisitor m2 = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC, "m_6469_", "()V", null, null);
            m2.visitCode();
            m2.visitInsn(org.objectweb.asm.Opcodes.RETURN);
            m2.visitMaxs(0, 1);
            m2.visitEnd();
            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 清场 helper：父类 Object，含移除面 + 击杀面 ⇒ 应该命中。 */
    private static byte[] cleanerBytes() {
        try {
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
            cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC,
                    "some/pkg/EntityCleaner", null, "java/lang/Object", null);
            org.objectweb.asm.MethodVisitor mv = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC,
                    "clean", "(Ljava/lang/Object;)V", null, null);
            mv.visitCode();
            mv.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKEVIRTUAL, "java/lang/Object",
                    "m_142467_", "()V", false);
            mv.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKEVIRTUAL, "java/lang/Object",
                    "m_6469_", "()V", false);
            mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);
            mv.visitMaxs(1, 1);
            mv.visitEnd();
            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }
}
