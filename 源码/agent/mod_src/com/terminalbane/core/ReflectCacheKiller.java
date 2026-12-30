package com.terminalbane.core;

import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224】JDK 反射缓存破坏器（反“反反射装甲”）。
 *
 * <p>对手会每隔 10ms 对目标类做：
 * <pre>
 * Object rd = Class.reflectionData; // SoftReference&lt;Class$ReflectionData&gt;
 * rd.declaredFields  = new Field[0];
 * rd.declaredMethods = new Method[0];
 * rd.publicFields    = new Field[0];
 * ... 共六个数组全部塞成空数组
 * </pre>
 * 空数组会让 {@code Class.getDeclaredFields/getDeclaredMethods/getMethod} 全部返回空（不是 null，JDK 不会重算）。
 * 本类用 {@code Unsafe} 直接按偏移读取 {@code Class.reflectionData}，把 ReflectionData 里的数组字段
 * 置成 <b>null</b>；JDK 下次反射时就会通过 {@code getDeclaredFields0()} 从 VM 重新生成完整元数据。
 * 之后我们立刻取出 {@link Field}/{@link Method} 句柄并缓存 —— 句柄自带元数据，对手再清缓存也夺不走。
 *
 * <p>纪律：
 * <ul>
 *   <li>只用 {@code sun.misc.Unsafe}（失败再试 {@code jdk.internal.misc.Unsafe}），不依赖
 *       {@code --add-opens java.base/java.lang=ALL-UNNAMED}；</li>
 *   <li><b>不清自己的类</b>（{@code com.terminalbane.*}）与 JDK 类；</li>
 *   <li>失败静默降级：{@link #fieldsOf}/{@link #methodsOf} 仍尝试普通反射，只是在被下毒时拿不到真实元数据；</li>
 *   <li>按类缓存成功拿到的字段/方法数组；类纪元（{@link SwapEpoch}）变化时清缓存。</li>
 * </ul>
 */
public final class ReflectCacheKiller {

    /** 成功清掉数组的次数（每次 breakCache 一次）。 */
    public static final AtomicLong BROKEN = new AtomicLong();
    /** 类还没有缓存 ReflectionData（SoftReference 为空/已被 GC）的次数 —— 此时普通反射本来就可用。 */
    public static final AtomicLong MISS = new AtomicLong();
    /** 清理/取字段/取方法失败次数。 */
    public static final AtomicLong FAIL = new AtomicLong();
    /** 成功取得字段/方法数组的类数（去重后近似：每次首次缓存 +1）。 */
    public static final AtomicLong FIELDS = new AtomicLong();
    public static final AtomicLong METHODS = new AtomicLong();
    /** 因疑似仍被下毒而重试的次数。 */
    public static final AtomicLong RETRIES = new AtomicLong();

    private static final Field[] NO_FIELDS = new Field[0];
    private static final Method[] NO_METHODS = new Method[0];
    private static final int TRIES = 12;

    private static final Map<Class<?>, Field[]> FIELD_CACHE = new ConcurrentHashMap<Class<?>, Field[]>();
    private static final Map<Class<?>, Method[]> METHOD_CACHE = new ConcurrentHashMap<Class<?>, Method[]>();
    private static volatile long cacheEpoch = Long.MIN_VALUE;

    private static final AtomicBoolean TRIED = new AtomicBoolean();
    private static final AtomicBoolean DIAG = new AtomicBoolean();
    private static volatile boolean usable;
    private static volatile Object unsafe;
    private static volatile Class<?> unsafeClass;
    private static volatile Method objectFieldOffsetM;
    private static volatile Method getObjectM;
    private static volatile Method putObjectM;
    private static volatile long reflectionDataOffset = -1L;
    private static volatile long[] rdArrayOffsets = new long[0];

    private ReflectCacheKiller() {
    }

    private static synchronized void init() {
        if (TRIED.get()) {
            return;
        }
        TRIED.set(true);
        try {
            Object u = null;
            Class<?> uc = null;
            try {
                uc = Class.forName("sun.misc.Unsafe");
                Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                u = uf.get(null);
            } catch (Throwable ignored) {
                /* JDK 没有 sun.misc 时再试 jdk.internal */
            }
            if (u == null) {
                try {
                    uc = Class.forName("jdk.internal.misc.Unsafe");
                    Field uf = uc.getDeclaredField("theUnsafe");
                    uf.setAccessible(true);
                    u = uf.get(null);
                } catch (Throwable ignored) {
                    /* 无 Unsafe ⇒ 降级 */
                }
            }
            if (u == null || uc == null) {
                diag("无 Unsafe，" + "反射缓存破坏不可用（降级为普通反射）");
                return;
            }
            Method offM = uc.getMethod("objectFieldOffset", Field.class);
            Method getM = uc.getMethod("getObjectVolatile", Object.class, long.class);
            Method putM = uc.getMethod("putObjectVolatile", Object.class, long.class, Object.class);
            Field rdF = Class.class.getDeclaredField("reflectionData");
            long rdOff = ((Number) offM.invoke(u, rdF)).longValue();
            unsafe = u;
            unsafeClass = uc;
            objectFieldOffsetM = offM;
            getObjectM = getM;
            putObjectM = putM;
            reflectionDataOffset = rdOff;
            usable = true;
        } catch (Throwable t) {
            FAIL.incrementAndGet();
            diag("初始化失败：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : "：" + t.getMessage()));
            SilentWatch.note("ReflectCacheKiller.init", t);
        }
    }

    private static void diag(String msg) {
        if (DIAG.compareAndSet(false, true)) {
            try {
                GuardEvents.report("[反射缓存破坏] " + msg);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
    }

    /** Unsafe 通道是否可用（诊断用）。 */
    public static boolean usable() {
        if (!TRIED.get()) {
            init();
        }
        return usable;
    }

    /** 我们的类与 JDK 类不去清缓存。 */
    private static boolean excluded(Class<?> c) {
        if (c == null) {
            return true;
        }
        String n = c.getName();
        return n.startsWith("com.terminalbane.")
                || n.startsWith("java.") || n.startsWith("javax.")
                || n.startsWith("jdk.") || n.startsWith("sun.") || n.startsWith("com.sun.");
    }

    /**
     * 把 {@code c} 的 ReflectionData 数组全部置 null（无缓存时什么也不做）。
     * <p>幂等、便宜（一次 getObjectVolatile + N 次 putObjectVolatile）；不清自己的类与 JDK 类。
     *
     * @return true = 本次确实清掉了至少一个数组；false = 没有 ReflectionData/被排除/失败
     */
    public static boolean breakCache(Class<?> c) {
        if (c == null || c.isPrimitive() || c.isArray() || excluded(c)) {
            return false;
        }
        if (!TRIED.get()) {
            init();
        }
        if (!usable) {
            return false;
        }
        try {
            Object sr = getObjectM.invoke(unsafe, c, reflectionDataOffset);
            if (!(sr instanceof SoftReference<?> ref)) {
                MISS.incrementAndGet();
                return false;
            }
            Object rd = ref.get();
            if (rd == null) {
                MISS.incrementAndGet();
                return false;
            }
            long[] offs = rdArrayOffsets;
            if (offs.length == 0) {
                offs = offsetsOf(rd.getClass());
                if (offs.length == 0) {
                    FAIL.incrementAndGet();
                    return false;
                }
                rdArrayOffsets = offs;
            }
            for (long off : offs) {
                putObjectM.invoke(unsafe, rd, off, null);
            }
            BROKEN.incrementAndGet();
            return true;
        } catch (Throwable t) {
            FAIL.incrementAndGet();
            SilentWatch.note("ReflectCacheKiller.breakCache", t);
            return false;
        }
    }

    /** 取 Class$ReflectionData 里所有数组字段的 Unsafe 偏移（不要求 setAccessible）。 */
    private static long[] offsetsOf(Class<?> rdClass) {
        try {
            if (TRIED.get() && !usable) {
                return new long[0];
            }
            Object u = unsafe;
            if (u == null) {
                return new long[0];
            }
            Method offM = objectFieldOffsetM;
            if (offM == null) {
                return new long[0];
            }
            // 名称里明确列出的 6 个数组优先；再加 ReflectionData 上所有数组成员（兼容不同 JDK 版本）。
            String[] names = {"publicFields", "declaredFields", "publicMethods",
                    "declaredMethods", "declaredPublicFields", "declaredPublicMethods"};
            List<Long> out = new ArrayList<Long>();
            for (String n : names) {
                addOffset(rdClass, n, u, offM, out);
            }
            for (Field f : rdClass.getDeclaredFields()) {
                if (f.getType().isArray()) {
                    addOffset(rdClass, f.getName(), u, offM, out);
                }
            }
            long[] arr = new long[out.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = out.get(i).longValue();
            }
            return arr;
        } catch (Throwable t) {
            SilentWatch.note("ReflectCacheKiller.offsets", t);
            return new long[0];
        }
    }

    private static void addOffset(Class<?> rdClass, String name, Object u, Method offM, List<Long> out) {
        try {
            Field f = rdClass.getDeclaredField(name);
            if (!Modifier.isStatic(f.getModifiers()) && f.getType().isArray()) {
                long off = ((Number) offM.invoke(u, f)).longValue();
                for (int i = 0; i < out.size(); i++) {
                    if (out.get(i).longValue() == off) {
                        return;
                    }
                }
                out.add(Long.valueOf(off));
            }
        } catch (Throwable ignored) {
            /* 该 JDK 版本没有这个字段 */
        }
    }

    private static void refreshEpoch() {
        long ep = SwapEpoch.get();
        if (ep != cacheEpoch) {
            synchronized (ReflectCacheKiller.class) {
                if (ep != cacheEpoch) {
                    FIELD_CACHE.clear();
                    METHOD_CACHE.clear();
                    cacheEpoch = ep;
                }
            }
        }
    }

    /**
     * 取一个类<b>声明</b>的字段。先破缓存再 {@code getDeclaredFields}，若返回空则重试（防对手 10ms 清空抢先），
     * 成功结果按类缓存（{@link Field} 句柄自带元数据，对手之后清缓存不影响）。
     */
    public static Field[] fieldsOf(Class<?> c) {
        if (c == null) {
            return NO_FIELDS;
        }
        refreshEpoch();
        Field[] hit = FIELD_CACHE.get(c);
        if (hit != null) {
            return hit;
        }
        Field[] raw = null;
        for (int i = 0; i < TRIES; i++) {
            if (i > 0) {
                RETRIES.incrementAndGet();
                if ((i & 1) == 0) {
                    Thread.yield();
                }
            }
            if (!excluded(c)) {
                breakCache(c);
            }
            try {
                raw = c.getDeclaredFields();
            } catch (Throwable t) {
                raw = null;
            }
            if (raw != null && raw.length > 0) {
                break;
            }
        }
        Field[] out = raw == null ? NO_FIELDS : raw;
        if (out.length > 0) {
            FIELDS.incrementAndGet();
            FIELD_CACHE.put(c, out);
        } else if (excluded(c)) {
            // JDK/我方类字段稳定为空可缓存；第三方空结果不缓存：可能只是对手的缓存清理刚好抢赢了，
            //   下次调用继续破缓存重试（避免把“被下毒成空”永久记成真相）。
            FIELD_CACHE.put(c, out);
        }
        return out;
    }

    /** 取一个类<b>声明</b>的方法（先破缓存 + 空结果重试 + 按类缓存）。 */
    public static Method[] methodsOf(Class<?> c) {
        if (c == null) {
            return NO_METHODS;
        }
        refreshEpoch();
        Method[] hit = METHOD_CACHE.get(c);
        if (hit != null) {
            return hit;
        }
        Method[] raw = null;
        for (int i = 0; i < TRIES; i++) {
            if (i > 0) {
                RETRIES.incrementAndGet();
                if ((i & 1) == 0) {
                    Thread.yield();
                }
            }
            if (!excluded(c)) {
                breakCache(c);
            }
            try {
                raw = c.getDeclaredMethods();
            } catch (Throwable t) {
                raw = null;
            }
            if (raw != null && raw.length > 0) {
                break;
            }
        }
        Method[] out = raw == null ? NO_METHODS : raw;
        if (out.length > 0) {
            METHODS.incrementAndGet();
            METHOD_CACHE.put(c, out);
        } else if (excluded(c)) {
            // 同上：第三方空结果不长期缓存，允许下一轮破缓存后恢复。
            METHOD_CACHE.put(c, out);
        }
        return out;
    }

    /**
     * 行为等价于 {@code c.getMethod(name, params)}，但沿继承链直接扫 {@link #methodsOf}（已破缓存），
     * 不依赖 {@code Class.publicMethods} 缓存；找不到再兜底 {@code breakCache + getMethod}。
     * 找不到返回 null。
     */
    public static Method publicMethod(Class<?> c, String name, Class<?>... params) {
        if (c == null || name == null) {
            return null;
        }
        Class<?>[] want = params == null ? new Class<?>[0] : params;
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Method m : methodsOf(k)) {
                if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (m.getName().equals(name) && Arrays.equals(m.getParameterTypes(), want)) {
                    return m;
                }
            }
        }
        // 接口 default 方法：沿继承链接口扫一层。
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (Class<?> itf : k.getInterfaces()) {
                for (Method m : methodsOf(itf)) {
                    if (!Modifier.isStatic(m.getModifiers()) && m.getName().equals(name)
                            && Arrays.equals(m.getParameterTypes(), want)) {
                        return m;
                    }
                }
            }
        }
        if (!excluded(c)) {
            breakCache(c);
        }
        try {
            return c.getMethod(name, want);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 清空本类缓存（测试/类纪元外部变更时用；正常由 SwapEpoch 自动清）。 */
    public static void clearCache() {
        FIELD_CACHE.clear();
        METHOD_CACHE.clear();
    }

    public static String line() {
        return "反折缓存=拆" + BROKEN.get() + "/无缓存" + MISS.get() + "/败" + FAIL.get()
                + "/字段" + FIELDS.get() + "/方法" + METHODS.get() + "/重试" + RETRIES.get();
    }
}
