package com.terminalbane.core;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45CY · 修573】<b>同步槽类型守卫</b>（治「每 tick CCE ⇒ 服务端 tick 停摆」）。
 *
 * <p>定因（车45CX）：剑打「超级史蒂夫」后服务端每 tick 抛
 * {@code ClassCastException: java.lang.Float cannot be cast to java.lang.Integer} @
 * {@code Entity.m_20146_}（读 INT 型同步槽的 getter）⇒ 槽里被写进了 {@code Float} ⇒ 每 tick 都抛 ⇒ 服务端停摆。
 *
 * <p>三类写入点收口到本类：
 * <ol>
 *   <li>{@link #setNumeric(Object, float)}：按<b>槽位当前值的实际类型</b>写（Float→Float、Integer→Integer…）；
 *       当前不是数字的槽直接拒写 ⇒ 我方「值清扫 / 同步层扣血 / 钉血」永远写不歪槽位；</li>
 *   <li>{@link #acceptWrite(EntityDataAccessor, Object)}：给 mixin 侧通用闸门用（<b>任何</b>写入者都过这道类型校验）；</li>
 *   <li>{@link #repairPolluted(Entity)}：把已经被写歪的槽<b>按声明类型复位</b>（修现场，防 CCE 继续）。</li>
 * </ol>
 *
 * <p>纪律：判据只看「槽位声明 / 现状类型」，不认任何 mod 名；未知 serializer 一律放行不干涉；
 * 热路径零类加载（只用已加载类型 + 按类缓存句柄）；全程 try/catch，绝不影响主流程。
 * 计数进自证行：{@code 同步槽=写N/拒M/修K}。
 */
public final class SyncSlots {

    /** 成功写入的数据项次数。 */
    public static final AtomicLong WRITES = new AtomicLong();
    /** 因类型不符被拒写的次数（含第三方写入者）。 */
    public static final AtomicLong REFUSED = new AtomicLong();
    /** 被写歪的槽按声明类型复位的次数。 */
    public static final AtomicLong REPAIRED = new AtomicLong();

    private static final Map<Class<?>, Field> VALUE_F = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Field> ACCESSOR_F = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> SET_M = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Boolean> SET_M_MISSING = new ConcurrentHashMap<>();
    /** 【车45DF · 修578】getValue 方法句柄缓存（原先每次反射 getMethod）。 */
    private static final Map<Class<?>, Method> VALUE_M = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Boolean> VALUE_M_MISSING = new ConcurrentHashMap<>();
    private static volatile long LAST_NOTE_MS;
    private static volatile long LAST_FIX_MS;

    private SyncSlots() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "同步槽=写" + WRITES.get() + "/拒" + REFUSED.get() + "/修" + REPAIRED.get();
    }

    // ------------------------------------------------------------------ 判据

    /** 该 serializer 期望的值类型；null = 未知（放行、不干涉）。只认原版 6 个基础类型。 */
    public static Class<?> expectedType(EntityDataSerializer<?> s) {
        if (s == null) {
            return null;
        }
        try {
            if (s == EntityDataSerializers.BYTE) {
                return Byte.class;
            }
            if (s == EntityDataSerializers.INT) {
                return Integer.class;
            }
            if (s == EntityDataSerializers.LONG) {
                return Long.class;
            }
            if (s == EntityDataSerializers.FLOAT) {
                return Float.class;
            }
            if (s == EntityDataSerializers.STRING) {
                return String.class;
            }
            if (s == EntityDataSerializers.BOOLEAN) {
                return Boolean.class;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 类型是否匹配（未知 serializer ⇒ true，不干涉）。 */
    public static boolean typeOk(EntityDataSerializer<?> s, Object v) {
        Class<?> exp = expectedType(s);
        return exp == null || exp.isInstance(v);
    }

    /** 总闸（默认开）。 */
    public static boolean guardOn() {
        try {
            return BaneConfig.syncTypeGuard;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * mixin 侧通用闸门：类型不符 ⇒ 拒写 + 取证（带写入者栈）。
     *
     * @return true = 放行；false = 应取消本次写入
     */
    public static boolean acceptWrite(EntityDataAccessor<?> key, Object v) {
        try {
            if (!guardOn() || key == null) {
                return true;
            }
            Class<?> exp = expectedType(key.getSerializer());
            if (exp == null || exp.isInstance(v)) {
                return true;
            }
            REFUSED.incrementAndGet();
            noteTypeMismatch(key.getId(), exp, v);
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    // ------------------------------------------------------------------ 写入（按现状类型）

    /** 把数值写进数据项：按<b>当前值类型</b>写；当前不是数字 ⇒ 拒写（记一笔）。 */
    public static boolean setNumeric(Object item, float v) {
        if (item == null) {
            return false;
        }
        Object cur = value(item);
        if (!(cur instanceof Number)) {
            REFUSED.incrementAndGet();
            return false;
        }
        Object out;
        if (cur instanceof Float) {
            out = Float.valueOf(v);
        } else if (cur instanceof Double) {
            out = Double.valueOf((double) v);
        } else if (cur instanceof Long) {
            out = Long.valueOf((long) v);
        } else if (cur instanceof Integer) {
            out = Integer.valueOf(Math.round(v));
        } else if (cur instanceof Short) {
            out = Short.valueOf((short) Math.round(v));
        } else if (cur instanceof Byte) {
            out = Byte.valueOf((byte) Math.round(v));
        } else {
            REFUSED.incrementAndGet();
            return false;
        }
        return write(item, out);
    }

    /** 原样写回（恢复现场用）：类型必须与当前值同型，否则拒写。 */
    public static boolean setExact(Object item, Object v) {
        if (item == null || v == null) {
            return false;
        }
        Object cur = value(item);
        if (cur != null && cur.getClass() != v.getClass()) {
            REFUSED.incrementAndGet();
            return false;
        }
        return write(item, v);
    }

    /** 直写数据项（内部）：类型必须与当前值同型，否则拒写 + 记一笔。 */
    private static boolean write(Object item, Object v) {
        try {
            Object cur = value(item);
            if (cur != null && v != null && cur.getClass() != v.getClass()) {
                REFUSED.incrementAndGet();
                noteTypeMismatch(-1, cur.getClass(), v);
                return false;
            }
            Method m = setMethod(item.getClass());
            if (m != null) {
                m.invoke(item, v);
                WRITES.incrementAndGet();
                return true;
            }
            Field f = valueField(item.getClass());
            if (f == null) {
                return false;
            }
            f.set(item, v);
            WRITES.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 数据项当前值（m_135403_ / getValue，退化为字段）。【车45DF · 修578】方法句柄按类缓存。 */
    public static Object value(Object item) {
        if (item == null) {
            return null;
        }
        try {
            Class<?> k = item.getClass();
            Method m = VALUE_M.get(k);
            if (m == null && !VALUE_M_MISSING.containsKey(k)) {
                m = valueMethod(k);
                if (m != null) {
                    VALUE_M.put(k, m);
                } else {
                    VALUE_M_MISSING.put(k, Boolean.TRUE);
                }
            }
            if (m != null) {
                return m.invoke(item);
            }
        } catch (Throwable ignored) {
        }
        try {
            Field f = valueField(item.getClass());
            return f == null ? null : f.get(item);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【车45DF · 修578】getValue 方法句柄解析（只跑一次/类）。 */
    private static Method valueMethod(Class<?> c) {
        try {
            for (String n : new String[]{"m_135403_", "getValue"}) {
                try {
                    Method m = c.getMethod(n);
                    m.setAccessible(true);
                    return m;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 数据项的 accessor（按字段类型扫，按类缓存）。 */
    public static EntityDataAccessor<?> accessorOf(Object item) {
        if (item == null) {
            return null;
        }
        try {
            Field f = ACCESSOR_F.get(item.getClass());
            if (f == null) {
                for (Field cand : item.getClass().getDeclaredFields()) {
                    if (EntityDataAccessor.class.isAssignableFrom(cand.getType())) {
                        cand.setAccessible(true);
                        ACCESSOR_F.put(item.getClass(), cand);
                        f = cand;
                        break;
                    }
                }
                if (f == null) {
                    ACCESSOR_F.put(item.getClass(), null);
                    return null;
                }
            }
            Object o = f.get(item);
            return o instanceof EntityDataAccessor<?> acc ? acc : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** SynchedEntityData 内部 itemsById（f_135345_ / itemsById）。 */
    public static Map<?, ?> itemsOf(Object data) {
        if (data == null) {
            return null;
        }
        try {
            Field f = null;
            for (Class<?> c = data.getClass(); c != null && f == null; c = c.getSuperclass()) {
                for (String n : new String[]{"f_135345_", "itemsById"}) {
                    try {
                        f = c.getDeclaredField(n);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (f == null) {
                return null;
            }
            f.setAccessible(true);
            Object o = f.get(data);
            return o instanceof Map<?, ?> m ? m : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 修现场

    /**
     * 把目标实体身上<b>已经被写歪的同步槽</b>按声明类型复位（Float 落到 INT 槽 ⇒ 复位成 Integer 0）。
     * 冷路径调用（判死/钉血时），每个实体最多 ~20 项，开销可忽略。
     *
     * @return 复位的槽数
     */
    public static int repairPolluted(Entity e) {
        if (!guardOn() || e == null) {
            return 0;
        }
        try {
            Map<?, ?> items = itemsOf(e.getEntityData());
            if (items == null || items.isEmpty()) {
                return 0;
            }
            int n = 0;
            for (Object item : items.values()) {
                if (item == null) {
                    continue;
                }
                EntityDataAccessor<?> acc = accessorOf(item);
                if (acc == null) {
                    continue;
                }
                Class<?> exp = expectedType(acc.getSerializer());
                if (exp == null) {
                    continue;
                }
                Object cur = value(item);
                if (cur == null || exp.isInstance(cur)) {
                    continue;
                }
                Object dft = defaultOf(exp);
                if (dft == null) {
                    continue;
                }
                if (write(item, dft)) {
                    n++;
                    REPAIRED.incrementAndGet();
                    noteRepair(acc.getId(), cur, dft);
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static Object defaultOf(Class<?> exp) {
        if (exp == Integer.class) {
            return Integer.valueOf(0);
        }
        if (exp == Float.class) {
            return Float.valueOf(0.0F);
        }
        if (exp == Long.class) {
            return Long.valueOf(0L);
        }
        if (exp == Byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (exp == Boolean.class) {
            return Boolean.FALSE;
        }
        if (exp == String.class) {
            return "";
        }
        return null;
    }

    // ------------------------------------------------------------------ 句柄缓存

    private static Method setMethod(Class<?> c) {
        Method cached = SET_M.get(c);
        if (cached != null) {
            return cached;
        }
        if (SET_M_MISSING.containsKey(c)) {
            return null;
        }
        try {
            for (Method cand : c.getMethods()) {
                if (cand.getParameterCount() != 1) {
                    continue;
                }
                if (cand.getName().equals("m_135397_") || cand.getName().equals("setValue")) {
                    cand.setAccessible(true);
                    SET_M.put(c, cand);
                    return cand;
                }
            }
        } catch (Throwable ignored) {
        }
        SET_M_MISSING.put(c, Boolean.TRUE);
        return null;
    }

    private static Field valueField(Class<?> c) {
        Field cached = VALUE_F.get(c);
        if (cached != null) {
            return cached;
        }
        try {
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                // 【修695】旧名 f_135403_ 是**方法** m_135403_（getValue）的混淆名，1.20.1 里根本不是字段
                //   ⇒ 这条回退路径永远 NoSuchField（主路径 setValue 还在，所以一直没炸）。
                //   javap 实证：SynchedEntityData$DataItem 的字段是 f_135391_（T），getValue 是 m_135403_。
                for (String n : new String[]{"f_135391_", "value"}) {
                    try {
                        Field f = k.getDeclaredField(n);
                        f.setAccessible(true);
                        VALUE_F.put(c, f);
                        return f;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ 取证

    /** 类型不符取证（节流 1s，带写入者栈）。 */
    private static void noteTypeMismatch(int slotId, Class<?> expected, Object actual) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_NOTE_MS < 1000L) {
                return;
            }
            LAST_NOTE_MS = now;
            GuardEvents.reportThrottled("syncslot:" + slotId,
                    "[修573 同步槽类型守卫] 拒写：槽#" + slotId
                            + " 期望 " + (expected == null ? "?" : expected.getSimpleName())
                            + " 实得 " + (actual == null ? "null" : actual.getClass().getSimpleName() + "(" + actual + ")")
                            + "｜写入者=" + writerOf());
        } catch (Throwable ignored) {
        }
    }

    private static void noteRepair(int slotId, Object was, Object now) {
        try {
            long nowMs = TrustedClock.monoMillis();
            if (nowMs - LAST_FIX_MS < 1000L) {
                return;
            }
            LAST_FIX_MS = nowMs;
            GuardEvents.reportThrottled("syncfix:" + slotId,
                    "[修573 同步槽复位] 槽#" + slotId + " 原为 " + was.getClass().getSimpleName()
                            + " 已按声明类型复位为 " + now.getClass().getSimpleName());
        } catch (Throwable ignored) {
        }
    }

    /** 第一个"不是我方工具/不是 JDK"的栈帧 = 写入者（取证用）。 */
    private static String writerOf() {
        try {
            for (StackTraceElement s : new Throwable().getStackTrace()) {
                String c = s.getClassName();
                if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.")
                        || c.startsWith("com.terminalbane.core.SyncSlots")) {
                    continue;
                }
                return c + "#" + s.getMethodName() + ":" + s.getLineNumber();
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }
}
