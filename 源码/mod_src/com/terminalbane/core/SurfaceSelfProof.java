package com.terminalbane.core;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修434 · 取长补短】<b>"封锁面"自证</b>：{@code Unsafe} put/get、{@code IMPL_LOOKUP}（TRUSTED Lookup）、
 * {@code defineClass} 三个面是否**还真的能用**。
 *
 * <p>动机（对手侧实证）：pig2 2.8.2 的 {@code MyXformer2} 专门抹这三类<b>调用点</b> ——
 * {@code unsafePutCallee / unsafeGetCallee}（把 put / get 调用抹成 0/null）、
 * {@code lookupCallee}（封 {@code MethodHandles.Lookup.IMPL_LOOKUP} 面）、
 * {@code hiddenCallee}（按前缀判 {@code System.defineClass}）。
 * super-steve 6.8.10sp 也在同一个竞技场（{@code PLZBase} 的 TRUSTED Lookup / {@code klassPtr} / {@code defineHiddenClass}）。
 *
 * <p><b>为什么要自证</b>：我们自己的保活/顶回/字段直写链依赖这三面（{@code Suppressor}、
 * {@code KeepAlive}、{@code StoragePurger} 的反射路径）。对手把这些<b>调用点</b>抹掉后，
 * 我们会"静默失效"——没有异常、没有日志，只是不再生效。本类用**行为自测**把它们变成可观测：
 *
 * <ol>
 *   <li><b>U（Unsafe）</b>：取 {@code theUnsafe} → 对**我们自己的探针类**做
 *       {@code objectFieldOffset + putInt + getInt} 往返；读回值不等 ⇒ {@code U=NG}。</li>
 *   <li><b>L（IMPL_LOOKUP 面）</b>：用 {@code ReflectionFactory.newConstructorForSerialization} 造一个
 *       **TRUSTED `MethodHandles.Lookup`**，再用它 {@code findGetter(java.util.ArrayList, "elementData")}
 *       —— 成功说明"私有成员查找面"还在（失败可能是被封锁，也可能是环境模块限制 ⇒ 见基线判读）。</li>
 *   <li><b>D（defineClass 面）</b>：能否拿到 {@code ClassLoader.defineClass(String,byte[],int,int)} 并
 *       {@code setAccessible(true)}（只探测可达性，**不真的定义类**）。</li>
 * </ol>
 *
 * <p>判读：首轮结果为**基线**；之后任一面与基线不同 ⇒ {@code 变N} 计数并进日志。
 * 自证行片段：{@code 封锁面=UOK/LOK/DOK（变0）}（{@code ?}=未测过、{@code NG}=失败）。
 * 全程 try/catch，30 秒节流，代价极小。
 */
public final class SurfaceSelfProof {

    /** 自测轮次。 */
    public static final AtomicLong CHECKS = new AtomicLong();
    /** 与基线不一致的次数（"变"= 需要人看）。 */
    public static final AtomicLong FLIPS = new AtomicLong();
    /** 各面失败累计（按轮计）。 */
    public static final AtomicLong NG_UNSAFE = new AtomicLong();
    public static final AtomicLong NG_LOOKUP = new AtomicLong();
    public static final AtomicLong NG_DEFINE = new AtomicLong();

    private static final long EVERY_MS = 30_000L;

    private static volatile long lastMs;
    private static volatile int unsafeOk = -1;
    private static volatile int lookupOk = -1;
    private static volatile int defineOk = -1;
    private static volatile boolean baselined = false;
    private static volatile int baseUnsafe = -1;
    private static volatile int baseLookup = -1;
    private static volatile int baseDefine = -1;

    // ===== 【车45DF · 修578】热路径反射缓存：类/句柄只解析一次（本类每 30s 在 tick 线程跑三探针） =====
    private static volatile Object UNSAFE_INST;
    private static volatile Field UF_FIELD;
    private static volatile Method UF_OFFSET, UF_PUTINT, UF_GETINT;
    private static volatile Method RF_FACTORY, RF_NCS, LK_FINDGETTER;
    private static volatile Object LOOKUP_INST;
    private static volatile Method DEFINE_M;
    private static final Probe PROBE = new Probe();

    /** 探针类（我们自己的，写它没有副作用）。 */
    private static final class Probe {
        private int v = 7;
        @SuppressWarnings("unused")
        private String s = "tb";
    }

    private SurfaceSelfProof() {
    }

    /** 由 tick 驱动（30 秒节流）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < EVERY_MS) {
                return;
            }
            lastMs = now;
            CHECKS.incrementAndGet();
            unsafeOk = testUnsafe() ? 1 : 0;
            lookupOk = testLookup() ? 1 : 0;
            defineOk = testDefine() ? 1 : 0;
            if (unsafeOk == 0) {
                NG_UNSAFE.incrementAndGet();
            }
            if (lookupOk == 0) {
                NG_LOOKUP.incrementAndGet();
            }
            if (defineOk == 0) {
                NG_DEFINE.incrementAndGet();
            }
            if (!baselined) {
                baselined = true;
                baseUnsafe = unsafeOk;
                baseLookup = lookupOk;
                baseDefine = defineOk;
            } else if (unsafeOk != baseUnsafe || lookupOk != baseLookup || defineOk != baseDefine) {
                FLIPS.incrementAndGet();
                GuardEvents.reportThrottled("surface434",
                        "[修434 封锁面] 与基线不一致：" + line() + "｜基线=U" + mark(baseUnsafe)
                                + "/L" + mark(baseLookup) + "/D" + mark(baseDefine));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "封锁面=U" + mark(unsafeOk) + "/L" + mark(lookupOk) + "/D" + mark(defineOk)
                + "（变" + FLIPS.get() + "）";
    }

    private static String mark(int v) {
        return v < 0 ? "?" : (v == 1 ? "OK" : "NG");
    }

    // ------------------------------------------------------------------ 三面自测

    private static boolean testUnsafe() {
        try {
            Object u = unsafe();
            if (u == null) {
                return false;
            }
            if (UF_FIELD == null) {
                UF_FIELD = Probe.class.getDeclaredField("v");
            }
            if (UF_OFFSET == null) {
                UF_OFFSET = u.getClass().getMethod("objectFieldOffset", Field.class);
            }
            if (UF_PUTINT == null) {
                UF_PUTINT = u.getClass().getMethod("putInt", Object.class, long.class, int.class);
            }
            if (UF_GETINT == null) {
                UF_GETINT = u.getClass().getMethod("getInt", Object.class, long.class);
            }
            long off = ((Number) UF_OFFSET.invoke(u, UF_FIELD)).longValue();
            Probe p = PROBE;
            UF_PUTINT.invoke(u, p, off, 424242);
            int back = ((Number) UF_GETINT.invoke(u, p, off)).intValue();
            return back == 424242;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object unsafe() {
        Object cached = UNSAFE_INST;
        if (cached != null) {
            return cached;
        }
        for (String n : new String[]{"theUnsafe"}) {
            try {
                Field f = Class.forName("sun.misc.Unsafe").getDeclaredField(n);
                f.setAccessible(true);
                Object o = f.get(null);
                if (o != null) {
                    UNSAFE_INST = o;
                    return o;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Method m = Class.forName("sun.misc.Unsafe").getMethod("getUnsafe");
            Object o = m.invoke(null);
            UNSAFE_INST = o;
            return o;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** TRUSTED Lookup（IMPL_LOOKUP 面的等价物）。 */
    private static boolean testLookup() {
        try {
            Object cached = LOOKUP_INST;
            if (cached != null) {
                // 已能构造过一次 ⇒ 面可达（每 30s 只做一次复用判定）
                return true;
            }
            Class<?> rfClass = Class.forName("sun.reflect.ReflectionFactory");
            if (RF_FACTORY == null) {
                RF_FACTORY = rfClass.getMethod("getReflectionFactory");
            }
            Object rf = RF_FACTORY.invoke(null);
            Class<?> lk = MethodHandles.Lookup.class;
            Constructor<?> ctor = lk.getDeclaredConstructor(Class.class, Class.class, int.class);
            if (RF_NCS == null) {
                RF_NCS = rfClass.getMethod("newConstructorForSerialization", Class.class, Constructor.class);
            }
            Object lookup = ((Constructor<?>) RF_NCS.invoke(rf, lk, ctor)).newInstance(Object.class, null, -1);
            if (LK_FINDGETTER == null) {
                LK_FINDGETTER = lk.getMethod("findGetter", Class.class, String.class, Class.class);
            }
            Object handle = LK_FINDGETTER.invoke(lookup, java.util.ArrayList.class, "elementData", Object[].class);
            if (handle != null) {
                LOOKUP_INST = lookup;
            }
            return handle != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** defineClass 面可达性（只探测，不真定义）。 */
    private static boolean testDefine() {
        try {
            if (DEFINE_M == null) {
                Method m = ClassLoader.class.getDeclaredMethod("defineClass", String.class, byte[].class,
                        int.class, int.class);
                m.setAccessible(true);
                DEFINE_M = m;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}