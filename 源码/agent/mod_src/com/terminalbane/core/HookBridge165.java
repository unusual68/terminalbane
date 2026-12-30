package com.terminalbane.core;

/**
 * 【第32轮修165】隐藏类创建（classdata 变体）的“改指包装”。
 * <p>原因：{@code Lookup.defineHiddenClassWithClassData} 为 5 槽实参 + 返回值，
 * 3 字节等长哑火塞不下 → 调用点改指到这里：恒返回 null + 记一条“已拦截”。
 * <p>（普通变体 {@code defineHiddenClass} 走 NEUTER 就地哑火，不经此类。）
 */
public final class HookBridge165 {

    private HookBridge165() {
    }

    /** 拦：Lookup.defineHiddenClassWithClassData → 恒返回 null。 */
    public static java.lang.invoke.MethodHandles.Lookup tbHiddenBlock(byte[] bytes, Object classData, boolean nestmate,
                                                                      java.lang.invoke.MethodHandles.Lookup.ClassOption... options) {
        // 【修1133】定义期是隐藏类字节的唯一可见时刻（定义完就不可 retransform、也拿不到字节），
        //   所以先落一份再拦。取证失败不影响拦截语义。
        try {
            com.terminalbane.core.HiddenByteDump.capture(bytes, "WithClassData");
        } catch (Throwable ignored) {
            /* 允许：取证不能影响拦截 */
        }
        try {
            java.io.FileWriter fw = new java.io.FileWriter(
                    "/storage/emulated/0/FCL/terminalbane-agent.log", true);
            fw.write("[TerminalBane-Hook] [已拦截] 隐藏类创建：defineHiddenClassWithClassData（改指包装，返回 null）\n");
            fw.close();
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 【修1133】拦：{@code Lookup.defineHiddenClass(byte[], boolean, ClassOption...)} → 先取证，再恒返回 null。
     *
     * <p>为什么把原来的 {@code NEUTER} 换成改指本方法：NEUTER 是"就地哑火"，字节码从我们眼前过
     * 却什么都看不到；而 {@code [修1120 隐藏类]} 的结论是"运行期无法改写 ⇒ 只能靠加载期封印"，
     * 加载期封印的前提就是<b>拿到那份字节</b>。本方法的行为与 NEUTER 一致（返回 null = 创建失败），
     * 只是顺手把字节与结构摘要落盘，所以不改变任何既有拦截语义。
     */
    public static java.lang.invoke.MethodHandles.Lookup tbHiddenSeal(byte[] bytes, boolean nestmate,
                                                                     java.lang.invoke.MethodHandles.Lookup.ClassOption... options) {
        try {
            // 只走 HiddenByteDump 一条落盘通道：它的 index.txt 里带 tag，等于日志+字节一份搞定，
            // 这里不再另写一份 FileWriter（也避免再多一处硬编码路径）。
            com.terminalbane.core.HiddenByteDump.capture(bytes, "Hidden");
        } catch (Throwable ignored) {
            /* 允许：取证不能影响拦截 */
        }
        return null;
    }

    // ================= 【第32轮修175】句柄面哨兵：findX 运行时判定（命中才拦）=================
    /** “已拦截”日志（直写 agent 日志，同 tbHiddenBlock 风格）。【修281】同类 10 秒节流（治 ×126 刷屏）。 */
    private static final java.util.Map<String, Long> LOG175_LAST =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();

    private static void log175(String s) {
        try {
            long now = (System.nanoTime() / 1_000_000L); // 【车45EY ·修615】单调源：墙钟跳变不再让节流窗口瞬间失效
            synchronized (LOG175_LAST) {
                Long last = LOG175_LAST.get(s);
                if (last != null && now - last < 10000L) {
                    return;
                }
                LOG175_LAST.put(s, now);
                if (LOG175_LAST.size() > 2000) {
                    LOG175_LAST.clear();
                }
            }
            java.io.FileWriter fw = new java.io.FileWriter(
                    "/storage/emulated/0/FCL/terminalbane-agent.log", true);
            fw.write("[TerminalBane-Hook] " + s + "\n");
            fw.close();
        } catch (Throwable ignored) {
        }
    }
    /** 运行时判据：目标类是我方 / 危险类，或方法名高置信危险 → 拦。 */
    private static boolean blocked175(Class<?> c, String name) {
        try {
            String cn = (c == null) ? "" : c.getName();
            if (cn.startsWith("com.terminalbane")) {
                return true;
            }
            if (cn.equals("java.lang.Runtime") || cn.equals("java.lang.ProcessBuilder")
                    || cn.equals("sun.misc.Unsafe") || cn.equals("jdk.internal.misc.Unsafe")
                    || cn.startsWith("com.sun.tools.attach") || cn.startsWith("sun.tools.attach")
                    || cn.equals("java.lang.invoke.MethodHandles")
                    || cn.startsWith("java.lang.invoke.MethodHandles$Lookup")) {
                return true;
            }
            if (name != null) {
                if (name.startsWith("com.terminalbane")) {
                    return true;
                }
                if (name.equals("exec") || name.equals("exit") || name.equals("halt")
                        || name.equals("loadAgent") || name.equals("loadAgentLibrary")
                        || name.equals("loadAgentPath") || name.equals("getRuntime")
                        || name.equals("defineClass") || name.equals("defineHiddenClass")
                        || name.equals("defineAnonymousClass") || name.equals("addTransformer")
                        || name.equals("removeTransformer") || name.equals("retransformClasses")
                        || name.equals("redefineClasses") || name.equals("setSecurityManager")
                        || name.equals("redefineModule") || name.equals("setNativeMethodPrefix")
                        || name.equals("addOpens") || name.equals("addExports")
                        || name.equals("privateLookupIn") || name.equals("unreflect")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
    private static String cn175(Class<?> c) {
        return c == null ? "" : c.getName();
    }
    /** 原样重抛（sneaky-throw；不改调用方可见的异常类型）。 */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneak175(Throwable e) throws T {
        throw (T) e;
    }

    public static java.lang.invoke.MethodHandle tbFindStatic(java.lang.invoke.MethodHandles.Lookup lk,
                                                             Class<?> c, String n, java.lang.invoke.MethodType t) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findStatic(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findStatic(c, n, t);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.MethodHandle tbFindVirtual(java.lang.invoke.MethodHandles.Lookup lk,
                                                              Class<?> c, String n, java.lang.invoke.MethodType t) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findVirtual(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findVirtual(c, n, t);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.MethodHandle tbFindSpecial(java.lang.invoke.MethodHandles.Lookup lk,
                                                              Class<?> c, String n, java.lang.invoke.MethodType t,
                                                              Class<?> specialCaller) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findSpecial(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findSpecial(c, n, t, specialCaller);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.MethodHandle tbFindGetter(java.lang.invoke.MethodHandles.Lookup lk,
                                                             Class<?> c, String n, Class<?> type) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findGetter(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findGetter(c, n, type);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.MethodHandle tbFindSetter(java.lang.invoke.MethodHandles.Lookup lk,
                                                             Class<?> c, String n, Class<?> type) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findSetter(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findSetter(c, n, type);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.MethodHandle tbFindStaticGetter(java.lang.invoke.MethodHandles.Lookup lk,
                                                                   Class<?> c, String n, Class<?> type) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findStaticGetter(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findStaticGetter(c, n, type);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.MethodHandle tbFindStaticSetter(java.lang.invoke.MethodHandles.Lookup lk,
                                                                   Class<?> c, String n, Class<?> type) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findStaticSetter(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findStaticSetter(c, n, type);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.VarHandle tbFindVarHandle(java.lang.invoke.MethodHandles.Lookup lk,
                                                             Class<?> c, String n, Class<?> type) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findVarHandle(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findVarHandle(c, n, type);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    public static java.lang.invoke.VarHandle tbFindStaticVarHandle(java.lang.invoke.MethodHandles.Lookup lk,
                                                                   Class<?> c, String n, Class<?> type) {
        if (blocked175(c, n)) {
            log175("[已拦截] 句柄面：findStaticVarHandle(" + cn175(c) + "#" + n + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findStaticVarHandle(c, n, type);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修176】findConstructor：目标类我方/危险 → 拦；否则原样。 */
    public static java.lang.invoke.MethodHandle tbFindConstructor(java.lang.invoke.MethodHandles.Lookup lk,
                                                                  Class<?> c, java.lang.invoke.MethodType t) {
        if (blocked175(c, "<init>")) {
            log175("[已拦截] 句柄面：findConstructor(" + cn175(c) + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findConstructor(c, t);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修176】findClass：目标名我方/危险 → 拦；否则原样。 */
    public static Class<?> tbFindClass(java.lang.invoke.MethodHandles.Lookup lk, String targetName) {
        if (blocked175(null, targetName)) {
            log175("[已拦截] 句柄面：findClass(" + targetName + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.findClass(targetName);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修178】unreflectSpecial：目标方法声明类我方/危险 或名字危险 → 拦。 */
    public static java.lang.invoke.MethodHandle tbUnreflectSpecial(java.lang.invoke.MethodHandles.Lookup lk,
            java.lang.reflect.Method m, Class<?> specialCaller) {
        if (m != null && blocked175(m.getDeclaringClass(), m.getName())) {
            log175("[已拦截] 句柄面：unreflectSpecial(" + m.getDeclaringClass().getName() + "#" + m.getName() + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.unreflectSpecial(m, specialCaller);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修178】unreflectGetter：目标字段声明类我方/危险 → 拦。 */
    public static java.lang.invoke.MethodHandle tbUnreflectGetter(java.lang.invoke.MethodHandles.Lookup lk,
            java.lang.reflect.Field f) {
        if (f != null && blocked175(f.getDeclaringClass(), f.getName())) {
            log175("[已拦截] 句柄面：unreflectGetter(" + f.getDeclaringClass().getName() + "#" + f.getName() + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.unreflectGetter(f);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修178】unreflectSetter：目标字段声明类我方/危险 → 拦。 */
    public static java.lang.invoke.MethodHandle tbUnreflectSetter(java.lang.invoke.MethodHandles.Lookup lk,
            java.lang.reflect.Field f) {
        if (f != null && blocked175(f.getDeclaringClass(), f.getName())) {
            log175("[已拦截] 句柄面：unreflectSetter(" + f.getDeclaringClass().getName() + "#" + f.getName() + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.unreflectSetter(f);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修178】unreflectConstructor：目标构造器声明类我方/危险 → 拦。 */
    public static java.lang.invoke.MethodHandle tbUnreflectConstructor(java.lang.invoke.MethodHandles.Lookup lk,
            java.lang.reflect.Constructor<?> ctor) {
        if (ctor != null && blocked175(ctor.getDeclaringClass(), "<init>")) {
            log175("[已拦截] 句柄面：unreflectConstructor(" + ctor.getDeclaringClass().getName() + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.unreflectConstructor(ctor);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修178】unreflectVarHandle：目标字段声明类我方/危险 → 拦。 */
    public static java.lang.invoke.VarHandle tbUnreflectVarHandle(java.lang.invoke.MethodHandles.Lookup lk,
            java.lang.reflect.Field f) {
        if (f != null && blocked175(f.getDeclaringClass(), f.getName())) {
            log175("[已拦截] 句柄面：unreflectVarHandle(" + f.getDeclaringClass().getName() + "#" + f.getName() + ")");
            return null;
        }
        try {
            if (lk == null) { return null; }
            return lk.unreflectVarHandle(f);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修181】框架/我方类判据（与 agent 侧 CallFix 同口径的最小内联版）。 */
    private static boolean isFramework165(String dot) {
        if (dot == null || dot.length() == 0) {
            return true;
        }
        return dot.startsWith("net.minecraft") || dot.startsWith("net.minecraftforge")
                || dot.startsWith("com.mojang") || dot.startsWith("cpw.mods")
                || dot.startsWith("org.spongepowered") || dot.startsWith("java.")
                || dot.startsWith("javax.") || dot.startsWith("jdk.") || dot.startsWith("sun.")
                || dot.startsWith("com.sun.") || dot.startsWith("com.google")
                || dot.startsWith("org.slf4j") || dot.startsWith("org.apache")
                || dot.startsWith("it.unimi") || dot.startsWith("io.netty")
                || dot.startsWith("org.lwjgl") || dot.startsWith("org.jetbrains")
                || dot.startsWith("kotlin.") || dot.startsWith("com.terminalbane");
    }

    /** 【第32轮修181】privateLookupIn 哨兵：目标是我方/框架类 → 拦；第三方給自己类用 → 放行。 */
    public static java.lang.invoke.MethodHandles.Lookup tbPrivateLookupIn(Class<?> target,
            java.lang.invoke.MethodHandles.Lookup caller) {
        if (target == null || caller == null || isFramework165(target.getName())) {
            log175("[已拦截] 句柄面：privateLookupIn(" + (target == null ? "null" : target.getName()) + ")");
            return null;
        }
        try {
            return java.lang.invoke.MethodHandles.privateLookupIn(target, caller);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }

    /** 【第32轮修181】unreflect 哨兵：目标方法危险/我方 → 拦；其它 → 放行。 */
    public static java.lang.invoke.MethodHandle tbUnreflect(java.lang.invoke.MethodHandles.Lookup lk,
            java.lang.reflect.Method m) {
        if (lk == null || m == null || blocked175(m.getDeclaringClass(), m.getName())) {
            log175("[已拦截] 句柄面：unreflect(" + (m == null ? "null" : m.getDeclaringClass().getName() + "#" + m.getName()) + ")");
            return null;
        }
        try {
            return lk.unreflect(m);
        } catch (Throwable e) {
            throw sneak175(e);
        }
    }
}