package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【v56 · 修1131 · 参考通用 GetterHealthLock.wrapCapability】动态代理包 getter 恒返回 0。
 *
 * <p><b>对手原理</b>：对手用 {@code Proxy.newProxyInstance} 把目标的 Capability 实例包一层，
 * InvocationHandler 拦住健康 getter 恒返回 0，并用 {@code WRITING_SYNCED_ZERO} ThreadLocal 防递归。
 * 这比硬改字段更能扛"目标每 tick 回填血量"——因为读的时候永远是 0。
 *
 * <p><b>我方实现（更通用、纯 Java、无 agent 依赖）</b>：
 * <ol>
 *   <li>沿目标继承链扫非静态、非 final 的<b>接口类型字段</b>；</li>
 *   <li>若该接口有"名字含 health 且返回 float/double/Number"的方法，认为它是健康 getter 持有者；</li>
 *   <li>用动态代理包装原对象：健康 getter ⇒ 0；其余方法反射转发给原对象；</li>
 *   <li>把字段引用替换成代理（{@code Field.set}）；</li>
 *   <li>{@code IN_PROXY} ThreadLocal 防递归（转发调用时不二次拦截）。</li>
 * </ol>
 *
 * <p><b>纪律 / 降级</b>：
 * <ul>
 *   <li>只对非真玩家、非自家类、非盟友生效；对 java./net.minecraft./net.minecraftforge./com.mojang. 字段一律跳过（不碰原版内部对象）；</li>
 *   <li>只包装<b>接口</b>（Proxy 只能代理接口）；类类型字段跳过；</li>
 *   <li>单实体最多包装 {@link #CAP} 个字段；整段 try/catch，任何异常静默降级；</li>
 *   <li>这层是"读口径锁"，不替代写血：攻击主链仍走 setHealth/HealthFieldProbe，这里只是让"读"也归零，防诈尸。</li>
 * </ul>
 */
public final class GetterProxyLock {

    public static final AtomicLong SCANS = new AtomicLong();
    public static final AtomicLong WRAPPED = new AtomicLong();
    private static final int CAP = 8;

    /** 转发调用期间的防递归标记。 */
    private static final ThreadLocal<Boolean> IN_PROXY = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private GetterProxyLock() {
    }

    /** 健康 getter 方法名关键字（official + SRG 常见形态）。 */
    private static boolean healthName(String n) {
        if (n == null) {
            return false;
        }
        String l = n.toLowerCase(Locale.ROOT);
        return l.contains("health") || l.equals("m_21223_") || l.equals("gethealth");
    }

    private static boolean numericReturn(Class<?> r) {
        return r == float.class || r == double.class || Number.class.isAssignableFrom(r);
    }

    /**
     * 对目标做 getter 代理包装。
     *
     * @return 实际包装并替换的字段数
     */
    public static int apply(LivingEntity e) {
        if (e == null || !BaneConfig.proxyGetterLock) {
            return 0;
        }
        try {
            // 【2026-12-14 自伤放行】死亡物品持有者是真玩家，但自伤窗口内允许对其做 getter 代理锁
            //   （治 getHealth 被覆写成常量/满血）；窗口外行为完全不变。
            if ((BaneCore.isRealPlayer(e) && !SelfKillPass.active(e))
                    || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) {
                return 0;
            }
        } catch (Throwable ignored) {
            return 0;
        }
        SCANS.incrementAndGet();
        int wrapped = 0;
        try {
            for (Class<?> c = e.getClass(); c != null && c != Object.class && wrapped < CAP; c = c.getSuperclass()) {
                Field[] fields;
                try {
                    fields = c.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (Field f : fields) {
                    if (wrapped >= CAP) {
                        break;
                    }
                    int mod = f.getModifiers();
                    if (Modifier.isStatic(mod) || Modifier.isFinal(mod) || f.isSynthetic()) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (!ft.isInterface()) {
                        continue; // Proxy 只能代理接口
                    }
                    String fn = ft.getName();
                    if (fn.startsWith("java.") || fn.startsWith("net.minecraft.")
                            || fn.startsWith("net.minecraftforge.") || fn.startsWith("com.mojang.")) {
                        continue; // 不碰框架/原版内部对象
                    }
                    // 接口里是否有健康 getter？
                    Method healthGetter = findHealthGetter(ft);
                    if (healthGetter == null) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object cur = f.get(e);
                        if (cur == null || Proxy.isProxyClass(cur.getClass())) {
                            continue; // 已包装过
                        }
                        Object proxy = wrap(cur, ft);
                        if (proxy != null) {
                            f.set(e, proxy);
                            wrapped++;
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("GetterProxyLock#field", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("GetterProxyLock#scan", t);
        }
        if (wrapped > 0) {
            WRAPPED.addAndGet(wrapped);
        }
        return wrapped;
    }

    private static Method findHealthGetter(Class<?> iface) {
        for (Method m : iface.getMethods()) {
            if (m.getParameterCount() == 0 && healthName(m.getName()) && numericReturn(m.getReturnType())) {
                return m;
            }
        }
        return null;
    }

    private static Object wrap(Object target, Class<?> iface) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (IN_PROXY.get()) {
                return forward(target, method, args); // 防递归：转发链里不再拦截
            }
            if (method.getParameterCount() == 0 && healthName(method.getName())
                    && numericReturn(method.getReturnType())) {
                return zeroFor(method.getReturnType());
            }
            IN_PROXY.set(Boolean.TRUE);
            try {
                return forward(target, method, args);
            } finally {
                IN_PROXY.set(Boolean.FALSE);
            }
        };
        try {
            return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler);
        } catch (Throwable t) {
            SilentWatch.count("GetterProxyLock#newProxy", t);
            return null;
        }
    }

    private static Object forward(Object target, Method method, Object[] args) {
        try {
            Method real = target.getClass().getMethod(method.getName(), method.getParameterTypes());
            real.setAccessible(true);
            return real.invoke(target, args);
        } catch (Throwable t) {
            // Object.toString/hashCode/equals 兜底
            String n = method.getName();
            if (n.equals("toString")) {
                return "GetterProxy(" + target + ")";
            }
            if (n.equals("hashCode")) {
                return System.identityHashCode(target);
            }
            if (n.equals("equals") && args != null && args.length == 1) {
                return proxyEquals(target, args[0]);
            }
            return defaultValue(method.getReturnType());
        }
    }

    private static boolean proxyEquals(Object target, Object other) {
        // 解包代理场景：若 other 也是 Proxy，取它的 handler 目标较复杂，这里保守按身份
        return target == other;
    }

    private static Object zeroFor(Class<?> r) {
        if (r == float.class) {
            return Float.valueOf(0.0F);
        }
        if (r == double.class) {
            return Double.valueOf(0.0D);
        }
        if (r == int.class) {
            return Integer.valueOf(0);
        }
        if (r == long.class) {
            return Long.valueOf(0L);
        }
        if (r == short.class) {
            return Short.valueOf((short) 0);
        }
        if (r == byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (r == Float.class) {
            return Float.valueOf(0.0F);
        }
        if (r == Double.class) {
            return Double.valueOf(0.0D);
        }
        if (r == Integer.class) {
            return Integer.valueOf(0);
        }
        return defaultValue(r);
    }

    private static Object defaultValue(Class<?> r) {
        if (!r.isPrimitive()) {
            return null;
        }
        if (r == boolean.class) {
            return Boolean.FALSE;
        }
        if (r == char.class) {
            return Character.valueOf('\0');
        }
        return zeroFor(r);
    }

    public static String line() {
        return "代理锁=扫" + SCANS.get() + "/包" + WRAPPED.get();
    }
}
