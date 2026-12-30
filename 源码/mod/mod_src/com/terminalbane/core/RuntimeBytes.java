package com.terminalbane.core;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1289】运行期真实字节桥（mod → agent）。
 *
 * <p><b>要治的病</b>：{@link AllReturn#bytesOf} 取的是 {@link ClassLoader#getResourceAsStream} 读到的
 * <b>jar 资源字节</b>——那是"所有 transformer 之前"的那一份。运行期类可能被 Mixin / 他人 transformer
 * 改过字段表；拿这份字节造同名副本，副本与真类的字段布局就可能不一致，换 klass 指针 = 按错布局读写活对象。
 * 上一轮加的 {@code layoutMismatch} 只会**拒绝**这种类（安全，但等于手段失效）。
 *
 * <p><b>做法</b>：调 agent 的 {@code TBAgent.runtimeBytesOf(Class)}——它内部用"只抓字节的 transformer +
 * retransform"拿到<b>过完所有 transformer</b> 的真实字节（{@code ByteSelfProof} 的自证通道，同一套闸门）。
 * 用这份字节造副本，副本与运行期类逐字节同源，布局天然一致。
 *
 * <p><b>代价</b>：一次 retransform（会 deopt 目标类），所以这里**按类缓存**、只在真要造副本时调一次；
 * agent 未加载/拒调用/父类解析不到时返回 null，调用方回落到 jar 资源字节 + 布局闸。
 */
public final class RuntimeBytes {

    /** 缓存上限（每个条目是一份类字节；128 个外部类 ≈ 几 MB 封顶）。 */
    private static final int MAX = 128;

    private static final Map<Class<?>, byte[]> CACHE = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong OK =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static final java.util.concurrent.atomic.AtomicLong MISS =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile Method method;
    private static volatile boolean resolved;
    private static volatile String last = "-";

    private RuntimeBytes() {
    }

    /**
     * 取运行期真实字节；拿不到返回 null（调用方回落 jar 字节）。
     * <p>只对"外部目标类"有意义：原版/框架类、以及我们自己造出来的副本类（TwinLoader）一律直接返回 null。
     */
    public static byte[] of(Class<?> c) {
        if (c == null) {
            return null;
        }
        byte[] hit = CACHE.get(c);
        if (hit != null) {
            return hit;
        }
        try {
            if (c.isArray() || c.isPrimitive() || c.isInterface()) {
                return null;
            }
            ClassLoader cl = c.getClassLoader();
            // 副本类不是"真类"：拿它的运行期字节没有意义，而且 retransform 它会踩到自己的 loader
            if (cl != null && cl.getClass().getName().contains("AllReturn$TwinLoader")) {
                return null;
            }
            String dot = c.getName();
            if (dot.startsWith("java.") || dot.startsWith("javax.") || dot.startsWith("jdk.")
                    || dot.startsWith("com.terminalbane.")) {
                return null;
            }
            Method m = resolve();
            if (m == null) {
                MISS.incrementAndGet();
                return null;
            }
            Object r = m.invoke(null, c);
            if (!(r instanceof byte[])) {
                MISS.incrementAndGet();
                return null;
            }
            byte[] got = (byte[]) r;
            if (got.length < 16) {
                MISS.incrementAndGet();
                return null;
            }
            if (CACHE.size() >= MAX) {
                CACHE.clear();   // 简单上限：宁可重新取一次，也不无限钉住类字节
            }
            CACHE.put(c, got);
            OK.incrementAndGet();
            last = dot;
            return got;
        } catch (Throwable t) {
            SilentWatch.note("RuntimeBytes.of", t);
            return null;
        }
    }

    /** 反射解析 agent 入口（只解析一次；agent 未加载 ⇒ 永久 null）。 */
    private static Method resolve() {
        if (resolved) {
            return method;
        }
        synchronized (RuntimeBytes.class) {
            if (resolved) {
                return method;
            }
            resolved = true;
            try {
                Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                        ClassLoader.getSystemClassLoader());
                method = c.getMethod("runtimeBytesOf", Class.class);
            } catch (Throwable t) {
                method = null;
                SilentWatch.note("RuntimeBytes.resolve", t);
            }
            return method;
        }
    }

    /** 一行状态（审计页用）。 */
    public static String line() {
        return "运行期字节=" + (resolved ? (method == null ? "无 agent" : "可用") : "未探测")
                + " 成功=" + OK.get() + " 缺=" + MISS.get()
                + (last == null || "-".equals(last) ? "" : " 最近：" + last);
    }

    /** 极短标签（状态行里塞得下的那种）。 */
    public static String shortLabel() {
        Method m = method;
        if (m == null) {
            return "jar";
        }
        long n = OK.get();
        return n > 0L ? ("实时×" + n) : "实时";
    }

    /** 累计成功次数。 */
    public static long ok() {
        return OK.get();
    }
}
