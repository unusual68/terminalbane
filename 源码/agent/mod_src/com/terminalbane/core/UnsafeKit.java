package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Unsafe 小工具：用来写「静态 final 字段」（例如把对方的保护集合整个换掉），
 * 因为普通反射写 final 会被 JVM 拒绝，而 setAccessible 到 java.base 私有成员会被模块系统挡。
 */
public final class UnsafeKit {

    private static Object unsafe;
    private static Method staticFieldBase;
    private static Method staticFieldOffset;
    private static Method putObjectMethod;
    private static Method objectFieldOffsetMethod;
    private static Method getObjectMethod;
    private static Method putIntMethod;
    private static Method getIntMethod;

    /** 【修706】ArrayList.size：Field 句柄 / 反射是否可用 / Unsafe 偏移，全部一次探测后缓存（避免每次调都抛 InaccessibleObjectException）。 */
    private static volatile Field sizeFieldCache;
    private static volatile int LIST_REFLECT_STATE = -1;   // -1 未探 / 1 可反射（--add-opens 给了 java.util）/ 0 不行
    private static volatile boolean sizeOffsetReady;
    private static volatile long sizeOffset;
    private static final java.util.concurrent.atomic.AtomicLong LIST_REFLECT = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong LIST_UNSAFE = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong LIST_FAIL = new java.util.concurrent.atomic.AtomicLong();

    private UnsafeKit() {
    }

    private static synchronized boolean init() {
        if (unsafe != null) {
            return true;
        }
        // 【修416 · 取长补短】只做字符串反射拿 `theUnsafe`（不写对 Unsafe 的直接方法调用 ⇒ 对手的
        //   调用点重定向对我们无效）。
        // 【修706 实测 JDK17】`sun.misc.Unsafe` 在 `jdk.unsupported` 里且该模块**默认 opens** ⇒ setAccessible 可用；
        //   `jdk.internal.misc.Unsafe` 在 `java.base` 里、**默认不 opens** ⇒ setAccessible 必抛
        //   InaccessibleObjectException（除非启动参数给了 --add-opens=java.base/jdk.internal.misc）。
        //   所以顺序反过来：先用确定能用的 sun.misc，再试 jdk.internal（给加了 --add-opens 的环境）。
        String[] candidates = {"sun.misc.Unsafe", "jdk.internal.misc.Unsafe"};
        for (int i = 0; i < candidates.length; i++) {
            try {
                Class<?> unsafeClass = Class.forName(candidates[i], false, UnsafeKit.class.getClassLoader());
                Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
                theUnsafe.setAccessible(true);
                Object u = theUnsafe.get(null);
                if (u == null) {
                    continue;
                }
                unsafe = u;
                staticFieldBase = unsafeClass.getMethod("staticFieldBase", Field.class);
                staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", Field.class);
                putObjectMethod = unsafeClass.getMethod("putObject", Object.class, long.class, Object.class);
                objectFieldOffsetMethod = unsafeClass.getMethod("objectFieldOffset", Field.class);
                getObjectMethod = unsafeClass.getMethod("getObject", Object.class, long.class);
                putIntMethod = unsafeClass.getMethod("putInt", Object.class, long.class, int.class);
                getIntMethod = unsafeClass.getMethod("getInt", Object.class, long.class);
                unsafeVia = candidates[i];
                return true;
            } catch (Throwable ignored) {
                // 试下一个来源
            }
        }
        return false;
    }

    /** 【修416】当前 Unsafe 来自哪个类（统计用；null=未就绪）。 */
    private static String unsafeVia;

    /** 【修416】来源一行（体检/统计）。 */
    public static String source() {
        return unsafeVia == null ? "未就绪" : unsafeVia;
    }

    /** 写静态 final 字段（把对方的保护集合作废时用）。 */
    /** 「类是否存在」的一次性缓存：不存在就记住，之后不再反复 Class.forName（手机上抛/吞异常很贵）。 */
    private static final java.util.Set<String> MISSING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 拿一个类；类不存在时返回 {@code null} 并**记住**（下次直接返回 null）。
     * <p>
     * 本项目的反制能力是"**默认全部装载、不依赖是否检测到某个模组**"的，
     * 所以每个维护周期都会去摸一遍各个对手的类 —— 用这个缓存避免"对方没装"时的无谓开销。
     */
    public static Class<?> clazz(String name) {
        if (name == null || MISSING.contains(name)) {
            return null;
        }
        try {
            return Class.forName(name, false, UnsafeKit.class.getClassLoader());
        } catch (Throwable ignored) {
            MISSING.add(name);
            return null;
        }
    }

    public static Class<?> clazz(String name, boolean initialize, ClassLoader loader) {
        if (name == null) {
            return null;
        }
        try {
            return Class.forName(name, initialize, loader);
        } catch (Throwable ignored) {
            // 三参数版本**不缓存**失败：它多用于"主动触发类初始化"的探测（初始化失败是可恢复的场面），
            // 缓存住反而会让后续的重试/接管失效。
            return null;
        }
    }

    public static boolean setStaticFinal(Field field, Object value) {
        if (!init()) {
            return false;
        }
        try {
            field.setAccessible(true);
            long offset = (Long) staticFieldOffset.invoke(unsafe, field);
            Object base = staticFieldBase.invoke(unsafe, field);
            putObjectMethod.invoke(unsafe, base, offset, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 按「类 + 字段名」替换静态字段。 */
    public static boolean replaceStatic(String className, String fieldName, Object value) {
        try {
            Class<?> owner = Class.forName(className);
            Field field = owner.getDeclaredField(fieldName);
            return setStaticFinal(field, value);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 读静态字段。 */
    public static Object getStatic(String className, String fieldName) {
        try {
            Class<?> owner = Class.forName(className);
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 写对象里的 final 字段（普通反射写不了时用）。 */
    public static boolean setObjectField(Object instance, Field field, Object value) {
        if (instance == null || field == null) {
            return false;
        }
        try {
            field.setAccessible(true);
        } catch (Throwable ignored) {
        }
        try {
            field.set(instance, value);
            return true;
        } catch (Throwable ignored) {
        }
        if (!init()) {
            return false;
        }
        try {
            long offset = (Long) objectFieldOffsetMethod.invoke(unsafe, field);
            putObjectMethod.invoke(unsafe, instance, offset, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 写对象里的 int 字段（普通反射失败时用 Unsafe）。 */
    public static boolean setIntField(Object instance, Field field, int value) {
        if (instance == null || field == null) {
            return false;
        }
        try {
            field.setAccessible(true);
            field.setInt(instance, value);
            return true;
        } catch (Throwable ignored) {
        }
        if (!init()) {
            return false;
        }
        try {
            long offset = (Long) objectFieldOffsetMethod.invoke(unsafe, field);
            putIntMethod.invoke(unsafe, instance, offset, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
    /** 把 ArrayList（或它的子类，例如对方的 ProtectedArrayList）里的元素数直接按成 0。 */
    public static boolean zeroListSize(Object list) {
        if (list == null) {
            return false;
        }
        // 路径 1：直接反射写 ArrayList.size —— 只有游戏启动参数带
        // --add-opens=java.base/java.util=ALL-UNNAMED 时才可用（修706：开没开只探一次，不再每次都抛异常）。
        if (reflectOpen()) {
            try {
                sizeField().setInt(list, 0);
                LIST_REFLECT.incrementAndGet();
                return true;
            } catch (Throwable ignored) {
                // 落到 Unsafe（模块被关掉时就是这条路）
            }
        }
        if (unsafeOffset()) {
            try {
                putIntMethod.invoke(unsafe, list, sizeOffset, 0);
                LIST_UNSAFE.incrementAndGet();
                return true;
            } catch (Throwable ignored) {
                // 落到失败计数
            }
        }
        LIST_FAIL.incrementAndGet();
        return false;
    }

    /** Unsafe 通路是否可用（用来打诊断日志）。 */
    public static boolean unsafeAvailable() {
        return init();
    }

    /** 读一个 ArrayList 的真实尺寸（绕过它自己覆写的 size()）。 */
    public static int trueListSize(Object list) {
        if (list == null) {
            return -1;
        }
        if (reflectOpen()) {
            try {
                int n = sizeField().getInt(list);
                LIST_REFLECT.incrementAndGet();
                return n;
            } catch (Throwable ignored) {
                // 落到 Unsafe
            }
        }
        if (unsafeOffset()) {
            try {
                int n = (Integer) getIntMethod.invoke(unsafe, list, sizeOffset);
                LIST_UNSAFE.incrementAndGet();
                return n;
            } catch (Throwable ignored) {
                // 落到失败计数
            }
        }
        LIST_FAIL.incrementAndGet();
        return -1;
    }

    /** ArrayList.size 的 Field 句柄（只取句柄，不 open）。 */
    private static Field sizeField() {
        Field f = sizeFieldCache;
        if (f != null) {
            return f;
        }
        try {
            f = Class.forName("java.util.ArrayList").getDeclaredField("size");
            sizeFieldCache = f;
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 【修706】只探一次：java.util 是否对未命名模块开放。
     *
     * <p>JDK17 强封装下，模块未 opens 时 {@code setAccessible(true)} 会抛 {@code InaccessibleObjectException}；
     * 游戏启动参数通常带 {@code --add-opens=java.base/java.util=ALL-UNNAMED}（见 {@link BaneModRegistry} 的说明），
     * 但换个启动器/版本就可能没有 ⇒ 这里探一次并记住，避免热路径每次调用都抛异常。
     */
    private static boolean reflectOpen() {
        int v = LIST_REFLECT_STATE;
        if (v >= 0) {
            return v == 1;
        }
        synchronized (UnsafeKit.class) {
            if (LIST_REFLECT_STATE >= 0) {
                return LIST_REFLECT_STATE == 1;
            }
            boolean ok = false;
            try {
                Field f = sizeField();
                if (f != null) {
                    f.setAccessible(true);
                    ok = true;
                }
            } catch (Throwable ignored) {
                ok = false;
            }
            LIST_REFLECT_STATE = ok ? 1 : 0;
            return ok;
        }
    }

    /** 【修706】size 的 Unsafe 偏移（只算一次；不需要模块开放）。 */
    private static boolean unsafeOffset() {
        if (sizeOffsetReady) {
            return true;
        }
        synchronized (UnsafeKit.class) {
            if (sizeOffsetReady) {
                return true;
            }
            if (!init()) {
                return false;
            }
            try {
                Field f = sizeField();
                if (f == null) {
                    return false;
                }
                sizeOffset = (Long) objectFieldOffsetMethod.invoke(unsafe, f);
                sizeOffsetReady = true;
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    /**
     * 【20261223】**直接从 ArrayList 内部数组里按引用相等剔除 target**（含第三方代理子类，
     * 例如继承 ArrayList 并覆写 remove/iterator 的代理集合）。全程只改 elementData/size/modCount 原字段，
     * **不经过任何被覆写的 remove/iterator/removeIf** ⇒ 不会触发拦截日志、不会陷入"删不掉还被反复调"的循环。
     * @return 实际剔除的个数（0=不是 ArrayList 或没命中/拿不到字段）
     */
    public static int removeFromArrayList(Object list, Object target) {
        if (list == null || target == null || !(list instanceof java.util.ArrayList)) {
            return 0;
        }
        try {
            Class<?> ac = java.util.ArrayList.class;
            Field edF = ac.getDeclaredField("elementData");
            Field szF = ac.getDeclaredField("size");
            // 【20261224】Android/libcore 的 ArrayList 自身不声明 modCount（在 AbstractList）；
            //   旧实现直接 ac.getDeclaredField("modCount") 抛 NoSuchFieldException ⇒ 整个就地删除恒返 0，
            //   ObjectIdentityPurge 只能退回被覆写的迭代器（日志：UnsafeKit.removeWhere 热点 NoSuchFieldException）。
            //   沿父类链找字段，找不到也不影响 elementData/size 的就地删除。
            Field mcF = fieldInHierarchy(ac, "modCount");
            Object[] arr;
            int n;
            boolean ref = reflectOpen();
            if (ref) {
                try {
                    edF.setAccessible(true);
                    szF.setAccessible(true);
                    arr = (Object[]) edF.get(list);
                    n = szF.getInt(list);
                } catch (Throwable t) {
                    ref = false;
                    if (!init()) {
                        return 0;
                    }
                    long edOff = (Long) objectFieldOffsetMethod.invoke(unsafe, edF);
                    long szOff = (Long) objectFieldOffsetMethod.invoke(unsafe, szF);
                    arr = (Object[]) getObjectMethod.invoke(unsafe, list, edOff);
                    n = (Integer) getIntMethod.invoke(unsafe, list, szOff);
                }
            } else {
                if (!init()) {
                    return 0;
                }
                long edOff = (Long) objectFieldOffsetMethod.invoke(unsafe, edF);
                long szOff = (Long) objectFieldOffsetMethod.invoke(unsafe, szF);
                arr = (Object[]) getObjectMethod.invoke(unsafe, list, edOff);
                n = (Integer) getIntMethod.invoke(unsafe, list, szOff);
            }
            if (arr == null || n <= 0 || n > arr.length) {
                return 0;
            }
            int w = 0;
            int removed = 0;
            for (int i = 0; i < n; i++) {
                Object o = arr[i];
                if (o == target) {
                    removed++;
                    continue;
                }
                arr[w++] = o;
            }
            if (removed == 0) {
                return 0;
            }
            for (int i = w; i < n; i++) {
                arr[i] = null;
            }
            if (ref) {
                try {
                    szF.setInt(list, w);
                } catch (Throwable ignored) {
                }
                if (mcF != null) {
                    try {
                        mcF.setAccessible(true);
                        mcF.setInt(list, mcF.getInt(list) + 1);
                    } catch (Throwable ignored) {
                    }
                }
            } else {
                long szOff = (Long) objectFieldOffsetMethod.invoke(unsafe, szF);
                putIntMethod.invoke(unsafe, list, szOff, w);
                if (mcF != null) {
                    try {
                        long mcOff = (Long) objectFieldOffsetMethod.invoke(unsafe, mcF);
                        putIntMethod.invoke(unsafe, list, mcOff, (Integer) getIntMethod.invoke(unsafe, list, mcOff) + 1);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return removed;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * 【20261223-4】按谓词直接改 ArrayList（含子类）的 elementData/size/modCount：
     * 绕开被覆写的 remove/removeIf（13:13 事故同型），也不走迭代器。匹配/改数组异常按"不匹配"处理。
     */
    public static int removeWhereFromArrayList(Object list, java.util.function.Predicate<Object> match) {
        if (list == null || match == null || !(list instanceof java.util.ArrayList)) {
            return 0;
        }
        try {
            Class<?> ac = java.util.ArrayList.class;
            Field edF = ac.getDeclaredField("elementData");
            Field szF = ac.getDeclaredField("size");
            Field mcF = fieldInHierarchy(ac, "modCount");
            Object[] arr;
            int n;
            boolean ref = reflectOpen();
            if (ref) {
                try {
                    edF.setAccessible(true);
                    szF.setAccessible(true);
                    arr = (Object[]) edF.get(list);
                    n = szF.getInt(list);
                } catch (Throwable t) {
                    ref = false;
                    if (!init()) {
                        return 0;
                    }
                    long edOff = (Long) objectFieldOffsetMethod.invoke(unsafe, edF);
                    long szOff = (Long) objectFieldOffsetMethod.invoke(unsafe, szF);
                    arr = (Object[]) getObjectMethod.invoke(unsafe, list, edOff);
                    n = (Integer) getIntMethod.invoke(unsafe, list, szOff);
                }
            } else {
                if (!init()) {
                    return 0;
                }
                long edOff = (Long) objectFieldOffsetMethod.invoke(unsafe, edF);
                long szOff = (Long) objectFieldOffsetMethod.invoke(unsafe, szF);
                arr = (Object[]) getObjectMethod.invoke(unsafe, list, edOff);
                n = (Integer) getIntMethod.invoke(unsafe, list, szOff);
            }
            if (arr == null || n <= 0 || n > arr.length) {
                return 0;
            }
            int w = 0;
            int removed = 0;
            for (int i = 0; i < n; i++) {
                Object o = arr[i];
                boolean hit;
                try {
                    hit = match.test(o);
                } catch (Throwable t) {
                    hit = false;
                }
                if (hit) {
                    removed++;
                    continue;
                }
                arr[w++] = o;
            }
            if (removed == 0) {
                return 0;
            }
            for (int i = w; i < n; i++) {
                arr[i] = null;
            }
            if (ref) {
                try {
                    szF.setInt(list, w);
                } catch (Throwable t) {
                    SilentWatch.count("UnsafeKit.removeWhere.reflect", t);
                }
                if (mcF != null) {
                    try {
                        mcF.setAccessible(true);
                        mcF.setInt(list, mcF.getInt(list) + 1);
                    } catch (Throwable t) {
                        SilentWatch.count("UnsafeKit.removeWhere.reflect", t);
                    }
                }
            } else {
                long szOff = (Long) objectFieldOffsetMethod.invoke(unsafe, szF);
                putIntMethod.invoke(unsafe, list, szOff, w);
                if (mcF != null) {
                    try {
                        long mcOff = (Long) objectFieldOffsetMethod.invoke(unsafe, mcF);
                        putIntMethod.invoke(unsafe, list, mcOff, (Integer) getIntMethod.invoke(unsafe, list, mcOff) + 1);
                    } catch (Throwable t) {
                        SilentWatch.count("UnsafeKit.removeWhere.unsafe", t);
                    }
                }
            }
            return removed;
        } catch (Throwable t) {
            SilentWatch.count("UnsafeKit.removeWhere", t);
            return 0;
        }
    }

    /** 【20261224】沿类继承链找字段（Android/libcore 的 ArrayList.modCount 在 AbstractList）；
     *  找不到返回 null，调用方按可选字段处理，绝不让整个就地删除因可选字段缺失而失败。 */
    private static Field fieldInHierarchy(Class<?> k, String name) {
        for (Class<?> c = k; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                /* 继续找父类 */
            }
        }
        return null;
    }

    /** 【修706】尺寸口诊断：java.util 开没开放、走的哪条路、成败次数（自检页/回归用）。 */
    public static String listLine() {
        int v = LIST_REFLECT_STATE;
        String port = v == 1 ? "java.util 已开放(反射)"
                : v == 0 ? "java.util 未开放(Unsafe)" : "未探测";
        return "尺寸口=" + port + "/反射" + LIST_REFLECT.get() + "/Unsafe" + LIST_UNSAFE.get() + "/败" + LIST_FAIL.get();
    }
}