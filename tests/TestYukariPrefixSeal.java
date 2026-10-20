package com.terminalbane.agent;

import org.objectweb.asm.*;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/**
 * 【接手轮 · 2026-10-17 · 目标第 1 项】**离线证明：`sealMethods=yukari$*` + `vanillaHostSeal=true`
 * 真的会去封「注入在原版宿主里的 `yukari$…` handler」**。
 *
 * <p>为什么需要它：实机那局我们打了 4 剑、总攻全跑了，八云紫还站着 —— 根因是**他们注入进
 * `net.minecraft.world.entity.Entity` / `LivingEntity` 的 `yukari$*` handler 一个都没被封**（`前缀数=0`）。
 * 于是把 `sealMethods=yukari$*`、`prefixes=yukari` 写进配置。但"写进配置"不等于"真会封"：
 * 那条路要同时满足 ①原版宿主闸门放行 ②存在 `*` 结尾的 handler 前缀规则 ③拿得到宿主类字节。
 * 本测试用真实 SRG 里的 `Entity` 造一个注入后的宿主，直接跑 {@code BaneTransformer}，把这三条串起来验。
 *
 * <p><b>反面对照是关键</b>：同样条件下把 `sealMethods` 清空 ⇒ 必须**不再**出现 yukari 封印。
 * 否则"封了"可能来自别的规则（叫假证明）。
 *
 * <p>用法：{@code java ... TestYukariPrefixSeal <srg.jar> <agent.properties>}
 */
public class TestYukariPrefixSeal {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String what, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what + " :: " + detail);
        }
    }

    public static void main(String[] args) throws Exception {
        BootQuiet.markReady("offline-test");
        String srg = args[0];
        String cfgPath = args[1];
        String cls = "net/minecraft/world/entity/Entity";
        byte[] base = TestWardSealHelper.read(srg, cls + ".class");
        byte[] inj = addYukariHandler(base);
        System.out.println("宿主类 = " + cls + "｜注入 yukari$ handler 后 " + inj.length + "B");

        // ① 有前缀规则（= 现在写进设备配置的那两行）
        String[] a = run(cfgPath, cls, inj, true);
        // ② 反面对照：清空 sealMethods / prefixes
        String[] b = run(cfgPath, cls, inj, false);

        System.out.println("① 有规则 ⇒ 改写=" + a[0] + "｜台账=" + a[1] + "｜handler 方法体=" + a[2]);
        System.out.println("② 无规则 ⇒ 改写=" + b[0] + "｜台账=" + b[1] + "｜handler 方法体=" + b[2]);

        // ★直接证据：看输出字节里 `yukari$cancelDamageEvent` 的方法体★
        //   原来它 `ICONST_1; IRETURN`（=返回 true，取消伤害）；被中性化后应变成"返回默认值"或整条方法消失。
        check("有 sealMethods=yukari$* 时，宿主的 yukari$ handler 被中性化（不再返回 true）",
                a[2].startsWith("已移除") || a[2].contains("ICONST_0") || a[2].contains("ACONST_NULL"),
                "方法体=" + a[2]);
        // 对照：要么整类没被改写，要么 handler 仍是 ICONST_1（返回 true）——两者都算"原样"
        check("★反面对照★：清空这两行后 handler 保持原样（未改写或仍返回 true）",
                b[2].startsWith("(未改写)") || b[2].contains("ICONST_1"), "对照里方法体=" + b[2]);

        System.out.println("== yukari$* 前缀封印：通过 " + pass + " / 失败 " + fail + " ==");
        System.exit(fail == 0 ? 0 : 1);
    }

    /** 跑一次变换，返回 {是否改写, 封印台账}。 */
    private static String[] run(String cfgPath, String cls, byte[] inj, boolean withRules) throws Exception {
        AgentConfig cfg = AgentConfig.load(cfgPath);
        cfg.enabled = true;
        cfg.mixinSeal = true;
        cfg.mixinGuard = true;
        cfg.vanillaHostSeal = true;          // 原版宿主闸门（实机已开）
        cfg.preSealVerify = false;           // 离线测试不做 JVM 校验（那会再定义一份类）
        cfg.sealMethods.clear();
        cfg.prefixes.clear();
        if (withRules) {
            cfg.sealMethods.add("yukari$*"); // ★被证明的那一行★
            cfg.prefixes.add("yukari");
        }
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///mods/fantasy_boundary.jar"), (Certificate[]) null), null);
        String rewritten;
        byte[] out = null;
        try {
            out = bt.transform(null, cls, null, pd, inj);
            rewritten = out == null ? "未改写" : ("已改写 " + out.length + "B");
        } catch (Throwable t) {
            rewritten = "抛异常:" + t.getClass().getSimpleName();
        }
        java.util.List<String> sealed = BytecodeEditor.takeSealed626();
        String body = out == null ? "(未改写)" : handlerBody(out);
        return new String[]{rewritten, sealed.isEmpty() ? "无" : sealed.toString(), body};
    }

    /** 读输出字节里 `yukari$cancelDamageEvent` 的方法体（指令名序列）；方法不存在 ⇒ "已移除"。 */
    private static String handlerBody(byte[] cls) {
        final StringBuilder sb = new StringBuilder();
        try {
            new ClassReader(cls).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int acc, String name, String desc, String sig, String[] ex) {
                    if (!"yukari$cancelDamageEvent".equals(name)) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitInsn(int op) {
                            sb.append(OP_NAMES.getOrDefault(op, "op" + op)).append(' ');
                        }
                    };
                }
            }, 0);
        } catch (Throwable t) {
            return "读取失败:" + t.getClass().getSimpleName();
        }
        return sb.length() == 0 ? "已移除或空体" : sb.toString().trim();
    }

    private static final java.util.Map<Integer, String> OP_NAMES = new java.util.HashMap<Integer, String>();

    static {
        OP_NAMES.put(Opcodes.ICONST_0, "ICONST_0");
        OP_NAMES.put(Opcodes.ICONST_1, "ICONST_1");
        OP_NAMES.put(Opcodes.IRETURN, "IRETURN");
        OP_NAMES.put(Opcodes.RETURN, "RETURN");
        OP_NAMES.put(Opcodes.ACONST_NULL, "ACONST_NULL");
        OP_NAMES.put(Opcodes.POP, "POP");
    }

    /** 给宿主类加一个 `yukari$…` handler（模拟对手 Mixin 注入原版宿主的形态；与实机 jar 实测前缀一致）。 */
    private static byte[] addYukariHandler(byte[] b) {
        ClassReader cr = new ClassReader(b);
        ClassWriter cw = new ClassWriter(0);
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public void visitEnd() {
                // 名字取对手 jar 里实测存在的一个：yukari$cancelDamageEvent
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
