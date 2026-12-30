package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1130 · 派生血字段差分探针】治「直写命中 0 / 血钉三路全被压回」。
 *
 * <p><b>病根</b>（2026-12-12 局实锤）：{@code 外部实体/0x…} 覆写了 {@code getHealth()}
 * （{@code [修899 改血计划] 读血覆写}），而 {@link HealthFieldProbe#byFields} 的判据是
 * <b>「写探针后 getHealth() == 探针值」</b>。派生实现下这个等式永远不成立 ⇒ 每一项都被判"不匹配"
 * ⇒ 回滚 ⇒ {@code 直写命中 0} ⇒ {@code setter+直写+硬写} 三路全空转（一局 450 次）。
 * {@link HealthFieldProbe#hardWriteByValueMatch} 也失效：它要求同步数据项 ≈ getHealth()，
 * 而 {@code [面板血·未拿表] 字段=false｜表=null} 说明连血表都没有。
 *
 * <p><b>做法</b>（不猜字段名、不看字节码、不需要 retransform）：对每个数值字段做<b>差分</b>——
 * 写 {@code v+δ}，看 {@code getHealth()} 怎么变。变了就说明这个字段是血量的<b>来源</b>，
 * 变化率就是增益 {@code gain = Δhealth/Δfield}。于是"要写多少"可以反解：
 * <pre>field = field₀ + (target - health₀) / gain</pre>
 * 这同时覆盖三种对手实现：
 * <ul>
 *   <li>普通实体：{@code health} 字段，{@code gain=+1}；</li>
 *   <li>镜像血：{@code getHealth()} 返回自建字段，{@code gain=+1}（只是字段名不是 health）；</li>
 *   <li>伤害账本型（{@code health = max - damage}）：{@code gain=-1}，反解自动变号。</li>
 * </ul>
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>只在攻击闸内、且目标不是真玩家/我方实体时探（{@link #authorized}）；</li>
 *   <li>每个类只标定一次，失败进冷却（{@value #FAIL_COOLDOWN_MS} ms），不反复扰动对手字段；</li>
 *   <li>每次探针<b>写完必还原</b>，还原失败即判定该类"不可扰"，整类拉黑；</li>
 *   <li>两次不同 δ 复核线性，避免"写某个字段碰巧引起掉血"的假阳性；</li>
 *   <li>全部 try/catch，任何异常只计数不抛出。</li>
 * </ul>
 *
 * <p>自证行见 {@link #line()}；字段清单见 {@link #dump(LivingEntity)}（血钉放弃时落一条，
 * 下一局不用再猜"19.37872 到底存在哪"）。
 */
public final class DerivedHealthField {

    /** 标定成功次数。 */
    public static final java.util.concurrent.atomic.AtomicLong LOCATED = new java.util.concurrent.atomic.AtomicLong();
    /** 写成功次数（反解后 getHealth 读回达标）。 */
    public static final java.util.concurrent.atomic.AtomicLong WROTE = new java.util.concurrent.atomic.AtomicLong();
    /** 标定失败次数（扫完所有字段都没找到血源）。 */
    public static final java.util.concurrent.atomic.AtomicLong MISS = new java.util.concurrent.atomic.AtomicLong();
    /** 还原失败/线性复核不过 ⇒ 整类拉黑次数。 */
    public static final java.util.concurrent.atomic.AtomicLong POISON = new java.util.concurrent.atomic.AtomicLong();

    /** 标定失败的类冷却（ms）：这段时间内不再扰动它的字段。 */
    private static final long FAIL_COOLDOWN_MS = 300_000L;
    /** 单次标定最多探多少个字段（防病态类图长时间写字段）。 */
    private static final int FIELD_BUDGET = 40;
    /** 继承链最多走多少层。 */
    private static final int MAX_CHAIN = 16;
    /** 增益可信区间：|gain| 落在这个范围才认（覆盖 1 倍镜像、-1 反解、少量倍率换算）。 */
    private static final float GAIN_MIN = 0.25F;
    private static final float GAIN_MAX = 128.0F;
    /** 线性复核容差（血量单位）。 */
    private static final float LINEAR_TOL = 0.05F;

    /**
     * 明显不是血源、写了会扰动 AI/死亡链的字段（小写比较）。
     * 与 {@code HealthFieldProbe} 的读陷阱跳过表同口径，另外补了对手常见的自回血计时。
     */
    private static final String[] SKIP = {
            "deathtime", "deathticks", "hurttime", "invulnerabletime", "lasthurt",
            "lasthurtbymobtimestamp", "noactiontime", "age", "tickcount", "falldistance",
            "portalcooldown", "removalreason", "airsupply", "fireticks", "absorptionamount",
            "x", "y", "z", "xo", "yo", "zo", "yaw", "pitch", "headyaw", "bodyyaw", "yrot", "xrot",
            "random", "id", "uuid", "walkanimation", "swingtime", "walkdist", "flydist",
            "hurtresistanttime", "invulnerableticks", "regentime", "regencooldown", "iframes",
            "lastdamagetime", "damagetimestamp", "shieldtime", "blocktime"
    };

    /** 一个类的标定结果。 */
    public static final class Mapping {
        final Class<?> owner;
        final String name;
        final Class<?> type;
        /** Δhealth / Δfield。 */
        final float gain;
        /** 标定时刻的（字段值, 血量）基准点。 */
        final float fieldAt;
        final float healthAt;
        final long atMs;

        Mapping(Class<?> owner, String name, Class<?> type, float gain, float fieldAt, float healthAt, long atMs) {
            this.owner = owner;
            this.name = name;
            this.type = type;
            this.gain = gain;
            this.fieldAt = fieldAt;
            this.healthAt = healthAt;
            this.atMs = atMs;
        }

        @Override
        public String toString() {
            return owner.getSimpleName() + "#" + name + "(" + type.getSimpleName() + ") gain="
                    + String.format(java.util.Locale.ROOT, "%.3f", Float.valueOf(gain));
        }
    }

    private static final Map<Class<?>, Mapping> OK = new ConcurrentHashMap<Class<?>, Mapping>();
    private static final Map<Class<?>, Long> FAILED = new ConcurrentHashMap<Class<?>, Long>();
    private static final Map<Class<?>, Boolean> POISONED = new ConcurrentHashMap<Class<?>, Boolean>();
    /** 最近一次标定的可读描述（自证行/日志用）。 */
    private static volatile String lastNote = "未标定";

    private DerivedHealthField() {
    }

    /** 已经标定过的类直接给结果（无副作用）。 */
    public static Mapping mappingOf(Class<?> c) {
        return c == null ? null : OK.get(c);
    }

    /**
     * 反解并写血。返回 true = 写完 {@code getHealth()} 读回已达标。
     *
     * <p>没标定过会先标定（受冷却/拉黑/预算约束）。
     */
    public static boolean write(LivingEntity e, float target) {
        if (e == null) {
            return false;
        }
        try {
            if (!authorized(e)) {
                return false;
            }
            Class<?> c = e.getClass();
            if (POISONED.containsKey(c)) {
                return false;
            }
            Mapping m = OK.get(c);
            if (m == null) {
                m = locate(e);
            }
            if (m == null) {
                return false;
            }
            if (!apply(e, m, target)) {
                // 标定点漂移（对手改了倍率/基准）⇒ 丢弃重标一次，不无限重试
                OK.remove(c);
                Mapping m2 = locate(e);
                if (m2 == null || !apply(e, m2, target)) {
                    return false;
                }
            }
            WROTE.incrementAndGet();
            return true;
        } catch (Throwable t) {
            SilentWatch.note("DerivedHealthField.write", t);
            return false;
        }
    }

    /**
     * 差分标定：找出 {@code getHealth()} 真正读的那个字段。
     *
     * @return 标定结果；找不到返回 null（并进冷却）
     */
    public static Mapping locate(LivingEntity e) {
        if (e == null) {
            return null;
        }
        Class<?> c = e.getClass();
        Mapping cached = OK.get(c);
        if (cached != null) {
            return cached;
        }
        if (POISONED.containsKey(c)) {
            return null;
        }
        Long failAt = FAILED.get(c);
        long now = TrustedClock.monoMillis();
        if (failAt != null && now - failAt.longValue() < FAIL_COOLDOWN_MS) {
            return null;
        }
        if (!authorized(e)) {
            return null;
        }
        float h0;
        try {
            h0 = e.getHealth();
        } catch (Throwable t) {
            return null;
        }
        if (!Float.isFinite(h0)) {
            // 血量本身非法（Infinity/NaN）⇒ 改血无意义，交给移除链（与修1085 同口径）
            return null;
        }
        int budget = FIELD_BUDGET;
        Class<?> k = c;
        int chain = 0;
        while (k != null && chain++ < MAX_CHAIN && budget > 0) {
            Field[] fs;
            try {
                fs = k.getDeclaredFields();
            } catch (Throwable t) {
                fs = new Field[0];
            }
            for (Field f : fs) {
                if (budget <= 0) {
                    break;
                }
                if (!candidate(f)) {
                    continue;
                }
                budget--;
                Mapping m = probe(e, f, h0);
                if (m != null) {
                    OK.put(c, m);
                    FAILED.remove(c);
                    LOCATED.incrementAndGet();
                    lastNote = "类=" + c.getName() + "｜" + m + "｜基准=" + h0;
                    return m;
                }
            }
            if (k == LivingEntity.class) {
                break;
            }
            k = k.getSuperclass();
        }
        MISS.incrementAndGet();
        FAILED.put(c, Long.valueOf(now));
        if (FAILED.size() > 512) {
            FAILED.clear();
        }
        lastNote = "未找到血源｜类=" + c.getName() + "｜基准=" + h0;
        return null;
    }

    /** 单个字段的差分探测（写完必还原；两次 δ 复核线性）。 */
    private static Mapping probe(LivingEntity e, Field f, float h0) {
        Object orig;
        try {
            f.setAccessible(true);
            orig = f.get(e);
        } catch (Throwable t) {
            return null;
        }
        if (!(orig instanceof Number)) {
            return null;
        }
        float v0 = ((Number) orig).floatValue();
        if (!Float.isFinite(v0)) {
            return null;
        }
        float d1 = step(f.getType());
        if (d1 == 0.0F) {
            return null;
        }
        boolean restored = false;
        try {
            // 第一次：+δ
            if (!HealthFieldProbe.writeNumeric(f, e, v0 + d1)) {
                return null;
            }
            float h1;
            try {
                h1 = e.getHealth();
            } catch (Throwable t) {
                return null;
            }
            float g1 = (h1 - h0) / d1;
            if (!(Math.abs(g1) >= GAIN_MIN && Math.abs(g1) <= GAIN_MAX)) {
                return null;
            }
            // 第二次：+2δ，验线性（同一个字段再扰动一次，仍按比例变才算真血源）
            if (!HealthFieldProbe.writeNumeric(f, e, v0 + d1 * 2.0F)) {
                return null;
            }
            float h2;
            try {
                h2 = e.getHealth();
            } catch (Throwable t) {
                return null;
            }
            float g2 = (h2 - h0) / (d1 * 2.0F);
            if (!Float.isFinite(h2) || Math.abs(h2 - (h0 + g1 * d1 * 2.0F)) > LINEAR_TOL) {
                return null; // 非线性 ⇒ 不是血源（可能只是碰巧触发了掉血/回血逻辑）
            }
            // 增益取两次的均值，减少取整噪声
            float gain = (g1 + g2) * 0.5F;
            if (!(Math.abs(gain) >= GAIN_MIN && Math.abs(gain) <= GAIN_MAX)) {
                return null;
            }
            return new Mapping(e.getClass(), f.getName(), f.getType(), gain, v0, h0, TrustedClock.monoMillis());
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                restored = HealthFieldProbe.writeNumeric(f, e, v0);
            } catch (Throwable ignored) {
                restored = false;
            }
            if (!restored) {
                // 还原不回去 ⇒ 这个类不能再被扰动，整类拉黑（比留下一个被改坏的字段安全）
                POISONED.put(e.getClass(), Boolean.TRUE);
                POISON.incrementAndGet();
                lastNote = "还原失败·整类拉黑｜类=" + e.getClass().getName() + "｜字段=" + f.getName();
                GuardEvents.reportThrottled("derivedPoison:" + e.getClass().getName(),
                        "[修1130 派生血字段·还原失败] 类=" + e.getClass().getName()
                                + "｜字段=" + f.getName() + " ⇒ 该类不再做差分标定");
            }
        }
    }

    /** 按标定结果反解写入并读回核对。 */
    private static boolean apply(LivingEntity e, Mapping m, float target) {
        try {
            Field f = fieldOf(e.getClass(), m.name, m.type);
            if (f == null) {
                return false;
            }
            float cur;
            try {
                cur = e.getHealth();
            } catch (Throwable t) {
                return false;
            }
            float curField = ((Number) f.get(e)).floatValue();
            float want = curField + (target - cur) / m.gain;
            if (!Float.isFinite(want)) {
                return false;
            }
            if (!HealthFieldProbe.writeNumeric(f, e, want)) {
                return false;
            }
            float back;
            try {
                back = e.getHealth();
            } catch (Throwable t) {
                return false;
            }
            return Math.abs(back - target) <= Math.max(0.05F, Math.abs(target) * 0.01F);
        } catch (Throwable t) {
            SilentWatch.note("DerivedHealthField.apply", t);
            return false;
        }
    }

    private static Field fieldOf(Class<?> c, String name, Class<?> type) {
        Class<?> k = c;
        int guard = 0;
        while (k != null && guard++ < MAX_CHAIN) {
            try {
                Field f = k.getDeclaredField(name);
                if (f.getType() == type) {
                    f.setAccessible(true);
                    return f;
                }
            } catch (Throwable ignored) {
                // 继续往上找
            }
            k = k.getSuperclass();
        }
        return null;
    }

    private static boolean candidate(Field f) {
        try {
            int mod = f.getModifiers();
            if (Modifier.isStatic(mod) || f.isSynthetic()) {
                return false;
            }
            Class<?> t = f.getType();
            if (t != float.class && t != double.class && t != int.class && t != long.class
                    && t != short.class && t != byte.class
                    && t != Float.class && t != Double.class && t != Integer.class) {
                return false;
            }
            String n = f.getName().toLowerCase(java.util.Locale.ROOT);
            for (String s : SKIP) {
                if (n.equals(s)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static float step(Class<?> t) {
        if (t == float.class || t == Float.class) {
            return 0.5F;
        }
        if (t == double.class || t == Double.class) {
            return 0.5F;
        }
        if (t == long.class) {
            return 1.0F;
        }
        if (t == int.class || t == Integer.class || t == short.class || t == byte.class) {
            return 1.0F;
        }
        return 0.0F;
    }

    /** 只在攻击闸内、且不是真玩家/我方实体时探（避免把自家实体/玩家字段写坏）。 */
    private static boolean authorized(LivingEntity e) {
        try {
            if (e == null || e.level() == null || e.level().isClientSide()) {
                return false;
            }
            if (BaneCore.isRealPlayer(e) || EntityRole.isOurs(e)) {
                return false;
            }
            return ModeSession.allowed(ModeSession.Scope.ATTACK);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 字段清单（只读）：把继承链上每个数值字段的当前值打一行。
     *
     * <p>血钉放弃时落一条，下一局直接看"19.37872 存在哪"，不用再猜。
     */
    public static String dump(LivingEntity e) {
        if (e == null) {
            return "字段清单=null";
        }
        StringBuilder sb = new StringBuilder(256);
        try {
            sb.append("类=").append(e.getClass().getName());
            try {
                sb.append("｜getHealth=").append(e.getHealth());
            } catch (Throwable t) {
                sb.append("｜getHealth=异常");
            }
            Class<?> k = e.getClass();
            int chain = 0;
            while (k != null && chain++ < MAX_CHAIN) {
                List<String> parts = new ArrayList<String>();
                Field[] fs;
                try {
                    fs = k.getDeclaredFields();
                } catch (Throwable t) {
                    fs = new Field[0];
                }
                for (Field f : fs) {
                    int mod = f.getModifiers();
                    if (Modifier.isStatic(mod)) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    if (t != float.class && t != double.class && t != int.class && t != long.class
                            && t != short.class && t != byte.class
                            && t != Float.class && t != Double.class && t != Integer.class) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(e);
                        parts.add(f.getName() + "=" + v);
                    } catch (Throwable ignored) {
                        // 读不到就跳过（字段清单不是关键路径）
                    }
                    if (parts.size() >= 24) {
                        break;
                    }
                }
                if (!parts.isEmpty()) {
                    sb.append("｜").append(k.getSimpleName()).append("{").append(String.join(",", parts)).append("}");
                }
                if (k == LivingEntity.class) {
                    break;
                }
                k = k.getSuperclass();
            }
        } catch (Throwable t) {
            sb.append("｜清单异常=").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }

    /** 自证行片段。 */
    public static String line() {
        return "派生血=标" + LOCATED.get() + "/写" + WROTE.get() + "/空" + MISS.get() + "/黑" + POISON.get();
    }

    /** 最近一次标定描述（自证/诊断用）。 */
    public static String lastNote() {
        return lastNote;
    }

    /** 换类纪元变化时清表（旧 Field 对新实例无效）。 */
    public static void reset() {
        OK.clear();
        FAILED.clear();
        POISONED.clear();
        lastNote = "已重置";
    }
}
