package com.terminalbane.core;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【第32轮修290 · 取长补短 A】自研 klass_ptr。
 * <p>
 * 直接用 {@code sun.misc.Unsafe} 改写对象头里的 klass 指针（压缩指针默认开启 ⇒ offset 8、4 字节；
 * 未开启则 offset 8、8 字节）。等价于对手 外部模组 的
 * {@code com.example.mod.api.第三方基类#klassPtr}，但**不依赖任何第三方 mod**。
 * <p>
 * 旧实现（修192/193/194）借的是对手自己的 {@code 第三方基类.klassPtr}：对手不在场时
 * {@code Class.forName("...")} 直接失败、静默失效 ⇒ 反换回根本没发生。
 * <p>
 * <b>用法边界</b>：只能把实例换成「字段布局兼容」的类（同名副本 / 父类）。我们只用于
 * **把被掉包的实例换回原版类**这一安全方向（对象内存只会变“简单”，不会越界）。
 * <p>
 * 【第39轮 · 类指针对比后的安全升级】
 * <ul>
 *   <li><b>MethodHandle 快速路径</b>（借第三方模组自定义 Unsafe 代理的思路）：优先用
 *       {@code MethodHandles.Lookup} 绑定 {@code sun.misc.Unsafe} 的公开方法，省掉每次
 *       {@code Method.invoke} 的装箱/反射检查；绑定失败自动退回反射，不影响可用性。</li>
 *   <li><b>结构性宽度探针</b>（借 Lessier 按对象头实测指针宽度的思路）：用一个只有
 *       {@code int marker} 的探针类，读 {@code objectFieldOffset}：12 = 压缩 4 字节、
 *       16 = 非压缩 8 字节、8 = 紧凑对象头；再故意写入 marker 从 offset 8 读回验证。
 *       不再只信 MXBean；与 MXBean 冲突时 fail-closed 禁用。</li>
 *   <li><b>通用字段布局闸</b>（借 外部模组 / Lessier 的布局校验）：比对从父类继承下来的
 *       所有实例字段（声明类 + 字段名 + 类型 + 真实偏移）。普通
 *       {@link #swap(Object, Class)} 只允许目标布局是当前布局的子集（只会变“简单”，
 *       不会给对象凭空加字段）；只有显式 {@link #swapRestore(Object, Class)} 的恢复路径
 *       才允许朝“字段更多”的原类展开。初始化失败、字段偏移拿不到、类型/偏移对不上
 *       一律拒绝（fail-closed），并计数留痕。可用 {@code -Dtb.klassPtrLayoutGate=0} 关闭。</li>
 * </ul>
 *
 * <p><b>性能</b>：klass word 按 Class 缓存（对手每次调用都 allocateInstance 造临时对象，
 * 我们每 tick 3 次调用就是 3 次分配；缓存后只在首次解析）。
 */
public final class KlassPtr {

    /** 对象头中 klass 指针的偏移（HotSpot：mark word 8 字节之后）。 */
    private static final long OFFSET = 8L;

    private static Object unsafe;
    private static Method mGetIntVolatile;
    private static Method mPutIntVolatile;
    private static Method mGetLongVolatile;
    private static Method mPutLongVolatile;
    private static Method mAllocInstance;
    private static Method mEnsureInit;
    /** 【修1288】实例字段偏移读取（字段布局闸用）。 */
    private static Method mFieldOffset;

    /** 【第39轮】MethodHandle 快速路径（绑定失败为 null，自动退回反射）。 */
    private static MethodHandle mhGetInt;
    private static MethodHandle mhPutInt;
    private static MethodHandle mhGetLong;
    private static MethodHandle mhPutLong;
    private static MethodHandle mhAlloc;
    private static MethodHandle mhEnsure;
    private static MethodHandle mhFieldOffset;
    private static boolean fastPath;

    private static boolean ready;
    private static boolean compressed = true;
    private static boolean widthKnown;
    /** 【审查修复 P0-3】紧凑对象头（off 时 OFFSET 失效）。 */
    private static boolean compactHeaders;
    /** 【审查修复 P0-3】结构性自检失败（同/异类 word 比对不通过）。 */
    private static boolean selfCheckFailed;
    /** 【第39轮】结构性宽度探针失败（objectFieldOffset 拿不到/读回不一致）。 */
    private static boolean widthProbeFailed;

    /** Class → klass word（压缩=4 字节，非压缩=8 字节；统一存 long）。 */
    private static final Map<Class<?>, Long> WORDS = new ConcurrentHashMap<>();

    /**
     * 【第39轮】字段布局闸开关。只影响 KlassPtr 自己的通用闸（AllReturn 另有逐字段闸）；
     * 默认开启，出问题时可用 JVM 参数 {@code -Dtb.klassPtrLayoutGate=0} 退回旧行为。
     */
    private static final boolean LAYOUT_GATE =
            !"0".equals(System.getProperty("tb.klassPtrLayoutGate", "1"));

    /** 布局判定的结果缓存；键带 allowExpand 与 Class 身份哈希，防止同名不同加载器串味。 */
    private static final Map<String, Boolean> LAYOUT_CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong LAYOUT_REJECTED = new AtomicLong();
    private static volatile String lastLayoutReject = "-";

    private static long okCount;
    private static long failCount;
    private static long blockedCount;

    /** 宽度探针：只有一个 int 实例字段，用来实测对象头宽度。 */
    private static final class WidthProbe {
        @SuppressWarnings("unused")
        int marker;
    }

    private static final class FieldInfo {
        final String owner;
        final String name;
        final String type;
        final long offset;

        FieldInfo(String owner, String name, String type, long offset) {
            this.owner = owner;
            this.name = name;
            this.type = type;
            this.offset = offset;
        }
    }

    private static final class Layout {
        final List<FieldInfo> fields = new ArrayList<>();
    }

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
            mGetLongVolatile = uc.getMethod("getLongVolatile", Object.class, long.class);
            mPutLongVolatile = uc.getMethod("putLongVolatile", Object.class, long.class, long.class);
            mAllocInstance = uc.getMethod("allocateInstance", Class.class);
            mEnsureInit = uc.getMethod("ensureClassInitialized", Class.class);
            // 【修1288】字段偏移：sun.misc.Unsafe 在 JDK17 仍保留 objectFieldOffset(Field)；
            //   取不到只是让"布局闸"退化成"不做偏移比对"，**不能**把整个换类能力拖死。
            try {
                mFieldOffset = uc.getMethod("objectFieldOffset", Field.class);
            } catch (Throwable ignored) {
                mFieldOffset = null;
            }
            // 【第39轮】优先绑定 MethodHandle 快速路径；任何一步失败都保留反射调用可用。
            bindMethodHandles(uc);

            // 【第39轮】先做结构性宽度探针：不依赖 MXBean，直接看对象头里第一个 int 字段的偏移。
            boolean mxKnown = false;
            boolean mxCompressed = false;
            try {
                Class<?> beanC = Class.forName("com.sun.management.HotSpotDiagnosticMXBean");
                Object bean = java.lang.management.ManagementFactory.getPlatformMXBean((Class) beanC);
                Object opt = beanC.getMethod("getVMOption", String.class).invoke(bean, "UseCompressedClassPointers");
                Object val = opt.getClass().getMethod("getValue").invoke(opt);
                mxCompressed = Boolean.parseBoolean(String.valueOf(val));
                mxKnown = true;
            } catch (Throwable ignored) {
                /* 某些精简 JRE 没有 MXBean：仍可用宽度探针完成判定 */
            }

            // 【审查修复 P0-3 · 2026-12-01】紧凑对象头（JDK 21+ -XX:+UseCompactObjectHeaders）会把
            //   mark+klass 压成 8 字节，OFFSET=8 直接指到第一个字段 ⇒ 写下去就是内存破坏。命中即禁用。
            try {
                Class<?> beanC = Class.forName("com.sun.management.HotSpotDiagnosticMXBean");
                Object bean = java.lang.management.ManagementFactory.getPlatformMXBean((Class) beanC);
                Object opt = beanC.getMethod("getVMOption", String.class).invoke(bean, "UseCompactObjectHeaders");
                Object val = opt.getClass().getMethod("getValue").invoke(opt);
                if (Boolean.parseBoolean(String.valueOf(val))) {
                    compactHeaders = true;
                    widthKnown = mxKnown;
                    if (mxKnown) {
                        compressed = mxCompressed;
                    }
                    ready = false;
                    return;
                }
            } catch (Throwable ignored) {
                /* JDK 17 没有这个选项 ⇒ 视为未启用 */
            }

            int probed = probeWidth();
            if (probed == 0) {
                // 拿不到真实对象头宽度 ⇒ 绝不猜宽度去写活对象。
                widthProbeFailed = true;
                ready = false;
                widthKnown = mxKnown;
                if (mxKnown) {
                    compressed = mxCompressed;
                }
                return;
            }
            if (mxKnown && mxCompressed != (probed == 4)) {
                // MXBean 与实测对象头矛盾：宁可禁用，不带着冲突结论写对象。
                selfCheckFailed = true;
                widthKnown = true;
                compressed = probed == 4;
                ready = false;
                return;
            }
            compressed = probed == 4;
            widthKnown = true;

            // 【审查修复 P0-3】结构性自检（不再只看"非 0"）：
            //   同类的两个实例必须读到同一个 word，不同类必须读到不同的 word。
            //   任一不满足 ⇒ OFFSET 不是 klass 指针 ⇒ 永久禁用，绝不带着错的偏移去写活对象。
            Object pa = new Object();
            Object pb = new Object();
            Object pc = new int[0];
            long wa = readWord(pa);
            long wb = readWord(pb);
            long wc = readWord(pc);
            boolean same = wa != 0L && wa == wb;
            boolean differs = wa != wc;
            boolean aligned = compressed || (wa & 7L) == 0L;
            ready = same && differs && aligned;
            if (!ready) {
                selfCheckFailed = true;
            }
        } catch (Throwable t) {
            ready = false;
        }
    }

    /** 【第39轮】绑定 MethodHandle；只绑定 sun.misc.Unsafe 的公开方法，失败就留 null。 */
    private static void bindMethodHandles(Class<?> uc) {
        try {
            MethodHandles.Lookup lk = MethodHandles.publicLookup();
            mhGetInt = lk.findVirtual(uc, "getIntVolatile",
                    MethodType.methodType(int.class, Object.class, long.class)).bindTo(unsafe);
            mhPutInt = lk.findVirtual(uc, "putIntVolatile",
                    MethodType.methodType(void.class, Object.class, long.class, int.class)).bindTo(unsafe);
            mhGetLong = lk.findVirtual(uc, "getLongVolatile",
                    MethodType.methodType(long.class, Object.class, long.class)).bindTo(unsafe);
            mhPutLong = lk.findVirtual(uc, "putLongVolatile",
                    MethodType.methodType(void.class, Object.class, long.class, long.class)).bindTo(unsafe);
            mhAlloc = lk.findVirtual(uc, "allocateInstance",
                    MethodType.methodType(Object.class, Class.class)).bindTo(unsafe);
            mhEnsure = lk.findVirtual(uc, "ensureClassInitialized",
                    MethodType.methodType(void.class, Class.class)).bindTo(unsafe);
            try {
                mhFieldOffset = lk.findVirtual(uc, "objectFieldOffset",
                        MethodType.methodType(long.class, Field.class)).bindTo(unsafe);
            } catch (Throwable ignored) {
                mhFieldOffset = null;
            }
            fastPath = mhGetInt != null && mhPutInt != null && mhGetLong != null
                    && mhPutLong != null && mhAlloc != null && mhEnsure != null;
        } catch (Throwable ignored) {
            // 绑定中途失败时保留已经绑好的句柄；每个 raw 方法独立判断 null。
            fastPath = mhGetInt != null && mhPutInt != null && mhGetLong != null
                    && mhPutLong != null && mhAlloc != null && mhEnsure != null;
        }
    }

    /**
     * 【第39轮】实测 klass 指针宽度，并验证 offset 8 确实读得到对象头。
     *
     * @return 4 = 压缩指针；8 = 非压缩指针；0 = 未知/紧凑对象头/探针失败（调用方应禁用）
     */
    private static int probeWidth() {
        try {
            Field f = WidthProbe.class.getDeclaredField("marker");
            long off = rawFieldOffset(f);
            if (off != 12L && off != 16L) {
                // 8 = 紧凑对象头（mark+klass 共 8 字节，第一个字段就在 offset 8）；其他 = 异常布局
                return 0;
            }
            Object probe = rawAlloc(WidthProbe.class);
            if (probe == null) {
                return 0;
            }
            for (int mark : new int[]{0x5A5A5A5A, 0xA5A5A5A5}) {
                rawPutInt(probe, off, mark);
                long lw = rawGetLong(probe, OFFSET);
                if (off == 12L) {
                    // 压缩头：offset 8 是 4 字节 klass，紧接着 offset 12 是 marker
                    if ((int) (lw >>> 32) != mark) {
                        return 0;
                    }
                } else {
                    // 非压缩头：offset 8 是完整 8 字节 klass；marker 在 offset 16，不能出现在高 32 位
                    int iw = rawGetInt(probe, OFFSET);
                    if (lw == 0L || (int) lw != iw || (int) (lw >>> 32) == mark) {
                        return 0;
                    }
                }
            }
            return off == 12L ? 4 : 8;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static boolean ready() {
        return ready;
    }

    public static String stats() {
        return "自研klass_ptr[就绪=" + ready + " 压缩=" + (widthKnown ? compressed : "未知")
                + (compactHeaders ? " 紧凑头=是(已禁用)" : "")
                + (selfCheckFailed ? " 自检=失败(已禁用)" : "")
                + (widthProbeFailed ? " 宽度探针=失败(已禁用)" : "")
                + " 访问=" + (fastPath ? "MethodHandle" : "反射")
                + " 布局闸=" + (LAYOUT_GATE ? "开" : "关")
                + " 布局拒=" + LAYOUT_REJECTED.get()
                + " ok=" + okCount + " fail=" + failCount + " blocked=" + blockedCount + "]";
    }

    /**
     * 把 {@code o} 的 klass 指针换成 {@code clazz} 的（**只允许目标布局是当前布局的子集**）。
     *
     * <p>用于“降级 / 换同名副本 / 缩小到父类”这类只会让对象内存变简单的操作。
     * 想从降级后的父类换回原类（目标字段更多）必须显式走 {@link #swapRestore(Object, Class)}。
     *
     * @return true 表示**确实改写了**；对象本来就是该类、或未就绪/参数非法/布局不兼容时返回 false。
     */
    public static boolean swap(Object o, Class<?> clazz) {
        return swap0(o, clazz, false);
    }

    /**
     * 【第39轮】恢复方向：允许目标类的字段布局是当前类的**超集**（把降级/孪生换回字段更多的原类）。
     * 仍然要求两边在公共字段上“声明类 + 名字 + 类型 + 偏移”一致；仅用于回滚/还原路径。
     */
    public static boolean swapRestore(Object o, Class<?> clazz) {
        return swap0(o, clazz, true);
    }

    /** 【修1283】隐藏类换类被拒次数（自证/排障用）。 */
    private static final java.util.concurrent.atomic.AtomicLong hiddenBlockedCount =
            new java.util.concurrent.atomic.AtomicLong();

    public static long hiddenBlockedCount() {
        return hiddenBlockedCount.get();
    }

    /** 【修1283】是否 JVM 隐藏类（lambda / 动态代理 / 运行期动态生成类）。 */
    public static boolean isHiddenType(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            if (c.isHidden()) {
                return true;
            }
            String n = c.getName();
            return ClassMatch.isHidden(n) || n.contains("$$Lambda$");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean swap0(Object o, Class<?> clazz, boolean allowExpand) {
        if (!ready || o == null || clazz == null) {
            blockedCount++;
            return false;
        }
        try {
            Class<?> actual = o.getClass();
            if (actual == clazz) {
                return false;
            }
            // 【修1283】隐藏类（动态代理 / lambda / 超级史蒂夫动态生成实体）禁止做对象头换类：
            //   JVMTI 隐藏类的 klass 与元数据生命周期不受常规 redefine/retransform 管理，
            //   把它的实例换成普通类对象（或反向）后，G1 GC 扫描线程会读到损坏指针
            //   （实机 2026-12-21 02:40:32 GC Thread#3 SIGSEGV，R0=0x00000008f2fa41cc，8s 前刚换过隐藏类）。
            //   仅保留恢复方向（目标就是原隐藏类，即 allowExpand && hiddenTarget），供回滚使用。
            boolean hiddenActual = isHiddenType(actual);
            boolean hiddenTarget = isHiddenType(clazz);
            if (hiddenActual || hiddenTarget) {
                if (!(allowExpand && hiddenTarget)) {
                    hiddenBlockedCount.incrementAndGet();
                    try {
                        GuardEvents.reportThrottled("klassHidden:" + clazz.getName(),
                                "[修1283] 拒绝隐藏类换类（" + actual.getName() + " → " + clazz.getName()
                                        + "，allowExpand=" + allowExpand + "）");
                    } catch (Throwable ignored) {
                        /* 允许：日志失败不影响拒绝 */
                    }
                    blockedCount++;
                    return false;
                }
            }
            if (clazz.isPrimitive() || clazz.isArray() || clazz.isInterface()
                    || clazz == Object.class || Modifier.isAbstract(clazz.getModifiers())) {
                blockedCount++;
                return false;
            }
            if (LAYOUT_GATE && !layoutCompatible(actual, clazz, allowExpand)) {
                blockedCount++;
                return false;
            }
            Long word = WORDS.get(clazz);
            if (word == null) {
                rawEnsure(clazz);
                Object probe = rawAlloc(clazz);
                if (probe == null) {
                    failCount++;
                    return false;
                }
                long w = readWord(probe);
                if (w == 0L) {
                    failCount++;
                    return false;
                }
                word = Long.valueOf(w);
                WORDS.put(clazz, word);
            }
            long old = readWord(o);
            if (old == 0L) {
                failCount++;
                return false;
            }
            writeWord(o, word.longValue());
            // 【修959】写后校验；宽度/偏移不对就回滚，绝不留下“看起来换了、其实写坏”的对象。
            if (o.getClass() == clazz) {
                okCount++;
                // 【修1097】换类真的发生了 ⇒ 推进纪元：按类缓存字段的组件必须整体失效重建，
                //   否则换类后仍拿旧类的 Field 写新对象（静默失效）。
                try {
                    SwapEpoch.bump("swap→" + clazz.getSimpleName());
                } catch (Throwable ignored) {
                    /* 允许：纪元失败不影响换类本身 */
                }
                return true;
            }
            writeWord(o, old);
            failCount++;
            return false;
        } catch (Throwable t) {
            failCount++;
            return false;
        }
    }

    /**
     * 【第39轮】字段布局兼容性判定（严格模式：{@code to} 的字段必须是 {@code from} 的子集）。
     *
     * <p>比较从父类继承链下来的所有实例字段，键含声明类、字段名，并同时核对类型与真实偏移。
     * 任一未知偏移/反射异常/类身份缺失都按不兼容处理（fail-closed）。
     */
    public static boolean layoutCompatible(Class<?> from, Class<?> to) {
        return layoutCompatible(from, to, false);
    }

    /**
     * @param allowExpand true 时允许 {@code from} 与 {@code to} 任一方向是对方子集（仅恢复路径用）
     */
    public static boolean layoutCompatible(Class<?> from, Class<?> to, boolean allowExpand) {
        if (!ready || from == null || to == null) {
            return false;
        }
        String key = from.getName() + "@" + System.identityHashCode(from)
                + "->" + to.getName() + "@" + System.identityHashCode(to)
                + (allowExpand ? ":R" : ":S");
        Boolean cached = LAYOUT_CACHE.get(key);
        if (cached != null) {
            return cached.booleanValue();
        }
        try {
            Layout a = layoutOf(from);
            Layout b = layoutOf(to);
            boolean ok = false;
            if (a != null && b != null) {
                ok = covered(a, b) || (allowExpand && covered(b, a));
            }
            if (LAYOUT_CACHE.size() >= 4096) {
                LAYOUT_CACHE.clear();
            }
            LAYOUT_CACHE.put(key, Boolean.valueOf(ok));
            if (!ok) {
                rejectLayout(from, to);
            }
            return ok;
        } catch (Throwable t) {
            rejectLayout(from, to);
            return false;
        }
    }

    /** 收集一个类（含所有父类，直到 Object）的全部实例字段。字段偏移拿不到 ⇒ null（拒绝）。 */
    private static Layout layoutOf(Class<?> cls) throws Throwable {
        Layout out = new Layout();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                String key = c.getName() + "#" + f.getName();
                if (seen.put(key, Boolean.TRUE) != null) {
                    continue; // 同一类中不可能重名；防御性去重
                }
                long off = rawFieldOffset(f);
                if (off < 0L) {
                    return null;
                }
                out.fields.add(new FieldInfo(c.getName(), f.getName(), f.getType().getName(), off));
            }
        }
        return out;
    }

    /** {@code required} 的每个字段都必须在 {@code container} 里同声明类、同名、同类型、同偏移。 */
    private static boolean covered(Layout container, Layout required) {
        for (FieldInfo need : required.fields) {
            FieldInfo hit = null;
            for (FieldInfo have : container.fields) {
                if (have.owner.equals(need.owner) && have.name.equals(need.name)) {
                    hit = have;
                    break;
                }
            }
            if (hit == null || !hit.type.equals(need.type) || hit.offset != need.offset) {
                return false;
            }
        }
        return true;
    }

    private static void rejectLayout(Class<?> from, Class<?> to) {
        LAYOUT_REJECTED.incrementAndGet();
        lastLayoutReject = (from == null ? "?" : from.getName()) + "→"
                + (to == null ? "?" : to.getName());
    }

    /** 【第39轮】布局闸拒绝次数（诊断用）。 */
    public static long layoutRejected() {
        return LAYOUT_REJECTED.get();
    }

    /** 【第39轮】最近一次布局闸拒绝的 from→to（诊断用）。 */
    public static String lastLayoutReject() {
        return lastLayoutReject;
    }

    private static long readWord(Object o) throws Throwable {
        if (compressed) {
            return ((long) rawGetInt(o, OFFSET)) & 0xFFFFFFFFL;
        }
        return rawGetLong(o, OFFSET);
    }

    private static void writeWord(Object o, long word) throws Throwable {
        if (compressed) {
            rawPutInt(o, OFFSET, (int) word);
        } else {
            rawPutLong(o, OFFSET, word);
        }
    }

    private static int rawGetInt(Object o, long off) throws Throwable {
        if (mhGetInt != null) {
            return (int) mhGetInt.invokeExact(o, off);
        }
        Object v = mGetIntVolatile.invoke(unsafe, o, off);
        return ((Integer) v).intValue();
    }

    private static void rawPutInt(Object o, long off, int val) throws Throwable {
        if (mhPutInt != null) {
            mhPutInt.invokeExact(o, off, val);
            return;
        }
        mPutIntVolatile.invoke(unsafe, o, off, Integer.valueOf(val));
    }

    private static long rawGetLong(Object o, long off) throws Throwable {
        if (mhGetLong != null) {
            return (long) mhGetLong.invokeExact(o, off);
        }
        Object v = mGetLongVolatile.invoke(unsafe, o, off);
        return ((Long) v).longValue();
    }

    private static void rawPutLong(Object o, long off, long val) throws Throwable {
        if (mhPutLong != null) {
            mhPutLong.invokeExact(o, off, val);
            return;
        }
        mPutLongVolatile.invoke(unsafe, o, off, Long.valueOf(val));
    }

    private static Object rawAlloc(Class<?> c) throws Throwable {
        if (mhAlloc != null) {
            return (Object) mhAlloc.invokeExact(c);
        }
        return mAllocInstance.invoke(unsafe, c);
    }

    private static void rawEnsure(Class<?> c) throws Throwable {
        if (mhEnsure != null) {
            mhEnsure.invokeExact(c);
            return;
        }
        mEnsureInit.invoke(unsafe, c);
    }

    private static long rawFieldOffset(Field f) throws Throwable {
        if (f == null) {
            return -1L;
        }
        if (mhFieldOffset != null) {
            return (long) mhFieldOffset.invokeExact(f);
        }
        if (mFieldOffset == null) {
            return -1L;
        }
        Object v = mFieldOffset.invoke(unsafe, f);
        return v instanceof Long ? ((Long) v).longValue() : -1L;
    }

    /** 读对象头里的 klass word（诊断用）。 */
    public static int wordOf(Object o) {
        try {
            return (int) readWord(o);
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 【修1288】实例字段在对象内的偏移（给"字段布局闸"用）。
     *
     * <p>语义：返回 {@code >=0} = 真实偏移；{@code -1} = **不知道**（未就绪/静态字段/JDK 不提供）。
     * 把"不知道"和"偏移是 0"分开，是为了让判据 fail-closed 得对：闸门只在两边都拿到真实偏移时才比数值，
     * 任何一边是 -1 就按"不可比"处理（由调用方的字段名/数量比对兜底），而不是把 -1 当合法偏移。
     */
    public static long fieldOffset(Field f) {
        if (!ready || f == null) {
            return -1L;
        }
        try {
            long off = rawFieldOffset(f);
            return off >= 0L ? off : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    private KlassPtr() {
    }
}
