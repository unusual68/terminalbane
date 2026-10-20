package com.terminalbane.agent;

import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/**
 * 【修626-CS】离线验证「自动封印必须过提议制」：
 *
 * <pre>
 * 第一段：autoSealNeedsApproval=true（默认）⇒ 反向点名学到前缀后**不得**当场加规则，
 *         只能在 terminalbane-proposals.txt 留一条提议（InjectReverse 待批 +1）；
 * 第二段：autoSealNeedsApproval=false（旧行为）⇒ 学到即当场加规则。
 * </pre>
 *
 * 用法：java ... TestReverseGate &lt;SRG 版 MC jar&gt;（与 TestReverse 相同，需 /tmp/mods/x.jar=对手 jar 副本）
 */
public class TestReverseGate {

    public static void main(String[] args) throws Exception {
        String tmp = System.getProperty("tb.ledgerDir", "/tmp/tb-state");
        System.setProperty("tb.ledgerDir", tmp);
        System.setProperty("tb.stateDir", System.getProperty("tb.stateDir", tmp));
        new java.io.File(tmp).mkdirs();
        System.out.println("状态/台账目录（离线隔离）= " + tmp);

        // ---------- 第一段：提议制开着 ----------
        AgentConfig gated = base();
        gated.autoSealNeedsApproval = true;
        gated.proposeOnly = true;
        System.out.println("第一段：autoSealNeedsApproval=" + gated.autoSealNeedsApproval
                + "｜proposeOnly=" + gated.proposeOnly);
        run(gated, args[0]);
        boolean leaked1 = gated.sealMethods.contains("yukari$*");
        System.out.println("  规则是否被当场加入 = " + leaked1 + "（期望 false）｜" + InjectReverse.summary());
        java.io.File pf = new java.io.File(tmp + "/terminalbane-proposals.txt");
        System.out.println("  提议文件存在 = " + pf.isFile()
                + (pf.isFile() ? ("｜内容含规则 = " + read(pf).contains("yukari$*")) : ""));

        // ---------- 第二段：旧行为（恢复"学到即封"） ----------
        AgentConfig raw = base();
        raw.autoSealNeedsApproval = false;
        raw.proposeOnly = false;
        System.out.println("第二段：autoSealNeedsApproval=" + raw.autoSealNeedsApproval
                + "｜proposeOnly=" + raw.proposeOnly);
        run(raw, args[0]);
        boolean learned2 = raw.sealMethods.contains("yukari$*");
        System.out.println("  规则是否被加入 = " + learned2 + "（期望 true）｜" + InjectReverse.summary());

        if (leaked1 || !learned2) {
            System.out.println("❌ FAIL：提议制闸门行为不符（越权封=" + leaked1 + "，旧行为未生效=" + !learned2 + "）");
            System.exit(1);
        }
        System.out.println("✅ PASS：默认走提议（不当场封），写 false 可恢复旧行为");
    }

    private static AgentConfig base() {
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.modsDir = "/tmp/mods";     // 含 x.jar（对手 jar 副本）
        // 【修626-CS42/CS45】★测试自带前提★：本用例考"提议制闸门"，前提是"点名范围"已覆盖
        //   ①对手 jar 自身的类（net.minecraft.FantasyBoundary=fsb.jar 的包名，前缀索引要靠它才扫得动）
        //   ②被注入的宿主类（LivingEntity）。两者都用**最高优先的 -Dterminalbane.drill 覆盖**显式给出，
        //   不再依赖实机配置、也不再依赖"把范围限制关掉"（那条路会撞原版类定义，见事故 2）。
        // 【修626-CS45】安全轨上线后，**原版宿主必须显式点名**才允许被动（放宽 scope 不再覆盖 net.minecraft.*）。
        //   本用例就显式点名它要处理的宿主类（走最高优先的 -Dterminalbane.drill 覆盖）。
        System.setProperty("terminalbane.drill", "net.minecraft.FantasyBoundary");
        // 【修626-CS46】新契约：**原版宿主必须显式点名**才允许被动（默认 vanillaHostSeal=false）。
        //   本用例显式把宿主类点名，正是它要考的场景（学到前缀 ⇒ 走提议制闸门）。
        cfg.sealClasses.add("net/minecraft/world/entity/LivingEntity");
        try {
            cfg.logFile = System.getProperty("tb.ledgerDir", "/tmp/tb-state") + "/agent.log";
        } catch (Throwable ignored) {
        }
        return cfg;
    }

    private static void run(AgentConfig cfg, String srgJar) throws Exception {
        BaneTransformer bt = new BaneTransformer(cfg);
        ProtectionDomain apk = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);
        byte[] le = TestWardSealHelper.injectedLivingEntityTwo(srgJar);
        bt.transform(null, "net/minecraft/world/entity/LivingEntity", null, apk, le);
    }

    private static String read(java.io.File f) {
        try {
            return new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }
}
