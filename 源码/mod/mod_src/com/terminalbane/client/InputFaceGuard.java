package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修362-W28 · 输入 / 画面守卫】（红队第九轮 W28）
 *
 * <p>推演结论：{@code mc.options} 与 {@code KeyMapping} **全无人守**——
 * {@code options.keyAttack.isDown()} 被 {@code ClientEvents} 依赖（剑的攻击键），
 * {@code keyUp} / {@code mouseHandler} / {@code hideGui} 只在诊断里读过。杀招两条：
 * <ol>
 *   <li>把 {@code options.keyAttack} 换成**假 KeyMapping**（永远 {@code isDown=false}）⇒ **原版攻击键失效＝剑不能用**；</li>
 *   <li>改 {@code Options} 极端值（{@code fov} 缩到极小＝像瞎、{@code renderDistance} 极小＝看不到世界）。</li>
 * </ol>
 *
 * <p>刀法（**客观阈值，零误伤**）：
 * <ul>
 *   <li>**键位对象与键码**：核心 {@code KeyMapping}（攻击/使用/前后左右跳/潜行）**类不符** ⇒ 反换回；
 *       **键码**与首次基线不同 ⇒ 记账户告警 ＋ 反射 {@code setKey} 还原（玩家在设置里改键位＝合法，
 *       但那会同步更新 {@code Options} 的键位表，本类只在"键码被单独改掉"时还原）；</li>
 *   <li>**越界值**：{@code fov < 30 或 > 110}、{@code renderDistance < 2}、
 *       {@code mouseSensitivity} 不在 0~1、{@code gamma} 不在 0~1 —— 这些**原版设置界面根本调不出来**
 *       ⇒ 判被改 ⇒ 告警 ＋ **夹回合法值**（fov=70／距离=8／灵敏度=0.5／gamma=0.5）。</li>
 * </ul>
 */
public final class InputFaceGuard {

    private static final AtomicLong EVENTS = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";
    private static final java.util.Map<Object, Integer> BASE_KEY =
            new java.util.concurrent.ConcurrentHashMap<Object, Integer>();

    private InputFaceGuard() {
    }

    /** 客户端每 tick 调用（内部 2 秒节流）。 */
    public static void tick() {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!com.terminalbane.core.BaneConfig.inputFaceGuard) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 2000L) {
                return;
            }
            lastCheck = now;
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.options == null) {
                return;
            }
            String hit = null;
            // ---- ① 核心键位：对象类 ＋ 键码基线 ----
            try {
                net.minecraft.client.KeyMapping[] kms = new net.minecraft.client.KeyMapping[]{
                        mc.options.keyAttack, mc.options.keyUse, mc.options.keyUp,
                        mc.options.keyDown, mc.options.keyJump, mc.options.keyShift};
                String[] names = new String[]{"攻击", "使用", "前", "后", "跳", "潜行"};
                for (int i = 0; i < kms.length; i++) {
                    net.minecraft.client.KeyMapping km = kms[i];
                    if (km == null) {
                        continue;
                    }
                    // 【修374】原版 `options.keyShift` 本身就是 `ToggleKeyMapping`（KeyMapping 的**子类**）⇒
                    //   原先「类必须恰好是 KeyMapping」的等值判据必然误报（本局实测：输入画面异常=1 潜行键对象=ToggleKeyMapping）。
                    //   改判据：**是 KeyMapping 的实例（含子类）即合法**；只有"根本不是 KeyMapping"才当被换 ⇒ 反换回。
                    if (!net.minecraft.client.KeyMapping.class.isAssignableFrom(km.getClass())) {
                        hit = app(hit, names[i] + "键对象不是 KeyMapping=" + km.getClass().getName());
                        com.terminalbane.core.BaneGuard.tryUnswap(km, net.minecraft.client.KeyMapping.class);
                        continue;
                    }
                    int code = km.getKey().getValue();
                    Integer base = BASE_KEY.get(km);
                    if (base == null) {
                        BASE_KEY.put(km, Integer.valueOf(code));
                        continue;
                    }
                    if (base.intValue() != code) {
                        hit = app(hit, names[i] + "键码 " + base + "→" + code);
                        // 【修376】SRG 候选：运行期 KeyMapping.setKey 是 `m_90848_`（反射字符串不重映射）
                        // 【车45DL · 修583】方法句柄缓存化（成功即缓存；失败保持重试）
                        try {
                            java.lang.reflect.Method mSet = SETKEY.get(km.getClass());
                            if (mSet == null) {
                                String[] mNames = new String[]{"setKey", "m_90848_"};
                                for (int mi = 0; mi < mNames.length && mSet == null; mi++) {
                                    try {
                                        mSet = km.getClass().getMethod(mNames[mi],
                                                com.mojang.blaze3d.platform.InputConstants.Key.class);
                                    } catch (NoSuchMethodException nsf) {
                                        // 试下一个名
                                    }
                                }
                                if (mSet != null) {
                                    SETKEY.put(km.getClass(), mSet);
                                }
                            }
                            if (mSet != null) {
                                mSet.invoke(km, com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM
                                        .getOrCreate(base.intValue()));
                            }
                        } catch (Throwable t) {
                            com.terminalbane.core.SilentWatch.note("InputFaceGuard.setKey", t);
                        }
                    }
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("InputFaceGuard.keys", t);
            }
            // ---- ② Options 越界值（1.20.1：这些是 private 字段 / OptionInstance ⇒ 全反射）----
            //   【修376】★必须给 SRG 候选名★：运行期是 SRG 命名（fov=f_92068_ / renderDistance=f_92106_ /
            //   gamma=f_92071_ / sensitivity=f_92053_），反射字符串**不会被重映射** ⇒
            //   原来只有官方名 ⇒ fieldOf 恒返 null ⇒ 这一段**静默失效**（与修374 的 StateProbe 同款坑）。
            // ① fov（合法 30~110）
            try {
                Object opt = fieldOf(mc.options, "fov", "f_92068_");
                double v = optDouble(opt);
                if (!Double.isNaN(v) && (v < 30.0D || v > 110.0D)) {
                    hit = app(hit, "fov=" + (int) v + " → 70");
                    optSet(opt, Integer.valueOf(70));
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("InputFaceGuard.fov", t);
            }
            // ② renderDistance（合法 ≥ 2）
            try {
                Object opt = fieldOf(mc.options, "renderDistance", "f_92106_");
                double v = optDouble(opt);
                if (!Double.isNaN(v) && v < 2.0D) {
                    hit = app(hit, "renderDistance=" + (int) v + " → 8");
                    optSet(opt, Integer.valueOf(8));
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("InputFaceGuard.rd", t);
            }
            // ③ 灵敏度（字段名随版本：sensitivity / mouseSensitivity；合法 0~1）
            try {
                Object opt = fieldOf(mc.options, "sensitivity", "mouseSensitivity", "f_92053_");
                double v = optDouble(opt);
                if (!Double.isNaN(v) && (v < 0.0D || v > 1.0D)) {
                    hit = app(hit, "sensitivity=" + v + " → 0.5");
                    optSet(opt, Double.valueOf(0.5D));
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("InputFaceGuard.sens", t);
            }
            // ④ gamma（合法 0~1）
            try {
                Object opt = fieldOf(mc.options, "gamma", "f_92071_");
                double v = optDouble(opt);
                if (!Double.isNaN(v) && (v < 0.0D || v > 1.0D)) {
                    hit = app(hit, "gamma=" + v + " → 0.5");
                    optSet(opt, Double.valueOf(0.5D));
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("InputFaceGuard.gamma", t);
            }
            if (hit != null) {
                EVENTS.incrementAndGet();
                lastNote = hit;
                com.terminalbane.core.GuardEvents.reportThrottled("inputface362",
                        "[修362-W28 输入/画面守卫] 输入或画面设置被改 ⇒ 已还原：" + hit
                                + "（攻击键被换成假对象＝剑直接不能用；fov/距离越界＝像瞎）");
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("InputFaceGuard.tick", t);
        }
    }

    /** 【车45DL · 修583】字段句柄缓存（只解析一次；成功即缓存，失败保持重试语义）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Field> FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Field>();
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method> OPT_GET =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method>();
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method> OPT_SET =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method>();
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method> SETKEY =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Method>();

    /** 反射读实例字段（多候选名，1.20.1 的 {@code Options} 字段是 private）。【车45DL · 修583】句柄缓存化。 */
    private static Object fieldOf(Object obj, String... names) {
        if (obj == null) {
            return null;
        }
        String key = obj.getClass().getName() + "|" + names[0];
        java.lang.reflect.Field f = FIELD_CACHE.get(key);
        if (f == null) {
            f = resolveField(obj.getClass(), names);
            if (f != null) {
                FIELD_CACHE.put(key, f);
            }
        }
        if (f == null) {
            return null;
        }
        try {
            return f.get(obj);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【车45DL · 修583】字段解析（不含缓存部分）。 */
    private static java.lang.reflect.Field resolveField(Class<?> cls, String... names) {
        for (int i = 0; i < names.length; i++) {
            for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(names[i]);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException nsf) {
                    continue;
                } catch (Throwable t) {
                    return null;
                }
            }
        }
        return null;
    }

    /** 【接手轮】按候选名找**无参**方法（官方名 / SRG 名都试）。 */
    private static java.lang.reflect.Method findNoArgMethod(Class<?> cls, String... names) {
        for (int i = 0; i < names.length; i++) {
            try {
                java.lang.reflect.Method m = cls.getMethod(names[i]);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
                /* 允许：候选名不存在是**预期路径**（官方名/SRG 名逐个试），继续试下一个 */
            }
        }
        return null;
    }

    /** 【接手轮】按候选名找**单参**方法（参数类型用擦除后的类型，如 {@code Object.class}）。 */
    private static java.lang.reflect.Method findOneArgMethod(Class<?> cls, Class<?> arg, String... names) {
        for (int i = 0; i < names.length; i++) {
            try {
                java.lang.reflect.Method m = cls.getMethod(names[i], arg);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
                /* 允许：同上——候选名不存在属预期路径 */
            }
        }
        return null;
    }

    /** 取数值：{@code OptionInstance.get()} / Number / Boolean 都能读（读不到 = NaN）。 */
    private static double optDouble(Object opt) {
        if (opt == null) {
            return Double.NaN;
        }
        if (opt instanceof Number) {
            return ((Number) opt).doubleValue();
        }
        if (opt instanceof Boolean) {
            return ((Boolean) opt).booleanValue() ? 1.0D : 0.0D;
        }
        try {
            Class<?> cls = opt.getClass();
            java.lang.reflect.Method m = OPT_GET.get(cls);
            if (m == null) {
                // 【接手轮 · 复核 P1】生产环境跑的是 SRG 名：`OptionInstance.get()` 实际叫 **m_231551_**，
                //   `set(T)` 叫 **m_231514_(T)**（javap 实证）。原来只写官方名 ⇒ 运行期
                //   NoSuchMethodException 被吞 ⇒ 每 2s 的"越界夹回"整段静默失效。
                m = findNoArgMethod(cls, "get", "m_231551_");
                if (m == null) {
                    return Double.NaN;
                }
                OPT_GET.put(cls, m);
            }
            Object v = m.invoke(opt);
            if (v instanceof Number) {
                return ((Number) v).doubleValue();
            }
        } catch (Throwable ignored) {
        }
        return Double.NaN;
    }

    /** 回写 OptionInstance（{@code set(T)} 擦除后是 {@code set(Object)}）。【车45DL · 修583】句柄缓存化。 */
    private static void optSet(Object opt, Object value) {
        try {
            Class<?> cls = opt.getClass();
            java.lang.reflect.Method m = OPT_SET.get(cls);
            if (m == null) {
                // 【接手轮 · 复核 P1】同上：SRG 运行期的真名是 m_231514_（set(T) 擦除后 (Object)）
                m = findOneArgMethod(cls, Object.class, "set", "m_231514_");
                if (m == null) {
                    return;
                }
                OPT_SET.put(cls, m);
            }
            m.invoke(opt, value);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("InputFaceGuard.optSet", t);
        }
    }

    private static String app(String hit, String add) {
        return hit == null ? add : hit + "; " + add;
    }

    /** 还原累计次数。 */
    public static long events() {
        return EVENTS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = EVENTS.get();
            if (n == 0L) {
                return "输入画面=正常";
            }
            return "输入画面异常=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "输入画面=?";
        }
    }
}