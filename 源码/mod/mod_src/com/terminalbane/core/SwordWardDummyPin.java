package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【新增 · 2026-12-14】**剑御靶子 · 字段级真值钉血**。
 *
 * <p>背景：剑御靶子（TestDummy + dummySwordWard）原来每 tick 只调 {@code setHealth(hpMax)}，
 * 而 attack 的 {@code reflect_health}/{@code varhandle_health}/{@code blind_float_write} 用
 * {@code Field.setFloat(-Infinity)} / VarHandle 直写血量字段，绕过 setHealth 闸 ⇒ 双方 tick 拉锯
 * （日志 100→0→-2147483648→0 来回跳），不能稳赢。本类每 tick 把血量真值源<b>直接写回</b>：
 * <ol>
 *   <li>继承链上名字像 health 的数值字段（含 final，VarHandle 优先，纯 Java）；</li>
 *   <li>{@code SynchedEntityData} 里值与 getHealth 对得上的数据项（反射直写 value + dirty）。</li>
 * </ol>
 *
 * <p>纪律：只在剑御靶子（或 SwordWarden）上生效、只服务端、只写实值 hpMax；
 * 每路独立 try/catch + {@link SilentWatch} 留痕；**不用 Unsafe / Instrumentation / 字节码改写**；
 * 字段句柄按类 + epoch 缓存，重扫 250ms 节流，普通 tick 只写缓存句柄（轻量）。
 */
public final class SwordWardDummyPin {

    public static final AtomicLong FIELD_WRITES = new AtomicLong();
    public static final AtomicLong SYNC_WRITES = new AtomicLong();
    public static final AtomicLong RESCANS = new AtomicLong();
    public static final AtomicLong FAILED = new AtomicLong();

    private static final int MAX_CHAIN = 16;
    private static final int MAX_FIELDS = 24;
    private static final long RESCAN_MS = 250L;

    private static final String[] HEALTH_WORDS = {"health", "hp", "life", "vitality", "hitpoint"};
    private static final String[] SKIP_WORDS = {"max", "regen", "time", "tick", "cooldown",
            "damage", "resist", "absorption", "armor", "food", "exp", "level"};

    private static final Map<Class<?>, Field[]> FIELD_CACHE = new ConcurrentHashMap<Class<?>, Field[]>();
    private static final Map<Class<?>, Long> RESCAN_AT = new ConcurrentHashMap<Class<?>, Long>();
    private static volatile long cacheEpoch = -1L;

    private SwordWardDummyPin() {
    }

    /** 每 tick 把靶子血量真值钉到 value。只在剑御靶子/傀儡上生效。 */
    public static void pin(LivingEntity e, float value) {
        if (e == null || e instanceof Player) {
            return;
        }
        try {
            if (e.level() == null || e.level().isClientSide()) {
                return;
            }
        } catch (Throwable t) {
            SilentWatch.count("SwordWardDummyPin.level", t);
            return;
        }
        int n = 0;
        try {
            n += byFields(e, value);
            n += bySync(e, value);
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("SwordWardDummyPin.pin", t);
        }
        if (n > 0) {
            GuardEvents.reportThrottled("swordWardDummyPin:" + e.getUUID(),
                    "§5[元设定权柄] §c剑御靶子字段钉血：写回 " + n + " 处真值=" + value
                            + "（挡 reflect/varhandle/blind_float 直写）");
        }
    }

    private static int byFields(LivingEntity e, float value) {
        int n = 0;
        Field[] fs = fieldsOf(e.getClass());
        for (Field f : fs) {
            if (writeNumeric(f, e, value)) {
                n++;
            }
        }
        if (n > 0) {
            FIELD_WRITES.addAndGet(n);
        }
        return n;
    }

    private static int bySync(LivingEntity e, float value) {
        int n = 0;
        try {
            Object data = e.getEntityData();
            if (data == null) {
                return 0;
            }
            Map<?, ?> items = syncItemsOf(data);
            if (items == null || items.isEmpty()) {
                return 0;
            }
            float api;
            try {
                api = e.getHealth();
            } catch (Throwable t) {
                api = Float.NaN;
            }
            for (Object item : items.values()) {
                if (item == null) {
                    continue;
                }
                Object cur = SyncSlots.value(item);
                if (!(cur instanceof Number)) {
                    continue;  // 只碰数值槽，String/引用槽不碰（防 CCE）
                }
                float v = ((Number) cur).floatValue();
                // 只写"血量形状"的槽：≈getHealth 或非有限（被 attack 写成 -Infinity）
                boolean suspect = (!Float.isFinite(v))
                        || (Float.isFinite(api) && Math.abs(v - api) <= 1.0F)
                        || (v <= 0.0F);
                if (!suspect) {
                    continue;
                }
                Object zero = NumZero.zeroLike(cur);
                if (zero == null) {
                    continue;
                }
                // 写实值（不是 0）：按当前类型写 value
                Object out = typedValue(cur, value);
                if (out != null && writeDataItemRaw(item, out)) {
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("SwordWardDummyPin.sync", t);
        }
        if (n > 0) {
            SYNC_WRITES.addAndGet(n);
        }
        return n;
    }

    private static Object typedValue(Object sample, float v) {
        if (sample instanceof Float) {
            return Float.valueOf(v);
        }
        if (sample instanceof Double) {
            return Double.valueOf((double) v);
        }
        if (sample instanceof Integer) {
            return Integer.valueOf((int) v);
        }
        if (sample instanceof Long) {
            return Long.valueOf((long) v);
        }
        if (sample instanceof Short) {
            return Short.valueOf((short) v);
        }
        if (sample instanceof Byte) {
            return Byte.valueOf((byte) v);
        }
        return null;
    }

    private static boolean writeDataItemRaw(Object item, Object value) {
        try {
            Field f = null;
            Class<?> q = item.getClass();
            int guard = 0;
            while (q != null && guard++ < 8 && f == null) {
                for (String name : new String[]{"f_135391_", "value"}) {
                    try {
                        f = q.getDeclaredField(name);
                        break;
                    } catch (Throwable ignored) {
                        /* 继续找 */
                    }
                }
                q = q.getSuperclass();
            }
            if (f == null) {
                return false;
            }
            f.setAccessible(true);
            f.set(item, value);
            // dirty 置真
            Field d = null;
            q = item.getClass();
            guard = 0;
            while (q != null && guard++ < 8 && d == null) {
                for (String name : new String[]{"f_135392_", "dirty"}) {
                    try {
                        d = q.getDeclaredField(name);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
                q = q.getSuperclass();
            }
            if (d != null && (d.getType() == boolean.class || d.getType() == Boolean.class)) {
                d.setAccessible(true);
                d.set(item, Boolean.TRUE);
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.count("SwordWardDummyPin.itemWrite", t);
            return false;
        }
    }

    private static Field[] fieldsOf(Class<?> c) {
        long ep = SwapEpoch.get();
        if (ep != cacheEpoch) {
            FIELD_CACHE.clear();
            RESCAN_AT.clear();
            cacheEpoch = ep;
        }
        Field[] cached = FIELD_CACHE.get(c);
        long now = TrustedClock.monoMillis();
        Long last = RESCAN_AT.get(c);
        boolean rescan = cached == null || last == null || now - last.longValue() >= RESCAN_MS;
        if (!rescan) {
            return cached;
        }
        RESCAN_AT.put(c, Long.valueOf(now));
        RESCANS.incrementAndGet();
        java.util.List<Field> out = new java.util.ArrayList<Field>();
        Class<?> q = c;
        int guard = 0;
        while (q != null && guard++ < MAX_CHAIN && out.size() < MAX_FIELDS) {
            Field[] fs;
            try {
                fs = q.getDeclaredFields();
            } catch (Throwable t) {
                fs = new Field[0];
            }
            for (Field f : fs) {
                if (out.size() >= MAX_FIELDS) {
                    break;
                }
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) || f.isSynthetic() || !numeric(f.getType())
                        || !healthLike(f.getName())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    out.add(f);
                } catch (Throwable ignored) {
                }
            }
            if (q == LivingEntity.class) {
                break;
            }
            q = q.getSuperclass();
        }
        Field[] arr = out.toArray(new Field[0]);
        FIELD_CACHE.put(c, arr);
        return arr;
    }

    private static boolean healthLike(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        for (String s : SKIP_WORDS) {
            if (n.contains(s)) {
                return false;
            }
        }
        for (String w : HEALTH_WORDS) {
            if (n.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static boolean numeric(Class<?> t) {
        return t == float.class || t == double.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || t == Float.class || t == Double.class || t == Integer.class || t == Long.class;
    }

    /** 纯 Java 写数值：VarHandle 优先（能写 final 实例字段），退回 Field.set。 */
    private static boolean writeNumeric(Field f, Object target, float v) {
        try {
            Class<?> t = f.getType();
            try {
                VarHandle vh = MethodHandles.privateLookupIn(f.getDeclaringClass(), MethodHandles.lookup())
                        .unreflectVarHandle(f);
                if (t == float.class || t == Float.class) {
                    vh.set(target, Float.valueOf(v));
                } else if (t == double.class || t == Double.class) {
                    vh.set(target, Double.valueOf((double) v));
                } else if (t == int.class || t == Integer.class) {
                    vh.set(target, Integer.valueOf((int) v));
                } else if (t == long.class || t == Long.class) {
                    vh.set(target, Long.valueOf((long) v));
                } else if (t == short.class) {
                    vh.set(target, Short.valueOf((short) v));
                } else if (t == byte.class) {
                    vh.set(target, Byte.valueOf((byte) v));
                } else {
                    return false;
                }
                return true;
            } catch (Throwable vhFail) {
                f.setAccessible(true);
                if (t == float.class) {
                    f.setFloat(target, v);
                } else if (t == double.class) {
                    f.setDouble(target, (double) v);
                } else if (t == int.class) {
                    f.setInt(target, (int) v);
                } else if (t == long.class) {
                    f.setLong(target, (long) v);
                } else if (t == Float.class) {
                    f.set(target, Float.valueOf(v));
                } else if (t == Double.class) {
                    f.set(target, Double.valueOf((double) v));
                } else if (t == Integer.class) {
                    f.set(target, Integer.valueOf((int) v));
                } else {
                    return false;
                }
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.count("SwordWardDummyPin.writeNumeric", t);
            return false;
        }
    }

    private static Map<?, ?> syncItemsOf(Object data) {
        try {
            Field f = null;
            Class<?> q = data.getClass();
            int guard = 0;
            while (q != null && guard++ < 8 && f == null) {
                for (String name : new String[]{"f_135345_", "itemsById"}) {
                    try {
                        f = q.getDeclaredField(name);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
                q = q.getSuperclass();
            }
            if (f == null) {
                return null;
            }
            f.setAccessible(true);
            Object o = f.get(data);
            return o instanceof Map<?, ?> m ? m : null;
        } catch (Throwable t) {
            SilentWatch.count("SwordWardDummyPin.itemsOf", t);
            return null;
        }
    }

    public static String line() {
        return "靶子钉血=字段" + FIELD_WRITES.get() + "/同步" + SYNC_WRITES.get()
                + "/重扫" + RESCANS.get() + "/败" + FAILED.get();
    }

    public static void reset() {
        FIELD_WRITES.set(0L);
        SYNC_WRITES.set(0L);
        RESCANS.set(0L);
        FAILED.set(0L);
        FIELD_CACHE.clear();
        RESCAN_AT.clear();
    }
}
