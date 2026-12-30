package com.terminalbane.agent;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicLong;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【修736 · P0-2】把「我方 transformer 外壳」藏进**隐藏类**。
 *
 * <p><b>为什么</b>（逆向 外部模组 1.20.1-3.8.0 v34 的实证）：它的
 * {@code InterceptorNeutralizer} 只用两样判据 —— <b>这个类实现了
 * {@code java.lang.instrument.ClassFileTransformer}</b> + 不在它的 skip 前缀里 —— 命中就把
 * {@code transform} 方法体清成 {@code ACONST_NULL; ARETURN}，并对**已加载**的实现类补一次
 * {@code retransformClasses}。我方 修417 的 {@code TransformerProxy}（{@code com.sun.proxy.$ProxyN}）
 * 仍然是"实现该接口的普通类"⇒ 正好落在它的判据里；外壳一旦被挖空，{@code KeepAlive.selfHeal}
 * 只能把**委托**（BaneTransformer）的字节顶回去，救不了这个运行时生成的外壳。
 *
 * <p><b>刀法</b>：用 {@code Lookup.defineHiddenClass} 定义一份只做转发的外壳 —— 隐藏类
 * <b>不会出现在 {@code Instrumentation.getAllLoadedClasses()}</b>、<b>{@code isModifiableClass} 恒 false</b>、
 * <b>不经过 ClassFileLoadHook</b>，所以"按已加载类扫 + retransform"这条链根本看不到它；
 * 它自己也不叫 {@code $ProxyN}，不带任何"可疑包"前缀。
 *
 * <p><b>兼容</b>：agent 以 {@code --release 8} 编译、运行在 17 —— {@code defineHiddenClass}
 * 与 {@code Class#isHidden} 全部**反射**调用；JDK 15 以下返回 null，调用方自动退回
 * {@link TransformerProxy}（行为与今天完全一致）。
 *
 * <p><b>安全</b>：外壳只做一次静态转发，任何异常都吞掉并返回 null（不改字节 = 与 отсутств 一致）；
 * 不在这里做 IO、不触发类加载（铁律①）。
 */
public final class HiddenTransformer {

    /** 隐藏类的内部名（必须与 lookup 类同包）。 */
    public static final String HIDDEN_NAME = "com/terminalbane/agent/TbHiddenXform";

    /** 外壳转发时调用的静态入口（本类方法）。 */
    private static final String DISPATCH = "com/terminalbane/agent/HiddenTransformer";
    private static final String DISPATCH_DESC =
            "(Ljava/lang/Object;Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;Ljava/security/ProtectionDomain;[B)[B";

    private static final AtomicLong CREATED = new AtomicLong();
    private static final AtomicLong CALLS = new AtomicLong();
    /** 【修1284】隐藏类外壳在 JDK 17 上**收不到** retransformClasses 回调（本机实测：
     *  隐藏类实例注册为 ClassFileTransformer 后首载/重转换都不被 JVM 调用）。
     *  因此另挂普通类 {@link RetransformBridge} 负责重转换；这里单独计数，并计入总回调数。 */
    private static final AtomicLong BRIDGE_CALLS = new AtomicLong();
    private static final AtomicLong FALLBACK = new AtomicLong();
    private static volatile String lastNote = "未尝试";

    private HiddenTransformer() {
    }

    /** JDK 是否提供 defineHiddenClass（15+）。 */
    public static boolean available() {
        return defineMethod() != null;
    }

    /**
     * 找 {@code Lookup.defineHiddenClass(byte[], boolean, ClassOption...)}。
     *
     * <p>注意：变参在反射里是 {@code ClassOption[]}，不是 {@code Class[]} ——
     * 最初按 {@code Class[].class} 精确 getMethod 会恒抛 NoSuchMethodException，
     * 表现为"JDK 17 上隐藏类不可用"（测试 TestHiddenTransformer 当场抓到）。
     */
    private static Method defineMethod() {
        try {
            Method[] ms = MethodHandles.Lookup.class.getMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (!"defineHiddenClass".equals(m.getName())) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == byte[].class && p[1] == boolean.class && p[2].isArray()) {
                    return m;
                }
            }
        } catch (Throwable ignored) {
            // 反射被限制 ⇒ 视为不可用，调用方退回动态代理
        }
        return null;
    }

    /**
     * 生成并定义一份隐藏外壳；失败返回 null（调用方退回动态代理）。
     *
     * @param d 委托对象（须有 {@code transform(ClassLoader,String,Class,ProtectionDomain,byte[])}）
     */
    public static java.lang.instrument.ClassFileTransformer create(Object d) {
        if (d == null) {
            return null;
        }
        try {
            byte[] bytes = generate();
            if (bytes == null) {
                FALLBACK.incrementAndGet();
                lastNote = "字节生成失败";
                return null;
            }
            MethodHandles.Lookup lk = MethodHandles.lookup();
            Method def = defineMethod();
            if (def == null) {
                FALLBACK.incrementAndGet();
                lastNote = "JDK 无 defineHiddenClass";
                return null;
            }
            Object options = java.lang.reflect.Array.newInstance(
                    def.getParameterTypes()[2].getComponentType(), 0);
            Object nl = def.invoke(lk, bytes, Boolean.TRUE, options);
            Class<?> hc = (Class<?>) nl.getClass().getMethod("lookupClass").invoke(nl);
            // 【修1294-2】每个外壳自带自己的委托：旧实现把 delegate 存在本类静态字段里，
            //   后建的 Capture 外壳会把先前 BaneTransformer 外壳的委托顶掉（全局转发到最后一个）。
            Constructor<?> ctor = hc.getDeclaredConstructor(Object.class);
            ctor.setAccessible(true);
            Object inst = ctor.newInstance(d);
            CREATED.incrementAndGet();
            lastNote = "已定义 " + hc.getName();
            AgentLog.detail("hidden", "[修736 隐藏外壳] " + lastNote
                    + "（isHidden=true，不进 getAllLoadedClasses、不可 retransform）");
            return (java.lang.instrument.ClassFileTransformer) inst;
        } catch (Throwable t) {
            FALLBACK.incrementAndGet();
            lastNote = "定义失败：" + t.getClass().getSimpleName();
            AgentLog.throttled("hidden-fail",
                    "[修736 隐藏外壳] 定义失败（退回动态代理）：" + t.getClass().getSimpleName()
                            + " / " + String.valueOf(t.getMessage()));
            return null;
        }
    }

    /** 反射判断一个 transformer 是不是隐藏类实例（JDK 14- 一律 false）。 */
    public static boolean isHidden(Object t) {
        if (t == null) {
            return false;
        }
        try {
            Method m = Class.class.getMethod("isHidden");
            Object r = m.invoke(t.getClass());
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 给台账/自证行用的一句话。 */
    public static String summary() {
        return "隐藏外壳：定义 " + CREATED.get() + " 次／转发 " + CALLS.get() + " 次／重转换桥 "
                + BRIDGE_CALLS.get() + " 次／退回代理 " + FALLBACK.get() + " 次（" + lastNote + "）";
    }

    /** 回调总数 = 外壳转发 + 重转换桥转发（两者任一发生都证明运行期通道活着）。 */
    public static long calls() {
        return CALLS.get() + BRIDGE_CALLS.get();
    }

    /** 隐藏外壳自身收到的回调数（用于判断首载是否由外壳处理）。 */
    public static long shellCalls() {
        return CALLS.get();
    }

    /** 【修1284】重转换桥转发时登记一次（由 {@link RetransformBridge} 调用）。 */
    public static void noteBridgeCall() {
        BRIDGE_CALLS.incrementAndGet();
    }

    public static long created() {
        return CREATED.get();
    }

    // ── 以下由隐藏外壳调用 ────────────────────────────────────────────────

    /**
     * 隐藏外壳的唯一入口：转发给**该外壳自己的**委托。
     *
     * <p>调用计数是「外壳还活着」的最硬证据 —— 外壳被清空时这里**一次都不会被调到**，
     * 与委托是否改写字节无关（委托对大多数类返回 null 也照样计数）。
     */
    public static byte[] dispatch(Object delegate, ClassLoader loader, String className,
                                  Class<?> classBeingRedefined, ProtectionDomain pd,
                                  byte[] classfileBuffer) {
        try {
            CALLS.incrementAndGet();
            Object d = delegate;
            if (d == null) {
                return null;
            }
            boolean isMain = false;
            try {
                isMain = (d == TBAgent.TRANSFORMER);
            } catch (Throwable ignored) {
            }
            // 【20261224】双通道去重：重转换桥刚处理完同一回调（桥排在主外壳之前时）⇒ 主外壳不再重复转发。
            if (isMain && RetransformBridge.bridgeJustHandledMain(className, classBeingRedefined)) {
                BaneTransformer.DEDUP_FORWARDS.incrementAndGet();
                return null;
            }
            Method m = findTransform(d.getClass());
            if (m == null) {
                return null;
            }
            byte[] out = (byte[]) m.invoke(d, new Object[]{loader, className, classBeingRedefined, pd, classfileBuffer});
            // 主外壳处理完 ⇒ 记出口标记；同一轮稍后到的重转换桥回调据此跳过（本机实测两者都会被 JVM 回调）。
            if (isMain) {
                RetransformBridge.noteShellExit(className, classBeingRedefined);
            }
            return out;
        } catch (Throwable t) {
            AgentLog.count("silent:hiddenDispatch");
            return null;
        }
    }

    private static Method findTransform(Class<?> c) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            Method[] ms = k.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (!"transform".equals(m.getName()) || m.getParameterTypes().length != 5
                        || !byte[].class.equals(m.getReturnType())) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                } catch (Throwable ignored) {
                    // 公开方法不需要 setAccessible
                }
                return m;
            }
        }
        return null;
    }

    // ── 字节生成 ─────────────────────────────────────────────────────────

    private static byte[] generate() {
        try {
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
                    HIDDEN_NAME, null, "java/lang/Object",
                    new String[]{"java/lang/instrument/ClassFileTransformer"});
            cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "delegate",
                    "Ljava/lang/Object;", null, null).visitEnd();

            MethodVisitor ctor = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(Ljava/lang/Object;)V", null, null);
            ctor.visitCode();
            ctor.visitVarInsn(Opcodes.ALOAD, 0);
            ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            ctor.visitVarInsn(Opcodes.ALOAD, 0);
            ctor.visitVarInsn(Opcodes.ALOAD, 1);
            ctor.visitFieldInsn(Opcodes.PUTFIELD, HIDDEN_NAME, "delegate", "Ljava/lang/Object;");
            ctor.visitInsn(Opcodes.RETURN);
            ctor.visitMaxs(2, 2);
            ctor.visitEnd();

            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "transform",
                    "(Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;Ljava/security/ProtectionDomain;[B)[B",
                    null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitFieldInsn(Opcodes.GETFIELD, HIDDEN_NAME, "delegate", "Ljava/lang/Object;");
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitVarInsn(Opcodes.ALOAD, 2);
            mv.visitVarInsn(Opcodes.ALOAD, 3);
            mv.visitVarInsn(Opcodes.ALOAD, 4);
            mv.visitVarInsn(Opcodes.ALOAD, 5);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, DISPATCH, "dispatch", DISPATCH_DESC, false);
            mv.visitInsn(Opcodes.ARETURN);
            mv.visitMaxs(6, 6);
            mv.visitEnd();

            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            AgentLog.count("silent:hiddenGen");
            return null;
        }
    }
}
