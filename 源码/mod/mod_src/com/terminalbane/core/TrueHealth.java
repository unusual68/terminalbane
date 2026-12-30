package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.LivingEntity;

/**
 * 【修690 A2】**真值血量三路对账**：同一次读取同时看 API / 继承链字段 / 同步层，供处决/补刀判定。
 *
 * <p>为什么需要：对手可以把 {@code getHealth()} / {@code SynchedEntityData.get} 改成任意值
 * （外部生命实现 的读层减法、healthtest 的多层存储、外部生物模组 的 coremod 改写都是实证）。
 * {@link FieldReconcile} 已经能对账，但**只记账**；{@link BaneCore} 的 {@code stillAlive} 仍只信
 * {@code getHealth()} ⇒ 读层被写成 0 时不再补刀（假成功），写成 20 时又可能多跑 {@code forceDrops}。
 *
 * <p>本类只做**只读**判定：
 * <ul>
 *   <li>{@code field}：继承链上名字像血量（health/hp）的数值字段，取最大；</li>
 *   <li>{@code sync}：同步层里 <b>DATA_HEALTH_ID 精确槽位</b>的原始值（不猜其它数字项）；</li>
 *   <li>{@code api}：{@code getHealth()} 本身；</li>
 *   <li>{@code chosen = max(api, field, sync)} —— 判活用保守最大；</li>
 *   <li>{@code diverged = max-min > 0.01} —— 只用于自证，不改变写路径。</li>
 * </ul>
 *
 * <p>纪律：任何一路失败就跳过，绝不抛；只对 {@link LivingEntity} 生效；不写字段、不碰同步槽。
 * 开关 {@link BaneConfig#trueHealth}（默认 true）。计数进 {@link #line()}。
 */
public final class TrueHealth {

    /** 对账次数。 */
    public static final AtomicLong READS = new AtomicLong();
    /** 至少一路背离的次数。 */
    public static final AtomicLong DIVERGED = new AtomicLong();
    /** 字段路命中次数。 */
    public static final AtomicLong FIELD_FOUND = new AtomicLong();
    /** 同步路命中次数。 */
    public static final AtomicLong SYNC_FOUND = new AtomicLong();

    private static final float EPS = 0.01F;

    private TrueHealth() {
    }

    /** 一次三路读数；{@code chosen} 是判活用的保守最大。 */
    public static final class Reading {
        public final float api;
        public final float field;
        public final float sync;
        public final float chosen;
        public final boolean diverged;

        private Reading(float api, float field, float sync) {
            this.api = api;
            this.field = field;
            this.sync = sync;
            float max = Math.max(api, Math.max(field, sync));
            float min = Math.min(api, Math.min(field, sync));
            this.chosen = max;
            this.diverged = (max - min) > EPS;
        }

        public boolean hasAny() {
            return chosen > 0.0F;
        }

        @Override
        public String toString() {
            return "api=" + api + "/field=" + field + "/sync=" + sync + "/chosen=" + chosen;
        }
    }

    /** 读一次；任何异常都退化为"只读 API"，绝不抛。 */
    public static Reading read(LivingEntity e) {
        if (e == null || !BaneConfig.trueHealth) {
            float api = safeApi(e);
            return new Reading(api, api, api);
        }
        READS.incrementAndGet();
        float api = safeApi(e);
        float field = readField(e);
        float sync = readSync(e);
        if (field > 0.0F) {
            FIELD_FOUND.incrementAndGet();
        }
        if (sync > 0.0F) {
            SYNC_FOUND.incrementAndGet();
        }
        Reading r = new Reading(api, field, sync);
        if (r.diverged) {
            DIVERGED.incrementAndGet();
        }
        return r;
    }

    /** 判活：只认"三路里任一路 >0"且对象未被移除；判死由调用方用 isRemoved/表负责。 */
    public static boolean isAlive(LivingEntity e) {
        try {
            if (e == null || e.isRemoved()) {
                return false;
            }
            return read(e).hasAny();
        } catch (Throwable t) {
            SilentWatch.note("TrueHealth.isAlive", t);
            return safeApi(e) > 0.0F;
        }
    }

    /** 判"这一刀之后还活着"（用于是否挂补刀账）；与 {@link #isAlive} 同口径。 */
    public static boolean stillAlive(LivingEntity e) {
        return isAlive(e);
    }

    /** 给"要不要再写 0"用的保守血量：只要任一路 >0 就返回最大。 */
    public static float health(LivingEntity e) {
        return read(e).chosen;
    }

    private static float safeApi(LivingEntity e) {
        try {
            return e == null ? 0.0F : e.getHealth();
        } catch (Throwable t) {
            return 0.0F;
        }
    }

    /** 继承链上名字像血量的数值字段，取最大。只读，字段句柄由 HealthFieldProbe 缓存。 */
    private static float readField(LivingEntity e) {
        float best = 0.0F;
        try {
            Field[] fields = HealthFieldProbe.fieldsOf(e.getClass());
            for (Field f : fields) {
                String n = f.getName() == null ? "" : f.getName().toLowerCase(java.util.Locale.ROOT);
                if (!(n.contains("health") || n.equals("hp") || n.endsWith("_hp"))) {
                    continue;
                }
                if (n.contains("max") || n.contains("absorption") || n.contains("healing")
                        || n.contains("last") || n.contains("sync")) {
                    continue;
                }
                Class<?> t = f.getType();
                if (t != float.class && t != double.class && t != int.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    double v = t == float.class ? f.getFloat(e) : (t == double.class ? f.getDouble(e) : f.getInt(e));
                    if (!Double.isNaN(v) && !Double.isInfinite(v) && v > 0.0D) {
                        best = Math.max(best, (float) v);
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个字段读失败跳过 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("TrueHealth.readField", t);
        }
        return best;
    }

    /**
     * 【修1103】同步层只读 {@code DATA_HEALTH_ID} 精确槽位（经 {@link ReadLayerPin} 反射锚点）。
     *
     * <p>旧实现遍历 SynchedEntityData 所有数字项取最大值——任何 1.0 的数值项都会被当成血量，
     * 导致自证行恒报 {@code sync=1.0}，把真实的同步层背离/归零都掩盖掉。现在只信精确 accessor：
     * 读不到（accessor 缺失/类型不符/异常）返回 0，绝不用无关数字项凑数。
     */
    private static float readSync(LivingEntity e) {
        // 【20261223】先读 DATA_HEALTH 精确槽位的原始 value 字段（不经过 getHealth/DataItem.getValue；
        //   旧路径 ReadLayerPin.rawValue→dataItemValue 读的是代理 getValue，读层被改写时拿到假值）。
        try {
            float raw = HealthFieldProbe.healthSlotRawValue(e);
            if (!Float.isNaN(raw)) {
                return (Float.isFinite(raw) && raw > 0.0F) ? raw : 0.0F;
            }
        } catch (Throwable t) {
            SilentWatch.note("TrueHealth.readSync.raw", t);
        }
        try {
            net.minecraft.network.syncher.EntityDataAccessor<Float> key = HealthFieldProbe.healthAccessor();
            if (key == null) {
                key = ReadLayerPin.healthKey();
            }
            if (key == null) {
                return 0.0F;
            }
            Object v = ReadLayerPin.rawValue(e.getEntityData(), key);
            if (v instanceof Number num) {
                float d = num.floatValue();
                if (!Float.isNaN(d) && !Float.isInfinite(d) && d > 0.0F) {
                    return d;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("TrueHealth.readSync", t);
        }
        return 0.0F;
    }

    // ------------------------------------------------------------------ 【20261223】读血真相探针

    /** 【20261223】活类读血真相（只读）：方法声明类/类链/DATA_HEALTH 原始槽/接管与注入自证。 */
    public static final class Truth {
        public final String cls;
        public final String loader;
        public final String hierarchy;
        public final Class<?> getHealthOwner;
        public final Class<?> setHealthOwner;
        public final Class<?> deadOwner;
        public final Class<?> aliveOwner;
        public final Class<?> removedOwner;
        public final boolean overrideGetHealth;
        public final boolean overrideSetHealth;
        public final boolean overrideDead;
        public final boolean overrideAlive;
        public final float api;
        public final float rawSlot;
        public final float slotGet;
        public final float field;
        public final String slotInfo;
        public final String mixinLine;
        public final boolean takeoverActive;
        public final boolean takeoverPinned;
        public final boolean takeoverArmed;

        Truth(String cls, String loader, String hierarchy,
              Class<?> getHealthOwner, Class<?> setHealthOwner, Class<?> deadOwner,
              Class<?> aliveOwner, Class<?> removedOwner,
              boolean overrideGetHealth, boolean overrideSetHealth, boolean overrideDead, boolean overrideAlive,
              float api, float rawSlot, float slotGet, float field, String slotInfo, String mixinLine,
              boolean takeoverActive, boolean takeoverPinned, boolean takeoverArmed) {
            this.cls = cls;
            this.loader = loader;
            this.hierarchy = hierarchy;
            this.getHealthOwner = getHealthOwner;
            this.setHealthOwner = setHealthOwner;
            this.deadOwner = deadOwner;
            this.aliveOwner = aliveOwner;
            this.removedOwner = removedOwner;
            this.overrideGetHealth = overrideGetHealth;
            this.overrideSetHealth = overrideSetHealth;
            this.overrideDead = overrideDead;
            this.overrideAlive = overrideAlive;
            this.api = api;
            this.rawSlot = rawSlot;
            this.slotGet = slotGet;
            this.field = field;
            this.slotInfo = slotInfo;
            this.mixinLine = mixinLine;
            this.takeoverActive = takeoverActive;
            this.takeoverPinned = takeoverPinned;
            this.takeoverArmed = takeoverArmed;
        }

        /** getHealth 是否仍由 LivingEntity 之下的活类声明（读血 API 不可信）。 */
        public boolean apiOverridden() {
            return overrideGetHealth;
        }

        public String text() {
            return "类=" + cls
                    + "｜loader=" + loader
                    + "｜链=" + hierarchy
                    + "｜getHealth@" + ownerText(getHealthOwner) + (overrideGetHealth ? "[下覆写]" : "[原版]")
                    + "｜setHealth@" + ownerText(setHealthOwner) + (overrideSetHealth ? "[下覆写]" : "[原版]")
                    + "｜isDeadOrDying@" + ownerText(deadOwner) + (overrideDead ? "[下覆写]" : "[原版]")
                    + "｜isAlive@" + ownerText(aliveOwner) + (overrideAlive ? "[下覆写]" : "[原版]")
                    + "｜isRemoved@" + ownerText(removedOwner)
                    + "｜api=" + api + "/raw=" + rawSlot + "/slotGet=" + slotGet + "/field=" + field
                    + "｜" + slotInfo
                    + "｜接管=armed:" + takeoverArmed + ",active:" + takeoverActive + ",pinned:" + takeoverPinned
                    + "｜" + mixinLine;
        }

        @Override
        public String toString() {
            return text();
        }
    }

    private static Method resolve(Class<?> c, String srg, String official, Class<?>... params) {
        if (c == null) {
            return null;
        }
        // 【20261224】反反射装甲：对手把 Class.reflectionData 的 publicMethods/declaredMethods 清成空数组，
        //   Class.getMethod 会退化成“父类方法”（日志真相探针曾误报 getHealth@LivingEntity）。
        //   这里改走 ReflectCacheKiller.publicMethod：先破缓存再沿继承链扫已缓存的 Method 句柄。
        for (String n : new String[]{srg, official}) {
            try {
                Method m = ReflectCacheKiller.publicMethod(c, n, params);
                if (m != null) {
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Class<?> ownerOf(Method m) {
        return m == null ? null : m.getDeclaringClass();
    }

    /** 声明类是否在 LivingEntity 之下（目标类或其父类）；LivingEntity/Entity/Object 都是原版声明。 */
    public static boolean isBelowLiving(Class<?> owner) {
        return owner != null && !owner.isAssignableFrom(LivingEntity.class);
    }

    private static String ownerText(Class<?> owner) {
        return owner == null ? "未找到" : owner.getName();
    }

    private static String chainOf(Class<?> c) {
        StringBuilder sb = new StringBuilder(96);
        int guard = 0;
        for (Class<?> k = c; k != null && k != Object.class && guard++ < 16; k = k.getSuperclass()) {
            if (sb.length() > 0) {
                sb.append("→");
            }
            sb.append(k.getName());
        }
        return sb.toString();
    }

    /**
     * 【20261223】活类是否有 LivingEntity 之下的方法覆写（getHealth/setHealth/isDeadOrDying/isAlive）。
     * 只有这种覆写才值得让 agent 剥；若声明类全是 LivingEntity，剥目标类无用（问题在 LivingEntity 方法体/注入本身）。
     */
    public static boolean hasLiveOverride(LivingEntity e) {
        try {
            if (e == null) {
                return false;
            }
            Class<?> c = e.getClass();
            return isBelowLiving(ownerOf(resolve(c, "m_21223_", "getHealth")))
                    || isBelowLiving(ownerOf(resolve(c, "m_21153_", "setHealth", float.class)))
                    || isBelowLiving(ownerOf(resolve(c, "m_21224_", "isDeadOrDying")))
                    || isBelowLiving(ownerOf(resolve(c, "m_6084_", "isAlive")));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【20261223】返回目标类链上（LivingEntity 之下）声明了死亡链方法的类（去重，按 getHealth/setHealth/判死/判活顺序）。 */
    public static List<Class<?>> healthOverrideClasses(LivingEntity e) {
        List<Class<?>> out = new ArrayList<Class<?>>();
        try {
            if (e == null) {
                return out;
            }
            Class<?> c = e.getClass();
            addIfBelow(out, ownerOf(resolve(c, "m_21223_", "getHealth")));
            addIfBelow(out, ownerOf(resolve(c, "m_21153_", "setHealth", float.class)));
            addIfBelow(out, ownerOf(resolve(c, "m_21224_", "isDeadOrDying")));
            addIfBelow(out, ownerOf(resolve(c, "m_6084_", "isAlive")));
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void addIfBelow(List<Class<?>> out, Class<?> owner) {
        if (isBelowLiving(owner) && !out.contains(owner)) {
            out.add(owner);
        }
    }

    /** 【20261223】读一次**活类真相**（只读，不写字段/槽）。绝不抛。 */
    public static Truth probe(LivingEntity e) {
        if (e == null) {
            return new Truth("null", "null", "-", null, null, null, null, null,
                    false, false, false, false, 0.0F, Float.NaN, Float.NaN, 0.0F, "无实体", "无", false, false, false);
        }
        try {
            Class<?> c = e.getClass();
            Method gm = resolve(c, "m_21223_", "getHealth");
            Method sm = resolve(c, "m_21153_", "setHealth", float.class);
            Method dm = resolve(c, "m_21224_", "isDeadOrDying");
            Method am = resolve(c, "m_6084_", "isAlive");
            Method rm = resolve(c, "m_213877_", "isRemoved");
            Class<?> go = ownerOf(gm);
            Class<?> so = ownerOf(sm);
            Class<?> dO = ownerOf(dm);
            Class<?> ao = ownerOf(am);
            Class<?> ro = ownerOf(rm);
            float api = safeApi(e);
            float field = readField(e);
            float raw = Float.NaN;
            float sg = Float.NaN;
            try {
                raw = HealthFieldProbe.healthSlotRawValue(e);
            } catch (Throwable ignored) {
            }
            try {
                sg = HealthFieldProbe.healthSlotGetValue(e);
            } catch (Throwable ignored) {
            }
            String slotInfo = "槽=读取失败";
            try {
                slotInfo = HealthFieldProbe.healthSlotInfo(e);
            } catch (Throwable ignored) {
            }
            boolean active = false;
            boolean pinned = false;
            boolean armed = false;
            try {
                active = HealthTakeover.active(e);
                pinned = HealthTakeover.pinned(e);
                armed = HealthTakeover.armed();
            } catch (Throwable ignored) {
            }
            String mixinLine = "读血注入=语义" + AppliedMark.count("LivingSemanticsMixin#terminalbane$semanticHealth")
                    + "/截断" + AppliedMark.count("HealthReadCutMixin#terminalbane$cutGetHealth")
                    + "/接管getHealth" + AppliedMark.count("LivingEntityHealthTakeoverMixin#terminalbane$takeoverGetHealth")
                    + "/判死截断" + AppliedMark.count("HealthReadCutMixin#terminalbane$cutDeadOrDying")
                    + "/判活" + AppliedMark.count("LivingSemanticsMixin#terminalbane$semanticAlive")
                    + "｜" + HealthTakeover.line();
            String loader = "null";
            try {
                ClassLoader cl = c.getClassLoader();
                loader = cl == null ? "bootstrap" : cl.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(cl));
            } catch (Throwable ignored) {
            }
            return new Truth(c.getName(), loader, chainOf(c),
                    go, so, dO, ao, ro,
                    isBelowLiving(go), isBelowLiving(so), isBelowLiving(dO), isBelowLiving(ao),
                    api, raw, sg, field, slotInfo, mixinLine,
                    active, pinned, armed);
        } catch (Throwable t) {
            SilentWatch.note("TrueHealth.probe", t);
            return new Truth("探针异常:" + t.getClass().getSimpleName(), "?", "?",
                    null, null, null, null, null, false, false, false, false,
                    safeApi(e), Float.NaN, Float.NaN, 0.0F, "槽=异常", "异常", false, false, false);
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "真血=读" + READS.get() + "/背离" + DIVERGED.get()
                + "/字段" + FIELD_FOUND.get() + "/同步" + SYNC_FOUND.get();
    }

    /** 测试隔离用。 */
    public static void reset() {
        READS.set(0L);
        DIVERGED.set(0L);
        FIELD_FOUND.set(0L);
        SYNC_FOUND.set(0L);
    }
}
