package com.terminalbane.agent;

import java.io.InputStream;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修741】类名护栏：交回 JVM 的字节，`this_class` 必须等于请求的类名。
 *
 * <h2>为什么要它（2026-11-18 两局实证）</h2>
 * 两局崩溃都是同一形态：JVM 要定义类 A，拿到的字节却是类 B ——
 * <pre>
 *   NoClassDefFoundError: net/minecraftforge/event/server/ServerStoppingEvent
 *       (wrong name: IlllIllllII/.../IllllIlIIll)              ← 全知之刃的类
 *   NoClassDefFoundError: net/minecraft/client/.../TimeArgument$Info$Template
 *       (wrong name: net/minecraft/client/renderer/LevelRenderer$RenderInfoMap)
 * </pre>
 * 机制是「某个类变换器带着『当前类字节/类名』的共享状态，遇到嵌套加载时把外层字节返回给内层请求」。
 * 我们治不了别人的状态，但可以在**最后一道出口**验一次：不对就把字节挡下来。
 *
 * <h2>刀法</h2>
 * <ol>
 *   <li><b>验</b>：解析 {@code classfileBuffer} 的 {@code this_class}（最小常量池扫描，不依赖 ASM）；</li>
 *   <li><b>不一致时重读</b>：用 {@code loader.getResourceAsStream(name + ".class")} 把**原始产物**再取一次
 *       （读资源不触发 defineClass ⇒ 不会再进变换管道），取回后仍要验；</li>
 *   <li><b>仍不对</b>：计数 {@link #FAILED} 并原样放行（我们救不了，但绝不假装救过）。</li>
 * </ol>
 *
 * <p><b>安全边界</b>：解析失败（非 class / 截断）⇒ 一律原样放行，绝不猜；{@code className == null}
 * （隐藏类/匿名类）⇒ 跳过；重读带 ThreadLocal 递归闸；本类只读不写，绝不修改任何字节。
 *
 * <p><b>可测性</b>：{@link #guard} 与 {@link #thisClass} 都是纯函数式入口，单测用两个真实 class 文件对拍。
 */
public final class ClassNameGuard {

    /** 已经验过的类数（自证：证明这道闸真的在跑）。 */
    public static final AtomicLong CHECKED = new AtomicLong();
    /** 名字与字节不一致的次数。 */
    public static final AtomicLong MISMATCH = new AtomicLong();
    /** 通过重读**救回来**的次数。 */
    public static final AtomicLong RECOVERED = new AtomicLong();
    /** 判出不一致、但重读也救不回来的次数。 */
    public static final AtomicLong FAILED = new AtomicLong();

    /** 重读递归闸（资源读取若意外触发类加载，内层不再进护栏）。 */
    private static final ThreadLocal<Boolean> IN_GUARD = new ThreadLocal<Boolean>();

    private static final int MAX_CLASS_BYTES = 32 * 1024 * 1024;

    private ClassNameGuard() {
    }

    public static String line() {
        return "类名护栏=验" + CHECKED.get() + "/拦" + MISMATCH.get() + "/救" + RECOVERED.get()
                + (FAILED.get() > 0L ? "/弃" + FAILED.get() : "");
    }

    /** 测试与非自证路径用的统计清零。 */
    static void resetForTest() {
        CHECKED.set(0L);
        MISMATCH.set(0L);
        RECOVERED.set(0L);
        FAILED.set(0L);
    }

    /**
     * 出口校验：{@code bytes} 的 this_class 必须等于 {@code className}（斜杠形式）。
     *
     * @return 可安全交给 JVM 的字节：正常情况下原样返回；名字不符时返回**重读到的正确字节**；
     *         救不回来时原样返回（并计 {@link #FAILED}），绝不返回 {@code null} 之外的臆造内容。
     */
    public static byte[] guard(boolean enabled, ClassLoader loader, String className, byte[] bytes) {
        // loader == null 时无法重读（bootstrap 类/合成调用），只验不给药：直接放行，避免噪音。
        if (!enabled || bytes == null || bytes.length < 16 || className == null || loader == null) {
            return bytes;
        }
        if (Boolean.TRUE.equals(IN_GUARD.get())) {
            return bytes;
        }
        IN_GUARD.set(Boolean.TRUE);
        try {
            CHECKED.incrementAndGet();
            String actual = thisClass(bytes);
            if (actual == null || actual.equals(className)) {
                return bytes;                   // 解析不了就放行；一致就是正常
            }
            MISMATCH.incrementAndGet();
            AgentLog.warn("[修741 类名护栏] 请求 " + className.replace('/', '.')
                    + "，字节里是 " + actual.replace('/', '.') + "（loader=" + loader + "）");
            byte[] fixed = reread(loader, className);
            if (fixed != null) {
                String fixedName = thisClass(fixed);
                if (className.equals(fixedName)) {
                    RECOVERED.incrementAndGet();
                    AgentLog.warn("[修741 类名护栏] 已用重读字节替换：" + className.replace('/', '.')
                            + "（" + fixed.length + " B）");
                    return fixed;
                }
            }
            FAILED.incrementAndGet();
            AgentLog.warn("[修741 类名护栏] 重读救不回：" + className.replace('/', '.')
                    + " ⇒ 原样放行（这局很可能仍会崩在 wrong name）");
            return bytes;
        } catch (Throwable t) {
            AgentLog.count("silent:ClassNameGuard");
            return bytes;
        } finally {
            IN_GUARD.remove();
        }
    }

    /** 重读原始 class 资源（不经 defineClass/变换管道）。失败一律 null。 */
    static byte[] reread(ClassLoader loader, String className) {
        String res = className + ".class";
        try {
            InputStream in = loader == null ? null : loader.getResourceAsStream(res);
            if (in == null) {
                in = ClassLoader.getSystemResourceAsStream(res);
            }
            if (in == null) {
                return null;
            }
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(16384);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > MAX_CLASS_BYTES) {
                        return null;            // 超限：不接（不猜）
                    }
                }
                byte[] b = bos.toByteArray();
                return (b.length >= 16) ? b : null;
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 最小 class 解析：只取 this_class 的名字（斜杠形式）。任何异常/畸形 ⇒ {@code null}。
     * <p>只读常量池，不做任何校验；解析不出来就说明这不该由我们下结论。
     */
    static String thisClass(byte[] b) {
        try {
            if (b.length < 16) return null;
            int p = 0;
            if (((b[0] & 0xFF) << 24 | (b[1] & 0xFF) << 16 | (b[2] & 0xFF) << 8 | (b[3] & 0xFF)) != 0xCAFEBABE) {
                return null;
            }
            p = 8;                                    // magic(4) + minor(2) + major(2)
            int cpCount = u2(b, p);
            p += 2;
            int[] classNameIndex = new int[cpCount];
            String[] utf8 = new String[cpCount];
            p = scanConstantPool(b, p, cpCount, classNameIndex, utf8);
            if (p < 0) return null;
            p += 2;                                   // access_flags
            int thisClass = u2(b, p);
            if (thisClass <= 0 || thisClass >= cpCount) return null;
            int nameIdx = classNameIndex[thisClass];
            if (nameIdx <= 0 || nameIdx >= cpCount) return null;
            return utf8[nameIdx];
        } catch (Throwable t) {
            return null;
        }
    }

    private static int scanConstantPool(byte[] b, int p, int cpCount, int[] classIdx, String[] utf8) {
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p++] & 0xFF;
            switch (tag) {
                case 1: {                              // Utf8
                    int len = u2(b, p);
                    p += 2;
                    utf8[i] = new String(b, p, len, java.nio.charset.StandardCharsets.UTF_8);
                    p += len;
                    break;
                }
                case 7:                                // Class
                    classIdx[i] = u2(b, p);
                    p += 2;
                    break;
                case 8: case 16: case 19: case 20:     // String / MethodType / Module / Package
                    p += 2;
                    break;
                case 15:                               // MethodHandle
                    p += 3;
                    break;
                case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                    p += 4;
                    break;
                case 5: case 6:                        // Long / Double（占两个槽）
                    p += 8;
                    i++;
                    break;
                default:
                    return -1;
            }
            if (p >= b.length) return -1;
        }
        return p;
    }

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }
}
