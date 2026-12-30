package com.terminalbane.core;

import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR88a · 底层手段 A6】**多路对账**：同一次心跳，用三条互不相同的路径读同一个语义（血量），
 * 不一致就记账。**对账本身只读**；但 {@code readTrap=true} 时 A5 读陷阱会在“字段背离”后
 * 短暂写试探值并回填——那不是零写入，必须把 {@link BaneConfig#readTrap} 当写开关对待。
 *
 * <p><b>为什么要它</b>（这是"类似 getter 插桩"的手段里<b>唯一不需要改写字节码</b>的那一类）：
 * 对手接管读路径的手法已经见过三种 —— ① getter 被 mixin 接管（healthtestentity 的 Tier1~4）；
 * ② getter 被字节码封印/改写成读别的源；③ 同步层被写 0 而字段仍 > 0。
 * 这三种的共同后果是：<b>同一个"血量"在不同读法下会给出不同的数</b>。
 * 所以不需要插桩，只要"同时从几条路读一遍再比"就能看见。
 *
 * <p><b>三条路</b>：
 * <ol>
 *   <li><b>API 面</b>：{@code living.getHealth()}（会经过对手的 mixin / 覆写）；</li>
 *   <li><b>字段面</b>：反射直读继承链上所有可探测字段（{@link HealthFieldProbe#fieldsOf}，句柄缓存）；
 *       逐个与 API 值比对 ⇒ 顺手就能**零成本定位"getter 到底在读哪个字段"**（不需要写试探值）；</li>
 *   <li><b>同步面</b>：{@code SynchedEntityData} 里"值等于 API 读数"的那个数据项
 *       （{@link HealthFieldProbe#dataItems}）。</li>
 * </ol>
 *
 * <p><b>判定（对账路径只记账）</b>：
 * <ul>
 *   <li>{@code 字段背离}：API &gt; 0 但**没有任何字段**等于 API ⇒ getter 读的不是本类任何字段
 *       （真值在别处 / getter 被接管）；</li>
 *   <li>{@code 同步背离}：同步层有值但 ≈0，而 API &gt; 0 ⇒ 客户端看到的血与逻辑血不是同一个源；</li>
 *   <li>{@code 真值源}：命中的字段名列进自证行 —— 这就是"真值字段定位"的只读版。</li>
 * </ul>
 *
 * <p><b>纪律</b>：① 对账路径只读；A5 读陷阱是“写后回填”的观测写，受 {@code readTrap} 独立开关；② 只对<b>登记过的目标</b>生效（{@link #track}），
 * 没有登记就零开销；③ 全部 try/catch，失败只记 {@link SilentWatch}；④ 开关 {@code fieldReconcile}，
 * 关掉连登记表都不清（下次打开继续用）；⑤ 服务端专属（客户端不跑，避免残影误报）。
 */
public final class FieldReconcile {

    private static final Logger LOG = LogUtils.getLogger();

    /** 一次对账的轮数（每轮 = 一个目标）。 */
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 成功登记的目标数（同一 UUID 重复登记不重复计数）。 */
    public static final AtomicLong TRACKED = new AtomicLong();
    /** API 与"所有字段"都不相等 ⇒ getter 不读本类字段的次数。 */
    public static final AtomicLong FIELD_DIVERGE = new AtomicLong();
    /** API > 0 而同步层 ≈ 0 ⇒ 两个真值源背离的次数。 */
    public static final AtomicLong SYNC_DIVERGE = new AtomicLong();
    /** 成功定位到"getter 读的那个字段"的次数（真值源命中）。 */
    public static final AtomicLong FIELD_FOUND = new AtomicLong();
    /** 【CR88c · A6】吸收背离 / 吸收真值源命中次数。 */
    public static final AtomicLong ABSORPTION_DIVERGE = new AtomicLong();
    public static final AtomicLong ABSORPTION_FOUND = new AtomicLong();
    /** 【CR88c · A6】有自定义生命（haveXxx）的目标数。 */
    public static final AtomicLong CUSTOM_LIFE = new AtomicLong();

    /** 登记表：UUID → 目标（弱引用不必要：目标实体已被处决链持有，且表有上限）。 */
    private static final com.terminalbane.core.CanonicalMap<LivingEntity> TARGETS = new com.terminalbane.core.CanonicalMap<LivingEntity>();
    /** 上限（防表无限增长；处决链每局可能登记很多目标）。 */
    private static final int MAX_TARGETS = 8;
    /** 对账周期（tick）。 */
    private static final int PERIOD_TICKS = 20;
    /** 读数容差。 */
    private static final float EPS = 0.01F;
    /** 上一次各目标的 API 读数（当前只保留/清理，尚未用于时间维度判定；见 docs/58 评审）。 */
    private static final com.terminalbane.core.CanonicalMap<Float> LAST_API = new com.terminalbane.core.CanonicalMap<Float>();
    /** 已报过的"目标|种类"（同一目标同一种背离只报一次，防刷屏）。 */
    private static final java.util.Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    /** 【CR88c】已做过 A5 健康试探的目标（每目标只探一次；防止每秒重复写字段）。 */
    private static final java.util.Set<UUID> PROBED = ConcurrentHashMap.newKeySet();
    /** 【CR88e】已做过 A5 吸收试探的目标。 */
    private static final java.util.Set<UUID> ABSORPTION_PROBED = ConcurrentHashMap.newKeySet();

    private static long tickCounter;

    private FieldReconcile() {
    }

    // ------------------------------------------------------------------ 登记 / 驱动

    /** 登记一个要盯的目标（由处决链调用；同一目标重复登记只算一次）。 */
    public static void track(LivingEntity e) {
        EntryProbe.enter("FieldReconcile.track");
        if (e == null || !BaneConfig.fieldReconcile || BaneCore.isRealPlayer(e)) {
            return; // 真人玩家绝不进对账/读陷阱（防止 A5 试探写玩家血量）
        }
        try {
            if (TARGETS.size() >= MAX_TARGETS && !TARGETS.containsKey(e.getUUID())) {
                return; // 满了就不再收（宁可不查，也不把表撑大）
            }
            if (TARGETS.put(e.getUUID(), e) == null) {
                TRACKED.incrementAndGet(); // 只统计真正新登记的目标
            }
        } catch (Throwable t) {
            SilentWatch.count("FieldReconcile#track", t);
        }
    }

    /** 服务端每 tick 调用（内部自行节流到 1 秒）。 */
    public static void tickServer(MinecraftServer server) {
        if (server == null || !BaneConfig.fieldReconcile) {
            return;
        }
        if (++tickCounter % PERIOD_TICKS != 0L) {
            return;
        }
        if (TARGETS.isEmpty()) {
            return;
        }
        try {
            Iterator<Map.Entry<UUID, LivingEntity>> it = TARGETS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, LivingEntity> en = it.next();
                LivingEntity e = en.getValue();
                if (e == null || e.isRemoved() || !e.isAlive()) {
                    it.remove();
                    LAST_API.remove(en.getKey());
                    PROBED.remove(en.getKey());
                    ABSORPTION_PROBED.remove(en.getKey());
                    forgetReport(en.getKey());
                    continue;
                }
                try {
                    reconcile(en.getKey(), e);
                } catch (Throwable t) {
                    SilentWatch.count("FieldReconcile#reconcile", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("FieldReconcile#tickServer", t);
        }
    }

    // ------------------------------------------------------------------ 一次对账

    private static void reconcile(UUID id, LivingEntity e) {
        ROUNDS.incrementAndGet();
        float api;
        try {
            api = e.getHealth();
        } catch (Throwable t) {
            return;
        }
        if (Float.isNaN(api) || Float.isInfinite(api)) {
            return;
        }
        LAST_API.put(id, api);

        // ---- 路径 2：字段面（只读；顺便定位"getter 读的是哪个字段"）----
        String found = null;
        String weak = null; // 名字不像血量的"同值字段"（避免 history 类字段抢答）
        boolean anyFieldDecoded = false;
        List<String> seen = new ArrayList<String>(4);
        for (Class<?> c = e.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fs = HealthFieldProbe.fieldsOf(c);
            if (fs == null) {
                continue;
            }
            for (Field f : fs) {
                anyFieldDecoded = true;
                try {
                    float v = asFloat(f.get(e));
                    if (Float.isNaN(v)) {
                        continue;
                    }
                    if (seen.size() < 4) {
                        seen.add(c.getSimpleName() + "." + f.getName() + "=" + v);
                    }
                    if (Math.abs(v - api) <= EPS) {
                        String name = c.getSimpleName() + "." + f.getName();
                        if (looksLikeHealth(f.getName()) && found == null) {
                            found = name; // 强证据：名字就是血量
                        } else if (weak == null) {
                            weak = name;  // 弱证据：值刚好一样
                        }
                    }
                } catch (Throwable ignored) {
                    // 单字段读失败不影响其它字段
                }
            }
        }
        if (found == null) {
            found = weak;
        }
        boolean fieldDiverged = false;
        if (found != null) {
            FIELD_FOUND.incrementAndGet();
        } else if (anyFieldDecoded && api > EPS) {
            // API 说"还活着且有余血"，但本类每个可探测字段都不是这个数 ⇒ getter 不读这些字段
            fieldDiverged = true;
            FIELD_DIVERGE.incrementAndGet();
            reportOnce(id, "字段背离",
                    "[CR88a 对账·字段背离] " + e.getClass().getName() + " #" + shortId(id)
                            + " getHealth=" + api + " 但无字段等于它（采样：" + String.join(",", seen) + "）");
        }

        // ---- 路径 3：同步面（只读）----
        try {
            Float sync = syncValue(e, api);
            if (sync != null && api > EPS && sync <= EPS) {
                SYNC_DIVERGE.incrementAndGet();
                reportOnce(id, "同步背离",
                        "[CR88a 对账·同步背离] " + e.getClass().getName() + " #" + shortId(id)
                                + " getHealth=" + api + " 但同步层=" + sync);
            }
        } catch (Throwable t) {
            SilentWatch.count("FieldReconcile#sync", t);
        }

        // ---- 【CR88b · A5】读陷阱：只在 A6 发现"字段背离"时，用试探值定位真正的真值源 ----
        //  H13（字段访问/修改事件）在无原生 JVMTI 时做不到；A5 用"写试探值 → 读 getter 是否跟随"
        //  把"事件"换成"主动探测"，且每个字段写后立刻回填 ⇒ 语义等价、净副作用为零。
        if (fieldDiverged && BaneConfig.readTrap && PROBED.add(id)) {
            // 每目标只探一次：probeSource 会短暂写字段，重复每秒试探既没必要也可能扰动目标。
            try {
                List<String> src = HealthFieldProbe.probeSource(e);
                if (!src.isEmpty()) {
                    reportOnce(id, "读陷阱",
                            "[CR88b 读陷阱·真值源] " + e.getClass().getName() + " #" + shortId(id)
                                    + " getHealth=" + api + " ← " + String.join(",", src));
                } else {
                    reportOnce(id, "读陷阱未定位",
                            "[CR88b 读陷阱·未定位] " + e.getClass().getName() + " #" + shortId(id)
                                    + " getHealth=" + api + " 试探完所有数字字段/同步槽仍无跟随");
                }
            } catch (Throwable t) {
                SilentWatch.count("FieldReconcile#readTrap", t);
            }
        }

        // ---- 【CR88c · A6】吸收/自定义生命两条语义：只读对账，不写 ----
        reconcileAbsorption(id, e);
        reconcileCustomLife(id, e);

        // ---- 真值源：首次命中时点一次名（这是"只读版的行为指纹"）----
        if (found != null) {
            reportOnce(id, "真值源", "[CR88a 对账·真值源] " + e.getClass().getName()
                    + " #" + shortId(id) + " getHealth=" + api + " ← " + found);
        }
    }

    /** 【CR88c · A6】吸收对账：getAbsorptionAmount vs 名字像 absorption 的字段。只读。 */
    private static void reconcileAbsorption(UUID id, LivingEntity e) {
        float api;
        try {
            api = e.getAbsorptionAmount();
        } catch (Throwable t) {
            return;
        }
        if (Float.isNaN(api) || Float.isInfinite(api) || api <= EPS) {
            return;
        }
        String found = null;
        for (Class<?> c = e.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : HealthFieldProbe.fieldsOf(c)) {
                if (!looksLikeAbsorption(f.getName())) {
                    continue;
                }
                try {
                    float v = asFloat(f.get(e));
                    if (Math.abs(v - api) <= EPS) {
                        found = c.getSimpleName() + "." + f.getName();
                        break;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单字段读失败不影响其它字段 */
                }
            }
            if (found != null) {
                break;
            }
        }
        if (found != null) {
            ABSORPTION_FOUND.incrementAndGet();
            reportOnce(id, "吸收真值源", "[CR88c 对账·吸收真值源] " + e.getClass().getName()
                    + " #" + shortId(id) + " getAbsorption=" + api + " ← " + found);
        } else {
            ABSORPTION_DIVERGE.incrementAndGet();
            reportOnce(id, "吸收背离", "[CR88c 对账·吸收背离] " + e.getClass().getName()
                    + " #" + shortId(id) + " getAbsorption=" + api + " 但无 absorption 字段等于它");
            // 【CR88e · A5 参数化】吸收背离时也做一次读陷阱（每目标一次）
            if (BaneConfig.readTrap && ABSORPTION_PROBED.add(id)) {
                try {
                    List<String> src = HealthFieldProbe.probeAbsorptionSource(e);
                    if (!src.isEmpty()) {
                        reportOnce(id, "吸收读陷阱", "[CR88e 读陷阱·吸收真值源] " + e.getClass().getName()
                                + " #" + shortId(id) + " getAbsorption=" + api + " ← " + String.join(",", src));
                    } else {
                        reportOnce(id, "吸收读陷阱未定位", "[CR88e 读陷阱·吸收未定位] " + e.getClass().getName()
                                + " #" + shortId(id) + " getAbsorption=" + api + " 试探完 absorption 字段仍无跟随");
                    }
                } catch (Throwable t) {
                    SilentWatch.count("FieldReconcile#absorptionTrap", t);
                }
            }
        }
    }

    /** 【CR88c · A6】自定义生命对账：haveXxx() vs getHealth()。只读，只记录一次。 */
    private static void reconcileCustomLife(UUID id, LivingEntity e) {
        if (!CustomLifeProbe.hasCustomLife(e)) {
            return;
        }
        float have = CustomLifeProbe.readCustomLife(e);
        if (Float.isNaN(have) || Float.isInfinite(have)) {
            return;
        }
        CUSTOM_LIFE.incrementAndGet();
        float api;
        try {
            api = e.getHealth();
        } catch (Throwable t) {
            api = Float.NaN;
        }
        reportOnce(id, "自定义生命", "[CR88c 对账·自定义生命] " + e.getClass().getName()
                + " #" + shortId(id) + " haveXxx=" + have + " / getHealth=" + api
                + "（自定义生命是独立真值源，getHealth 不代表它）");
    }

    /** 字段名像不像"伤害吸收"。 */
    private static boolean looksLikeAbsorption(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.contains("absorption");
    }

    // ------------------------------------------------------------------ 辅助

    /** 同步层里"值等于 API 读数"的那个数据项的值；找不到返回 null。 */
    private static Float syncValue(LivingEntity e, float api) {
        Map<?, ?> items = HealthFieldProbe.dataItems(e);
        if (items == null || items.isEmpty()) {
            return null;
        }
        Float best = null;
        for (Object item : items.values()) {
            if (item == null) {
                continue;
            }
            try {
                Object v = HealthFieldProbe.dataItemValue(item);
                if (!(v instanceof Number n)) {
                    continue;
                }
                float f = n.floatValue();
                if (Math.abs(f - api) <= EPS) {
                    return f; // 有槽与 API 一致 ⇒ 同步面没有背离
                }
                if (best == null) {
                    best = f; // 留一个"最像血量"的槽做证据
                }
            } catch (Throwable ignored) {
                /* 允许：单个数据项的类型/实现可能拿不到值，跳过它继续看其它槽 */
            }
        }
        // 【CR88f · M-1】只有"精确匹配"或"接近 0"才作为同步背离证据：
        //   不再把第一个数字槽（可能是 airSupply 等）当 best，避免假阳性。
        return best != null && best.floatValue() <= EPS ? best : null;
    }

    private static float asFloat(Object o) {
        if (o instanceof Number n) {
            return n.floatValue();
        }
        return Float.NaN;
    }

    private static String shortId(UUID id) {
        String s = id == null ? "?" : id.toString();
        return s.length() > 8 ? s.substring(0, 8) : s;
    }

    /** 同一目标同一种背离只报一次（重新登记/换目标才会再报）。 */
    private static void reportOnce(UUID id, String kind, String msg) {
        String key = (id == null ? "?" : id.toString()) + "|" + kind;
        if (!REPORTED.add(key)) {
            return;
        }
        try {
            GuardEvents.report(msg);
            LOG.info("[TerminalBane] " + msg);
        } catch (Throwable ignored) {
            /* 允许：事件环/日志本身出问题不该打断对账（它只是观测） */
        }
    }

    /** 【CR88a】目标下场（被移除/死亡）时忘掉它的"已报"印记，下次重新登记还能再报。 */
    private static void forgetReport(UUID id) {
        if (id == null) {
            return;
        }
        String prefix = id.toString() + "|";
        try {
            REPORTED.removeIf(s -> s != null && s.startsWith(prefix));
        } catch (Throwable ignored) {
            /* 允许：清不掉旧印记最多是少报一条，不影响对账正确性 */
        }
    }

    /** 字段名像不像"血量"（强证据优先；弱证据只是值恰好相同）。 */
    private static boolean looksLikeHealth(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.contains("health") || n.contains("hp") || n.equals("f_20916_");
    }

    /** 自证行片段。 */
    public static String summary() {
        return "对账=" + ROUNDS.get() + "/登记" + TRACKED.get()
                + "/字段背离" + FIELD_DIVERGE.get()
                + "/同步背离" + SYNC_DIVERGE.get()
                + "/真值源" + FIELD_FOUND.get()
                + "/吸收背离" + ABSORPTION_DIVERGE.get()
                + "/吸收源" + ABSORPTION_FOUND.get()
                + "/自定义生命" + CUSTOM_LIFE.get()
                + "/" + HealthFieldProbe.trapLine()
                + "/在案" + TARGETS.size();
    }

    /** 清空登记表（切换世界/退出时用）。 */
    public static void reset() {
        TARGETS.clear();
        LAST_API.clear();
        REPORTED.clear();
        PROBED.clear();
        ABSORPTION_PROBED.clear();
    }
}
