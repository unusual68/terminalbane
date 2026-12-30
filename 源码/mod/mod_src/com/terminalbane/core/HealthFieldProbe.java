package com.terminalbane.core;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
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
 * <p>动机（对手侧实证）：外部模组 6.8.10sp 的 {@code 外部写血(LivingEntity, float)}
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

    /**
     * 【修1099】<b>按目标</b>的写血计数。
     *
     * <p>为什么需要：{@link #WRITES} 是全局量，而因果戳要用它判断"这一只的血是谁改的"。
     * 一局里同时打几十只时，只要我方给<b>任意一只</b>写过血，全局计数就会涨，
     * 于是另一只被对手改血时也会被归因成"我方写的"——<b>"高置信外源"永远不会触发</b>。
     * 归因必须按目标隔离。
     */
    private static final Map<java.util.UUID, AtomicLong> BY_TARGET = new ConcurrentHashMap<>();
    /** 按目标表上限：超过就整体清空（长局里实体本来就不断换）。 */
    private static final int BY_TARGET_MAX = 512;

    /** 【修1099】取某只实体累计被我方写血的次数（因果戳归因用）。 */
    public static long writesOf(java.util.UUID id) {
        if (id == null) {
            return 0L;
        }
        AtomicLong a = BY_TARGET.get(id);
        return a == null ? 0L : a.get();
    }

    /** 【修1099】实体移除时丢掉计数，防长局累积。 */
    public static void forget(java.util.UUID id) {
        if (id != null) {
            BY_TARGET.remove(id);
        }
    }

    /** 【修1099】写血成功后按目标累加。异常全吞：计数失败不能影响写血本身。 */
    private static void bumpTarget(LivingEntity e, int n) {
        if (e == null || n <= 0) {
            return;
        }
        try {
            java.util.UUID id = e.getUUID();
            if (id == null) {
                return;
            }
            AtomicLong a = BY_TARGET.get(id);
            if (a == null) {
                if (BY_TARGET.size() >= BY_TARGET_MAX) {
                    BY_TARGET.clear();
                }
                AtomicLong fresh = new AtomicLong();
                AtomicLong prev = BY_TARGET.putIfAbsent(id, fresh);
                a = prev == null ? fresh : prev;
            }
            a.addAndGet(n);
        } catch (Throwable ignored) {
            /* 允许：计数失败不影响写血 */
        }
    }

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
                        // 【20261223-4】本循环只收 numeric() 字段（容器字段在上方已滤掉），不存在容器分支；
                        //   旧代码重复调 setContainerZero（既不可达又是复制粘贴）。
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
        // 【20261223】按 accessor 精确槽位直写（不依赖 getHealth 值匹配/读数是否被改写）
        try {
            if (pinHealthSlotExact(e, newValue)) {
                n++;
            }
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
            bumpTarget(e, n);
        }
        return n;
    }

    /** 自证行片段。 */
    public static String line() {
        return "指纹血=扫" + SCANS.get() + "/命" + HITS.get() + "/写" + WRITES.get() + "/同扣" + SYNC_DEBIT.get();
    }

    /**
     * 【修1084】**读值匹配 + Unsafe 硬写**（治 override 型探针失效）：
     * <ul>
     * <li>{@link #byDataItems} 靠「写探针 → getHealth 读回验证」定位血项；对手把
     * {@code getHealth()} override 成恒 20 ⇒ 验证恒假 ⇒ 直写命中 0（12-02 二局实锤：
     * {@code 修1083 血钉·守护证据 …（直写命中 0）}）。</li>
     * <li>本方法**不写探针、不经 getter 验证**：当前值 ≈ {@code getHealth()} 的 Float 数据项
     * → {@link DarkWrite}（Unsafe 偏移）直写 {@code value} 字段（f_135391_，javap 实证）。
     * 不走 setter、不靠读回——对手守护若只在 setter/方法层回写，这一下能钉住一拍。</li>
     * </ul>
     */
    public static int hardWriteByValueMatch(LivingEntity e, float newValue) {
        if (e == null) {
            return 0;
        }
        int n = 0;
        try {
            float cur = readHealthSafe(e);
            // 【修1085】★Infinity/NaN 病根★：12-03 局 第三方终端实体 的 getHealth() override 成
            //   Infinity ⇒ 旧判据 `Math.abs(fv - cur) > 0.001F` 恒为 Infinity（永远 > 0.001）⇒
            //   **每一项都被 continue 掉**，直写命中恒 0（实机 160 次「直写命中 0」），
            //   血钉三路全废。现在分两种口径：
            //   · cur 有限 ⇒ 精确值匹配（原语义，最安全）；
            //   · cur 非有限 ⇒ ① 先命中"同样非有限"的数据项（对手把数据项也写成 Infinity）；
            //                    ② 否则取"值域像血量"的有限项里最大的一个（数据项还是 20，只是 getter 被覆写）。
            boolean curFinite = Float.isFinite(cur);
            Map<?, ?> items = itemsOf(e.getEntityData());
            if (items == null || items.isEmpty()) {
                return 0;
            }
            Object best = null;
            float bestVal = Float.NEGATIVE_INFINITY;
            for (Object item : items.values()) {
                if (item == null) {
                    continue;
                }
                Object v = SyncSlots.value(item);
                if (!(v instanceof Float fv)) {
                    continue;
                }
                float f = fv.floatValue();
                if (curFinite) {
                    if (Math.abs(f - cur) > 0.001F) {
                        continue;
                    }
                    best = item;
                    break;
                }
                boolean sameNonFinite = !Float.isFinite(f);
                boolean plausible = Float.isFinite(f) && f >= 0.0F && f <= 1.0E6F;
                if (!sameNonFinite && !plausible) {
                    continue;
                }
                if (sameNonFinite) {
                    best = item;
                    break;
                }
                if (f > bestVal) {
                    bestVal = f;
                    best = item;
                }
            }
            if (best != null) {
                boolean ok = DarkWrite.setField(best, "f_135391_", Float.valueOf(newValue))
                        || DarkWrite.setField(best, "value", Float.valueOf(newValue));
                if (ok) {
                    // 【修1089】补标脏：ServerEntity 只发 dirty 的数据项；只改 value 不标脏 ⇒
                    //   服务端已经是 0、客户端一直显示旧血（"假血"）。DataItem 的脏位是
                    //   private boolean f_135392_（javap 实证），直写 true 即可。
                    DarkWrite.setField(best, "f_135392_", Boolean.TRUE);
                    DarkWrite.setField(best, "dirty", Boolean.TRUE);
                    n = 1;
                }
            }
            if (n > 0) {
                HITS.incrementAndGet();
                WRITES.addAndGet(n);
                bumpTarget(e, n);
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /**
     * 【修433 · 取长补短】<b>同步层扣血</b>（通用做法 的 {@code 外部同步数据.hurtOffset}）：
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
            float cur = readHealthSafe(e);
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
            cur = readHealthSafe(e);
        } catch (Throwable t) {
            return 0;
        }
        float probe = cur - 1.0F;
        int hits = 0;
        Class<?> c = e.getClass();
        int guard = 0;
        while (c != null && guard++ < MAX_CHAIN) {
            for (Field f : fieldsOf0(c)) {
                if (TimeBudget.scopeExpired()) {
                    TimeBudget.trip("HealthFieldProbe.byFields");
                    break;
                }
                Object orig;
                try {
                    orig = f.get(e);
                } catch (Throwable t) {
                    continue;
                }
                boolean containerField = !numeric(f.getType()) && f.getType() != String.class;
                Object snap = null;
                boolean wrote;
                try {
                    if (containerField) {
                        // 【20261223-4】容器/数组/Atomic：先拍快照再按 probe 写（保留元素数值类型）；第三方容器/
                        //   超大容器/不认识的形态一律不碰（旧实现直接清零全部 Number 且只回填引用 ⇒ 永久破坏数据）。
                        snap = snapshotContainer(f, e);
                        if (snap == null) {
                            continue;
                        }
                        wrote = containerWrite(f, e, probe);
                    } else {
                        wrote = setNumeric(f, e, probe);
                    }
                } catch (Throwable t) {
                    continue;
                }
                if (!wrote) {
                    if (containerField) {
                        restoreContainer(f, e, snap);
                    }
                    continue;
                }
                boolean matched = false;
                try {
                    matched = Math.abs(readHealthSafe(e) - probe) < 0.001F;
                } catch (Throwable ignored) {
                }
                if (matched) {
                    boolean ok;
                    if (containerField) {
                        ok = containerWrite(f, e, newValue);
                    } else {
                        try {
                            ok = setNumeric(f, e, newValue);
                        } catch (Throwable t) {
                            ok = false;
                        }
                    }
                    if (ok) {
                        hits++;
                    } else if (containerField) {
                        restoreContainer(f, e, snap);
                    }
                } else if (containerField) {
                    if (!restoreContainer(f, e, snap)) {
                        TRAP_RESTORE_FAIL.incrementAndGet();
                        SilentWatch.note("HealthFieldProbe.restoreContainer",
                                new IllegalStateException("容器内容回填失败：" + c.getName() + "#" + f.getName()));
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

    private static volatile long cacheEpoch = -1L;

    private static Field[] fieldsOf0(Class<?> c) {
        // 【修1097】换类纪元变了 ⇒ 旧类的 Field 对新对象无效（IllegalArgumentException / 错位读），
        //   整表丢弃重建。不这么做的话，孪生替换/降级之后的"写血"会整段静默失效。
        long ep = SwapEpoch.get();
        if (ep != cacheEpoch) {
            CACHE.clear();
            cacheEpoch = ep;
        }
        return CACHE.computeIfAbsent(c, k -> {
            List<Field> out = new ArrayList<>();
            try {
                // 【20261224】先破 JDK 反射缓存（对手把 Class.reflectionData 的六个数组清成空数组）再取字段；
                //   句柄拿到即缓存，之后对手再清也夺不走。
                for (Field f : ReflectCacheKiller.fieldsOf(k)) {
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
        if (t == float.class || t == double.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || t == Float.class || t == Double.class || t == Integer.class || t == String.class) {
            return true;
        }
        // 【修856】包装/容器形态的血：对手把血放在 AtomicInteger、float[]、Map<UUID,Float> 里，
        //   原来只认"数值字段" ⇒ 这些一律漏掉（这是纯 Java 环境下唯一还能扛住我方改血的做法）。
        return t == java.util.concurrent.atomic.AtomicInteger.class
                || t == java.util.concurrent.atomic.AtomicLong.class
                || t == java.util.concurrent.atomic.AtomicReference.class
                || t.isArray()
                || java.util.Map.class.isAssignableFrom(t)
                || java.util.Collection.class.isAssignableFrom(t);
    }

    /**
     * 【20261223-4】容器/数组/Atomic 探针快照：只对 JDK/fastutil 容器与数组做（第三方代理不碰）；
     * 返回 null = 不该探这个字段（不碰）。
     */
    private static Object snapshotContainer(Field f, Object holder) {
        try {
            Object v = f.get(holder);
            if (v == null) {
                return null;
            }
            if (v instanceof float[] a) {
                return a.clone();
            }
            if (v instanceof double[] a) {
                return a.clone();
            }
            if (v instanceof int[] a) {
                return a.clone();
            }
            if (v instanceof long[] a) {
                return a.clone();
            }
            if (v instanceof Number[] a) {
                return a.length <= 4096 ? a.clone() : null;
            }
            if (v instanceof java.util.concurrent.atomic.AtomicInteger ai) {
                return Integer.valueOf(ai.get());
            }
            if (v instanceof java.util.concurrent.atomic.AtomicLong al) {
                return Long.valueOf(al.get());
            }
            if (v instanceof java.util.concurrent.atomic.AtomicReference<?> ar) {
                Object inner = ar.get();
                return inner instanceof Number ? new Object[]{inner} : null;
            }
            if (v instanceof Map<?, ?> m) {
                String cn = v.getClass().getName();
                if (!(cn.startsWith("java.") || cn.startsWith("it.unimi.")) || m.size() > 1024) {
                    return null;
                }
                return new java.util.LinkedHashMap<Object, Object>(m);
            }
            if (v instanceof java.util.List<?> l) {
                String cn = v.getClass().getName();
                if (!(cn.startsWith("java.") || cn.startsWith("it.unimi.")) || l.size() > 1024) {
                    return null;
                }
                return new java.util.ArrayList<Object>(l);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【20261223-4】把容器/数组/Atomic 里的数值元素写成 value（保留元素数值类型；非数值元素不动）。
     * 第三方容器 / 不支持的类型返回 false 且不写。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean containerWrite(Field f, Object holder, float value) {
        try {
            Object v = f.get(holder);
            if (v == null) {
                return false;
            }
            if (v instanceof float[] a) {
                java.util.Arrays.fill(a, value);
                return true;
            }
            if (v instanceof double[] a) {
                java.util.Arrays.fill(a, value);
                return true;
            }
            if (v instanceof int[] a) {
                java.util.Arrays.fill(a, (int) value);
                return true;
            }
            if (v instanceof long[] a) {
                java.util.Arrays.fill(a, (long) value);
                return true;
            }
            if (v instanceof Number[] a) {
                boolean any = false;
                for (int i = 0; i < a.length; i++) {
                    Object e = a[i];
                    if (e instanceof Number num) {
                        Number nv = typedNumber(num, value);
                        if (nv != null) {
                            a[i] = nv;
                            any = true;
                        }
                    }
                }
                return any;
            }
            if (v instanceof java.util.concurrent.atomic.AtomicInteger ai) {
                ai.set((int) value);
                return true;
            }
            if (v instanceof java.util.concurrent.atomic.AtomicLong al) {
                al.set((long) value);
                return true;
            }
            if (v instanceof java.util.concurrent.atomic.AtomicReference<?> ar) {
                Object inner = ar.get();
                if (!(inner instanceof Number num)) {
                    return false;
                }
                Number nv = typedNumber(num, value);
                if (nv == null) {
                    return false;
                }
                ((java.util.concurrent.atomic.AtomicReference) ar).set(nv);
                return true;
            }
            if (v instanceof Map<?, ?> rawMap) {
                String cn = v.getClass().getName();
                if (!(cn.startsWith("java.") || cn.startsWith("it.unimi."))) {
                    return false;
                }
                boolean any = false;
                int guard = 0;
                for (Map.Entry en : rawMap.entrySet()) {
                    if (guard++ > 4096 || TimeBudget.scopeExpired()) {
                        break;
                    }
                    Object val = en.getValue();
                    if (val instanceof Number num) {
                        Number nv = typedNumber(num, value);
                        if (nv != null) {
                            try {
                                en.setValue(nv);
                                any = true;
                            } catch (Throwable t) {
                                return any;
                            }
                        }
                    }
                }
                return any;
            }
            if (v instanceof java.util.List<?> rawList) {
                String cn = v.getClass().getName();
                if (!(cn.startsWith("java.") || cn.startsWith("it.unimi."))) {
                    return false;
                }
                List raw = rawList;
                boolean any = false;
                int n = Math.min(raw.size(), 4096);
                for (int i = 0; i < n; i++) {
                    if (TimeBudget.scopeExpired()) {
                        break;
                    }
                    Object e = raw.get(i);
                    if (e instanceof Number num) {
                        Number nv = typedNumber(num, value);
                        if (nv != null) {
                            try {
                                raw.set(i, nv);
                                any = true;
                            } catch (Throwable t) {
                                return any;
                            }
                        }
                    }
                }
                return any;
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("HealthFieldProbe.containerWrite", t);
            return false;
        }
    }

    /** 数值类型保持：Float→Float、Double→Double、Integer→Integer…；不认识的 Number 子类返回 null（不写）。 */
    private static Number typedNumber(Number old, float value) {
        if (old instanceof Float) {
            return Float.valueOf(value);
        }
        if (old instanceof Double) {
            return Double.valueOf(value);
        }
        if (old instanceof Integer) {
            return Integer.valueOf((int) value);
        }
        if (old instanceof Long) {
            return Long.valueOf((long) value);
        }
        if (old instanceof Short) {
            return Short.valueOf((short) value);
        }
        if (old instanceof Byte) {
            return Byte.valueOf((byte) value);
        }
        if (old instanceof java.math.BigDecimal) {
            return java.math.BigDecimal.valueOf(value);
        }
        if (old instanceof java.math.BigInteger) {
            return java.math.BigInteger.valueOf((long) value);
        }
        return null;
    }

    /** 把 snapshotContainer 拍的快照写回原容器（探针没命中时恢复原内容，不再只恢复引用）。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean restoreContainer(Field f, Object holder, Object snap) {
        if (snap == null) {
            return false;
        }
        try {
            Object v = f.get(holder);
            if (v == null) {
                return false;
            }
            if (snap instanceof float[] s && v instanceof float[] a && a.length == s.length) {
                System.arraycopy(s, 0, a, 0, s.length);
                return true;
            }
            if (snap instanceof double[] s && v instanceof double[] a && a.length == s.length) {
                System.arraycopy(s, 0, a, 0, s.length);
                return true;
            }
            if (snap instanceof int[] s && v instanceof int[] a && a.length == s.length) {
                System.arraycopy(s, 0, a, 0, s.length);
                return true;
            }
            if (snap instanceof long[] s && v instanceof long[] a && a.length == s.length) {
                System.arraycopy(s, 0, a, 0, s.length);
                return true;
            }
            if (snap instanceof Number[] s && v instanceof Number[] a && a.length == s.length) {
                System.arraycopy(s, 0, a, 0, s.length);
                return true;
            }
            if (snap instanceof Integer i && v instanceof java.util.concurrent.atomic.AtomicInteger ai) {
                ai.set(i.intValue());
                return true;
            }
            if (snap instanceof Long l && v instanceof java.util.concurrent.atomic.AtomicLong al) {
                al.set(l.longValue());
                return true;
            }
            if (snap instanceof Object[] box && box.length == 1
                    && v instanceof java.util.concurrent.atomic.AtomicReference<?> ar) {
                ((java.util.concurrent.atomic.AtomicReference) ar).set(box[0]);
                return true;
            }
            if (snap instanceof Map<?, ?> s && v instanceof Map<?, ?> raw) {
                String cn = v.getClass().getName();
                if (!(cn.startsWith("java.") || cn.startsWith("it.unimi."))) {
                    return false;
                }
                Map m = (Map) raw;
                m.clear();
                m.putAll(s);
                return true;
            }
            if (snap instanceof java.util.List<?> s && v instanceof java.util.List<?> raw) {
                String cn = v.getClass().getName();
                if (!(cn.startsWith("java.") || cn.startsWith("it.unimi."))) {
                    return false;
                }
                List l = (List) raw;
                l.clear();
                l.addAll(s);
                return true;
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("HealthFieldProbe.restoreContainer", t);
            return false;
        }
    }

    /**
     * 【修1130】给同包 {@link DerivedHealthField} 用的数值写入入口。
     *
     * <p>为什么要有这一层：{@link #setNumeric} 是私有的，而差分标定必须用**同一套类型转换**
     * （float/double/int/long/short/byte/包装/String），否则"能写进字段"和"写对类型"会分裂成两套口径。
     * 失败一律返回 false，不抛。
     */
    static boolean writeNumeric(Field f, Object o, float v) {
        if (f == null || o == null) {
            return false;
        }
        try {
            f.setAccessible(true);
            return setNumeric(f, o, v);
        } catch (Throwable t) {
            return false;
        }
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
                probe = readHealthSafe(e) - 1.0F;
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
                    matched = Math.abs(readHealthSafe(e) - probe) < 0.001F;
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
        // 【20261223】先按 DATA_HEALTH accessor 精确槽位直写（与 getHealth() 读数无关）
        boolean exact = false;
        try {
            exact = pinHealthSlotExact(e, value);
        } catch (Throwable ignored) {
        }
        try {
            float cur = readHealthSafe(e);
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
            return exact || any;
        } catch (Throwable ignored) {
            return exact;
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

    // ------------------------------------------------------------------ 【20261223】DATA_HEALTH 精确槽位通道

    /** 精确解析到的 DATA_HEALTH accessor（ReadLayerPin 之外再加字段名/类型兜底）。 */
    private static volatile EntityDataAccessor<Float> HEALTH_KEY;
    private static volatile boolean HEALTH_KEY_DONE;

    /** 【20261223】精确解析 DATA_HEALTH_ID：ReadLayerPin → 已知字段名 → 静态 EntityDataAccessor 名含 health 兜底。 */
    @SuppressWarnings("unchecked")
    public static EntityDataAccessor<Float> healthAccessor() {
        if (HEALTH_KEY != null) {
            return HEALTH_KEY;
        }
        try {
            EntityDataAccessor<Float> k = ReadLayerPin.healthKey();
            if (k != null) {
                HEALTH_KEY = k;
                return k;
            }
        } catch (Throwable ignored) {
        }
        if (HEALTH_KEY_DONE) {
            return null;
        }
        try {
            for (String n : new String[]{"f_20961_", "DATA_HEALTH_ID", "DATA_HEALTH"}) {
                try {
                    Field f = LivingEntity.class.getDeclaredField(n);
                    if (!Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof EntityDataAccessor<?> a) {
                        HEALTH_KEY = (EntityDataAccessor<Float>) a;
                        return HEALTH_KEY;
                    }
                } catch (Throwable ignored) {
                }
            }
            for (Field f : LivingEntity.class.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (!EntityDataAccessor.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                String ln = f.getName() == null ? "" : f.getName().toLowerCase(java.util.Locale.ROOT);
                if (!ln.contains("health")) {
                    continue;
                }
                f.setAccessible(true);
                Object v = f.get(null);
                if (v instanceof EntityDataAccessor<?> a) {
                    try {
                        if (a.getSerializer() != net.minecraft.network.syncher.EntityDataSerializers.FLOAT) {
                            continue;
                        }
                    } catch (Throwable ignored) {
                    }
                    HEALTH_KEY = (EntityDataAccessor<Float>) a;
                    return HEALTH_KEY;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            HEALTH_KEY_DONE = true;
        }
        return HEALTH_KEY;
    }

    /**
     * 【20261223】直接读 LivingEntity 的私有 SynchedEntityData 字段（绕开目标可能覆写的 getEntityData）。
     * 读不到才回退 e.getEntityData()。
     */
    public static Object rawEntityData(LivingEntity e) {
        if (e == null) {
            return null;
        }
        try {
            for (String n : new String[]{"f_19804_", "entityData"}) {
                try {
                    Field f = LivingEntity.class.getDeclaredField(n);
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object v = f.get(e);
                    if (v instanceof SynchedEntityData) {
                        return v;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            return e.getEntityData();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 按 accessor id 取 DATA_HEALTH 精确槽位的 DataItem（不按值匹配）。 */
    public static Object healthSlotItem(LivingEntity e) {
        try {
            EntityDataAccessor<Float> key = healthAccessor();
            if (key == null) {
                return null;
            }
            Object data = rawEntityData(e);
            Map<?, ?> items = itemsOf(data);
            if (items == null) {
                return null;
            }
            return items.get(Integer.valueOf(key.getId()));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** DataItem 的原始 value 字段（f_135391_ / value；沿父类找，泛型擦除后是 Object）。 */
    private static Field rawValueField(Class<?> c) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            for (String n : new String[]{"f_135391_", "value"}) {
                try {
                    Field f = k.getDeclaredField(n);
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    if (t != float.class && t != double.class && t != int.class && t != long.class
                            && t != Object.class && !Number.class.isAssignableFrom(t)) {
                        continue;
                    }
                    f.setAccessible(true);
                    return f;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 原始 DataItem 值：优先直接读 value 字段（不受子类覆写 getValue 影响），失败回退 SyncSlots.value。 */
    public static Object rawDataItemValue(Object item) {
        if (item == null) {
            return null;
        }
        try {
            Field f = rawValueField(item.getClass());
            if (f != null) {
                Object v = f.get(item);
                if (v != null) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            return SyncSlots.value(item);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** DATA_HEALTH 槽位原始字段值（绕过 getHealth/DataItem.getValue 覆写）；读不到 NaN。 */
    public static float healthSlotRawValue(LivingEntity e) {
        Object v = rawDataItemValue(healthSlotItem(e));
        return v instanceof Number n ? n.floatValue() : Float.NaN;
    }

    /** DATA_HEALTH 槽位 getValue() 读数（观察是否被代理）；读不到 NaN。 */
    public static float healthSlotGetValue(LivingEntity e) {
        Object item = healthSlotItem(e);
        if (item == null) {
            return Float.NaN;
        }
        try {
            Object v = SyncSlots.value(item);
            return v instanceof Number n ? n.floatValue() : Float.NaN;
        } catch (Throwable ignored) {
            return Float.NaN;
        }
    }

    private static boolean invokeDataSet(Object data, EntityDataAccessor<Float> key, float value) {
        if (data == null || key == null) {
            return false;
        }
        try {
            for (String n : new String[]{"m_135381_", "set"}) {
                try {
                    Method m = data.getClass().getMethod(n, EntityDataAccessor.class, Object.class);
                    m.setAccessible(true);
                    m.invoke(data, key, Float.valueOf(value));
                    return true;
                } catch (Throwable ignored) {
                }
            }
            try {
                Method m = data.getClass().getMethod("m_276349_", EntityDataAccessor.class, Object.class, boolean.class);
                m.setAccessible(true);
                m.invoke(data, key, Float.valueOf(value), Boolean.TRUE);
                return true;
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 【20261223】按 DATA_HEALTH accessor <b>精确槽位</b>把血写成 value，完全不依赖 getHealth() 读数/值匹配：
     * ① 槽位 setValue（SyncSlots）；② SynchedEntityData.set；③ 直接写 DataItem.value 字段（f_135391_）；
     * ④ 标脏 f_135392_ 让 ServerEntity 下发。返回 raw 字段或 getValue 是否读回 value。
     */
    public static boolean pinHealthSlotExact(LivingEntity e, float value) {
        if (e == null || !Float.isFinite(value)) {
            return false;
        }
        try {
            EntityDataAccessor<Float> key = healthAccessor();
            if (key == null) {
                return false;
            }
            Object data = rawEntityData(e);
            Map<?, ?> items = itemsOf(data);
            if (items == null) {
                return false;
            }
            Object item = items.get(Integer.valueOf(key.getId()));
            if (item == null) {
                return false;
            }
            try {
                SyncSlots.setNumeric(item, value);
            } catch (Throwable ignored) {
            }
            try {
                invokeDataSet(data, key, value);
            } catch (Throwable ignored) {
            }
            try {
                Field f = rawValueField(item.getClass());
                if (f != null) {
                    Class<?> t = f.getType();
                    if (t == float.class) {
                        f.setFloat(item, value);
                    } else if (t == double.class) {
                        f.setDouble(item, (double) value);
                    } else if (t == int.class) {
                        f.setInt(item, Math.round(value));
                    } else if (t == long.class) {
                        f.setLong(item, (long) value);
                    } else {
                        f.set(item, Float.valueOf(value));
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                if (!DarkWrite.setField(item, "f_135392_", Boolean.TRUE)) {
                    DarkWrite.setField(item, "dirty", Boolean.TRUE);
                }
            } catch (Throwable ignored) {
            }
            float raw = healthSlotRawValue(e);
            float gv = healthSlotGetValue(e);
            return Math.abs(raw - value) <= 0.01F || Math.abs(gv - value) <= 0.01F;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String simpleClass(Object o) {
        return o == null ? "null" : o.getClass().getName();
    }

    private static String methodOwnerOf(Class<?> c, String srg, String official) {
        for (String n : new String[]{srg, official}) {
            try {
                Method m = c.getMethod(n);
                return m.getDeclaringClass().getSimpleName();
            } catch (Throwable ignored) {
            }
        }
        return "?";
    }

    /** 【20261223】DATA_HEALTH 槽位真相：accessor、data/rawData 类、items 类、item 类与 getValue/setValue 声明类、原始字段值。 */
    public static String healthSlotInfo(LivingEntity e) {
        StringBuilder sb = new StringBuilder(256);
        try {
            EntityDataAccessor<Float> key = healthAccessor();
            Object rawData = null;
            Object apiData = null;
            try {
                rawData = rawEntityData(e);
            } catch (Throwable ignored) {
            }
            try {
                apiData = e.getEntityData();
            } catch (Throwable ignored) {
            }
            Object item = healthSlotItem(e);
            Map<?, ?> items = itemsOf(rawData);
            sb.append("键=").append(key == null ? "null" : ("#" + key.getId()))
                    .append("｜data=").append(simpleClass(rawData))
                    .append("/apiData=").append(simpleClass(apiData))
                    .append("/同=").append(rawData == apiData)
                    .append("｜items=").append(simpleClass(items))
                    .append("｜item=").append(simpleClass(item));
            if (item != null) {
                sb.append("(raw=").append(rawDataItemValue(item))
                        .append(",getValue=").append(SyncSlots.value(item))
                        .append(",getValue声明=").append(methodOwnerOf(item.getClass(), "m_135403_", "getValue"))
                        .append(",setValue声明=").append(methodOwnerOf(item.getClass(), "m_135397_", "setValue"))
                        .append(")");
            }
        } catch (Throwable t) {
            sb.append("槽探针异常=").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }
    /**
     * 【20261224-2】锁定目标优先读原版 DATA_HEALTH，避免触发子类 getHealth 里的自愈/反作弊。
     * <p>实机：混沌凋零 getHealth() 每次都会调 cwDefence() 重建实体表并卡服 6 秒；
     * 我方血表/同步层探测若反复虚调它，会反过来帮它复活。只对已读锁/钉住/抹除的目标走直调；
     * 未锁定目标仍按原口径读 API，不影响探测语义。
     */
    private static float readHealthSafe(LivingEntity e) {
        if (e == null) {
            return Float.NaN;
        }
        try {
            if (HealthLockTable.isZeroLockedOrUuid(e) || HealthTakeover.zeroPinned(e)
                    || KillStateTable.isErased(e)) {
                float v = SuperCalls.directGetHealth(e);
                if (!Float.isNaN(v)) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：直调失败回退正常读取 */
        }
        return e.getHealth();
    }

}