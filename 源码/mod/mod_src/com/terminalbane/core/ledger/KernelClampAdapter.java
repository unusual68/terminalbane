package com.terminalbane.core.ledger;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.time.Duration;
import java.util.Map;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修914】**内核钳制适配器**：对付"血量存在隐藏内核 + 单次/窗口上限钳制"的设计。
 *
 * <p>形状识别（与模组无关）：
 * <ul>
 *   <li>某类有静态 {@code Map}，值是 {@code Object[]}（每实体的状态数组）；</li>
 *   <li>数组里能挑出「账本对象」（带 {@code damage/readCustomHealth}）与「能力对象」；</li>
 *   <li>账本对象上有 {@code config/limits/clamp/cap} 之类字段（钳制对象）。</li>
 * </ul>
 *
 * <p>做法：把钳制对象替换成"上限极大"的新实例（构造器按**参数类型**自动匹配），
 * 然后用内核自己的 {@code damage(...)} 发一刀（`lethalAllowed` 按模式给）。
 * 换不动钳制对象时**明确记日志**（不再静默失败——12:47 局 `ok=false` 就是这么来的）。
 */
public final class KernelClampAdapter implements LedgerAdapter {

    private static final String[] CLAMP_FIELDS = {"config", "limits", "clamp", "cap", "policy"};
    private static final java.util.concurrent.atomic.AtomicLong OK =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    @Override
    public String name() {
        return "kernel-clamp";
    }

    @Override
    public int priority() {
        return 30;
    }

    /** 按类缓存"这个类有没有内核状态数组"（真正的取状态仍在 kill/write 时按实体查）。 */
    private static final java.util.Map<Class<?>, Boolean> HAS_KERNEL =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, Boolean>();

    @Override
    public boolean applies(Entity target) {
        try {
            if (!LedgerRegistry.mayTouch(target)) {
                return false;
            }
            Class<?> c = target.getClass();
            Boolean v = HAS_KERNEL.get(c);
            if (v == null) {
                v = Boolean.valueOf(stateOf(target) != null);
                HAS_KERNEL.put(c, v);
            }
            return v.booleanValue();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean writeHealth(Entity target, float value, Player actor) {
        return strike(target, false, Math.max(0.0F, value));
    }

    @Override
    public boolean kill(Entity target, Player actor) {
        return strike(target, true, 0.0F);
    }

    /** 找"每实体状态数组"：静态 Map，值类型 Object[]。 */
    private static Object[] stateOf(Entity target) {
        try {
            ModuleIndex.JarModel m = ModuleIndex.of(target);
            if (m == null) {
                return null;
            }
            for (ModuleIndex.ClassModel c : m.classes) {
                if (c.ref == null || !Reflect.allowed(c.ref)) {
                    continue;
                }
                for (ModuleIndex.Hook h : c.hooks) {
                    if (h.kind != 0 || !Map.class.isAssignableFrom(h.rawType)) {
                        continue;
                    }
                    Object v = Reflect.staticField(c.ref, h.member);
                    if (!(v instanceof Map<?, ?> map)) {
                        continue;
                    }
                    Object st = map.get(target);
                    if (st instanceof Object[] arr && arr.length >= 2) {
                        return arr;
                    }
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("KernelClampAdapter.stateOf", t);
        }
        return null;
    }

    private static boolean strike(Entity target, boolean lethal, float want) {
        try {
            Object[] st = stateOf(target);
            if (st == null) {
                return false;
            }
            Object ledger = null;
            Object capability = null;
            long[] seq = null;
            for (Object o : st) {
                if (o == null) {
                    continue;
                }
                if (o instanceof long[] la) {
                    if (seq == null) {
                        seq = la;
                    }
                    continue;
                }
                if (ledger == null && hasDamage(o)) {
                    ledger = o;
                } else if (capability == null && !(o instanceof CharSequence) && !(o instanceof Number)) {
                    capability = o;
                }
            }
            if (ledger == null) {
                return false;
            }
            String clampNote = swapClamp(ledger);
            boolean ok = fireDamage(ledger, capability, seq, target, lethal);
            if (ok) {
                OK.incrementAndGet();
                last = target.getClass().getSimpleName() + " clamp=" + clampNote;
            }
            com.terminalbane.core.GuardEvents.reportThrottled("ledgerKernel:" + target.getUUID(),
                    "[修914 适配] kernel-clamp ⇒ damage ok=" + ok + "｜clamp=" + clampNote
                            + "｜lethal=" + lethal + "｜目标=" + target.getName().getString());
            if (ok && !lethal) {
                com.terminalbane.core.ForcedZero.pin(target, want, 60_000L);
            }
            return ok;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("KernelClampAdapter.strike", t);
            return false;
        }
    }

    private static boolean hasDamage(Object o) {
        try {
            for (Method m : o.getClass().getMethods()) {
                if (m.getName().startsWith("damage") || m.getName().startsWith("m_6469_")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return false;
    }

    /** 把钳制对象换成"上限极大"的新实例；返回说明串。 */
    private static String swapClamp(Object ledger) {
        for (String fname : CLAMP_FIELDS) {
            Field f;
            try {
                f = ledger.getClass().getDeclaredField(fname);
            } catch (Throwable ignored) {
                continue;
            }
            Object oldV;
            try {
                f.setAccessible(true);
                oldV = f.get(ledger);
            } catch (Throwable t) {
                return fname + "读失败:" + t.getClass().getSimpleName();
            }
            if (oldV == null) {
                continue;
            }
            Object fresh = buildBigger(oldV.getClass());
            if (fresh == null) {
                return "构造失败(" + oldV.getClass().getSimpleName() + ")";
            }
            // 【修924】策略①：普通 Field.set（final 实例字段在 JDK17 多数可写）
            try {
                f.set(ledger, fresh);
                if (readBack(f, ledger) == fresh) {
                    return fname + "+已换(set)";
                }
            } catch (Throwable ignored) {
                /* 走策略② */
            }
            // 【修924】策略②：privateLookupIn + unreflectSetter（对 final 字段更硬）
            try {
                java.lang.invoke.MethodHandles.Lookup lk =
                        java.lang.invoke.MethodHandles.privateLookupIn(ledger.getClass(),
                                java.lang.invoke.MethodHandles.lookup());
                lk.unreflectSetter(f).invoke(ledger, fresh);
                if (readBack(f, ledger) == fresh) {
                    return fname + "+已换(lookup)";
                }
            } catch (Throwable ignored) {
                /* 走策略③ */
            }
            // 【修924】策略③：VarHandle（同一字段走 varhandle 通道）
            try {
                java.lang.invoke.VarHandle vh = java.lang.invoke.MethodHandles
                        .privateLookupIn(ledger.getClass(), java.lang.invoke.MethodHandles.lookup())
                        .unreflectVarHandle(f);
                vh.set(ledger, fresh);
                if (readBack(f, ledger) == fresh) {
                    return fname + "+已换(varhandle)";
                }
            } catch (Throwable ignored) {
                /* 三种都失败 */
            }
            // 【修929】策略④：Unsafe 偏移直写（唯一能可靠写 final 的通道）
            try {
                if (com.terminalbane.core.DarkWrite.setField(ledger, fname, fresh)) {
                    if (readBack(f, ledger) == fresh) {
                        return fname + "+已换(unsafe)";
                    }
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return fname + "换失败:final不可写";
        }
        return "无钳制字段";
    }

    /** 读回校验：真换上了才算成功（final 字段可能"设了但没生效"）。 */
    private static Object readBack(Field f, Object owner) {
        try {
            f.setAccessible(true);
            return f.get(owner);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按参数类型自动匹配构造器，造一个"上限极大"的钳制对象。 */
    private static Object buildBigger(Class<?> cfg) {
        BigInteger big = BigInteger.TEN.pow(1500);
        for (Constructor<?> ctor : cfg.getDeclaredConstructors()) {
            Class<?>[] pt = ctor.getParameterTypes();
            Object[] args = new Object[pt.length];
            boolean ok = true;
            for (int i = 0; i < pt.length; i++) {
                if (pt[i] == int.class || pt[i] == Integer.class) {
                    args[i] = Integer.valueOf(1024);
                } else if (pt[i] == long.class || pt[i] == Long.class) {
                    args[i] = Long.valueOf(1L);
                } else if (pt[i] == BigInteger.class) {
                    args[i] = big;
                } else if (pt[i] == Duration.class) {
                    args[i] = Duration.ofMinutes(5L);
                } else if (pt[i] == float.class || pt[i] == Float.class) {
                    args[i] = Float.valueOf(Float.MAX_VALUE);
                } else if (pt[i] == double.class || pt[i] == Double.class) {
                    args[i] = Double.valueOf(Double.MAX_VALUE);
                } else {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                continue;
            }
            try {
                ctor.setAccessible(true);
                return ctor.newInstance(args);
            } catch (Throwable ignored) {
                /* 试下一个构造器 */
            }
        }
        return null;
    }

    /** 用账本对象自己的 damage 发一刀（参数类型按目标方法签名自动拼）。 */
    private static boolean fireDamage(Object ledger, Object capability, long[] seq,
                                      Entity target, boolean lethal) {
        for (Method m : ledger.getClass().getMethods()) {
            if (!(m.getName().startsWith("damage") || m.getName().startsWith("applyDamage"))) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            Object[] args = new Object[pt.length];
            boolean ok = true;
            for (int i = 0; i < pt.length; i++) {
                Object a = argFor(pt[i], capability, seq, target, lethal);
                if (a == null) {
                    ok = false;
                    break;
                }
                args[i] = a;
            }
            if (!ok) {
                continue;
            }
            try {
                m.setAccessible(true);
                Object r = m.invoke(ledger, args);
                boolean truthy = !(r instanceof Boolean b) || b.booleanValue();
                if (truthy) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 试下一个重载 */
            }
        }
        return false;
    }

    private static Object argFor(Class<?> t, Object capability, long[] seq, Entity target, boolean lethal) {
        try {
            if (t.isInstance(capability)) {
                return capability;
            }
            if (t == long.class || t == Long.class) {
                return Long.valueOf(seq == null ? 1L : seq[0] + 1L);
            }
            if (t == int.class || t == Integer.class) {
                return Integer.valueOf(target.tickCount);
            }
            if (t == boolean.class || t == Boolean.class) {
                return Boolean.valueOf(lethal);
            }
            if (t == String.class) {
                return "tb_generic";
            }
            if (t == BigInteger.class) {
                return BigInteger.TEN.pow(1300);
            }
            if (t == float.class || t == Float.class) {
                return Float.valueOf(lethal ? Float.MAX_VALUE : 1.0F);
            }
            if (t == double.class || t == Double.class) {
                return Double.valueOf(lethal ? Double.MAX_VALUE : 1.0D);
            }
            // 请求对象：找一个能塞进 (long,String,?,BigInteger|long,long,boolean) 的构造器
            for (Constructor<?> ctor : t.getDeclaredConstructors()) {
                Class<?>[] pt = ctor.getParameterTypes();
                Object[] args = new Object[pt.length];
                boolean ok = true;
                for (int i = 0; i < pt.length; i++) {
                    Object a = scalarFor(pt[i], target, lethal, seq);
                    if (a == null) {
                        ok = false;
                        break;
                    }
                    args[i] = a;
                }
                if (!ok) {
                    continue;
                }
                try {
                    ctor.setAccessible(true);
                    return ctor.newInstance(args);
                } catch (Throwable ignored) {
                    /* 下一个构造器 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return null;
    }

    private static Object scalarFor(Class<?> t, Entity target, boolean lethal, long[] seq) {
        if (t == long.class || t == Long.class) {
            return Long.valueOf(seq == null ? 1L : seq[0] + 1L);
        }
        if (t == int.class || t == Integer.class) {
            return Integer.valueOf(target.tickCount);
        }
        if (t == boolean.class || t == Boolean.class) {
            return Boolean.valueOf(lethal);
        }
        if (t == String.class) {
            return "tb_generic";
        }
        if (t == BigInteger.class) {
            return BigInteger.TEN.pow(1300);
        }
        if (t == float.class || t == Float.class) {
            return Float.valueOf(lethal ? Float.MAX_VALUE : 1.0F);
        }
        if (t == double.class || t == Double.class) {
            return Double.valueOf(lethal ? Double.MAX_VALUE : 1.0D);
        }
        if (t.isEnum()) {
            Object[] cs = t.getEnumConstants();
            return cs != null && cs.length > 0 ? cs[0] : null;
        }
        return null;
    }

    public static String line() {
        return "内核钳制=成功" + OK.get() + "（末次 " + last + "）";
    }
}
