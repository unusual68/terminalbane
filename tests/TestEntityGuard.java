package com.terminalbane.agent;

/**
 * 【修642 · 2026-10-28】实体类护栏：**所有整类封印路径**都不得封实体类本身。
 *
 * <h3>实机事故（10-28 18:27 局，用户实测）</h3>
 * 用户报三件事：① 剑的边框有问题；② **别的模组生物看不见**，`/say @e` 能搜到、`/forge entity list`
 * 也能搜到；③ **剑的左右键杀不了**。
 * agent 日志同一局：**141 个实体类被整类封印**，按判据拆分：
 * <pre>
 *   修626-AM 指纹追封   114 条 / 52 个实体类   ← 主凶
 *   修626-P 前缀封印     36 条 / 13 个实体类
 *   修330  清实体链      21 条 / 10 个实体类
 * </pre>
 *
 * <h3>为什么修639 没挡住（L-11 复发）</h3>
 * 修639 只给「修330 清实体链」**一条路**加了实体判据；而把类送进封印的路径有 9 条。
 * 主凶修626-AM 完全没覆盖 ⇒ 同一个症状、同一个根因，换个入口就复发。
 *
 * <h3>本测试为什么必须走主入口</h3>
 * 账本 L-02：只断言辅助函数 = 没测"它有没有被接线"。
 * 所以这里直接调 `BytecodeEditor.process(...)`（真正改写字节的那个入口），
 * 断言**产出字节里方法体没被改成恒返回**，而不是只断言 `EntityGuard.allowClassSeal` 返回 false。
 * 反面对照：同形状但父类是 Object 的清场 helper **必须仍被封印**（否则等于把防线整个关掉）。
 */
public final class TestEntityGuard {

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
        // ---------- 前置：替身确实能复现事故 ----------
        byte[] entity = entityBytes("net/mcreator/ultimateskeletons/entity/Titangodentity",
                "net/minecraft/world/entity/LivingEntity");
        if (entity == null) {
            System.out.println("  ✗ 无法构造实体类替身（这一条没测到，不能算通过）");
            System.exit(1);
        }
        check("前置：实体替身父类被判为实体（结构性）", EntityGuard.isEntityBytes(entity));

        // ---------- ★端到端：走主入口，实体类不得被整类封印 ----------
        AgentConfig cfg = sealAllConfig();
        LAST_CFG = cfg;
        // 让自动判据（前缀规则）命中 —— 这才是"自动路径"，不是用户点名
        armFallback("net/mcreator/ultimateskeletons/entity/Titangodentity", "m_6469_");
        byte[] outEntity = BytecodeEditor.process(entity, cfg,
                "net/mcreator/ultimateskeletons/entity/Titangodentity", false);
        boolean entitySealed = isNeutralized(outEntity, "m_6469_");
        check("★端到端：实体类经 BytecodeEditor.process 后方法体**未被**改成恒返回", !entitySealed);

        // ---------- ★前置（防假绿）：先证明"这条自动路径本来真的会封" ----------
        //   如果这条路径压根不封任何东西，那么"实体类没被封"就毫无意义（账本 L-13）。
        byte[] helperProbe = cleanerBytes("some/pkg/EntityCleaner");
        armFallback("some/pkg/EntityCleaner", "clean");
        byte[] probeOut = BytecodeEditor.process(helperProbe, cfg, "some/pkg/EntityCleaner", false);
        check("★前置：这条自动路径（前缀规则）确实会封普通类（否则本测试是假绿）",
                isNeutralized(probeOut, "clean"));

        // ---------- ★反面对照：非实体的清场 helper 必须仍被封印 ----------
        byte[] helper = cleanerBytes("some/pkg/EntityCleaner");
        if (helper == null) {
            System.out.println("  ✗ 无法构造 helper 替身");
            System.exit(1);
        }
        check("前置：helper 父类不是实体", !EntityGuard.isEntityBytes(helper));
        armFallback("some/pkg/EntityCleaner", "clean");
        byte[] outHelper = BytecodeEditor.process(helper, cfg, "some/pkg/EntityCleaner", false);
        check("★反面对照：非实体 helper 仍被整类封印（否则护栏把防线关掉了）", isNeutralized(outHelper, "clean"));

        // ---------- ★用**设备上真实 jar** 验（L-13/L-22：替身必须复现事故） ----------
        //   本轮（修643）的真根因是**大小写**：`Titangodentity` 结尾是**小写** entity，
        //   而第一版判据写 `endsWith("Entity")`（大写、大小写敏感）⇒ 漏掉它 ⇒ 它的所有子类
        //   全被判成"不是实体" ⇒ 护栏形同虚设 ⇒ 本局仍然封了 141 个实体类。
        //   这类错误**只有拿真实类跑才能抓到**，自己造的替身很容易"恰好"用大写。
        String realJar = "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/Ultimate_skeletons_and_titans-1.4.2.jar";
        if (new java.io.File(realJar).isFile()) {
            EntityGuard.resetEntityBaseCache();
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(realJar);
            // 本局实测被整类封印的 4 个代表类（含抽象基类 + 它的子类）
            String[] real = {
                    "net/mcreator/ultimateskeletons/Titangodentity",
                    "net/mcreator/ultimateskeletons/AnimatedEntity",
                    "net/mcreator/ultimateskeletons/entity/BallEntity",
                    "net/mcreator/ultimateskeletons/entity/WardentitanEntity",
                    "net/mcreator/ultimateskeletons/entity/StarshockEntity",
            };
            for (String rn : real) {
                java.util.zip.ZipEntry ze = zf.getEntry(rn + ".class");
                if (ze == null) {
                    continue;
                }
                byte[] rb;
                try (java.io.InputStream in = zf.getInputStream(ze)) {
                    rb = readAll(in);
                }
                check("★真实 jar：判为实体类 " + rn.substring(rn.lastIndexOf('/') + 1),
                        EntityGuard.isEntityBytes(rb));
            }
            // 反面对照：真实 jar 里的**非实体**类不得被误判
            String[] notReal = {
                    "net/mcreator/ultimateskeletons/BlockUtil",
                    "net/mcreator/ultimateskeletons/Aadamantiumgolemtitanarmor",
            };
            for (String rn : notReal) {
                java.util.zip.ZipEntry ze = zf.getEntry(rn + ".class");
                if (ze == null) {
                    continue;
                }
                byte[] rb;
                try (java.io.InputStream in = zf.getInputStream(ze)) {
                    rb = readAll(in);
                }
                check("★真实 jar 反面对照：非实体类不误判 " + rn.substring(rn.lastIndexOf('/') + 1),
                        !EntityGuard.isEntityBytes(rb));
            }
            zf.close();
        } else {
            System.out.println("  · 跳过真实 jar 校验（设备路径不可用）");
        }
        EntityGuard.resetEntityBaseCache();

        // ---------- ★按**真实事故形态**造替身（L-13）：三级父类链，中间层不带 entity 形状词 ----------
        //   实测（设备上的 Ultimate_skeletons_and_titans-1.4.2.jar）：
        //     BallEntity → Titangodentity → AnimatedEntity → net.minecraft.world.entity.PathfinderMob
        //   直接父类 net/mcreator/ultimateskeletons/Titangodentity 里**一个 entity 形状词都没有**。
        //   只判直接父类的第一版判据，对本局这 141 个实体一个都拦不住 —— 测试替身必须复现这一点。
        java.util.Map<String, byte[]> chainClasses = new java.util.HashMap<>();
        chainClasses.put("net/mcreator/ultimateskeletons/entity/BallEntity",
                entityBytes("net/mcreator/ultimateskeletons/entity/BallEntity",
                        "net/mcreator/ultimateskeletons/Titangodentity"));
        chainClasses.put("net/mcreator/ultimateskeletons/Titangodentity",
                entityBytes("net/mcreator/ultimateskeletons/Titangodentity",
                        "net/mcreator/ultimateskeletons/AnimatedEntity"));
        chainClasses.put("net/mcreator/ultimateskeletons/AnimatedEntity",
                entityBytes("net/mcreator/ultimateskeletons/AnimatedEntity",
                        "net/minecraft/world/entity/PathfinderMob"));
        ClassLoader fakeLoader = new HashMapLoader(chainClasses);

        byte[] realShape = chainClasses.get("net/mcreator/ultimateskeletons/entity/BallEntity");
        check("★前置：真实事故形态的直接父类**不含** entity 形状词（否则这条测试没测到真东西）",
                !EntityGuard.isEntitySuper("net/mcreator/ultimateskeletons/Titangodentity"));
        check("★端到端（沿父类链）：BallEntity 经三级父类链被判为实体类",
                EntityGuard.isEntityBytes(realShape, fakeLoader));
        armFallback("net/mcreator/ultimateskeletons/entity/BallEntity", "m_6469_");
        byte[] outReal = BytecodeEditor.process(realShape, sealAllConfig(),
                "net/mcreator/ultimateskeletons/entity/BallEntity", false, null, fakeLoader);
        check("★端到端（走主入口 + 真实父类链）：BallEntity **未被**整类封印",
                !isNeutralized(outReal, "m_6469_"));

        // ---------- 各种实体父类形状都要挡住 ----------
        String[][] supers = {
                {"net/minecraft/world/entity/monster/Monster", "原版 Monster"},
                {"net/minecraft/world/entity/PathfinderMob", "原版 PathfinderMob"},
                {"net/minecraft/world/entity/projectile/Projectile", "原版投射物"},
                {"com/example/mymod/MyMobEntity", "第三方抽象实体基类"},
                {"net/minecraft/world/entity/Entity", "直接继承 Entity"},
        };
        for (String[] s : supers) {
            byte[] b = entityBytes("net/mcreator/ultimateskeletons/entity/Probe", s[0]);
            check("实体父类被识别：" + s[1] + "（" + s[0] + "）",
                    b != null && EntityGuard.isEntityBytes(b));
        }

        // ---------- 非实体父类不得被误判（否则护栏把对手也放走了） ----------
        String[] notEntity = {
                "java/lang/Object", "java/lang/Thread",
                "net/minecraft/world/level/Level", "net/minecraft/server/MinecraftServer",
                "com/example/mymod/util/Helper",
        };
        for (String s : notEntity) {
            byte[] b = entityBytes("com/example/mymod/Probe", s);
            check("非实体父类不被误判：" + s, b != null && !EntityGuard.isEntityBytes(b));
        }

        // ---------- 解析失败必须"不拦"（不装懂） ----------
        check("空字节不被当成实体（解析失败 ⇒ 不拦）", !EntityGuard.isEntityBytes(null));
        check("垃圾字节不被当成实体", !EntityGuard.isEntityBytes(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}));

        System.out.println("== 修642 实体类护栏：" + (fail == 0 ? "通过" : "失败") + " "
                + pass + " / 失败 " + fail + " ==");
        if (fail != 0) {
            System.exit(1);
        }
    }

    /**
     * 造配置：**模拟自动判据**（不是用户显式点名）。
     *
     * <p>★为什么不能往 sealClasses 里写目标类★：那条路是"用户/配置显式点名"，
     * 修642 的护栏明确**放行**显式点名（否则连手动封一个实体类都做不到，
     * 实测会把 {@code TestSelfHarm} 的「显式点名后仍会被封」判红）。
     * 而本测试要测的是**自动判据**（修626-AM 指纹追封等 9 条路）会不会误封实体类 ——
     * 那 9 条路最终都调用 {@code BytecodeEditor.process}，靠 {@code fallbackSeal} 命中，
     * 与 sealClasses 无关。
     *
     * <p>所以这里让 {@code FALLBACK_SEAL} 命中（= "哑火失败 ⇒ 登记整方法封印"这条自动路径），
     * 同时 sealClasses 里只放**别的东西**，确保"不是显式点名"。
     */
    private static AgentConfig sealAllConfig() {
        AgentConfig cfg = new AgentConfig();
        cfg.safeMode = false;
        cfg.interceptionTier = 2;
        // 只点名一个**不相关**的类 ⇒ 被测类不是显式点名 ⇒ 走自动判据那条路
        cfg.sealClasses.add("com.example.never.Matches");
        return cfg;
    }

    /**
     * 让"自动判据"命中（模拟修626-AM 指纹追封等 9 条路走的那条）。
     *
     * <p>用 {@code sealMethods} 前缀规则：它由 {@code sealByRule} 在**每个方法**上判定，
     * 不需要"显式点名类"，也不需要归属校验 —— 这正是自动判据最终落到的那个开关
     * （指纹追封/渲染形状/清实体链最后都是把方法名加进这里或直接 sealClasses）。
     * 用兜底封印 FALLBACK_SEAL 不行：它还会过 {@code mixinSealNeedsAttribution} 归属校验。
     */
    private static void armFallback(String classSlash, String method) {
        // sealByRule 只认「精确名」或「* 结尾的前缀」两种；这里用精确名。
        LAST_CFG.sealMethods.add(method);
    }

    /** armFallback 用：记住当前配置（sealByRule 读 cfg.sealMethods）。 */
    private static AgentConfig LAST_CFG;

    /**
     * 判断"方法体是否被改成恒返回默认值"。
     * 封印后的方法体只剩 {@code return}/{@code iconst_0;ireturn} 这类极短序列，
     * 这里用**结构性**判据：字节里原本的方法调用（INVOKEVIRTUAL 到 probe 目标）消失 + 长度显著变短。
     */
    /**
     * 判断**指定方法**的方法体是否被改成"恒返回默认值"。
     *
     * <p>★必须逐方法判（本轮踩过的假绿）★：第一版是把**整个类**的调用数加起来，
     * 而实体替身有 {@code m_6469_} 与 {@code m_142467_} 两个方法 —— 只封了一个、另一个还有调用
     * ⇒ 全类调用数不为 0 ⇒ 判据恒返回 false ⇒ **变异测试假绿**（把护栏删掉测试照样全过）。
     * 这正是账本 L-13 说的"测试替身/判据没覆盖到被测路径"。
     */
    private static boolean isNeutralized(byte[] out, String method) {
        if (out == null) {
            return false;
        }
        try {
            final boolean[] sealed = new boolean[]{false};
            final boolean[] found = new boolean[]{false};
            new org.objectweb.asm.ClassReader(out).accept(
                    new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public org.objectweb.asm.MethodVisitor visitMethod(int access, String name,
                                String desc, String sig, String[] ex) {
                            if (!method.equals(name)) {
                                return null;
                            }
                            found[0] = true;
                            final int[] calls = new int[1];
                            final int[] rets = new int[1];
                            return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                @Override
                                public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                                    calls[0]++;
                                }
                                @Override
                                public void visitInsn(int op) {
                                    if (op >= org.objectweb.asm.Opcodes.IRETURN
                                            && op <= org.objectweb.asm.Opcodes.RETURN) {
                                        rets[0]++;
                                    }
                                }
                                @Override
                                public void visitEnd() {
                                    sealed[0] = calls[0] == 0 && rets[0] > 0;
                                }
                            };
                        }
                    }, 0);
            return found[0] && sealed[0];
        } catch (Throwable t) {
            return false;
        }
    }

    /** 按事故形态造实体类：指定父类，方法体里带真实调用（这样"被封了"能被结构性检测出来）。 */
    private static byte[] entityBytes(String name, String superName) {
        try {
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
            cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC,
                    name, null, superName, null);
            // m_6469_ (hurt) —— 方法体里有一次真实调用，便于判断"是否被改成恒返回"
            org.objectweb.asm.MethodVisitor mv = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC, "m_6469_",
                    "(Lnet/minecraft/world/damagesource/DamageSource;F)Z", null, null);
            mv.visitCode();
            mv.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
            mv.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKEVIRTUAL, name,
                    "m_21233_", "()Z", false);
            mv.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
            mv.visitMaxs(1, 3);
            mv.visitEnd();
            // m_142467_ (setRemoved)
            org.objectweb.asm.MethodVisitor m2 = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC, "m_142467_", "()V", null, null);
            m2.visitCode();
            m2.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
            m2.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKEVIRTUAL, name, "m_21233_", "()Z", false);
            m2.visitInsn(org.objectweb.asm.Opcodes.POP);
            m2.visitInsn(org.objectweb.asm.Opcodes.RETURN);
            m2.visitMaxs(1, 1);
            m2.visitEnd();
            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读全一个流（测试内用）。 */
    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** 假加载器：从内存里的 map 提供 class 字节（用来复现"父类链在 jar 里"的真实形态）。 */
    static final class HashMapLoader extends ClassLoader {
        private final java.util.Map<String, byte[]> map;

        HashMapLoader(java.util.Map<String, byte[]> map) {
            super(HashMapLoader.class.getClassLoader());
            this.map = map;
        }

        @Override
        public java.io.InputStream getResourceAsStream(String name) {
            String key = name.endsWith(".class") ? name.substring(0, name.length() - 6) : name;
            byte[] b = map.get(key);
            if (b != null) {
                return new java.io.ByteArrayInputStream(b);
            }
            return super.getResourceAsStream(name);
        }
    }

    /** 清场 helper：父类 Object，方法体带真实调用 ⇒ 应该被整类封印。 */
    private static byte[] cleanerBytes(String name) {
        try {
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
            cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC,
                    name, null, "java/lang/Object", null);
            org.objectweb.asm.MethodVisitor mv = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC,
                    "clean", "(Ljava/lang/Object;)V", null, null);
            mv.visitCode();
            mv.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
            mv.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKEVIRTUAL, "java/lang/Object",
                    "toString", "()Ljava/lang/String;", false);
            mv.visitInsn(org.objectweb.asm.Opcodes.POP);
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
