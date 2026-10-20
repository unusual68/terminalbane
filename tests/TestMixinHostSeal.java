package com.terminalbane.agent;

import org.objectweb.asm.*;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/**
 * 【修626-CS7 定位】`mixinGuardOnlyDrill` 一改，受害的**原版宿主类**变多了吗？
 *
 * <p>怀疑链：`mixinGuardOnlyDrill=false` ⇒ `mixinGuardHit()` 对所有 handler 返回 true
 * ⇒ 原版宿主类（Entity / LivingEntity / Mob —— 幻想境界的 `yukari$…` handler 就住在它们里面）
 * **从"不动"变成"要改写"** ⇒ 改写必然走 `PreSealVerify`（封印前 JVM 校验，它会**再定义一份该类**）
 * ⇒ 在 ModLauncher 正在定义 `Entity` 的当口发生重入 ⇒
 * `LinkageError: attempted duplicate abstract class definition for net.minecraft.world.entity.Entity`。
 *
 * <p>本测试只回答"改写/校验是否真的发生了"（不需要 ModLauncher 就能证的前提条件）。
 */
public class TestMixinHostSeal {

    public static void main(String[] args) throws Exception {
        BootQuiet.markReady("offline-test");
        String srg = args[0];
        String cls = "net/minecraft/world/entity/Entity";
        byte[] base = TestWardSealHelper.read(srg, cls + ".class");
        byte[] inj = addYukariHandler(base);
        System.out.println("宿主类 = " + cls + "｜原始 " + base.length + "B ⇒ 注入 yukari$ handler 后 " + inj.length + "B");
        for (String drill : new String[]{"true", "false"}) {
            AgentConfig cfg = AgentConfig.load(args[1]);
            cfg.enabled = true;
            cfg.mixinGuard = true;
            cfg.mixinSeal = true;
            cfg.mixinGuardOnlyDrill = "true".equals(drill);
            long c0 = PreSealVerify.CHECKED.get();
            long v0 = PreSealVerify.VETOED.get();
            BaneTransformer bt = new BaneTransformer(cfg);
            ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                    new java.net.URL("file:///mods/x.jar"), (Certificate[]) null), null);
            byte[] out = bt.transform(null, cls, null, pd, inj);
            java.util.List<String> sealed = BytecodeEditor.takeSealed626();
            System.out.printf("mixinGuardOnlyDrill=%-5s ⇒ %s｜台账=%s｜封印前校验：查+%d/否+%d%n",
                    drill,
                    out == null ? "未改写（安全）" : ("**已改写 " + out.length + "B**"),
                    sealed.isEmpty() ? "无" : sealed.toString(),
                    PreSealVerify.CHECKED.get() - c0, PreSealVerify.VETOED.get() - v0);
        }
    }

    /** 给任意类加一个 `yukari$…` handler（模拟对手 Mixin 注入原版宿主的形态）。 */
    private static byte[] addYukariHandler(byte[] b) {
        ClassReader cr = new ClassReader(b);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public void visitEnd() {
                MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PRIVATE, "yukari$preventSetPosRaw",
                        "(DDD" + "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;" + ")V", null, null);
                mv.visitCode();
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 6);
                mv.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }
}
