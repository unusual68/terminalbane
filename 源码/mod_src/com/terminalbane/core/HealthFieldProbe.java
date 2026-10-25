package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修432 · 取长补短】<b>行为指纹定位"血量字段"（不点名）</b>。
 *
 * <p>动机（对手侧实证）：super-steve 6.8.10sp 的 {@code SSUtil.tryModifyHealth(LivingEntity, float)}
 * 从不"点名"某个字段，而是：
 * <ol>
 *   <li>沿「本类 → … → LivingEntity」整条继承链，遍历所有非静态字段；</li>
 *   <li>先写一个<b>试探值</b> {@code testValue = 当前血量 - 1}；</li>
 *   <li>再读 {@code getHealth()}：<b>如果读数跟着变成 testValue，就证明这个字段是"血量本源"</b>；</li>
 *   <li>确认后写目标值；否则把原值写回（完全无副作用）。</li>
 * </ol>
 * 对 {@code SynchedEntityData}（同步数据层）里的每个 Number/String 项，也做同一套试探。
 *
 * <p>我们这边的对应问题：{@link BaneCore#execute} 只会 {@code living.setHealth(0)} ——
 * 遇到「血藏在它自己字段里 / 血表被架空」的目标，写 0 会被读回 &gt; 0。
 * 本类把 {@code setHealth} 之后的"最后一层"补上：<b>用行为指纹把那口血的真正来源按 0 写掉</b>。
 *
 * <p>纪律：
 * <ul>
 *   <li><b>结构性、不点名</b>：判据只有"写试探值 → 读 getHealth() 是否跟随"，与 mod 名/类名无关；</li>
 *   <li>只对 {@link LivingEntity}、且只由已判定为敌人的调用链触发（{@code execute()}）；</li>
 *   <li>{@link #writeHealth} 是攻击写；{@link #probeSource} 是观测写：试探后**尝试回填并读回核对**，
 *       回填失败计入 {@code TRAP_RESTORE_FAIL}，不再宣称“零副作用”；字段句柄按类缓存（同一类只反射一次）。</li>
 * </ul>
 * 计数进自证行：{@code 指纹血=扫N/命M/写K}（扫=调用次数、命=命中该类有血量字段的实体数、写=改写的字段项数）。
 */
public final class HealthFieldProbe {

    /** 调用次数（扫描次数）。 */
    public static final AtomicLong SCANS = new AtomicLong();
    /** 命中的实体数（至少定位到一个"血量本源"）。 */
    public static final AtomicLong HITS = new AtomicLong();
    /** 实际改写的字段/数据项数。 */
    public static final AtomicLong WRITES = new AtomicLong();
    /** 【修433】同步层扣血次数（把"欠账"直接落到 SynchedEntityData 数据项上）。 */
    public static final AtomicLong SYNC_DEBIT = new AtomicLong();
    /** 【CR88b · A5】读陷阱试探次数 / 命中真值源的次数 / 未定位次数 / 回填失败次数。 */
    public static final AtomicLong TRAP_SCANS = new AtomicLong();
    public static final AtomicLong TRAP_HITS = new AtomicLong();
    public static final AtomicLong TRAP_MISS = new AtomicLong();
    public static final AtomicLong TRAP_RESTORE_FAIL = new AtomicLong();

    private static final Map<Class<?>, Field[]> CACHE = new ConcurrentHashMap<>();
    /** 继承链最多走多少层（防病态类图）。 */
    private static final int MAX_CHAIN = 16;
    /** 【CR88b】读陷阱单次最多试探多少个字段（防在病态类图上长时间写字段）。 */
    private static final int TRAP_FIELD_BUDGET = 48;
    /** 【CR88b】读陷阱跳过明显不是"血量源"的字段（时间/状态/坐标类，写了可能扰动 AI/死亡链）。 */
    private static final String[] TRAP_SKIP_NAMES = {
            "deathtime", "deathticks", "hurttime", "invulnerabletime", "lasthurt",
            "lasthurtbymobtimestamp", "noactiontime", "age", "tickcount", "falldistance",
            "portalcooldown", "removalreason", "airsupply", "fireticks", "absorptionamount",
            "x", "y", "z", "xo", "yo", "zo", "yaw", "pitch", "headyaw", "bodyyaw", "yrot", "xrot",
            "random", "id", "uuid", "walkanimation", "swingtime", "walkdist", "flydist"
    };

    private HealthFieldProbe() {
    }

    // ------------------------------------------------------------------ 【CR88a】只读访问口（给 FieldReconcile 用）

    /**
     * 【CR88a】只读：某类自己声明的、可探测的实例字段（句柄已 setAccessible、按类缓存）。
     * <p>与 {@link #writeHealth} 用的是<b>同一份缓存</b>，所以对账不会重复反射；
     * 调用方<b>只能读</b>，本方法不提供写入口。
     */
    public static Field[] fieldsOf(Class<?> c) {
        return c == null ? new Field[0] : fieldsOf0(c);
    }

    /** 【CR88a】只读：实体的 SynchedEntityData 内部 items 映射（拿不到返回 null）。 */
    public static Map<?, ?> dataItems(LivingEntity e) {
        if (e == null) {
            return null;
        }
        try {
            return itemsOf(e.getEntityData());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 【CR88a】只读：一个 DataItem 当前的值（拿不到返回 null）。 */
    public static Object dataItemValue(Object item) {
        if (item == null) {
            return null;
        }
        try {
            return invoke(item, "m_135403_", "getValue");
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 【CR88e · A5】健康语义的读陷阱（兼容旧调用）。 */
    public static List<String> probeSource(LivingEntity e) {
        if (e == null) {
            return new ArrayList<String>();
        }
        return probeSourceFor(e, e::getHealth, name -> true, true);
    }

    /** 【CR88e · A5】吸收语义的读陷阱：只探名字含 absorption 的字段，不探同步槽。 */
    public static List<String> probeAbsorptionSource(LivingEntity e) {
        if (e == null) {
            return new ArrayList<String>();
        }
        return probeSourceFor(e, e::getAbsorptionAmount,
                name -> name != null && name.toLowerCase(java.util.Locale.ROOT).contains("absorption"), false);
    }

    /** 可抛的 float getter（让 health / absorption 共用同一套试探逻辑）。 */
    private interface FloatGetter {
        float get() throws Throwable;
    }

    /**
     * 【CR88e · A5 参数化】通用读陷阱：写 {@code cur±1} → 读 getter 是否跟随 → 立即回填。
     *
     * <p>副作用边界（诚实版）：每个字段/数据项写入后**尝试回填原值**（命中与否都回填），
     * 回填结果会读回核对，失败计入 {@link #TRAP_RESTORE_FAIL} 并留 SilentWatch；
     * 只探非 final 的数字字段，跳过时间/状态/坐标类字段；单次最多 {@value #TRAP_FIELD_BUDGET} 个字段。
     * 这是**观测写**，不是零写入。
     */
    private static List<String> probeSourceFor(LivingEntity e, FloatGetter getter,
                                               java.util.function.Predicate<String> fieldFilter,
                                               boolean probeSync) {
        List<String> hits = new ArrayList<>();
        if (e == null || getter == null || BaneCore.isRealPlayer(e)) {
            return hits;
        }
        float api;
        try {
            api = getter.get();
        } catch (Throwable t) {
            return hits;
        }
        if (Float.isNaN(api) || Float.isInfinite(api)) {
            return hits;
        }
        TRAP_SCANS.incrementAndGet();
        float probe = api > 1.0F ? api - 1.0F : api + 1.0F;
        int budget = TRAP_FIELD_BUDGET;
        int chain = 0;
        try {
            for (Class<?> c = e.getClass(); c != null && c != Object.class && chain++ < MAX_CHAIN; c = c.getSuperclass()) {
                for (Field f : fieldsOf0(c)) {
                    if (budget <= 0) {
                        break;
                    }
                    if (!numeric(f.getType()) || skipTrapName(f.getName())
                            || Modifier.isFinal(f.getModifiers())
                            || (fieldFilter != null && !fieldFilter.test(f.getName()))) {
                        continue;
                    }
                    budget--;
                    Object orig;
                    try {
                        orig = f.get(e);
                    } catch (Throwable t) {
                        continue;
                    }
                    boolean wrote;
                    try {
                        wrote = setNumeric(f, e, probe);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (!wrote) {
                        continue;
                    }
                    boolean matched = false;
                    try {
                        matched = Math.abs(getter.get() - probe) < 0.001F;
                    } catch (Throwable ignored) {
                        /* 允许：读失败按"未跟随"处理，仍会尝试回填原值 */
                    }
                    try {
                        f.set(e, orig); // 尝试回填：读陷阱不是零写入，必须把回填结果当证据
                        Object back = f.get(e);
                        if (!java.util.Objects.equals(back, orig)) {
                            TRAP_RESTORE_FAIL.incrementAndGet();
                            SilentWatch.count("HealthFieldProbe#restoreMismatch",
                                    new IllegalStateException("字段回填不一致：" + c.getName() + "#" + f.getName()));
                        }
                    } catch (Throwable t) {
                        TRAP_RESTORE_FAIL.incrementAndGet();
                        SilentWatch.count("HealthFieldProbe#restoreField", t);
                    }
                    if (matched) {
                        addHit(hits, c.getSimpleName() + "." + f.getName());
                    }
                }
                if (budget <= 0) {
                    break;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("HealthFieldProbe#probeFields", t);
        }
        // ---- 同步层：同一套试探，写后按原类型回填并核对（吸收语义不探同步槽）----
        if (probeSync) {
            try {
                Map<?, ?> items = dataItems(e);
                if (items != null) {
                    for (java.util.Map.Entry<?, ?> en : items.entrySet()) {
                        Object slot = en.getKey();
                        Object item = en.getValue();
                        Object v = dataItemValue(item);
                        if (!(v instanceof Number)) {
                            continue;
                        }
                        if (!SyncSlots.setNumeric(item, probe)) {
                            continue;
                        }
                        boolean matched = false;
                        try {
                            matched = Math.abs(getter.get() - probe) < 0.001F;
                        } catch (Throwable ignored) {
                            /* 允许：读失败按"未跟随"处理，仍会尝试回填原值 */
                        }
                        if (!SyncSlots.setExact(item, v)) {
                            TRAP_RESTORE_FAIL.incrementAndGet();
                            SilentWatch.count("HealthFieldProbe#restoreSync",
                                    new IllegalStateException("同步槽回填失败：" + slot));
                        }
                        if (matched) {
                            addHit(hits, "sync:" + slot);
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.count("HealthFieldProbe#probeSync", t);
            }
        }
        if (hits.isEmpty()) {
            TRAP_MISS.incrementAndGet();
        } else {
            TRAP_HITS.incrementAndGet();
        }
        return hits;
    }

    /** 读陷阱自证行片段。 */
    public static String trapLine() {
        return "读陷阱=扫" + TRAP_SCANS.get() + "/中" + TRAP_HITS.get() + "/空" + TRAP_MISS.get()
                + "/回填败" + TRAP_RESTORE_FAIL.get();
    }

    private static void addHit(List<String> hits, String name) {
        if (name != null && hits.size() < 4 && !hits.contains(name)) {
            hits.add(name);
        }
    }

    private static boolean numeric(Class<?> t) {
        return t == float.class || t == double.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || t == Float.class || t == Double.class || t == Integer.class;
    }

    private static boolean skipTrapName(String name) {
        if (name == null) {
            return true;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT);
        for (String s : TRAP_SKIP_NAMES) {
            if (n.equals(s) || n.endsWith("_" + s)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 用"行为指纹"把血量改写成 {@code newValue}。
     *
     * @return 命中并改写的字段/数据项个数（0 = 没找到，调用方按原逻辑收尾即可）
     */
    public static int writeHealth(LivingEntity e, float newValue) {
        if (e == null) {
            return 0;
        }
        int n = 0;
        try {
            SCANS.incrementAndGet();
        } catch (Throwable ignored) {
        }
        try {
            n += byFields(e, newValue);
        } catch (Throwable ignored) {
        }
        try {
            n += byDataItems(e, newValue);
        } catch (Throwable ignored) {
        }
        if (n > 0) {
            HITS.incrementAndGet();
            WRITES.addAndGet(n);
        }
        return n;
    }

    /** 自证行片段。 */
    public static String line() {
        return "指纹血=扫" + SCANS.get() + "/命" + HITS.get() + "/写" + WRITES.get() + "/同扣" + SYNC_DEBIT.get();
    }

    /**
     * 【修433 · 取长补短】<b>同步层扣血</b>（学 super-steve 的 {@code HurtSynchedEntityData.hurtOffset}）：
     * 把"这一刀该扣多少"<b>直接落到 SynchedEntityData 的数据项上</b>，而不是只依赖 {@code getHealth()} 口径。
     *
     * <p>做法：只认"当前数值 ≈ {@code getHealth()} 的那个数据项"（值匹配，不试探），把它写成
     * {@code max(0, v - delta)}；写成功记一次 {@link #SYNC_DEBIT}。
     *
     * @return 实际扣掉的量（0 = 没找到数据项）
     */
    public static float debitByDataItem(LivingEntity e, float delta) {
        if (e == null || delta <= 0.0F) {
            return 0.0F;
        }
        try {
            float cur = e.getHealth();
            Map<?, ?> items = itemsOf(e.getEntityData());
            if (items == null || items.isEmpty()) {
                return 0.0F;
            }
            for (Object item : items.values()) {
                if (item == null) {
                    continue;
                }
                Object v = invoke(item, "m_135403_", "getValue");
                if (!(v instanceof Number n)) {
                    continue;
                }
                float f = n.floatValue();
                if (Math.abs(f - cur) > 0.001F) {
                    continue;
                }
                float nv = Math.max(0.0F, f - delta);
                if (SyncSlots.setNumeric(item, nv)) {
                    SYNC_DEBIT.incrementAndGet();
                    return delta;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0.0F;
    }

    // ------------------------------------------------------------------ 字段层

    private static int byFields(LivingEntity e, float newValue) {
        float cur;
        try {
            cur = e.getHealth();
        } catch (Throwable t) {
            return 0;
        }
        float probe = cur - 1.0F;
        int hits = 0;
        Class<?> c = e.getClass();
        int guard = 0;
        while (c != null && guard++ < MAX_CHAIN) {
            for (Field f : fieldsOf0(c)) {
                Object orig;
                try {
                    orig = f.get(e);
                } catch (Throwable t) {
                    continue;
                }
                boolean wrote;
                try {
                    wrote = setNumeric(f, e, probe);
                } catch (Throwable t) {
                    continue;
                }
                if (!wrote) {
                    continue;
                }
                boolean matched = false;
                try {
                    matched = Math.abs(e.getHealth() - probe) < 0.001F;
                } catch (Throwable ignored) {
                }
                if (matched) {
                    try {
                        if (setNumeric(f, e, newValue)) {
                            hits++;
                        }
                    } catch (Throwable ignored) {
                    }
                } else {
                    try {
                        f.set(e, orig);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (c == LivingEntity.class) {
                break;
            }
            c = c.getSuperclass();
        }
        return hits;
    }

    private static Field[] fieldsOf0(Class<?> c) {
        return CACHE.computeIfAbsent(c, k -> {
            List<Field> out = new ArrayList<>();
            try {
                for (Field f : k.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (Modifier.isStatic(m) || f.isSynthetic()) {
                        continue;
                    }
                    if (!probeable(f.getType())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        out.add(f);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            return out.toArray(new Field[0]);
        });
    }

    private static boolean probeable(Class<?> t) {
        return t == float.class || t == double.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || t == Float.class || t == Double.class || t == Integer.class || t == String.class;
    }

    private static boolean setNumeric(Field f, Object o, float v) throws IllegalAccessException {
        Class<?> t = f.getType();
        if (t == float.class) {
            f.setFloat(o, v);
            return true;
        }
        if (t == double.class) {
            f.setDouble(o, (double) v);
            return true;
        }
        if (t == int.class) {
            f.setInt(o, (int) v);
            return true;
        }
        if (t == long.class) {
            f.setLong(o, (long) v);
            return true;
        }
        if (t == short.class) {
            f.setShort(o, (short) v);
            return true;
        }
        if (t == byte.class) {
            f.setByte(o, (byte) v);
            return true;
        }
        if (t == Float.class) {
            f.set(o, Float.valueOf(v));
            return true;
        }
        if (t == Double.class) {
            f.set(o, Double.valueOf((double) v));
            return true;
        }
        if (t == Integer.class) {
            f.set(o, Integer.valueOf((int) v));
            return true;
        }
        if (t == String.class) {
            f.set(o, Float.toString(v));
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ 同步数据层

    /** 对 SynchedEntityData 里的每个 Number/String 项做同一套"试探 → 确认 → 改写"。 */
    private static int byDataItems(LivingEntity e, float newValue) {
        int hits = 0;
        try {
            Object data = e.getEntityData();
            Map<?, ?> items = itemsOf(data);
            if (items == null || items.isEmpty()) {
                return 0;
            }
            float probe;
            try {
                probe = e.getHealth() - 1.0F;
            } catch (Throwable t) {
                return 0;
            }
            for (Object item : items.values()) {
                if (item == null) {
                    continue;
                }
                Object v = invoke(item, "m_135403_", "getValue");
                // 【修573】只碰数字槽：String / 引用槽一律跳过（写歪一次＝全服每 tick CCE）
                if (!(v instanceof Number)) {
                    continue;
                }
                if (!SyncSlots.setNumeric(item, probe)) {
                    continue;
                }
                boolean matched = false;
                try {
                    matched = Math.abs(e.getHealth() - probe) < 0.001F;
                } catch (Throwable ignored) {
                }
                if (matched) {
                    if (SyncSlots.setNumeric(item, newValue)) {
                        hits++;
                    }
                } else {
                    SyncSlots.setExact(item, v); // 按原类型写回
                }
            }
        } catch (Throwable ignored) {
        }
        return hits;
    }

    /** 拿到 SynchedEntityData 内部的 itemsById 映射（f_135345_ / itemsById），失败返回 null。 */
    private static Map<?, ?> itemsOf(Object data) {
        if (data == null) {
            return null;
        }
        try {
            Field f = fieldByName(data.getClass(), "f_135345_", "itemsById");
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

    /** 写 DataItem 的值 —— 【修573】唯一写口收口到 {@link SyncSlots}（按槽位现状类型写，类型不符拒写）。 */
    private static boolean setDataItem(Object item, Object value) {
        if (item == null || value == null) {
            return false;
        }
        if (value instanceof Number n) {
            return SyncSlots.setNumeric(item, n.floatValue());
        }
        return SyncSlots.setExact(item, value);
    }

    /**
     * 【修432 · 同步层兜底入口】把"当前读数等于 {@code getHealth()} 的那个数据项"直接写成 {@code value}。
     *
     * <p>与 {@link #writeHealth} 的区别：这里<b>不试探</b>（不写 testValue、不计数），
     * 只用"值匹配"定位同步数据项 —— 供 {@link SyncHealthPin} 的"钉住已判死的血"用。
     *
     * @return 是否真的写进去了
     */
    public static boolean pinDataItem(LivingEntity e, float value) {
        if (e == null) {
            return false;
        }
        try {
            float cur = e.getHealth();
            Object data = e.getEntityData();
            Map<?, ?> items = itemsOf(data);
            if (items == null || items.isEmpty()) {
                return false;
            }
            boolean any = false;
            for (Object item : items.values()) {
                if (item == null) {
                    continue;
                }
                Object v = invoke(item, "m_135403_", "getValue");
                if (!(v instanceof Number n)) {
                    continue;
                }
                if (Math.abs(n.floatValue() - cur) > 0.001F) {
                    continue;
                }
                if (SyncSlots.setNumeric(item, value)) {
                    any = true;
                }
            }
            return any;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object invoke(Object o, String... names) {
        if (o == null) {
            return null;
        }
        for (String n : names) {
            try {
                Method m = o.getClass().getMethod(n);
                m.setAccessible(true);
                return m.invoke(o);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Field fieldByName(Class<?> c, String... names) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (String n : names) {
                try {
                    return k.getDeclaredField(n);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }
}