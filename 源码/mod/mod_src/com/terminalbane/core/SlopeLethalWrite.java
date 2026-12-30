package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【v56 · 修1132 · 参考通用 DataFlowInversion.inferSlopes】数据流斜率反解致死写入。
 *
 * <p><b>对手原理</b>（见逆向报告）：{@code DataFlowInversion} 不直接写 setHealth，而是——
 * <ol>
 *   <li>用两个不同的试探值 x1、x2 写进某个"血源字段" F；</li>
 *   <li>读 {@code getHealth()} 得到 y1、y2；</li>
 *   <li>若 (y2-y1)/(x2-x1) 稳定（斜率 a≈1 或线性），则推断 {@code getHealth = a*F + b}；</li>
 *   <li><b>反解</b>：要让 {@code getHealth == 0}，应写 {@code F = (0-b)/a = F0 - y0/a}（F0/y0 为当前配对）；</li>
 *   <li>把反解值写进 F，再标脏同步。</li>
 * </ol>
 * 这样即使 getHealth 被包了一层线性变换（血量放大/偏移），也能一次算准致死写入值，
 * 而不是盲目写 0（写 0 可能只让 getHealth 变成 b≠0）。
 *
 * <p><b>与我方现有 HealthFieldProbe 的区别</b>：HealthFieldProbe 是"写 cur-1 → 读回等于 cur-1 才算命中"的
 * <b>单点等值</b>判据，遇到 getHealth=2*F 这类<b>线性缩放</b>会判未命中（读数 2*(F-1)≠F-1）。
 * 本类补的就是这条缝：先测斜率，再反解。
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>只对非真玩家、非自家类、非盟友的敌方实体生效；</li>
 *   <li>纯 Java 反射，不依赖 agent / Unsafe / JVMTI（手机环境 agent 挂不上也能跑）；</li>
 *   <li>每个字段写试探值后<b>必定回填原值</b>（观测写），确认是血源后才写致死值；</li>
 *   <li>斜率非有限 / a≈0 / 比例不稳定 ⇒ 跳过该字段；单次字段数受 {@link BaneConfig#slopeProbeCap} 限制；</li>
 *   <li>整段 try/catch，任何异常不影响攻击主链；计数进 SilentWatch 自证。</li>
 * </ul>
 */
public final class SlopeLethalWrite {

    public static final AtomicLong SLOPE_SCANS = new AtomicLong();
    public static final AtomicLong SLOPE_HITS = new AtomicLong();
    public static final AtomicLong SLOPE_WRITES = new AtomicLong();
    public static final AtomicLong SLOPE_RESTORE_FAIL = new AtomicLong();

    /** 跳过明显不是血量的字段（时间/状态/坐标/移除相关，写了会扰动 AI 或死亡链）。 */
    private static final String[] SKIP = {
            "deathtime", "deathticks", "hurttime", "invulnerabletime", "lasthurt",
            "noactiontime", "age", "tickcount", "falldistance", "portalcooldown",
            "removalreason", "airsupply", "fireticks", "absorptionamount",
            "x", "y", "z", "xo", "yo", "zo", "yaw", "pitch", "headyaw", "bodyyaw", "yrot", "xrot",
            "random", "id", "uuid", "walkanimation", "swingtime", "walkdist", "flydist"
    };

    private SlopeLethalWrite() {
    }

    /**
     * 对目标做斜率反解致死写入。
     *
     * @return 实际改写的字段数（0 = 没找到线性血源，调用方按原逻辑收尾）
     */
    public static int apply(LivingEntity e) {
        if (e == null || !BaneConfig.slopeLethalWrite) {
            return 0;
        }
        try {
            // 【2026-12-14 自伤放行】死亡物品持有者是真玩家，但自伤窗口内允许对其做斜率反解
            //   （治血量被线性缩放/派生字段）；窗口外行为完全不变。
            if ((BaneCore.isRealPlayer(e) && !SelfKillPass.active(e))
                    || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) {
                return 0;
            }
        } catch (Throwable ignored) {
            return 0;
        }
        float y0;
        try {
            y0 = e.getHealth();
        } catch (Throwable t) {
            return 0;
        }
        if (!Float.isFinite(y0)) {
            return 0; // Infinity/NaN 口径交给 HealthFieldProbe.hardWriteByValueMatch
        }
        SLOPE_SCANS.incrementAndGet();
        int hits = 0;
        int budget = Math.max(1, Math.min(BaneConfig.slopeProbeCap, 64));
        try {
            for (Class<?> c = e.getClass(); c != null && c != Object.class && budget > 0; c = c.getSuperclass()) {
                Field[] fields;
                try {
                    fields = c.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (Field f : fields) {
                    if (budget <= 0) {
                        break;
                    }
                    int mod = f.getModifiers();
                    if (Modifier.isStatic(mod) || Modifier.isFinal(mod) || f.isSynthetic()
                            || !numeric(f.getType()) || skipName(f.getName())) {
                        continue;
                    }
                    budget--;
                    hits += tryField(e, f, y0);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("SlopeLethalWrite#scan", t);
        }
        if (hits > 0) {
            SLOPE_HITS.incrementAndGet();
            SLOPE_WRITES.addAndGet(hits);
        }
        return hits;
    }

    /** 对单个字段做双点采样 → 斜率 → 反解 → 写入。返回是否写入成功(1/0)。 */
    private static int tryField(LivingEntity e, Field f, float y0) {
        Object orig;
        Number x0;
        try {
            f.setAccessible(true);
            orig = f.get(e);
            if (!(orig instanceof Number n0)) {
                return 0;
            }
            x0 = n0;
        } catch (Throwable t) {
            return 0;
        }
        // 取两个试探点：x1 = x0 + d，x2 = x0 + 2d；d 取 x0 量级的 small step，避免溢出/取整丢失
        double x0d = x0.doubleValue();
        double d = stepFor(x0d);
        double x1 = x0d + d;
        double x2 = x0d + 2.0D * d;
        double y1;
        double y2;
        try {
            setNumber(f, e, x1);
            y1 = readHealth(e);
            setNumber(f, e, x2);
            y2 = readHealth(e);
        } catch (Throwable t) {
            restore(f, e, orig);
            return 0;
        }
        // 恢复原值（观测写纪律）：无论后面是否命中，先把字段还原
        restore(f, e, orig);

        if (!Double.isFinite(y1) || !Double.isFinite(y2) || d == 0.0D) {
            return 0;
        }
        double a = (y2 - y1) / (x2 - x1); // 斜率
        if (!Double.isFinite(a) || Math.abs(a) < 1.0E-6D) {
            return 0; // a≈0 ⇒ 该字段不影响 getHealth
        }
        // 一致性校验：用 (x1,y1) 外推到 x0 应≈y0
        double y0Pred = y1 + a * (x0d - x1);
        if (!Double.isFinite(y0Pred) || Math.abs((float) y0Pred - y0) > 0.5F) {
            return 0; // 非线性 / 有噪声 ⇒ 放弃
        }
        // 反解：让 getHealth==0 时 F = x0 - y0/a
        double lethal = x0d - (double) y0 / a;
        if (!Double.isFinite(lethal) || Math.abs(lethal) > 1.0E12D) {
            return 0;
        }
        try {
            f.setAccessible(true);
            setNumber(f, e, lethal);
            // 写后验证：读数应≈0（容差按血量量级）
            float after = (float) readHealth(e);
            if (Float.isFinite(after) && Math.abs(after) < Math.max(1.0F, Math.abs(y0) * 0.05F)) {
                return 1;
            }
            // 验证不过：回填原值，不算命中
            restore(f, e, orig);
        } catch (Throwable t) {
            restore(f, e, orig);
        }
        return 0;
    }

    private static double readHealth(LivingEntity e) {
        try {
            return e.getHealth();
        } catch (Throwable t) {
            return Double.NaN;
        }
    }

    /** 试探步长：按 x0 量级取一个小值，保证 x1/x2 在字段类型里可分辨。 */
    private static double stepFor(double x0) {
        double mag = Math.max(1.0D, Math.abs(x0));
        return mag * 0.01D;
    }

    private static void restore(Field f, Object o, Object orig) {
        try {
            f.setAccessible(true);
            f.set(o, orig);
        } catch (Throwable t) {
            SLOPE_RESTORE_FAIL.incrementAndGet();
            SilentWatch.count("SlopeLethalWrite#restore", t);
        }
    }

    private static void setNumber(Field f, Object o, double v) throws IllegalAccessException {
        Class<?> t = f.getType();
        if (t == float.class) {
            f.setFloat(o, (float) v);
        } else if (t == double.class) {
            f.setDouble(o, v);
        } else if (t == int.class) {
            f.setInt(o, (int) v);
        } else if (t == long.class) {
            f.setLong(o, (long) v);
        } else if (t == short.class) {
            f.setShort(o, (short) v);
        } else if (t == byte.class) {
            f.setByte(o, (byte) v);
        } else if (t == Float.class) {
            f.set(o, Float.valueOf((float) v));
        } else if (t == Double.class) {
            f.set(o, Double.valueOf(v));
        } else if (t == Integer.class) {
            f.set(o, Integer.valueOf((int) v));
        } else if (t == Long.class) {
            f.set(o, Long.valueOf((long) v));
        } else {
            throw new IllegalAccessException("unsupported number type: " + t);
        }
    }

    private static boolean numeric(Class<?> t) {
        return t == float.class || t == double.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || t == Float.class || t == Double.class || t == Integer.class || t == Long.class;
    }

    private static boolean skipName(String name) {
        if (name == null) {
            return true;
        }
        String n = name.toLowerCase(Locale.ROOT);
        for (String s : SKIP) {
            if (n.equals(s) || n.endsWith("_" + s)) {
                return true;
            }
        }
        return false;
    }

    public static String line() {
        return "斜率反解=扫" + SLOPE_SCANS.get() + "/命" + SLOPE_HITS.get()
                + "/写" + SLOPE_WRITES.get() + "/回填败" + SLOPE_RESTORE_FAIL.get();
    }
}
