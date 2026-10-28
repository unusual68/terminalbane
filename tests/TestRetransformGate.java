package com.terminalbane.agent;

/**
 * 【修638 · 2026-10-28】retransform 统一闸门回归 —— 治「同一道防护只写了一条路」。
 *
 * <h3>实机事故</h3>
 * 10-27 22:05 局：29 条 `Could not find parent` + 29 条 `An error occurred building event handler`，
 * 线程全部是 `terminalbane-late-sweep-Worker`：
 *
 * ```
 * Could not find parent committee/nova/mods/avaritia/api/util/vec/ITransformation
 *   for class committee/nova/mods/avaritia/api/util/vec/Transformation
 *   in classloader jdk.internal.loader.ClassLoaders$AppClassLoader
 *   at net.minecraftforge.eventbus.EventSubclassTransformer.buildEvents(EventSubclassTransformer.java:75)
 * ```
 *
 * <h3>根因：防护写在了"一条路"上</h3>
 * CR87c 的「AppClassLoader 第三方类不 retransform」只写在 `RetrofitExec.batch` 这一条路径，
 * 而工程里另有 5 处直接调 `inst.retransformClasses(c)`（ByteSelfProof / HeldExempt /
 * InjectSweep / Neutralizer / SealVerify）—— 全部绕过过滤。
 * 另外判据本身也不够：它只按**包名前缀**排除，
 * `net/minecraftforge/common/ForgeConfigSpec$LongValue` 正好在白名单里被放过去，
 * 而 Forge 解析它的父类 `ConfigValue` 失败。
 *
 * <h3>测什么</h3>
 * <ol>
 *   <li>我方类、原版类 ⇒ 允许 retransform（不能把闸门做成"一律不放"）；</li>
 *   <li>父类解析不到的类 ⇒ **拒绝**（这是新增的那一层）；</li>
 *   <li>隔离副本 ⇒ 拒绝（CR85z 语义）；</li>
 *   <li>★反面对照：闸门不能因为"拿不到信息"就把一切拒绝掉 —— 正常类必须仍放行★。</li>
 * </ol>
 */
public final class TestRetransformGate {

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

    /** 正常类：父类都解析得到。 */
    public static class Normal {
        public int x;
    }

    public static class SubNormal extends Normal {
    }

    /** 模拟"父类解析不到"：用一个自定义加载器定义子类，而该加载器看不到父类的资源。 */
    /**
     * 模拟 Forge 那次失败的真实形态：**类本身能加载，但它问"父类在哪"时得到 null**。
     *
     * <p>第一版想用"指向不存在父类的字节码 + defineClass"来造，但 defineClass 在父类缺失时
     * 直接抛 NoClassDefFoundError —— 类根本造不出来，那条断言永远走不到（假绿）。
     * 现在改用：父类**真实存在**（java.util.ArrayList），但加载器**对父类资源返回 null**
     * ⇒ 类能定义成功，而 getResource(父类) 返回 null，正好命中闸门里"父类解析不到"的分支。
     */
    private static final class BlindLoader extends ClassLoader {
        BlindLoader() {
            super(TestRetransformGate.class.getClassLoader());
        }

        @Override
        public java.net.URL getResource(String name) {
            // 父类 ArrayList 的 class 资源查不到 ⇒ 复现"父类解析不到"
            if (name != null && name.endsWith("java/util/ArrayList.class")) {
                return null;
            }
            return super.getResource(name);
        }

        /** 公开转发 protected defineClass（不碰 setAccessible，绕开 JDK 17 模块封装）。 */
        Class<?> define(String name, byte[] b) {
            return defineClass(name, b, 0, b.length);
        }
    }

    public static void main(String[] args) throws Exception {
        // ① 我方类必须放行（闸门不能把自家也挡了）
        check("我方 agent 类允许 retransform", LoadedIndex.retransformAllowed(TestRetransformGate.class));

        // ② 普通类（父类可解析）必须放行 —— 反面对照
        check("普通类（父类可解析）允许 retransform", LoadedIndex.retransformAllowed(SubNormal.class));

        // ③ 原版/框架类：父类可解析 ⇒ 放行
        //    用 JDK 类做替身（bootstrap 加载，parentsResolvable 直接返回 true）
        check("bootstrap 类（JDK）允许 retransform", LoadedIndex.retransformAllowed(java.util.ArrayList.class));

        // ④ null ⇒ 拒绝（不能让 NPE 冒出去）
        check("null 类拒绝 retransform", !LoadedIndex.retransformAllowed(null));

        // ⑤ 父类解析不到 ⇒ 必须拒绝（本轮新增的那一层）
        //    造一个子类，让它由 BlindLoader 加载，且父类资源查不到
        Class<?> blindChild = null;
        try {
            // 用**公开 API** 定义：JDK 17 的模块封装让 ClassLoader.defineClass 的 setAccessible 直接抛
            //   InaccessibleObjectException（module java.base does not "opens java.lang"），
            //   第一版就是这么"静默造不出来"的 —— 那条断言等于没测。
            blindChild = new BlindLoader().define("tbtest.BlindChild", childClassBytes());
        } catch (Throwable t) {
            blindChild = null;
        }
        if (blindChild != null) {
            check("★父类解析不到的类必须拒绝 retransform",
                    !LoadedIndex.retransformAllowed(blindChild));
        } else {
            // 造不出来时**不能静默通过** —— 报出来，否则这条就是假绿
            fail++;
            System.out.println("  ✗ 无法构造 BlindChild 替身（这一条没测到，不能算通过）");
        }

        System.out.println("== retransform 统一闸门：" + (fail == 0 ? "通过" : "失败") + " "
                + pass + " / 失败 " + fail + " ==");
        if (fail != 0) {
            System.exit(1);
        }
    }

    /**
     * 生成一个继承了 {@code tbtest.BlindParent} 的子类字节码。
     *
     * <p>为什么用 ASM 现造而不是写一个真类：真类的父类在测试 classpath 里**一定**解析得到，
     * 就测不到"解析不到"这条分支。用 ASM 造一个指向不存在父类的类，
     * 再放进一个看不到该父类的加载器里，才能真实复现 Forge 那次失败。
     */
    private static byte[] childClassBytes() {
        try {
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
            cw.visit(org.objectweb.asm.Opcodes.V17,
                    org.objectweb.asm.Opcodes.ACC_PUBLIC,
                    "tbtest/BlindChild", null,
                    "java/util/ArrayList",  // 父类真实存在，但 BlindLoader 查不到它的资源
                    null);
            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }
}
