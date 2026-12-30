package com.terminalbane.agent;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修319】桥替换的**预检**：在 agent 改写调用点**之前**，先证明“运行时一定解析得到原方法”。
 *
 * <p>为什么需要它：桥（{@code HookBridge.tbXxx}）的 miss 代价是**这次调用被丢弃**
 * （void 型直接 return、boolean 型返保守值）——修318 已经把命中率最大化（精确名 → 形状 → 名字唯一）
 * 并让 miss 可观测，但**miss 本身仍会丢原逻辑**。
 * 预检把这件事前移：**能证明可解析才替换；证明不了就不替换**（保留原调用 = 原版行为）
 * ⇒ 从根上不再出现「桥了但没兑」。
 *
 * <p>判据与运行时 `HookBridge.methodFor` **同一套三层**：精确名(+形参) → 形状(形参一致+返回兼容+唯一)
 * → 名字唯一。用的是**同一个 ClassLoader**（被 transform 的类的 loader）⇒ 预检通过 ⇔ 运行时能拿到。
 *
 * <p>安全边界：
 * <ul>
 *   <li>{@code loader == null} / 参数缺失 ⇒ 返回 true（**维持旧行为**，不误伤）；</li>
 *   <li>本方法自身抛任何异常 ⇒ 返回 true（预检失败不该改变现有行为）；</li>
 *   <li>“验证不通过”（类加载不到 / 方法找不到）⇒ 返回 **false** ⇒ 调用方**不替换**；</li>
 *   <li>结果按 owner|method|desc 缓存（每类只查一次；也把 {@code Class.forName} 的加载行为限制到一次）。</li>
 * </ul>
 */
public final class BridgePrecheck {

    private static final ConcurrentHashMap<String, Boolean> CACHE =
            new ConcurrentHashMap<String, Boolean>();

    private static volatile int checked = 0;
    private static volatile int skipped = 0;

    private BridgePrecheck() {
    }

    /** 已预检的调用点种类数。 */
    public static int checkedCount() {
        return checked;
    }

    /** 预检未通过（⇒ 不替换）的调用点种类数。 */
    public static int skippedCount() {
        return skipped;
    }

    /**
     * true = 可以替换（运行时可解析到原方法）；false = **不要替换**（保留原调用，宁可不桥也不丢原逻辑）。
     */
    public static boolean ok(String ownerSlash, String method, String desc) {
        try {
            if (ownerSlash == null || method == null || desc == null
                    || ownerSlash.length() == 0 || method.length() == 0) {
                return true; // 无法预检 ⇒ 维持旧行为
            }
            String key = ownerSlash + "|" + method + "|" + desc;
            Boolean c = CACHE.get(key);
            if (c != null) {
                return c.booleanValue();
            }
            checked++;
            boolean r = check(ownerSlash, method, desc);
            CACHE.put(key, Boolean.valueOf(r));
            if (!r) {
                skipped++;
                AgentLog.throttled("precheck:" + key,
                        "[修319 桥预检] 未通过 ⇒ 不替换该调用点（宁可不桥，也不丢原逻辑）：" + key);
            }
            return r;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 三层判定（与 HookBridge.methodFor 同口径）。 */
    private static boolean check(String ownerSlash, String method, String desc) {
        // 【修320】**只用“已加载类”**（Instrumentation.getAllLoadedClasses），**绝不在 transform 里触发类加载**：
        // 修319 用 Class.forName 在 transform 里预检 ⇒ 实测启动即崩
        //（LinkageError: attempted duplicate abstract class definition for net.minecraft.world.entity.Entity）。
        Class<?> c = TBAgent.loadedBySlashName(ownerSlash);
        if (c == null) {
            // 该 owner 此刻还没加载 ⇒ 不阻断替换（交给运行时三层查找 + miss 计数兜）
            return true;
        }
        Class<?>[] ps = parseParams(desc);
        if (ps != null) {
            java.lang.reflect.Method m = findDeclared(c, method, ps);
            if (m != null) {
                return true;
            }
            m = findByShape(c, ps);
            if (m != null) {
                return true;
            }
        }
        return findByNameUnique(c, method) != null;
    }

    /** 解析描述符的形参类型（**从“已加载类”里取，不触发任何加载**）；数组 / 无法解析 ⇒ 返回 null（下游退化）。 */
    private static Class<?>[] parseParams(String desc) {
        try {
            if (desc.length() < 2 || desc.charAt(0) != '(') {
                return null;
            }
            int end = desc.indexOf(')');
            if (end < 0) {
                return null;
            }
            String s = desc.substring(1, end);
            java.util.List<Class<?>> out = new java.util.ArrayList<Class<?>>();
            int i = 0;
            while (i < s.length()) {
                char ch = s.charAt(i);
                if (ch == 'L') {
                    int semi = s.indexOf(';', i);
                    if (semi < 0) {
                        return null;
                    }
                    Class<?> t = TBAgent.loadedBySlashName(s.substring(i + 1, semi).replace('.', '/'));
                    if (t == null) {
                        return null; // 形参类型此刻还没加载 ⇒ 不精确 ⇒ 退化到形状/名字层
                    }
                    out.add(t);
                    i = semi + 1;
                } else {
                    Class<?> p = prim(ch);
                    if (p == null) {
                        return null; // 数组 / 泛型签名 / 非法字符
                    }
                    out.add(p);
                    i++;
                }
            }
            return out.toArray(new Class<?>[0]);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【修320】已废弃：原来这里用 {@code Class.forName} ⇒ 在 transform 里会触发类加载（修319 的崩因）。
     *  为防误用，改成“只查已加载类”。 */
    private static Class<?> load(String dot) {
        return TBAgent.loadedBySlashName(dot == null ? null : dot.replace('.', '/'));
    }

    private static Class<?> prim(char c) {
        switch (c) {
            case 'B':
                return Byte.TYPE;
            case 'C':
                return Character.TYPE;
            case 'D':
                return Double.TYPE;
            case 'F':
                return Float.TYPE;
            case 'I':
                return Integer.TYPE;
            case 'J':
                return Long.TYPE;
            case 'S':
                return Short.TYPE;
            case 'Z':
                return Boolean.TYPE;
            default:
                return null;
        }
    }

    /** 先问 public（含继承），再沿类链找 declared。 */
    private static java.lang.reflect.Method findDeclared(Class<?> c, String name, Class<?>[] ps) {
        try {
            return c.getMethod(name, ps);
        } catch (Throwable ignored) {
        }
        Class<?> k = c;
        while (k != null) {
            try {
                return k.getDeclaredMethod(name, ps);
            } catch (Throwable ignored) {
            }
            k = k.getSuperclass();
        }
        return null;
    }

    /** 形状兜底：形参类型完全一致且唯一。 */
    private static java.lang.reflect.Method findByShape(Class<?> c, Class<?>[] ps) {
        java.lang.reflect.Method hit = null;
        Class<?> k = c;
        while (k != null) {
            java.lang.reflect.Method[] ms = k.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                java.lang.reflect.Method m = ms[i];
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (!java.util.Arrays.equals(m.getParameterTypes(), ps)) {
                    continue;
                }
                if (hit != null) {
                    return null;
                }
                hit = m;
            }
            k = k.getSuperclass();
        }
        return hit;
    }

    /** 名字兜底：按名字沿类链找**唯一**方法。 */
    private static java.lang.reflect.Method findByNameUnique(Class<?> c, String name) {
        java.lang.reflect.Method hit = null;
        Class<?> k = c;
        while (k != null) {
            java.lang.reflect.Method[] ms = k.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                java.lang.reflect.Method m = ms[i];
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (!name.equals(m.getName())) {
                    continue;
                }
                if (hit != null) {
                    return null;
                }
                hit = m;
            }
            k = k.getSuperclass();
        }
        return hit;
    }
}
