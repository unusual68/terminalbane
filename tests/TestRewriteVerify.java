package com.terminalbane.agent;

import org.objectweb.asm.*;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【接手轮 · 2026-10-17】离线复现：我们改写 Entity/LivingEntity 后字节**过不了 JVM 校验**。
 *  目的：不重启游戏就能定位"哪条改写把字节码改坏了"。 */
public class TestRewriteVerify {
    public static void main(String[] args) throws Exception {
        BootQuiet.markReady("offline-test");
        String srg = args[0];
        String cfgPath = args[1];
        for (String cls : new String[]{"net/minecraft/world/entity/Entity", "net/minecraft/world/entity/LivingEntity"}) {
            byte[] base = TestWardSealHelper.read(srg, cls + ".class");
            byte[] inj = addYukariHandler(base);
            AgentConfig cfg = AgentConfig.load(cfgPath);
            cfg.enabled = true;
            cfg.mixinSeal = true;
            cfg.mixinGuard = true;
            cfg.vanillaHostSeal = true;
            cfg.preSealVerify = false;
            cfg.sealMethods.clear();
            cfg.sealMethods.add("yukari$*");
            BaneTransformer bt = new BaneTransformer(cfg);
            ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                    new java.net.URL("file:///mods/fantasy_boundary.jar"), (Certificate[]) null), null);
            byte[] out = bt.transform(null, cls, null, pd, inj);
            System.out.println("== " + cls + "：改写=" + (out == null ? "未改写" : (out.length + "B")));
            java.util.List<String> sealed = BytecodeEditor.takeSealed626();
            System.out.println("   封印台账=" + (sealed.isEmpty() ? "无" : sealed));
            if (out != null) {
                String err = verify(out, cls.replace('/', '.'));
                System.out.println("   JVM 校验=" + (err == null ? "通过" : ("**失败**：" + err)));
            }
        }
    }

    /** 用**隔离 loader** 定义并强制链接（与 PreSealVerify 同口径：只定义、不初始化）。 */
    private static String verify(byte[] b, String name) {
        try {
            ClassLoader iso = new ClassLoader(TestRewriteVerify.class.getClassLoader()) {
                @Override
                protected Class<?> findClass(String n) throws ClassNotFoundException {
                    if (!n.equals(name)) {
                        throw new ClassNotFoundException(n);
                    }
                    return defineClass(n, b, 0, b.length);
                }
            };
            Class<?> c = iso.loadClass(name);
            c.getDeclaredMethods();   // 强制链接 ⇒ 跑 JVM 校验
            return null;
        } catch (Throwable t) {
            String m = t.toString();
            Throwable c = t.getCause() != null ? t.getCause() : t;
            if (c != t) {
                m = c.toString();
            }
            return m.length() > 220 ? m.substring(0, 220) : m;
        }
    }

    private static byte[] addYukariHandler(byte[] b) {
        ClassReader cr = new ClassReader(b);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public void visitEnd() {
                MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PRIVATE, "yukari$cancelDamageEvent",
                        "(Lnet/minecraft/world/damagesource/DamageSource;)Z", null, null);
                mv.visitCode();
                mv.visitInsn(Opcodes.ICONST_1);
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitMaxs(1, 2);
                mv.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }
}
