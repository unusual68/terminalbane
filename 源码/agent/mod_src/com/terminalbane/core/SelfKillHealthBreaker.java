package com.terminalbane.core;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * 【新增 · 2026-12-14】**自伤专用 · 纯 Java 改血破防器**（{@code terminalbane:death_tick_item} 的改血面）。
 *
 * <h3>为什么需要它</h3>
 * <p>背包死亡物品的持有者是**真玩家**，而我方所有深层改血手段（{@link CustomLifeProbe} /
 * {@link DerivedHealthField} / {@link DeepHealthCoverage} / {@link MaxHealthTactic} /
 * {@link HealthFieldProbe#probeSource}）都带「真玩家不碰」硬闸 —— 于是对手只要把血量搬离
 * 原版 {@code health} 字段，**死亡物品就只剩 {@code setHealth(0)} 一条路可走**，被任何一层
 * 覆写/回写/钉上限轻松扛住。本类就是把这些路径在**自伤窗口内**对持有者本人重新打开。
 *
 * <h3>纯 Java 纪律（用户红线）</h3>
 * <ul>
 *   <li>只用 {@code java.lang.reflect} + {@link VarHandle}（{@code privateLookupIn().unreflectVarHandle}）；</li>
 *   <li><b>不用</b> {@code sun.misc.Unsafe}（不调 {@link DarkWrite} / {@link UnsafeKit}）；</li>
 *   <li><b>不抢</b> Instrumentation、<b>不做</b>字节码改写 / retransform；</li>
 *   <li>每一路独立 try/catch + {@link SilentWatch} 留痕，失败只记账不改主流程。</li>
 * </ul>
 *
 * <h3>覆盖的"扛改血"手段</h3>
 * <ol>
 *   <li><b>字段层</b>：继承链上名字像血量的数值字段（含 {@code final}）直写 0；</li>
 *   <li><b>差分标定</b>：写 {@code v+δ} 看 {@code getHealth()} 是否跟随，标定出"血源字段"与增益，
 *       反解写 0（治 {@code getHealth()} 被覆写 / 派生字段）；</li>
 *   <li><b>同步数据层</b>：{@code SynchedEntityData.itemsById} 里每个 {@code DataItem} 的
 *       {@code value} 字段<b>反射直写</b>（绕开被覆写的 setter）+ 置 dirty；</li>
 *   <li><b>容器形态</b>：{@code AtomicInteger/AtomicLong/AtomicReference}、数值数组、
 *       {@code Map}/{@code Collection} 里的 Number 值写 0；</li>
 *   <li><b>自定义命源</b>：{@code float haveXxx()} + {@code damageXxx/giveXxx/setXxx(float)}；</li>
 *   <li><b>对象图</b>：Capability / 数据容器（深度 ≤3）里的健康数值字段写 0；</li>
 *   <li><b>属性上限</b>：{@code MAX_HEALTH} 的 {@code baseValue} 压到 1.0（治"钉在上限"）；</li>
 *   <li><b>吸收值</b>：名字含 absorption 的数值字段清零。</li>
 * </ol>
 *
 * <p><b>安全边界</b>：只在 {@link SelfKillPass#active} 为真（自伤窗口/持久会话）时生效，
 * 且只作用于**持有者本人**；窗口外零行为变化。服务端专用。
 */
public final class SelfKillHealthBreaker {

    public static final AtomicLong ROUNDS = new AtomicLong();
    public static final AtomicLong FIELD_WRITES = new AtomicLong();
    public static final AtomicLong SYNC_WRITES = new AtomicLong();
    public static final AtomicLong CONTAINER_WRITES = new AtomicLong();
    public static final AtomicLong CUSTOM_LIFE_WRITES = new AtomicLong();
    public static final AtomicLong GRAPH_WRITES = new AtomicLong();
    public static final AtomicLong ATTR_WRITES = new AtomicLong();
    public static final AtomicLong ABSORB_WRITES = new AtomicLong();
    public static final AtomicLong CALIBRATIONS = new AtomicLong();
    /** 6 个外部改血/破防工具的命中计数（getter 代理/斜率/破防/面板外血表/接管/同步钉）。 */
    public static final AtomicLong EXTERNAL_HELPERS = new AtomicLong();
    public static final AtomicLong FAILED = new AtomicLong();

    private static volatile String lastNote = "无";

    /** 继承链最多走多少层。 */
    private static final int MAX_CHAIN = 16;
    /** 单次慢路径最多探多少个字段。 */
    private static final int FIELD_BUDGET = 64;
    /** 对象图最大深度。 */
    private static final int MAX_DEPTH = 3;
    /** 对象图最多写多少项。 */
    private static final int MAX_GRAPH_WRITES = 32;
    /** 差分标定冷却（毫秒）——慢路径不每 tick 跑。 */
    private static final long CALIBRATE_COOLDOWN_MS = 500L;

    private static final String[] HEALTH_TOKENS = {
            "health", "hp", "life", "vital", "vitality", "hitpoint", "hitpoints", "blood"
    };
    private static final String[] SKIP_TOKENS = {
            "max", "regen", "time", "timer", "tick", "ticks", "cooldown", "scale", "speed",
            "damage", "resist", "resistance", "absorption", "armor", "food", "exp", "level",
            "id", "uuid", "age", "x", "y", "z", "yaw", "pitch", "dist", "distance"
    };

    /** 按类缓存的"名字像血量"的字段（含 epoch 校验）。 */
    private static final Map<Class<?>, Field[]> NAMED_CACHE = new ConcurrentHashMap<Class<?>, Field[]>();
    /** 差分标定出来的血源字段。 */
    private static final Map<Class<?>, Field[]> CALIBRATED = new ConcurrentHashMap<Class<?>, Field[]>();
    private static final Map<Class<?>, Long> CALIBRATE_AT = new ConcurrentHashMap<Class<?>, Long>();
    private static volatile long cacheEpoch = -1L;

    private SelfKillHealthBreaker() {
    }

    // ------------------------------------------------------------------ 入口

    /**
     * 把持有者"血量真值"的所有可能承载处清零。
     *
     * @return 本轮成功写入的项数（0 = 一处都没写进去）
     */
    public static int breakAll(LivingEntity holder) {
        if (holder == null || !SelfKillPass.active(holder)) {
            return 0;
        }
        try {
            if (holder.level() == null || holder.level().isClientSide()) {
                return 0;
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.level", t);
            return 0;
        }
        ROUNDS.incrementAndGet();
        int n = 0;
        TimeBudget.beginScope(4);
        try {
            n += byCalibratedFields(holder);
            n += byNamedFields(holder);
            n += bySyncSlots(holder);
            n += byCustomLife(holder);
            n += byContainers(holder);
            n += byGraph(holder);
            n += byAttributeCap(holder);
            n += byAbsorption(holder);
            n += applyExternalHelpers(holder);
            if (n == 0) {
                n += calibrate(holder);
            }
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("SelfKillHealthBreaker.breakAll", t);
        } finally {
            TimeBudget.endScope();
        }
        lastNote = n > 0 ? ("写入 " + n + " 项") : "一处都没写进去";
        if (n > 0) {
            GuardEvents.reportThrottled("selfKillBreaker:" + holder.getUUID(),
                    "§5[元设定权柄] §c自伤改血破防：已清 " + n + " 处血量承载（纯 Java）");
        }
        return n;
    }

    /** 自证行片段（体检页）。 */
    public static String line() {
        return "自伤改血=轮" + ROUNDS.get() + "/字段" + FIELD_WRITES.get()
                + "/同步" + SYNC_WRITES.get() + "/容器" + CONTAINER_WRITES.get()
                + "/命源" + CUSTOM_LIFE_WRITES.get()
                + "/图" + GRAPH_WRITES.get() + "/上限" + ATTR_WRITES.get()
                + "/吸收" + ABSORB_WRITES.get() + "/标定" + CALIBRATIONS.get()
                + "/外援" + EXTERNAL_HELPERS.get()
                + "/败" + FAILED.get() + "（最近：" + lastNote + "）";
    }

    /** 测试隔离用。 */
    public static void reset() {
        ROUNDS.set(0L);
        FIELD_WRITES.set(0L);
        SYNC_WRITES.set(0L);
        CONTAINER_WRITES.set(0L);
        CUSTOM_LIFE_WRITES.set(0L);
        GRAPH_WRITES.set(0L);
        ATTR_WRITES.set(0L);
        ABSORB_WRITES.set(0L);
        CALIBRATIONS.set(0L);
        EXTERNAL_HELPERS.set(0L);
        FAILED.set(0L);
        NAMED_CACHE.clear();
        CALIBRATED.clear();
        CALIBRATE_AT.clear();
        lastNote = "无";
    }

    // ------------------------------------------------------------------ 0. 外部改血/破防工具（6 个）

    /**
     * 【2026-12-14 新增】把全链里成熟、但带「真玩家不碰」闸的 6 个改血/破防工具接入死亡物品。
     * 这些工具的类内闸已加 {@link SelfKillPass#active} 放行，这里只负责调度与节流。
     *
     * <ol>
     *   <li>{@link GetterProxyLock}：把血量 getter 字段用动态代理包住恒返回 0（治 getter 覆写）；</li>
     *   <li>{@link SlopeLethalWrite}：写 v+δ 标定斜率，反解致死值（治线性缩放/派生血）；</li>
     *   <li>{@link CustomDefenseBreaker}：破无敌墙 / 自定义血 API / 数据类替换；</li>
     *   <li>{@link PanelHealthBreaker}：面板外静态血表清零；</li>
     *   <li>{@link HealthTakeover}：血量读写单一真值源接管（每 tick 写表 0）；</li>
     *   <li>{@link SyncHealthPin}：同步层钉 0 + 每 5 tick 复核。</li>
     * </ol>
     *
     * <p>节流：getter 代理 / 斜率 / 破防 / 面板外血表是重反射，按目标 800ms 一次；
     * 接管写表与同步钉是轻量调用，每次都做。首轮即跑，之后不拖慢服务端。
     */
    private static int applyExternalHelpers(LivingEntity holder) {
        int acted = 0;
        // 轻量两路：血量读写接管 + 同步层钉（每次都跑；类内已有档位/调用者闸）
        try {
            HealthTakeover.set(holder, 0.0F);
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.takeover", t);
        }
        try {
            SyncHealthPin.pinDead(holder, 0.0F);
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.syncPin", t);
        }
        // 重量四路：按目标 800ms 节流
        boolean heavy = Suppressor.rateLimit("selfKillHelper:" + holder.getUUID(), 800L);
        if (heavy) {
            try {
                acted += com.terminalbane.core.GetterProxyLock.apply(holder);
            } catch (Throwable t) {
                SilentWatch.count("SelfKillHealthBreaker.getterProxy", t);
            }
            try {
                acted += com.terminalbane.core.SlopeLethalWrite.apply(holder);
            } catch (Throwable t) {
                SilentWatch.count("SelfKillHealthBreaker.slope", t);
            }
            try {
                if (com.terminalbane.core.CustomDefenseBreaker.strike(holder)) acted++;
            } catch (Throwable t) {
                SilentWatch.count("SelfKillHealthBreaker.defBreak", t);
            }
            try {
                com.terminalbane.core.PanelHealthBreaker.zeroHealthOnly(holder);
                acted++;
            } catch (Throwable t) {
                SilentWatch.count("SelfKillHealthBreaker.omni", t);
            }
            if (acted > 0) {
                EXTERNAL_HELPERS.addAndGet(acted);
                GuardEvents.reportThrottled("selfKillHelper:" + holder.getUUID(),
                        "§5[元设定权柄] §c自伤改血破防：外部 6 工具命中 " + acted + " 项"
                                + "（getter代理/斜率/破防/面板外血表/接管/同步钉）");
            }
        }
        return acted;
    }

    // ------------------------------------------------------------------ 1. 字段层

    /** 已标定的血源字段：每 tick 直接写 0（快路径）。 */
    private static int byCalibratedFields(LivingEntity e) {
        Field[] fs = calibratedOf(e.getClass());
        if (fs == null || fs.length == 0) {
            return 0;
        }
        int n = 0;
        for (Field f : fs) {
            if (writeZero(f, e)) {
                n++;
            }
        }
        if (n > 0) {
            FIELD_WRITES.addAndGet(n);
        }
        return n;
    }

    /** 继承链上名字像血量的数值字段（含 final）直写 0。 */
    private static int byNamedFields(LivingEntity e) {
        Field[] fs = namedOf(e.getClass());
        int n = 0;
        for (Field f : fs) {
            if (writeZero(f, e)) {
                n++;
            }
        }
        if (n > 0) {
            FIELD_WRITES.addAndGet(n);
        }
        return n;
    }

    // ------------------------------------------------------------------ 2. 同步数据层

    /**
     * 同步数据层：只写<b>值与 {@code getHealth()} 对得上</b>的数值槽（纯 Java 反射直写 value + 置 dirty）。
     *
     * <p>不盲目清空所有数值槽 —— 那会把 {@code airSupply}/{@code hurtTime} 之类一起写歪，
     * 反而可能把死亡动画/计时器复位。判据与 {@code HealthFieldProbe.hardWriteByValueMatch} 同口径，
     * 但<b>不用 Unsafe</b>：走 {@code Field.set} 直写 {@code f_135391_/value}。
     */
    private static int bySyncSlots(LivingEntity e) {
        int n = 0;
        try {
            Object data = e.getEntityData();
            if (data == null) {
                return 0;
            }
            Map<?, ?> items = itemsOf(data);
            if (items == null || items.isEmpty()) {
                return 0;
            }
            float api;
            try {
                api = e.getHealth();
            } catch (Throwable t) {
                api = Float.NaN;
            }
            boolean apiFinite = Float.isFinite(api);
            Object best = null;
            float bestVal = Float.NEGATIVE_INFINITY;
            for (Object item : items.values()) {
                if (item == null) {
                    continue;
                }
                Object cur = SyncSlots.value(item);
                if (!(cur instanceof Number num)) {
                    continue;   // String / 引用槽交给加密槽那一路，写歪会种 CCE
                }
                float v = num.floatValue();
                if (apiFinite) {
                    if (Math.abs(v - api) <= 0.001F) {
                        Object zero = NumZero.zeroLike(cur);
                        if (zero != null && writeDataItemRaw(item, zero)) {
                            n++;
                        }
                    }
                } else if (Float.isFinite(v) && v > 0.0F && v <= 4096.0F && v > bestVal) {
                    // getHealth() 被覆写成 Infinity/NaN ⇒ 取"值域像血量"的最大项
                    best = item;
                    bestVal = v;
                }
            }
            if (!apiFinite && best != null) {
                Object cur = SyncSlots.value(best);
                Object zero = cur instanceof Number ? NumZero.zeroLike(cur) : null;
                if (zero != null && writeDataItemRaw(best, zero)) {
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.sync", t);
        }
        if (n > 0) {
            SYNC_WRITES.addAndGet(n);
        }
        return n;
    }

    /** 直写 DataItem 的 value 字段（不走 setter），并把 dirty 置真。 */
    private static boolean writeDataItemRaw(Object item, Object value) {
        boolean ok = false;
        try {
            for (String name : new String[]{"f_135391_", "value"}) {
                Field f = fieldByName(item.getClass(), name);
                if (f == null) {
                    continue;
                }
                f.setAccessible(true);
                f.set(item, value);
                ok = true;
                break;
            }
            if (ok) {
                for (String name : new String[]{"f_135392_", "dirty"}) {
                    Field d = fieldByName(item.getClass(), name);
                    if (d != null && (d.getType() == boolean.class || d.getType() == Boolean.class)) {
                        d.setAccessible(true);
                        d.set(item, Boolean.TRUE);
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.dataItem", t);
        }
        return ok;
    }

    // ------------------------------------------------------------------ 4. 自定义命源

    /** {@code float haveXxx()} + {@code damageXxx/giveXxx/setXxx(float)}：对持有者放行。 */
    private static int byCustomLife(LivingEntity e) {
        int n = 0;
        try {
            Class<?> c = e.getClass();
            List<Method> haves = new ArrayList<Method>();
            List<Method> writers = new ArrayList<Method>();
            Class<?> q = c;
            int guard = 0;
            while (q != null && guard++ < MAX_CHAIN) {
                for (Method m : q.getDeclaredMethods()) {
                    try {
                        if (m.getParameterCount() == 0 && m.getReturnType() == float.class
                                && m.getName().length() > 4 && m.getName().startsWith("have")) {
                            m.setAccessible(true);
                            haves.add(m);
                        } else if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == float.class
                                && m.getReturnType() == void.class) {
                            String nm = m.getName().toLowerCase(Locale.ROOT);
                            if (nm.startsWith("damage") || nm.startsWith("give") || nm.startsWith("set")) {
                                m.setAccessible(true);
                                writers.add(m);
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 允许：单个方法拿不到句柄不影响其它方法 */
                    }
                }
                q = q.getSuperclass();
            }
            for (Method have : haves) {
                Object v;
                try {
                    v = have.invoke(e);
                } catch (Throwable t) {
                    continue;
                }
                if (!(v instanceof Number num)) {
                    continue;
                }
                float cur = num.floatValue();
                if (!Float.isFinite(cur) || cur <= 0.0F) {
                    continue;
                }
                String token = have.getName().substring(4).toLowerCase(Locale.ROOT);
                boolean wrote = false;
                for (Method w : writers) {
                    String wn = w.getName().toLowerCase(Locale.ROOT);
                    if (!wn.endsWith(token)) {
                        continue;
                    }
                    try {
                        if (wn.startsWith("damage")) {
                            w.invoke(e, Float.valueOf(cur));
                        } else {
                            w.invoke(e, Float.valueOf(0.0F));
                        }
                        wrote = true;
                    } catch (Throwable t) {
                        SilentWatch.count("SelfKillHealthBreaker.customLife", t);
                    }
                }
                if (wrote) {
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.customLifeScan", t);
        }
        if (n > 0) {
            CUSTOM_LIFE_WRITES.addAndGet(n);
        }
        return n;
    }

    // ------------------------------------------------------------------ 5. 容器形态

    /** 原子类、数值数组、Map、Collection 形态的血：名字像血量的容器字段整体清零。 */
    private static int byContainers(LivingEntity e) {
        int n = 0;
        try {
            Class<?> q = e.getClass();
            int guard = 0;
            while (q != null && guard++ < MAX_CHAIN) {
                Field[] fs;
                try {
                    fs = q.getDeclaredFields();
                } catch (Throwable t) {
                    fs = new Field[0];
                }
                for (Field f : fs) {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()
                            || !isHealthName(f.getName())) {
                        continue;
                    }
                    if (writeContainerZero(f, e)) {
                        n++;
                    }
                }
                q = q.getSuperclass();
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.containers", t);
        }
        if (n > 0) {
            CONTAINER_WRITES.addAndGet(n);
        }
        return n;
    }

    // ------------------------------------------------------------------ 6. 对象图

    /** Capability / 数据容器（深度 ≤3）里的健康数值字段写 0。 */
    private static int byGraph(LivingEntity e) {
        int[] writes = {0};
        try {
            Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            Class<?> q = e.getClass();
            int guard = 0;
            while (q != null && guard++ < MAX_CHAIN && writes[0] < MAX_GRAPH_WRITES) {
                Field[] fs;
                try {
                    fs = q.getDeclaredFields();
                } catch (Throwable t) {
                    fs = new Field[0];
                }
                for (Field f : fs) {
                    if (writes[0] >= MAX_GRAPH_WRITES) {
                        break;
                    }
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                        continue;
                    }
                    String hint = (f.getName() + " " + f.getType().getName()).toLowerCase(Locale.ROOT);
                    if (!hint.contains("capabil") && !hint.contains("health") && !hint.contains("data")
                            && !hint.contains("state") && !hint.contains("vital")) {
                        continue;
                    }
                    Object root;
                    try {
                        f.setAccessible(true);
                        root = f.get(e);
                    } catch (Throwable t) {
                        continue;
                    }
                    scanGraph(root, 0, visited, writes);
                }
                q = q.getSuperclass();
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.graph", t);
        }
        if (writes[0] > 0) {
            GRAPH_WRITES.addAndGet(writes[0]);
        }
        return writes[0];
    }

    private static void scanGraph(Object node, int depth, Set<Object> visited, int[] writes) {
        if (node == null || depth > MAX_DEPTH || writes[0] >= MAX_GRAPH_WRITES || visited.contains(node)) {
            return;
        }
        String cn = node.getClass().getName();
        if (cn.startsWith("net.minecraft.") || cn.startsWith("java.") || cn.startsWith("com.terminalbane.")) {
            return;
        }
        visited.add(node);
        try {
            if (node instanceof Map<?, ?> map) {
                for (Object v : map.values()) {
                    scanGraph(v, depth + 1, visited, writes);
                }
                return;
            }
            if (node instanceof Iterable<?> it) {
                for (Object v : it) {
                    scanGraph(v, depth + 1, visited, writes);
                }
                return;
            }
            if (node.getClass().isArray() && !node.getClass().getComponentType().isPrimitive()) {
                for (Object v : (Object[]) node) {
                    scanGraph(v, depth + 1, visited, writes);
                }
                return;
            }
        } catch (Throwable ignored) {
            /* 允许：容器展开失败就按普通对象处理 */
        }
        Class<?> c = node.getClass();
        int guard = 0;
        while (c != null && c != Object.class && guard++ < MAX_CHAIN && writes[0] < MAX_GRAPH_WRITES) {
            Field[] fs;
            try {
                fs = c.getDeclaredFields();
            } catch (Throwable t) {
                fs = new Field[0];
            }
            for (Field f : fs) {
                if (writes[0] >= MAX_GRAPH_WRITES) {
                    break;
                }
                if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    if (numeric(f.getType()) && isHealthName(f.getName())) {
                        if (writeZero(f, node)) {
                            writes[0]++;
                        }
                    } else if (!numeric(f.getType())) {
                        String hint = (f.getName() + " " + f.getType().getName()).toLowerCase(Locale.ROOT);
                        if (hint.contains("capabil") || hint.contains("health") || hint.contains("data")
                                || hint.contains("state") || hint.contains("map") || hint.contains("list")) {
                            scanGraph(f.get(node), depth + 1, visited, writes);
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个字段失败不影响其余 */
                }
            }
            c = c.getSuperclass();
        }
    }

    // ------------------------------------------------------------------ 7. 属性上限 / 吸收

    /** {@code MAX_HEALTH} 的 base 压到 1.0（治"把血钉在上限"）。纯反射写 baseValue。 */
    private static int byAttributeCap(LivingEntity e) {
        try {
            AttributeInstance attr = e.getAttribute(Attributes.MAX_HEALTH);
            if (attr == null) {
                return 0;
            }
            for (String name : new String[]{"baseValue", "f_22327_"}) {
                Field f = fieldByName(attr.getClass(), name);
                if (f != null && f.getType() == double.class) {
                    f.setAccessible(true);
                    f.setDouble(attr, 1.0D);
                    ATTR_WRITES.incrementAndGet();
                    return 1;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.attr", t);
        }
        return 0;
    }

    /** 吸收值清零：继承链上名字含 absorption 的数值字段写 0。 */
    private static int byAbsorption(LivingEntity e) {
        int n = 0;
        try {
            Class<?> q = e.getClass();
            int guard = 0;
            while (q != null && guard++ < MAX_CHAIN) {
                Field[] fs;
                try {
                    fs = q.getDeclaredFields();
                } catch (Throwable t) {
                    fs = new Field[0];
                }
                for (Field f : fs) {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic() || !numeric(f.getType())) {
                        continue;
                    }
                    if (!f.getName().toLowerCase(Locale.ROOT).contains("absorption")) {
                        continue;
                    }
                    if (writeZero(f, e)) {
                        n++;
                    }
                }
                q = q.getSuperclass();
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.absorption", t);
        }
        if (n > 0) {
            ABSORB_WRITES.addAndGet(n);
        }
        return n;
    }

    // ------------------------------------------------------------------ 8. 差分标定（慢路径）

    /**
     * 差分标定：逐个数值字段写 {@code v+δ}，看 {@code getHealth()} 是否跟随；
     * 跟随就说明它是血源字段，缓存下来，之后每 tick 走 {@link #byCalibratedFields} 快路径。
     */
    private static int calibrate(LivingEntity e) {
        Class<?> c = e.getClass();
        long now = TrustedClock.monoMillis();
        Long last = CALIBRATE_AT.get(c);
        if (last != null && now - last.longValue() < CALIBRATE_COOLDOWN_MS) {
            return 0;
        }
        CALIBRATE_AT.put(c, Long.valueOf(now));
        CALIBRATIONS.incrementAndGet();

        float h0;
        try {
            h0 = e.getHealth();
        } catch (Throwable t) {
            return 0;
        }
        if (!Float.isFinite(h0)) {
            return 0;
        }
        List<Field> hits = new ArrayList<Field>();
        int budget = FIELD_BUDGET;
        Class<?> q = c;
        int guard = 0;
        while (q != null && guard++ < MAX_CHAIN && budget > 0 && hits.isEmpty()) {
            Field[] fs;
            try {
                fs = q.getDeclaredFields();
            } catch (Throwable t) {
                fs = new Field[0];
            }
            for (Field f : fs) {
                if (budget <= 0 || hits.size() >= 4) {
                    break;
                }
                if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic() || !numeric(f.getType())) {
                    continue;
                }
                if (skipCalibrateName(f.getName())) {
                    continue;
                }
                budget--;
                try {
                    f.setAccessible(true);
                } catch (Throwable t) {
                    continue;
                }
                Object orig;
                try {
                    orig = f.get(e);
                } catch (Throwable t) {
                    continue;
                }
                if (!(orig instanceof Number num)) {
                    continue;
                }
                float v0 = num.floatValue();
                if (!Float.isFinite(v0)) {
                    continue;
                }
                float delta = step(f.getType());
                if (delta == 0.0F) {
                    continue;
                }
                boolean followed = false;
                try {
                    if (!writeNumeric(f, e, v0 + delta)) {
                        continue;
                    }
                    float h1 = e.getHealth();
                    followed = Float.isFinite(h1) && Math.abs(h1 - h0) > 0.001F;
                } catch (Throwable t) {
                    followed = false;
                }
                // 无论命中与否都先回填原值（标定是观测写，不是零写入）
                try {
                    f.set(e, orig);
                } catch (Throwable ignored) {
                    /* 允许：回填失败只影响本次标定 */
                }
                if (followed) {
                    hits.add(f);
                }
            }
            q = q.getSuperclass();
        }
        if (hits.isEmpty()) {
            return 0;
        }
        CALIBRATED.put(c, hits.toArray(new Field[0]));
        int n = 0;
        for (Field f : hits) {
            if (writeZero(f, e)) {
                n++;
            }
        }
        if (n > 0) {
            FIELD_WRITES.addAndGet(n);
        }
        return n;
    }

    // ------------------------------------------------------------------ 工具

    private static Field[] calibratedOf(Class<?> c) {
        long ep = SwapEpoch.get();
        if (ep != cacheEpoch) {
            NAMED_CACHE.clear();
            CALIBRATED.clear();
            cacheEpoch = ep;
        }
        return CALIBRATED.get(c);
    }

    private static Field[] namedOf(Class<?> c) {
        long ep = SwapEpoch.get();
        if (ep != cacheEpoch) {
            NAMED_CACHE.clear();
            CALIBRATED.clear();
            cacheEpoch = ep;
        }
        Field[] cached = NAMED_CACHE.get(c);
        if (cached != null) {
            return cached;
        }
        List<Field> out = new ArrayList<Field>();
        Class<?> q = c;
        int guard = 0;
        while (q != null && guard++ < MAX_CHAIN) {
            Field[] fs;
            try {
                fs = q.getDeclaredFields();
            } catch (Throwable t) {
                fs = new Field[0];
            }
            for (Field f : fs) {
                if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                    continue;
                }
                if (!numeric(f.getType()) && !container(f.getType())) {
                    continue;
                }
                if (!isHealthName(f.getName())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    out.add(f);
                } catch (Throwable ignored) {
                    /* 允许：拿不到句柄就跳过 */
                }
            }
            q = q.getSuperclass();
        }
        Field[] arr = out.toArray(new Field[0]);
        NAMED_CACHE.put(c, arr);
        return arr;
    }

    /** 名字像"当前血量"（按 token 切词判定，排除 max/regen/time 等）。 */
    private static boolean isHealthName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        List<String> tokens = tokenize(name);
        boolean health = false;
        for (String t : tokens) {
            for (String s : SKIP_TOKENS) {
                if (t.equals(s)) {
                    return false;
                }
            }
            for (String h : HEALTH_TOKENS) {
                if (t.equals(h)) {
                    health = true;
                }
            }
        }
        return health;
    }

    private static boolean skipCalibrateName(String name) {
        if (name == null) {
            return true;
        }
        for (String t : tokenize(name)) {
            for (String s : SKIP_TOKENS) {
                if (t.equals(s)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 驼峰 + 下划线切词（{@code maxHealth} → [max, health]）。 */
    private static List<String> tokenize(String name) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        char[] cs = name.toCharArray();
        for (int i = 0; i < cs.length; i++) {
            char ch = cs[i];
            if (ch == '_' || ch == '$' || !Character.isLetterOrDigit(ch)) {
                if (cur.length() > 0) {
                    out.add(cur.toString().toLowerCase(Locale.ROOT));
                    cur.setLength(0);
                }
                continue;
            }
            if (Character.isUpperCase(ch) && cur.length() > 0
                    && !Character.isUpperCase(cs[i - 1])) {
                out.add(cur.toString().toLowerCase(Locale.ROOT));
                cur.setLength(0);
            }
            cur.append(ch);
        }
        if (cur.length() > 0) {
            out.add(cur.toString().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static boolean numeric(Class<?> t) {
        return t == float.class || t == double.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || t == Float.class || t == Double.class || t == Integer.class || t == Long.class;
    }

    private static boolean container(Class<?> t) {
        return t == java.util.concurrent.atomic.AtomicInteger.class
                || t == java.util.concurrent.atomic.AtomicLong.class
                || t == java.util.concurrent.atomic.AtomicReference.class
                || t.isArray()
                || Map.class.isAssignableFrom(t)
                || Collection.class.isAssignableFrom(t);
    }

    private static float step(Class<?> t) {
        if (t == float.class || t == Float.class || t == double.class || t == Double.class) {
            return 0.5F;
        }
        if (t == long.class || t == Long.class) {
            return 1.0F;
        }
        if (t == int.class || t == Integer.class || t == short.class || t == byte.class) {
            return 1.0F;
        }
        return 0.0F;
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
                } else if (t == short.class) {
                    f.setShort(target, (short) v);
                } else if (t == byte.class) {
                    f.setByte(target, (byte) v);
                } else if (t == Float.class) {
                    f.set(target, Float.valueOf(v));
                } else if (t == Double.class) {
                    f.set(target, Double.valueOf((double) v));
                } else if (t == Integer.class) {
                    f.set(target, Integer.valueOf((int) v));
                } else if (t == Long.class) {
                    f.set(target, Long.valueOf((long) v));
                } else {
                    return false;
                }
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.writeNumeric", t);
            return false;
        }
    }

    private static boolean writeZero(Field f, Object target) {
        if (numeric(f.getType())) {
            return writeNumeric(f, target, 0.0F);
        }
        if (container(f.getType())) {
            return writeContainerZero(f, target);
        }
        return false;
    }

    /** 容器形态清零：原子类 / 数值数组 / Map / Collection。键不动，只改值。 */
    private static boolean writeContainerZero(Field f, Object holder) {
        try {
            Class<?> t = f.getType();
            f.setAccessible(true);
            Object v = f.get(holder);
            if (v == null) {
                return false;
            }
            if (v instanceof java.util.concurrent.atomic.AtomicInteger ai) {
                ai.set(0);
                return true;
            }
            if (v instanceof java.util.concurrent.atomic.AtomicLong al) {
                al.set(0L);
                return true;
            }
            if (v instanceof java.util.concurrent.atomic.AtomicReference<?> ar) {
                Object cur = ar.get();
                Object z = cur instanceof Number ? NumZero.zeroLike(cur) : null;
                if (z == null) {
                    return false;
                }
                @SuppressWarnings("unchecked")
                java.util.concurrent.atomic.AtomicReference<Object> raw =
                        (java.util.concurrent.atomic.AtomicReference<Object>) ar;
                raw.set(z);
                return true;
            }
            if (t.isArray()) {
                Class<?> ct = t.getComponentType();
                if (ct == float.class) {
                    float[] arr = (float[]) v;
                    java.util.Arrays.fill(arr, 0.0F);
                    return true;
                }
                if (ct == double.class) {
                    double[] arr = (double[]) v;
                    java.util.Arrays.fill(arr, 0.0D);
                    return true;
                }
                if (ct == int.class) {
                    int[] arr = (int[]) v;
                    java.util.Arrays.fill(arr, 0);
                    return true;
                }
                if (ct == long.class) {
                    long[] arr = (long[]) v;
                    java.util.Arrays.fill(arr, 0L);
                    return true;
                }
                if (!ct.isPrimitive() && v instanceof Object[] arr) {
                    int n = 0;
                    for (int i = 0; i < arr.length; i++) {
                        Object z = arr[i] instanceof Number ? NumZero.zeroLike(arr[i]) : null;
                        if (z != null) {
                            arr[i] = z;
                            n++;
                        }
                    }
                    return n > 0;
                }
                return false;
            }
            if (v instanceof Map<?, ?> map) {
                int n = 0;
                for (Map.Entry<?, ?> en : map.entrySet()) {
                    Object val = en.getValue();
                    if (!(val instanceof Number)) {
                        continue;
                    }
                    Object z = NumZero.zeroLike(val);
                    if (z == null) {
                        continue;
                    }
                    try {
                        @SuppressWarnings("unchecked")
                        Map<Object, Object> raw = (Map<Object, Object>) map;
                        raw.put(en.getKey(), z);
                        n++;
                    } catch (Throwable ignored) {
                        /* 允许：不可变 Map 写不进去就跳过 */
                    }
                }
                return n > 0;
            }
            if (v instanceof Collection<?> col) {
                int n = 0;
                for (Object val : col) {
                    if (!(val instanceof Number)) {
                        continue;
                    }
                    Object z = NumZero.zeroLike(val);
                    if (z == null) {
                        continue;
                    }
                    try {
                        @SuppressWarnings("unchecked")
                        Collection<Object> raw = (Collection<Object>) col;
                        raw.remove(val);
                        raw.add(z);
                        n++;
                    } catch (Throwable ignored) {
                        /* 允许：不可变集合跳过 */
                    }
                }
                return n > 0;
            }
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.container", t);
        }
        return false;
    }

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
        } catch (Throwable t) {
            SilentWatch.count("SelfKillHealthBreaker.itemsOf", t);
            return null;
        }
    }

    private static Field fieldByName(Class<?> c, String... names) {
        Class<?> q = c;
        int guard = 0;
        while (q != null && guard++ < MAX_CHAIN) {
            for (String n : names) {
                try {
                    return q.getDeclaredField(n);
                } catch (Throwable ignored) {
                    /* 继续找 */
                }
            }
            q = q.getSuperclass();
        }
        return null;
    }
}
