package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修290 · 取长补短 A】自研 klass_ptr。
 * <p>
 * 直接用 {@code sun.misc.Unsafe} 改写对象头里的 klass 指针（压缩指针默认开启 ⇒ offset 8、4 字节；
 * 未开启则 offset 8、8 字节）。等价于对手 super-steve 的
 * {@code plz.lizi.supersteve.api.PLZBase#klassPtr}，但**不依赖任何第三方 mod**。
 * <p>
 * 旧实现（修192/193/194）借的是对手自己的 {@code PLZBase.klassPtr}：对手不在场时
 * {@code Class.forName("plz.lizi.supersteve.api.PLZBase")} 直接失败、静默失效 ⇒ 反换回根本没发生。
 * <p>
 * <b>用法边界</b>：只能把实例换成「字段布局兼容」的类（同名副本 / 父类）。我们只用于
 * **把被掉包的实例换回原版类**这一安全方向（对象内存只会变“简单”，不会越界）。
 * <p>
 * <b>性能</b>：klass word 按 Class 缓存（对手每次调用都 allocateInstance 造临时对象，
 * 我们每 tick 3 次调用就是 3 次分配；缓存后只在首次解析）。
 */
public final class KlassPtr {

    /** 对象头中 klass 指针的偏移（HotSpot：mark word 8 字节之后）。 */
    private static final long OFFSET = 8L;

    private static Object unsafe;
    private static Method mGetIntVolatile;
    private static Method mPutIntVolatile;
    private static Method mAllocInstance;
    private static Method mEnsureInit;
    private static boolean ready;

    /** Class → klass word（压缩指针下的 4 字节值）。 */
    private static final Map<Class<?>, Integer> WORDS = new ConcurrentHashMap<>();

    private static long okCount;
    private static long failCount;
    private static long blockedCount;

    static {
        init();
    }

    private static void init() {
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field f = uc.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            unsafe = f.get(null);
            mGetIntVolatile = uc.getMethod("getIntVolatile", Object.class, long.class);
            mPutIntVolatile = uc.getMethod("putIntVolatile", Object.class, long.class, int.class);
            mAllocInstance = uc.getMethod("allocateInstance", Class.class);
            mEnsureInit = uc.getMethod("ensureClassInitialized", Class.class);
            // 冒烟测试：读一个新对象的 klass word（非 0 即结构符合预期）
            Object probe = new Object();
            Object self = mGetIntVolatile.invoke(unsafe, probe, OFFSET);
            ready = (self instanceof Integer) && ((Integer) self) != 0;
        } catch (Throwable t) {
            ready = false;
        }
    }

    public static boolean ready() {
        return ready;
    }

    public static String stats() {
        return "自研klass_ptr[就绪=" + ready + " ok=" + okCount + " fail=" + failCount + " blocked=" + blockedCount + "]";
    }

    /**
     * 把 {@code o} 的 klass 指针换成 {@code clazz} 的。
     *
     * @return true 表示**确实改写了**；对象本来就是该类、或未就绪/参数非法时返回 false。
     */
    public static boolean swap(Object o, Class<?> clazz) {
        if (!ready || o == null || clazz == null) {
            blockedCount++;
            return false;
        }
        try {
            if (o.getClass() == clazz) {
                return false;
            }
            Integer word = WORDS.get(clazz);
            if (word == null) {
                mEnsureInit.invoke(unsafe, clazz);
                Object probe = mAllocInstance.invoke(unsafe, clazz);
                if (probe == null) {
                    failCount++;
                    return false;
                }
                Object w = mGetIntVolatile.invoke(unsafe, probe, OFFSET);
                if (!(w instanceof Integer) || ((Integer) w) == 0) {
                    failCount++;
                    return false;
                }
                word = (Integer) w;
                WORDS.put(clazz, word);
            }
            mPutIntVolatile.invoke(unsafe, o, OFFSET, word);
            okCount++;
            return true;
        } catch (Throwable t) {
            failCount++;
            return false;
        }
    }

    /** 读对象头里的 klass word（诊断用）。 */
    public static int wordOf(Object o) {
        try {
            Object w = mGetIntVolatile.invoke(unsafe, o, OFFSET);
            return w instanceof Integer ? (Integer) w : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private KlassPtr() {
    }
}
