package com.terminalbane.agent;

import org.objectweb.asm.*;
import java.security.*;
import java.security.cert.Certificate;
import java.util.*;

/**
 * 【修626-BZ】**封印方法体的字节级正确性**（逐种返回类型）。
 *
 * <p>治的事故：`sealMethod` 里 `("L".equals(ret) || "[".equals(ret))` 恒 false ✗
 * ⇒ 引用返回落到 else ⇒ 写出 `iconst_0; ireturn`（**方法声明返回对象却返回 int** ＝ 非法字节码 ✗），
 * 全靠"封印前校验"否决才没崩 —— 但也意味着**这些方法根本没被封**（功能静默丢失 ✗）。
 *
 * <p>本测试对 6 种返回类型各注入一个 handler、封印、然后断言：
 * ① 方法体是**该类型对应的正确 opcode**；② 封印后的字节**能过 JVM 校验**（PreSealVerify 不否决）。
 */
public class TestSealOpcodes {

    static final String[][] CASES = {
            // name, desc, 期望方法体（javap 风格 opcode 数值）, 说明
            {"yukari$void",   "()V",                        "177",        "RETURN"},
            {"yukari$int",    "()I",                        "3 172",      "ICONST_0; IRETURN"},
            {"yukari$long",   "()J",                        "9 173",      "LCONST_0; LRETURN"},
            {"yukari$float",  "()F",                        "11 174",     "FCONST_0; FRETURN"},
            {"yukari$double", "()D",                        "14 175",     "DCONST_0; DRETURN"},
            // 引用返回：**默认不封**（封了对方拿 null ⇒ NPE 崩游戏，三次实机事故）⇒ 期望"未改写"
            {"yukari$ref",    "()Ljava/util/List;",         "",           "不封（保持原样）"},
    };

    public static void main(String[] a) throws Exception {
        String srgJar = a[0];
        int pass = 0, fail = 0;
        for (String[] c : CASES) {
            String name = c[0], desc = c[1], want = c[2], note = c[3];
            try {
                byte[] le = TestWardSealHelper.read(srgJar, "net/minecraft/world/entity/LivingEntity.class");
                byte[] injected = inject(le, name, desc);
                AgentConfig cfg = new AgentConfig();
                cfg.enabled = true;
                cfg.sealMethods.add("yukari$*");
                cfg.vanillaHostSeal = true;   // 【审查 P0-2】本测试要验**opcode 生成**，显式允许封原版宿主名下的夹具类
                NeverTouch.load(cfg);
                InterventionPolicy.decide(cfg, "net/minecraft/world/entity/LivingEntity", null);  // 预热
                ProtectionDomain pd = new ProtectionDomain(
                        new CodeSource(new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
                // 引用返回只有"点名对手"才允许封 ⇒ 用对手类名做类级判定（字节仍是 LivingEntity 的，无妨）
                String clsName = name.contains("$ref")
                        ? "net/minecraft/FantasyBoundary/util/YukariList"
                        : "net/minecraft/world/entity/LivingEntity";
                // 【修626-CS46b】契约变更：原版宿主默认不准封 ⇒ 本用例**显式点名**它要封的类
                //   （测的是"封印 opcode 正确性"，不是"启发式授权"）
                // 【审查 P0-2】不要用 sealClasses（那是**整类封印**⇒ 会把整个类封坏）；只开宿主 + 前缀规则
                byte[] out = new BaneTransformer(cfg).transform(null, clsName, null, pd, injected);
                String body = out == null ? "（未改写）" : TestWardSealHelper.bodyOf(out, name);
                // want 为空 ⇒ 期望"未被改写"
                boolean bodyOk = want.isEmpty() ? (out == null) : (out != null && body.contains(want));
                boolean verOk = out == null || PreSealVerify.ok(cfg, TestSealOpcodes.class.getClassLoader(), clsName, out);
                if (bodyOk && verOk) {
                    pass++;
                    System.out.println("  ✓ " + name + desc + " ⇒ " + note);
                } else {
                    fail++;
                    System.out.println("  ✗ " + name + desc + " ⇒ 实际=" + body
                            + "（期望含 " + want + "）；JVM 校验=" + (verOk ? "通过" : "否决"));
                }
            } catch (Throwable t) {
                fail++;
                System.out.println("  ✗ " + name + desc + " 抛异常：" + t);
            }
        }
        System.out.println("== 封印 opcode 正确性：" + pass + " 通过 / " + fail + " 失败（共 " + CASES.length + " 种返回类型） ==");
        if (fail > 0) {
            System.exit(2);
        }
    }

    static byte[] inject(byte[] le, String name, String desc) {
        ClassReader cr = new ClassReader(le);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public void visitEnd() {
                MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC, name, desc, null, null);
                mv.visitCode();
                switch (desc) {
                    case "()V": mv.visitInsn(Opcodes.RETURN); break;
                    case "()I": mv.visitInsn(Opcodes.ICONST_1); mv.visitInsn(Opcodes.IRETURN); break;
                    case "()J": mv.visitInsn(Opcodes.LCONST_1); mv.visitInsn(Opcodes.LRETURN); break;
                    case "()F": mv.visitInsn(Opcodes.FCONST_1); mv.visitInsn(Opcodes.FRETURN); break;
                    case "()D": mv.visitInsn(Opcodes.DCONST_1); mv.visitInsn(Opcodes.DRETURN); break;
                    default: mv.visitInsn(Opcodes.ACONST_NULL); mv.visitInsn(Opcodes.ARETURN); break;
                }
                mv.visitMaxs(2, 0);
                mv.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }
}
