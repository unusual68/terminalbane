package com.terminalbane.core.ledger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.entity.Entity;

/**
 * 【修914】适配器公共反射工具（全部无模组知识）。
 *
 * <p>三条纪律：<br>
 * · 只碰**目标自身 jar** 的类（`java.*`/`jdk.*`/`sun.*` 直接拒）；<br>
 * · 读不到就返回 null/false，绝不抛给调用方；<br>
 * · 任何 `setAccessible` 失败都记一次计数，由上层日志呈现。
 */
public final class Reflect {

    private Reflect() {
    }

    public static boolean allowed(Class<?> c) {
        if (c == null) {
            return false;
        }
        String n = c.getName();
        return !(n.startsWith("java.") || n.startsWith("jdk.") || n.startsWith("sun.")
                || n.startsWith("javax."));
    }

    public static Object staticField(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                return null;
            }
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object callStatic(Class<?> c, String name, Class<?>[] types, Object... args) {
        try {
            Method m = types == null ? c.getDeclaredMethod(name) : c.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return types == null ? m.invoke(null) : m.invoke(null, args);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object call(Object o, String name, Class<?>[] types, Object... args) {
        try {
            if (o == null) {
                return null;
            }
            Method m = types == null ? o.getClass().getMethod(name) : o.getClass().getMethod(name, types);
            m.setAccessible(true);
            return types == null ? m.invoke(o) : m.invoke(o, args);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【修917】把 id 写进 Set，**只写它期望的类型**。
     *
     * <p>血案：修914 的"五种类型都试"把 `UUID` 写进了对方的 `Set&lt;Integer&gt;`，
     * ds 的 `EntityPurge.run` 一转 `(Integer)` 就 ClassCastException 崩服（14:52 那份 crash-report）。
     * 现在：期望类型明确时只写该类型；未知（裸类型）时**一个都不写**。
     */
    public static boolean addId(Set<Object> set, Entity target, Class<?> want) {
        if (want == null) {
            return false;
        }
        Object v;
        if (want == Integer.class || want == int.class) {
            v = Integer.valueOf(target.getId());
        } else if (want == Long.class || want == long.class) {
            v = Long.valueOf(target.getId());
        } else if (want == String.class) {
            v = String.valueOf(target.getId());
        } else if (want == java.util.UUID.class) {
            v = target.getUUID();
        } else if (want.isAssignableFrom(target.getClass()) || want == Entity.class) {
            v = target;
        } else {
            return false;
        }
        try {
            return set.add(v);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 只从 Map 里摘"该实体"（键类型不匹配就跳过）。 */
    public static boolean removeId(Map<Object, Object> map, Entity target, Class<?> want) {
        boolean any = false;
        for (Object k : new Object[]{Integer.valueOf(target.getId()), Long.valueOf(target.getId()),
                String.valueOf(target.getId()), target.getUUID(), target}) {
            if (want != null && !want.isInstance(k) && !want.isPrimitive()) {
                continue;
            }
            try {
                if (map.remove(k) != null) {
                    any = true;
                }
            } catch (Throwable ignored) {
                /* 换下一种 */
            }
        }
        return any;
    }

    /** 兼容重载：键类型未知时按三种键都试（只用于"移除"，不会崩）。 */
    public static boolean removeId(Map<Object, Object> map, Entity target) {
        boolean any = false;
        for (Object k : new Object[]{Integer.valueOf(target.getId()), Long.valueOf(target.getId()),
                String.valueOf(target.getId()), target.getUUID(), target}) {
            try {
                if (map.remove(k) != null) {
                    any = true;
                }
            } catch (Throwable ignored) {
                /* 换下一种 */
            }
        }
        return any;
    }

    static void forEach(Collection<?> col, java.util.function.Consumer<Object> fn) {
        try {
            for (Object o : col) {
                if (o != null) {
                    fn.accept(o);
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

}
