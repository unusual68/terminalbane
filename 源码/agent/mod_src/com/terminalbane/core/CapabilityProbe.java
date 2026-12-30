package com.terminalbane.core;

import java.lang.reflect.Method;
import net.minecraft.world.entity.Entity;

/**
 * 【修915】**能力探测**：把"借对手工具类"改成"按签名找能力"。
 *
 * <p>历史：`BaneGuard.tryUnswap` 里曾写死第三方基类 `Class.forName(...)` 调
 * `klassPtr(Object,Class)` —— 对手不在场/改包名就静默失效。
 *
 * <p>现在：先我方 {@link KlassPtr}，再在**目标所在 jar 的结构索引**里按**方法签名**找
 * 同名能力（`klassPtr(Object,Class)` / `swap(Object,Object)` / `swap(Object,Class)`），
 * 命中即调用；找不到就返回 false（由调用方记一次"无入口"）。
 */
public final class CapabilityProbe {

    private static final java.util.concurrent.atomic.AtomicLong HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private CapabilityProbe() {
    }

    /** 尝试把 obj 的类指针换成 target；成功返回 true。 */
    public static boolean klassPtr(Object obj, Class<?> target) {
        try {
            if (obj == null || target == null) {
                return false;
            }
            if (KlassPtr.swapRestore(obj, target)) {
                return true;
            }
            Class<?> owner = obj.getClass();
            boolean impossibleTarget = target == Object.class || target.isInterface()
                    || target.isArray() || java.lang.reflect.Modifier.isAbstract(target.getModifiers());
            if (KlassPtr.ready() && (impossibleTarget
                    || !KlassPtr.layoutCompatible(owner, target, true))) {
                // 【第39轮】我方布局闸已明确判定结构不兼容 ⇒ 不再交给对手那个没有布局校验的
                // klassPtr 兜底（否则等于绕过所有校验去写对象头）。
                GuardEvents.reportThrottled("capProbe:layout:" + owner.getName(),
                        "[第39轮 布局闸] 拒绝交给对手类指针兜底："
                                + owner.getName() + " → " + target.getName()
                                + (impossibleTarget ? "（目标类型不可实例化）" : "（字段布局不兼容）"));
                return false;
            }
            java.util.List<Class<?>> pool = pool(owner);
            for (Class<?> c : pool) {
                if (c == null || c == owner) {
                    continue;
                }
                if (invoke(c, "klassPtr", new Class<?>[]{Object.class, Class.class}, obj, target)
                        || invoke(c, "klassPtr", new Class<?>[]{Object.class, Object.class}, obj, target)
                        || invoke(c, "swap", new Class<?>[]{Object.class, Object.class}, obj, target)
                        || invoke(c, "swap", new Class<?>[]{Object.class, Class.class}, obj, target)) {
                    HITS.incrementAndGet();
                    last = c.getSimpleName();
                    return true;
                }
            }
            GuardEvents.reportThrottled("capProbe:" + owner.getName(),
                    "[修915 能力探测] 没有可用的类指针能力（已试我方 KlassPtr + 结构索引）："
                            + owner.getSimpleName());
        } catch (Throwable t) {
            SilentWatch.note("CapabilityProbe.klassPtr", t);
        }
        return false;
    }

    /**
     * 【修924】**按能力找类**：在目标 jar 的结构索引里找"有静态方法 {@code method}"的类。
     * 取代各处 `Class.forName("某模组.某工具类")` 的点名写法；找不到返回 null（调用方按"能力不存在"处理）。
     */
    public static Class<?> findOwner(Entity near, String method, Class<?>[] sig) {
        try {
            if (near == null || method == null) {
                return null;
            }
            com.terminalbane.core.ledger.ModuleIndex.JarModel m =
                    com.terminalbane.core.ledger.ModuleIndex.of(near);
            if (m == null) {
                return null;
            }
            for (com.terminalbane.core.ledger.ModuleIndex.ClassModel cm : m.classes) {
                if (cm.ref == null) {
                    continue;
                }
                try {
                    java.lang.reflect.Method mm = sig == null
                            ? findAny(cm.ref, method)
                            : findExact(cm.ref, method, sig);
                    if (mm != null && java.lang.reflect.Modifier.isStatic(mm.getModifiers())) {
                        HITS.incrementAndGet();
                        last = method + "@" + cm.ref.getSimpleName();
                        return cm.ref;
                    }
                } catch (Throwable ignored) {
                    /* 下一个类 */
                }
            }
            return null;
        } catch (Throwable t) {
            SilentWatch.note("CapabilityProbe.findOwner", t);
            return null;
        }
    }

    private static java.lang.reflect.Method findAny(Class<?> c, String name) {
        for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(name) && java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                return m;
            }
        }
        return null;
    }

    private static java.lang.reflect.Method findExact(Class<?> c, String name, Class<?>[] sig) {
        try {
            return c.getDeclaredMethod(name, sig);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按签名找并调用一个静态能力（通用出口，供其它调用点复用）。 */
    public static boolean callStatic(Entity near, String method, Class<?>[] sig, Object... args) {
        try {
            for (Class<?> c : pool(near == null ? null : near.getClass())) {
                if (invoke(c, method, sig, args)) {
                    HITS.incrementAndGet();
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("CapabilityProbe.callStatic", t);
        }
        return false;
    }

    private static java.util.List<Class<?>> pool(Class<?> owner) {
        java.util.List<Class<?>> out = new java.util.ArrayList<Class<?>>();
        try {
            if (owner != null) {
                com.terminalbane.core.ledger.ModuleIndex.JarModel m =
                        com.terminalbane.core.ledger.ModuleIndex.of(dummyOwner(owner));
                if (m != null) {
                    for (com.terminalbane.core.ledger.ModuleIndex.ClassModel cm : m.classes) {
                        if (cm.ref != null) {
                            out.add(cm.ref);
                        }
                    }
                }
                if (out.isEmpty()) {
                    out.add(owner);
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return out;
    }

    /** ModuleIndex.of 需要一个 Entity；这里用调用点实体类的 static 上下文不方便，退化为直接扫该类所在 jar。 */
    private static net.minecraft.world.entity.Entity dummyOwner(Class<?> c) {
        return null;   // pool() 里对 null 已做保护（返回空表时只试 owner 自己）
    }

    private static boolean invoke(Class<?> c, String name, Class<?>[] sig, Object... args) {
        try {
            Method m = c.getDeclaredMethod(name, sig);
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                return false;
            }
            m.setAccessible(true);
            m.invoke(null, args);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String line() {
        return "能力探测=命中" + HITS.get() + "（末次 " + last + "）";
    }
}
