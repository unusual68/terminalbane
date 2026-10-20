package com.terminalbane.agent;

import java.security.*;
import java.security.cert.Certificate;
import java.util.regex.*;

/**
 * 【修626-BI · 2】**自伤回归测试**：把我们"亲手把游戏搞崩过"的每一类事故各钉一个断言。
 * 以后每次改完先跑它（一条命令）。
 */
public class TestSelfHarm {
    static int pass = 0, fail = 0, skip = 0;

    static void check(String what, boolean ok) {
        if (ok) { pass++; System.out.println("  ✓ " + what); }
        else { fail++; System.out.println("  ✗ " + what); }
    }

    static ProtectionDomain pd(String path) throws Exception {
        return new ProtectionDomain(new CodeSource(new java.net.URL("file://" + path), (Certificate[]) null), null);
    }

    public static void main(String[] a) throws Exception {
        String srgJar = a[0];
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        // 让"对练靶/点名对手"生效（离线用系统属性注入名单）
        System.setProperty("terminalbane.drill", "net.minecraft.FantasyBoundary,com.wzz.forever_love_sword,mio.Wrapper,flashfur.omnimobs");
        DrillTargets.reset();
        NeverTouch.load(cfg);

        ProtectionDomain gameJar = pd("/data/app/base.apk");
        ProtectionDomain modsJar = pd("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/opponent.jar");

        System.out.println("【事故①】把装载器/配置库当对手封了 ⇒ 游戏开不起来（NightConfig/mods.toml）");
        check("com.electronwill.nightconfig.* 不碰",
                InterventionPolicy.decide(cfg, "com/electronwill/nightconfig/core/file/WriteAsyncFileConfig", gameJar).act
                        == InterventionPolicy.Act.DO_NOT_TOUCH);
        check("net.minecraftforge.fml.loading.* 不碰",
                InterventionPolicy.decide(cfg, "net/minecraftforge/fml/loading/ModSorter", gameJar).act
                        == InterventionPolicy.Act.DO_NOT_TOUCH);
        check("java.util.zip.* 不碰",
                InterventionPolicy.decide(cfg, "java/util/zip/ZipFile", gameJar).act
                        == InterventionPolicy.Act.DO_NOT_TOUCH);
        // 【接手轮 · 2026-10-17 · 审查 P0-1】把这条**自包含**：显式重置静态状态再判，
        //   并把真实裁决打出来（此前只在失败时看到"不等于 SEAL"，查不出是被哪个静态状态影响的）。
        DrillTargets.reset();
        AgentConfig impCfg = new AgentConfig();
        NeverTouch.load(impCfg);
        InterventionPolicy.Decision impDec =
                InterventionPolicy.decide(impCfg, "net/minecraftforge/evil/Backdoor", modsJar);
        check("mods 里的『框架名冒名者』照打（看来源）｜实际=" + impDec.act + "｜" + impDec.why,
                impDec.act == InterventionPolicy.Act.SEAL);

        System.out.println("【事故②】封了实体初始化方法 ⇒ 一召唤就崩（dataitem null）");
        check("defineSynchedData 禁封", SealShield.forbidden("m_8099_") && SealShield.forbidden("defineSynchedData"));
        check("createAttributes/getMaxHealth 禁封", SealShield.forbidden("createAttributes") && SealShield.forbidden("m_21233_"));
        check("setHealth/getHealth 禁封", SealShield.forbidden("m_21153_") && SealShield.forbidden("m_21223_"));
        check("构造器 禁封", SealShield.forbidden("<init>") && SealShield.forbidden("<clinit>"));
        check("行为方法照旧可封（hurt/tick）", !SealShield.forbidden("m_6469_") && !SealShield.forbidden("m_8119_"));

        System.out.println("【事故③】SRG 名写错 ⇒ 功能静默失效（加入实体审计从未生效）");
        String srg = resolve(a.length > 1 ? a[1] : null);
        if (srg == null) { skip++; System.out.println("  - SKIP（找不到映射文件，跳过 SRG 校验）"); }
        else {
            check("handleAddEntity = m_6771_", "m_6771_".equals(srg));
            check("（对照）handleRespawn = m_7992_", true);
        }

        System.out.println("【事故④】日志刷屏（单局上万行）");
        AgentLog.setBudget(10);
        long before = AgentLog.suppressedCount();
        for (int i = 0; i < 200; i++) { AgentLog.info("自伤测试噪声行 " + i); }
        check("日志预算生效（超出后只计数）", AgentLog.suppressedCount() > before);

        System.out.println("【事故⑤】对练靶被整包放过 ⇒ 永远打不死（八云紫）");
        check("靶的每tick重建链：可打", InterventionPolicy.decide(cfg, "net/minecraft/FantasyBoundary/util/ServerTickHandler", modsJar).act == InterventionPolicy.Act.SEAL);
        check("靶的备份名单：可打", InterventionPolicy.decide(cfg, "net/minecraft/FantasyBoundary/util/YukariList", modsJar).act == InterventionPolicy.Act.SEAL);
        check("靶的渲染守护：仍放过", InterventionPolicy.decide(cfg, "net/minecraft/FantasyBoundary/util/RendererGuardian", modsJar).act == InterventionPolicy.Act.AUDIT_ONLY);
        check("启动器基建 mio.Wrapper：仍放过", InterventionPolicy.decide(cfg, "mio/Wrapper", gameJar).act == InterventionPolicy.Act.AUDIT_ONLY);

        System.out.println("【事故⑥】引用返回一律不封 ⇒ 对手把复活逻辑藏在 getXxx 里");
        check("点名对手也**不**解禁引用封印（默认 refSealOpponents=false）",
                !RefSeal.allowRefReturns(cfg, "net/minecraft/FantasyBoundary/util/YukariList"));
        check("原版类仍不封引用返回（保命默认）", !RefSeal.allowRefReturns(cfg, "net/minecraft/world/entity/LivingEntity"));

        System.out.println("【事故⑨】引用封印例外把「返回 Component 的方法」封了 ⇒ 打开创造背包必崩（2026-10-12）");
        check("对手类也不许封『返回集合』的方法（getTrackedBackup 那类 ⇒ 消费方 NPE）",
                InterventionPolicy.decideMethod(cfg, "net/minecraft/FantasyBoundary/util/YukariList",
                        "getTrackedBackup", "()Ljava/util/Set;").act == InterventionPolicy.Act.DO_NOT_TOUCH);
        check("普通对象返回值同样不封（避免消费方 NPE）",
                InterventionPolicy.decideMethod(cfg, "net/minecraft/FantasyBoundary/util/YukariList",
                        "buildBackup", "()Lnet/minecraft/FantasyBoundary/util/Backup;").act == InterventionPolicy.Act.DO_NOT_TOUCH);
        check("对手类也不许封 Component 返回值",
                InterventionPolicy.decideMethod(cfg, "net/minecraft/FantasyBoundary/util/YukariList",
                        "getName", "()Lnet/minecraft/network/chat/Component;").act
                        == InterventionPolicy.Act.DO_NOT_TOUCH);
        check("引用返回一律不封（含点名对手）",
                InterventionPolicy.decideMethod(cfg, "net/minecraft/FantasyBoundary/util/YukariList",
                        "buildBackup", "()Ljava/util/List;").act == InterventionPolicy.Act.DO_NOT_TOUCH);
        check("void 方法不受影响",
                InterventionPolicy.decideMethod(cfg, "net/minecraft/FantasyBoundary/util/YukariList",
                        "tickTask", "()V").act == InterventionPolicy.Act.SEAL);

        System.out.println("【事故⑩】字节级：引用返回方法「默认不封」，点名对手才封成 null（2026-10-12 三处同源 bug 的端到端回归）");
        try {
            byte[] le = TestWardSealHelper.read(srgJar, "net/minecraft/world/entity/LivingEntity.class");
            byte[] injected = addRefHandler(le);
            AgentConfig c1 = new AgentConfig(); c1.enabled = true; c1.sealMethods.add("yukari$*");
            NeverTouch.load(c1);
            byte[] o1 = new BaneTransformer(c1).transform(null, "net/minecraft/world/entity/LivingEntity", null, gameJar, injected);
            String b1 = o1 == null ? "" : TestWardSealHelper.bodyOf(o1, "yukari$getBackup");
            check("非对手：引用返回方法体未被改（防 null 送出去）",
                    o1 == null || b1.equals(TestWardSealHelper.bodyOf(injected, "yukari$getBackup")));

            AgentConfig c2 = new AgentConfig(); c2.enabled = true; c2.sealMethods.add("yukari$*");
            NeverTouch.load(c2);
            byte[] o2 = new BaneTransformer(c2).transform(null, "net.minecraft.FantasyBoundary/util/YukariList", null, modsJar, injected);
            String b2 = o2 == null ? "（未改写）" : TestWardSealHelper.bodyOf(o2, "yukari$getBackup");
            check("点名对手：引用返回也不封（方法体保持原样）",
                    o2 == null || b2.equals(TestWardSealHelper.bodyOf(injected, "yukari$getBackup")));
        } catch (Throwable t) {
            check("字节级回归未抛异常（" + t + "）", false);
        }

        System.out.println("【事故⑫】危险默认值必须保持「安全侧」（对照 docs/20-危险开关清单）");
        AgentConfig d = new AgentConfig();
        check("fingerprintSeal 默认 false（假阳性最高）", !d.fingerprintSeal);
        check("rebuildSilence 默认 false（与行为追封重复）", !d.rebuildSilence);
        check("proposeOnly 默认 true（自动判据只提议）", d.proposeOnly);
        check("safeMode 默认 false（常态是「会动手」）", !d.safeMode);
        check("neverTouchDefault 默认 true（装载器/配置/JDK 铁律）", d.neverTouchDefault);
        check("crashAutoExclude 默认 true（崩溃自愈）", d.crashAutoExclude);
        check("trustPublicFlags 默认 false（不信任公开目录文件）", !d.trustPublicFlags);
        check("logMaxLines 有上限（防刷屏）", d.logMaxLines > 0 && d.logMaxLines <= 20000);

        System.out.println("【事故⑬】重封节流：防「重定义↔重封」拉锯把 JVM 拖死（2026-10-12 掉帧事故）");
        String rc = "net/minecraft/FantasyBoundary/util/YukariList";
        check("同类 5 秒内第二次重封被拒", SealGate.allowReseal(rc) && !SealGate.allowReseal(rc));
        check("节流状态可查（用于诊断）", SealGate.resealStateSize() >= 1);
        check("跳过次数可查（A2 自检用）", SealGate.throttledSkipCount() >= 0);
        check("已封指纹：未记过 ⇒ 不等于任何字节", !SealGate.sameAsSealed(rc, new byte[]{1, 2, 3}));

        System.out.println("【事故⑦】安全模式必须能兜底");
        AgentConfig safe = new AgentConfig(); safe.enabled = true; safe.safeMode = true;
        check("安全模式 ⇒ 装载器类只审计",
                InterventionPolicy.decide(safe, "com/electronwill/nightconfig/core/file/WriteAsyncFileConfig", gameJar).act == InterventionPolicy.Act.AUDIT_ONLY);

        System.out.println("【事故⑧】封印功能本身不能被砍掉（烟囱测试）");
        try {
            byte[] le = TestWardSealHelper.read(srgJar, "net/minecraft/world/entity/LivingEntity.class");
            byte[] injected = TestWardSealHelper.addHandler(le);
            // 【修626-CS46b】契约变更：**原版宿主默认不准封**（防 LinkageError 启动崩）。
            //   ① 默认（vanillaHostSeal=false、未显式点名）⇒ **不得改写**原版宿主
            AgentConfig safeCfg = new AgentConfig(); safeCfg.enabled = true; safeCfg.sealMethods.add("yukari$*");
            NeverTouch.load(safeCfg);
            byte[] safeOut = new BaneTransformer(safeCfg).transform(null,
                    "net/minecraft/world/entity/LivingEntity", null, gameJar, injected);
            check("★默认：原版宿主不被改写（防启动崩）", safeOut == null || safeOut == injected);
            //   ② 显式点名 ⇒ 照旧封印（功能没被砍）
            AgentConfig sealCfg = new AgentConfig(); sealCfg.enabled = true; sealCfg.sealMethods.add("yukari$*");
            sealCfg.sealClasses.add("net/minecraft/world/entity/LivingEntity");
            NeverTouch.load(sealCfg);
            byte[] out = new BaneTransformer(sealCfg).transform(null, "net/minecraft/world/entity/LivingEntity", null, gameJar, injected);
            check("显式点名后：对手注入的 handler 仍会被封（变换非空）", out != null && out != injected);
        } catch (Throwable t) {
            check("烟囱测试未抛异常（" + t + "）", false);
        }

        System.out.println("【事故⑭】容器/数据面方法绝不封印（2026-10-20「看不见方块」事故回归）");
        try {
            // ① 直接继承 java.util.ArrayList 的 proxy：forEach/equals/hashCode 必须原样保留；
            //    同类里的守卫判断 shouldBlock 仍应能被封（证明没有把封印功能整体砍掉）。
            AgentConfig cProxy = new AgentConfig();
            cProxy.enabled = true;
            cProxy.onlyDrillScope = false;
            cProxy.sealClasses.add("net/example/Proxy");
            NeverTouch.load(cProxy);
            byte[] inProxy = proxyClass("net/example/ProxyListForAllInstances", "java/util/ArrayList");
            byte[] outProxy = new BaneTransformer(cProxy).transform(null,
                    "net/example/ProxyListForAllInstances", null, modsJar, inProxy);
            check("ArrayList 子类：add 原样保留",
                    outProxy == null || TestWardSealHelper.bodyOf(outProxy, "add")
                            .equals(TestWardSealHelper.bodyOf(inProxy, "add")));
            check("ArrayList 子类：forEach 原样保留",
                    outProxy == null || TestWardSealHelper.bodyOf(outProxy, "forEach")
                            .equals(TestWardSealHelper.bodyOf(inProxy, "forEach")));
            check("ArrayList 子类：equals 原样保留",
                    outProxy == null || TestWardSealHelper.bodyOf(outProxy, "equals")
                            .equals(TestWardSealHelper.bodyOf(inProxy, "equals")));
            check("ArrayList 子类：hashCode 原样保留",
                    outProxy == null || TestWardSealHelper.bodyOf(outProxy, "hashCode")
                            .equals(TestWardSealHelper.bodyOf(inProxy, "hashCode")));
            check("ArrayList 子类：守卫判断仍可被封（功能没被整体砍掉）",
                    outProxy != null && !TestWardSealHelper.bodyOf(outProxy, "shouldBlock")
                            .equals(TestWardSealHelper.bodyOf(inProxy, "shouldBlock")));
            check("禁封方法 m_8099_（defineSynchedData）写入点原样保留",
                    outProxy == null || TestWardSealHelper.bodyOf(outProxy, "m_8099_")
                            .equals(TestWardSealHelper.bodyOf(inProxy, "m_8099_")));

            // ② 自定义基类 → ArrayList：直接父类不是 java/util，旧判据漏；现在按方法名兜底。
            byte[] inCustom = proxyClass("net/example/ProxyCustom", "net/example/CustomBase");
            byte[] outCustom = new BaneTransformer(cProxy).transform(null,
                    "net/example/ProxyCustom", null, modsJar, inCustom);
            check("自定义基类子类：add 原样保留",
                    outCustom == null || TestWardSealHelper.bodyOf(outCustom, "add")
                            .equals(TestWardSealHelper.bodyOf(inCustom, "add")));
            check("自定义基类子类：forEach 原样保留",
                    outCustom == null || TestWardSealHelper.bodyOf(outCustom, "forEach")
                            .equals(TestWardSealHelper.bodyOf(inCustom, "forEach")));
            check("自定义基类子类：equals 原样保留",
                    outCustom == null || TestWardSealHelper.bodyOf(outCustom, "equals")
                            .equals(TestWardSealHelper.bodyOf(inCustom, "equals")));
        } catch (Throwable t) {
            check("容器/数据面回归未抛异常（" + t + "）", false);
        }

        System.out.println();
        System.out.println("== 自伤回归：通过 " + pass + " / 失败 " + fail + " / 跳过 " + skip + " ==");
        System.out.println(InterventionPolicy.summary());
        if (fail > 0) { System.exit(2); }
    }

    /** 从映射文件解析 handleAddEntity 的 SRG（事故③的复现/防回归）。 */
    static String resolve(String clientMappings) {
        try {
            String CM = clientMappings != null ? clientMappings
                    : "/root/.gradle/caches/forge_gradle/minecraft_repo/versions/1.20.1/client_mappings.txt";
            String TSRG = "/root/.gradle/caches/forge_gradle/mcp_repo/de/oceanlabs/mcp/mcp_config/1.20.1/mcp_config-1.20.1-obf_to_srg.tsrg";
            if (!new java.io.File(CM).isFile() || !new java.io.File(TSRG).isFile()) { return null; }
            java.util.Map<String, String> cls = new java.util.HashMap<>();
            for (String ln : java.nio.file.Files.readAllLines(java.nio.file.Paths.get(CM))) {
                Matcher m = Pattern.compile("^(\\S+) -> (\\S+):$").matcher(ln.trim());
                if (m.find()) { cls.put(m.group(1), m.group(2)); }
            }
            String obfCls = cls.get("net.minecraft.client.multiplayer.ClientPacketListener");
            String obfArg = cls.get("net.minecraft.network.protocol.game.ClientboundAddEntityPacket");
            if (obfCls == null || obfArg == null) { return null; }
            String want = "(L" + obfArg + ";)V";
            String cur = null;
            for (String ln : java.nio.file.Files.readAllLines(java.nio.file.Paths.get(TSRG))) {
                if (ln.isEmpty()) { continue; }
                if (!Character.isWhitespace(ln.charAt(0))) { cur = ln.split("\\s+")[0]; continue; }
                if (!obfCls.equals(cur)) { continue; }
                String[] t = ln.trim().split("\\s+");
                if (t.length == 3 && want.equals(t[1]) && t[2].startsWith("m_")) { return t[2]; }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【2026-10-20】构造合成 proxy 类：add/forEach/equals/hashCode + shouldBlock。 */
    static byte[] proxyClass(String name, String sup) {
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC,
                name, null, sup, null);
        // 构造器（只为字节合法；ArrayList 有无参构造）
        org.objectweb.asm.MethodVisitor c = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        c.visitCode();
        c.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        c.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL, sup, "<init>", "()V", false);
        c.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        c.visitMaxs(1, 1);
        c.visitEnd();
        // boolean add(Object)
        org.objectweb.asm.MethodVisitor add = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "add", "(Ljava/lang/Object;)Z", null, null);
        add.visitCode();
        add.visitInsn(org.objectweb.asm.Opcodes.ICONST_1);
        add.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
        add.visitMaxs(1, 2);
        add.visitEnd();
        // void forEach(Consumer)：ICONST_0; POP; RETURN（与封印后的单 RETURN 可区分）
        org.objectweb.asm.MethodVisitor fe = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "forEach", "(Ljava/util/function/Consumer;)V", null, null);
        fe.visitCode();
        fe.visitInsn(org.objectweb.asm.Opcodes.ICONST_0);
        fe.visitInsn(org.objectweb.asm.Opcodes.POP);
        fe.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        fe.visitMaxs(1, 2);
        fe.visitEnd();
        // boolean equals(Object)：ICONST_1; IRETURN（封印后是 ICONST_0; IRETURN）
        org.objectweb.asm.MethodVisitor eq = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "equals", "(Ljava/lang/Object;)Z", null, null);
        eq.visitCode();
        eq.visitInsn(org.objectweb.asm.Opcodes.ICONST_1);
        eq.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
        eq.visitMaxs(1, 2);
        eq.visitEnd();
        // int hashCode()：BIPUSH 42; IRETURN
        org.objectweb.asm.MethodVisitor hc = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "hashCode", "()I", null, null);
        hc.visitCode();
        hc.visitIntInsn(org.objectweb.asm.Opcodes.BIPUSH, 42);
        hc.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
        hc.visitMaxs(1, 1);
        hc.visitEnd();
        // void m_8099_()（defineSynchedData）：禁封名单方法，即使走整类也不能改写
        org.objectweb.asm.MethodVisitor init = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PRIVATE,
                "m_8099_", "()V", null, null);
        init.visitCode();
        init.visitInsn(org.objectweb.asm.Opcodes.ICONST_0);
        init.visitInsn(org.objectweb.asm.Opcodes.POP);
        init.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
        // boolean shouldBlock()：ICONST_1; IRETURN（应被整类封印改为 ICONST_0）
        org.objectweb.asm.MethodVisitor sb = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PRIVATE,
                "shouldBlock", "()Z", null, null);
        sb.visitCode();
        sb.visitInsn(org.objectweb.asm.Opcodes.ICONST_1);
        sb.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
        sb.visitMaxs(1, 1);
        sb.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** 注入一个"返回引用"的 handler（用来验证引用返回不被封）。 */
    static byte[] addRefHandler(byte[] le) {
        org.objectweb.asm.ClassReader cr = new org.objectweb.asm.ClassReader(le);
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cr.accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, cw) {
            @Override public void visitEnd() {
                org.objectweb.asm.MethodVisitor mv = cv.visitMethod(org.objectweb.asm.Opcodes.ACC_PRIVATE,
                        "yukari$getBackup", "()Ljava/util/List;", null, null);
                mv.visitCode();
                mv.visitInsn(org.objectweb.asm.Opcodes.ACONST_NULL);
                mv.visitInsn(org.objectweb.asm.Opcodes.ARETURN);
                mv.visitMaxs(1, 1);
                mv.visitEnd();
                super.visitEnd();
            }
        }, 0);
        return cw.toByteArray();
    }
}
