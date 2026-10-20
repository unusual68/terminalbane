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

    private UnsafeKit() {
    }

    private static synchronized boolean init() {
        if (unsafe != null) {
            return true;
        }
        // 【修416 · 取长补短】优先 `jdk.internal.misc.Unsafe`（JDK9+ 就在 java.base 里），
        //   退化才用旧的 `sun.misc.Unsafe`。两个名字都**只做字符串反射**——
        //   我方**从不**写对 Unsafe 的直接方法调用（字节码 owner 层面），因此
        //   永爱 1.1 `UnsafeTransformer` 的"调用点重定向到 BadUnsafe"**对我们无效**（实测 0 调用点，见卡）。
        String[] candidates = {"jdk.internal.misc.Unsafe", "sun.misc.Unsafe"};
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
        // 路径 1：直接反射写 ArrayList.size —— 游戏启动参数里有
        // --add-opens=java.base/java.util=ALL-UNNAMED，所以这条最稳；
        // 而且 size 是「可变字段」，JIT 必须每次重读，立刻就能被对方的 tick 看到。
        try {
            Field sizeField = Class.forName("java.util.ArrayList").getDeclaredField("size");
            sizeField.setAccessible(true);
            sizeField.setInt(list, 0);
            return true;
        } catch (Throwable ignored) {
        }
        // 路径 2：Unsafe
        if (!init()) {
            return false;
        }
        try {
            Field size = Class.forName("java.util.ArrayList").getDeclaredField("size");
            long offset = (Long) objectFieldOffsetMethod.invoke(unsafe, size);
            putIntMethod.invoke(unsafe, list, offset, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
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
        try {
            Field sizeField = Class.forName("java.util.ArrayList").getDeclaredField("size");
            sizeField.setAccessible(true);
            return sizeField.getInt(list);
        } catch (Throwable ignored) {
        }
        if (!init()) {
            return -1;
        }
        try {
            Field size = Class.forName("java.util.ArrayList").getDeclaredField("size");
            long offset = (Long) objectFieldOffsetMethod.invoke(unsafe, size);
            return (Integer) getIntMethod.invoke(unsafe, list, offset);
        } catch (Throwable ignored) {
            return -1;
        }
    }
}