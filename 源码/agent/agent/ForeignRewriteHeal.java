package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 【20261228】外来改写自愈（读路径还原）。
 *
 * <p>背景（12-28 03:10 / 12:29 实测两次启动崩）：外来 coremod（特征=注入
 * {@code SafeMethodHandle.checkHandleBeforeInvoke}）对含 {@code MethodHandle.invokeExact}
 * 的第三方完整性检查类做改写时插桩位置破坏操作数栈，JVM 校验抛
 * {@code VerifyError: Bad type on operand stack}，启动直接失败。
 * 该改写发生在 coremod 早期阶段，配置开关管不住。
 *
 * <p>刀法（出口兜底，不点名任何第三方）：
 * <ol>
 *   <li>触发判据（行为）：类字节引用 {@code SafeMethodHandle}（= 被外来改写过的标志）
 *       且 JVM 级字节校验失败（隔离加载器 + privateLookupIn 强制逐方法链接）；</li>
 *   <li>恢复：从 {@link ProtectionDomain} 的来源 jar 重读同名 class 原字节，
 *       原字节必须校验通过才采用（原字节也坏 ⇒ 不动，宁可不修）；</li>
 *   <li>只处理<b>首次定义</b>（retransform 的字节不能换结构，绝不动）；</li>
 *   <li>校验/读 jar 任何异常 ⇒ 返回 null 原样放行。</li>
 * </ol>
 * 成本：只有含外来改写特征的类才做 JVM 校验（启动期个位数），其余类零开销。
 */
public final class ForeignRewriteHeal {

    private ForeignRewriteHeal() {
    }

    /** 外来改写特征引用（行为判据，非点名）。 */
    private static final String REWRITE_MARK = "SafeMethodHandle";

    public static byte[] heal(AgentConfig cfg, ClassLoader loader, String className,
                              byte[] bytes, ProtectionDomain pd) {
        if (className == null || bytes == null || bytes.length < 128
                || !Integrity.containsAscii(bytes, REWRITE_MARK)) {
            return null;
        }
        String slash = className.replace('.', '/');
        String bin = slash.replace('/', '.');
        try {
            // 候选诊断：含外来改写特征 ⇒ 记一行（每类一次），证明自愈路径走到了
            AgentLog.throttled("healCand:" + bin,
                    "[外来改写自愈] 候选 " + bin + "（含外来改写特征，pd="
                            + (pd == null ? "null" : String.valueOf(pd.getCodeSource())) + "）");
            // 来源一：CodeSource 是普通 jar 文件
            byte[] orig = fromJar(pd, slash);
            String src = "jar";
            // 来源二：类加载器资源（ModLauncher 的 union 路径不是普通文件，靠这条兜底）
            if (orig == null) {
                orig = ClassNameGuard.reread(loader, slash);
                src = "resource";
            }
            if (orig == null || orig.length < 64) {
                AgentLog.warn("[外来改写自愈] 候选 " + bin + " 找不到原字节（来源 jar/资源都取不到）⇒ 跳过");
                AgentLog.count("heal:noOrig");
                return null;
            }
            // 顺序很重要：先验原字节（原字节也坏 ⇒ 不动，宁可不修）
            if (!jvmVerifyOk(loader, bin, orig)) {
                AgentLog.warn("[外来改写自愈] " + bin + " 的 jar 原字节也过不了 JVM 校验（来源=" + src
                        + "，" + orig.length + " B）⇒ 不动（宁可不修）");
                AgentLog.count("heal:origBad");
                return null;
            }
            if (jvmVerifyOk(loader, bin, bytes)) {
                AgentLog.count("heal:runtimeOk");
                return null; // 运行期字节其实没问题（或判据误命中），不动
            }
            AgentLog.warn("[外来改写自愈] " + bin
                    + " 的运行期字节未通过 JVM 校验（外来 coremod 插桩破坏操作数栈）⇒ 已从来源 jar 还原原字节"
                    + "（避免 VerifyError 启动崩）");
            return orig;
        } catch (Throwable t) {
            AgentLog.count("heal:skip");
            return null;
        }
    }

    /** 从 ProtectionDomain 的 CodeSource 读同名 class；非普通文件/读不到返回 null。 */
    private static byte[] fromJar(ProtectionDomain pd, String slash) {
        try {
            if (pd == null) {
                return null;
            }
            java.security.CodeSource cs = pd.getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            java.net.URI uri = cs.getLocation().toURI();
            if (!"file".equalsIgnoreCase(uri.getScheme())) {
                return null;
            }
            java.io.File jar = new java.io.File(uri);
            if (!jar.isFile()) {
                return null;
            }
            try (java.util.jar.JarFile jf = new java.util.jar.JarFile(jar)) {
                java.util.jar.JarEntry e = jf.getJarEntry(slash + ".class");
                if (e == null) {
                    return null;
                }
                try (java.io.InputStream in = jf.getInputStream(e)) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bo.write(buf, 0, n);
                    }
                    return bo.toByteArray();
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * JVM 级字节校验（隔离加载器 + 强制链接）。
     * 用 {@code privateLookupIn} 逐方法解析——publicLookup 解析不了 private 方法，
     * 会漏掉 12:29 实机那个坏在 private 方法里的 VerifyError。
     *
     * @return true = 校验通过（或预算内无法判定，按通过处理保加载线程）
     */
    static boolean jvmVerifyOk(ClassLoader appLoader, String className, byte[] bytes) {
        final ClassLoader parent = appLoader == null ? ForeignRewriteHeal.class.getClassLoader() : appLoader;
        final String bin = className.replace('/', '.');
        ClassLoader iso = new ClassLoader(parent) {
            @SuppressWarnings("unused")
            Class<?> define(String n, byte[] b) {
                return defineClass(n, b, 0, b.length);
            }
        };
        try {
            IsolationCopies.register(iso);
            Class<?> cls;
            try {
                java.lang.reflect.Method def = iso.getClass().getDeclaredMethod("define", String.class, byte[].class);
                def.setAccessible(true);
                cls = (Class<?>) def.invoke(iso, bin, bytes);
            } catch (java.lang.reflect.InvocationTargetException ite) {
                Throwable cause = ite.getCause() == null ? ite : ite.getCause();
                return !isBytecodeError(cause); // defineClass 抛 VerifyError/ClassFormatError ⇒ 校验失败；其它基建异常 ⇒ 按通过
            } catch (Throwable t) {
                return true; // 基建异常 ⇒ 按通过处理
            }
            IsolationCopies.note(iso, cls);
            // privateLookupIn 是 Java 9+ API（编译 --release 8）⇒ 反射调用
            java.lang.invoke.MethodHandles.Lookup pl;
            try {
                pl = (java.lang.invoke.MethodHandles.Lookup) Class
                        .forName("java.lang.invoke.MethodHandles")
                        .getMethod("privateLookupIn", Class.class, java.lang.invoke.MethodHandles.Lookup.class)
                        .invoke(null, cls, java.lang.invoke.MethodHandles.lookup());
            } catch (VerifyError ve) {
                return false; // 链接期校验失败
            } catch (Throwable t) {
                return true; // 拿不到私有查找 ⇒ 无法判定
            }
            Method[] ms;
            try {
                ms = cls.getDeclaredMethods();
            } catch (VerifyError ve) {
                return false; // ★ 实机 13:15 的 VerifyError 就在这一步抛（被旧 catch(Throwable) 吞了）
            } catch (Throwable t) {
                return true; // 非字节错误 ⇒ 无法判定
            }
            int cap = Math.min(ms.length, 96);
            for (int i = 0; i < cap; i++) {
                Method m = ms[i];
                try {
                    m.setAccessible(true);
                    java.lang.invoke.MethodType mt = java.lang.invoke.MethodType.methodType(
                            m.getReturnType(), m.getParameterTypes());
                    if (Modifier.isStatic(m.getModifiers())) {
                        pl.findStatic(cls, m.getName(), mt);
                    } else {
                        pl.findVirtual(cls, m.getName(), mt);
                    }
                } catch (VerifyError ve) {
                    return false; // 真·字节校验错误
                } catch (Throwable t) {
                    if (isBytecodeError(t)) {
                        return false;
                    }
                    // 成员解析失败/依赖缺 ≠ 字节错误 ⇒ 不据此判坏
                }
            }
            return true;
        } catch (VerifyError ve) {
            return false;
        } catch (Throwable t) {
            return true; // 基建异常 ⇒ 按通过处理，不干预
        }
    }

    /** 沿 cause 链判断是不是 JVM 字节/格式类错误。 */
    private static boolean isBytecodeError(Throwable t) {
        try {
            Throwable c = t;
            for (int i = 0; i < 8 && c != null; i++) {
                if (c instanceof VerifyError || c instanceof ClassFormatError
                        || c instanceof UnsupportedClassVersionError) {
                    return true;
                }
                c = c.getCause();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
