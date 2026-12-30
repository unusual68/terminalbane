package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 【修929】**字段级硬写**（Unsafe 偏移直写）：最终兜底写 `final` / `static final` 字段。
 *
 * <p>为什么需要：`Field.set` / `privateLookupIn.unreflectSetter` / `VarHandle` 三条路对
 * **final 字段**都可能被 JVM 拒绝（尤其 `static final` 与已 JIT 折叠的常量）。
 * Unsafe 的 `objectFieldOffset` + `putX` 是唯一"JVM 自己也在用"的通道。
 *
 * <p>用途：
 * <ul>
 *   <li>`KernelClampAdapter` 换 `final config` 的第四条策略；</li>
 *   <li>改对手的静态判定常量（上限、开关、白名单容量）；</li>
 *   <li>`MethodHandles.Lookup.IMPL_LOOKUP` 的获取（给需要无限制 Lookup 的调用点）。</li>
 * </ul>
 *
 * <p>纪律：只写"目标 jar 里的类"，不碰 `java.*`/`jdk.*`（除非显式要 `IMPL_LOOKUP`）；失败静默返回 false。
 */
public final class DarkWrite {

    private static volatile Object unsafe;
    private static volatile boolean tried;
    private static final java.util.concurrent.atomic.AtomicLong WROTE =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile Object implLookup;

    private DarkWrite() {
    }

    private static Object unsafe() {
        if (!tried) {
            tried = true;
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                Field f = uc.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                unsafe = f.get(null);
            } catch (Throwable t) {
                SilentWatch.note("DarkWrite.unsafe", t);
            }
        }
        return unsafe;
    }

    public static boolean available() {
        return unsafe() != null;
    }

    /** 写一个**实例**字段（含 final）。 */
    public static boolean setField(Object target, String name, Object value) {
        try {
            Object u = unsafe();
            if (u == null || target == null) {
                return false;
            }
            Field f = fieldOf(target.getClass(), name);
            if (f == null) {
                return false;
            }
            long off = off(u, f);
            if (off < 0L) {
                return false;
            }
            put(u, target, off, f.getType(), value);
            WROTE.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 写一个**静态**字段（含 `static final`）。 */
    public static boolean setStatic(Class<?> owner, String name, Object value) {
        try {
            Object u = unsafe();
            if (u == null || owner == null) {
                return false;
            }
            Field f = fieldOf(owner, name);
            if (f == null || !Modifier.isStatic(f.getModifiers())) {
                return false;
            }
            Object base = invoke(u, "staticFieldBase", new Class<?>[]{Field.class}, f);
            long off = ((Number) invoke(u, "staticFieldOffset", new Class<?>[]{Field.class}, f)).longValue();
            put(u, base, off, f.getType(), value);
            WROTE.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1090】写静态字段，**带 volatile 语义**（`putXVolatile`）。
     *
     * <p>为什么需要：{@code Field.setBoolean} / {@code Unsafe.putBoolean} 对非 volatile 静态字段
     * 不建立 happens-before。我们的回写发生在服务端线程，而读取可能发生在 Netty/渲染/JIT 优化后的
     * 热路径上——没有 volatile 语义时，回写"成功"了但读方可能长期看不到，日志却记成功。
     * 用 volatile 变体可保证可见性（代价是一次内存屏障，字段回溯频率下可忽略）。
     *
     * <p>boolean 没有 `putBooleanVolatile`，用 `putByteVolatile`（HotSpot 里 boolean 就是 1 字节）。
     */
    public static boolean setStaticVolatile(Class<?> owner, String name, Object value) {
        try {
            Object u = unsafe();
            if (u == null || owner == null) {
                return false;
            }
            Field f = fieldOf(owner, name);
            if (f == null || !Modifier.isStatic(f.getModifiers())) {
                return false;
            }
            Object base = invoke(u, "staticFieldBase", new Class<?>[]{Field.class}, f);
            long off = ((Number) invoke(u, "staticFieldOffset", new Class<?>[]{Field.class}, f)).longValue();
            putVolatile(u, base, off, f.getType(), value);
            WROTE.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 写实例字段，带 volatile 语义。 */
    public static boolean setFieldVolatile(Object target, String name, Object value) {
        try {
            Object u = unsafe();
            if (u == null || target == null) {
                return false;
            }
            Field f = fieldOf(target.getClass(), name);
            if (f == null) {
                return false;
            }
            long off = off(u, f);
            if (off < 0L) {
                return false;
            }
            putVolatile(u, target, off, f.getType(), value);
            WROTE.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 拿 `MethodHandles.Lookup.IMPL_LOOKUP`（无限制 Lookup；失败返回 null）。 */
    public static Object implLookup() {
        if (implLookup != null) {
            return implLookup;
        }
        try {
            Object u = unsafe();
            if (u == null) {
                return null;
            }
            Class<?> lk = Class.forName("java.lang.invoke.MethodHandles$Lookup");
            Field f = lk.getDeclaredField("IMPL_LOOKUP");
            Object base = invoke(u, "staticFieldBase", new Class<?>[]{Field.class}, f);
            long off = ((Number) invoke(u, "staticFieldOffset", new Class<?>[]{Field.class}, f)).longValue();
            Object v = invoke(u, "getObject", new Class<?>[]{Object.class, long.class}, base, Long.valueOf(off));
            implLookup = v;
            return v;
        } catch (Throwable t) {
            SilentWatch.note("DarkWrite.implLookup", t);
            return null;
        }
    }

    // ── 内部 ──────────────────────────────────────────────────────

    private static Field fieldOf(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                /* 继续往上找 */
            }
        }
        return null;
    }

    private static long off(Object u, Field f) {
        try {
            if (Modifier.isStatic(f.getModifiers())) {
                return -1L;
            }
            return ((Number) invoke(u, "objectFieldOffset", new Class<?>[]{Field.class}, f)).longValue();
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static void put(Object u, Object base, long off, Class<?> type, Object v) {
        try {
            if (type == int.class || type == Integer.class) {
                invoke(u, "putInt", new Class<?>[]{Object.class, long.class, int.class}, base, Long.valueOf(off),
                        Integer.valueOf(((Number) v).intValue()));
            } else if (type == long.class || type == Long.class) {
                invoke(u, "putLong", new Class<?>[]{Object.class, long.class, long.class}, base, Long.valueOf(off),
                        Long.valueOf(((Number) v).longValue()));
            } else if (type == float.class || type == Float.class) {
                invoke(u, "putFloat", new Class<?>[]{Object.class, long.class, float.class}, base, Long.valueOf(off),
                        Float.valueOf(((Number) v).floatValue()));
            } else if (type == double.class || type == Double.class) {
                invoke(u, "putDouble", new Class<?>[]{Object.class, long.class, double.class}, base, Long.valueOf(off),
                        Double.valueOf(((Number) v).doubleValue()));
            } else if (type == boolean.class || type == Boolean.class) {
                invoke(u, "putBoolean", new Class<?>[]{Object.class, long.class, boolean.class}, base, Long.valueOf(off),
                        v);
            } else {
                invoke(u, "putObject", new Class<?>[]{Object.class, long.class, Object.class}, base, Long.valueOf(off), v);
            }
        } catch (Throwable t) {
            SilentWatch.note("DarkWrite.put", t);
        }
    }

    /** volatile 变体：保证写后对其他线程可见（boolean 用 putByteVolatile）。 */
    private static void putVolatile(Object u, Object base, long off, Class<?> type, Object v) {
        try {
            if (type == int.class || type == Integer.class) {
                invoke(u, "putIntVolatile", new Class<?>[]{Object.class, long.class, int.class}, base,
                        Long.valueOf(off), Integer.valueOf(((Number) v).intValue()));
            } else if (type == long.class || type == Long.class) {
                invoke(u, "putLongVolatile", new Class<?>[]{Object.class, long.class, long.class}, base,
                        Long.valueOf(off), Long.valueOf(((Number) v).longValue()));
            } else if (type == float.class || type == Float.class) {
                invoke(u, "putFloatVolatile", new Class<?>[]{Object.class, long.class, float.class}, base,
                        Long.valueOf(off), Float.valueOf(((Number) v).floatValue()));
            } else if (type == double.class || type == Double.class) {
                invoke(u, "putDoubleVolatile", new Class<?>[]{Object.class, long.class, double.class}, base,
                        Long.valueOf(off), Double.valueOf(((Number) v).doubleValue()));
            } else if (type == boolean.class || type == Boolean.class) {
                byte b = ((Boolean) v).booleanValue() ? (byte) 1 : (byte) 0;
                invoke(u, "putByteVolatile", new Class<?>[]{Object.class, long.class, byte.class}, base,
                        Long.valueOf(off), Byte.valueOf(b));
            } else {
                invoke(u, "putObjectVolatile", new Class<?>[]{Object.class, long.class, Object.class}, base,
                        Long.valueOf(off), v);
            }
        } catch (Throwable t) {
            SilentWatch.note("DarkWrite.putVolatile", t);
        }
    }

    private static Object invoke(Object u, String name, Class<?>[] sig, Object... args) throws Exception {
        java.lang.reflect.Method m = u.getClass().getMethod(name, sig);
        m.setAccessible(true);
        return m.invoke(u, args);
    }

    public static String line() {
        return "硬写=成功" + WROTE.get() + (available() ? "/Unsafe可用" : "/Unsafe不可用");
    }
}
