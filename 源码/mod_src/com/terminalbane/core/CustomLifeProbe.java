package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR87h】**自定义生命探针**：对付“死亡判定不看 {@code getHealth()}、而是看自己字段”的实体。
 *
 * <p>实证靶子：{@code DiexvCreeperEntity}
 * <ul>
 *   <li>自定义字段 {@code diexv = 1000}；{@code haveDiexv()} 返回它；</li>
 *   <li>{@code LivingEntityMixin} 在 {@code haveDiexv()>0} 时 cancel {@code tickDeath}/{@code remove}、
 *       把 {@code isDeadOrDying} 强制 false、{@code isAlive} 强制 true；</li>
 *   <li>所以把原版 {@code health} 写成 0 没用——它根本不看这个值。</li>
 * </ul>
 *
 * <p>本类按**方法形状**找“自定义生命”：
 * <ol>
 *   <li>无参、返回 {@code float}、名字以 {@code have} 开头 ⇒ {@code haveXxx()}；</li>
 *   <li>同类/父类上找 {@code void damageXxx(float)}、{@code void giveXxx(float)}、{@code void setXxx(float)}；</li>
 *   <li>优先 {@code damage(have)}（减法语义最明确），再退 {@code give(0)} / {@code set(0)}；</li>
 *   <li>写后必须**读回 {@code haveXxx() <= 0}** 才算成功，失败留证。</li>
 * </ol>
 *
 * <p>只对服务端、非玩家、且调用方已判定为敌人的目标生效；方法句柄按类缓存。
 * 不点名任何 mod；{@code Diexv} 的静态锁由 {@link DiexvLifeBreaker} 单独收口。
 */
public final class CustomLifeProbe {

    private static final Map<Class<?>, Probe> CACHE = new ConcurrentHashMap<Class<?>, Probe>();
    private static final Probe NONE = new Probe(null, null, null, null);

    private static final AtomicLong SCANS = new AtomicLong();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong ZEROED = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private static final class Probe {
        final Method have;
        final Method damage;
        final Method give;
        final Method set;

        Probe(Method have, Method damage, Method give, Method set) {
            this.have = have;
            this.damage = damage;
            this.give = give;
            this.set = set;
        }
    }

    private CustomLifeProbe() {
    }

    /**
     * 尝试把目标的“自定义生命”清零。
     *
     * @return true = 已确认 {@code haveXxx()} 读回 {@code <= 0}
     */
    public static boolean zero(LivingEntity e) {
        if (e == null || e instanceof Player || BaneCore.isRealPlayer(e)) {
            return false;
        }
        try {
            if (e.level() == null || e.level().isClientSide()) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        try {
            SCANS.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：自证计数失败不影响清零逻辑 */
        }
        Probe p = probeOf(e.getClass());
        if (p.have == null) {
            return false;
        }
        float before = invokeFloat(p.have, e);
        if (!Float.isFinite(before)) {
            return false;
        }
        if (before <= 0.0F) {
            // 【Diexv】即使自定义血已经是 0，也要关 GetHealth/revive：
            //   否则 revive=true 会在移除后重新生成；GetHealth=true 会让下次读回 1000。
            DiexvLifeBreaker.tryDisable(e);
            return true;
        }
        boolean wrote = false;
        if (p.damage != null) {
            wrote |= invokeVoid(p.damage, e, before);
        }
        if (p.give != null) {
            wrote |= invokeVoid(p.give, e, 0.0F);
        }
        if (p.set != null) {
            wrote |= invokeVoid(p.set, e, 0.0F);
        }
        // 【Diexv】先关 GetHealth/revive，再读 haveXxx()：
        //   GetHealth=true 时 haveXxx() 恒 1000，不先关锁会误判“写不进去”。
        boolean locks = DiexvLifeBreaker.tryDisable(e);
        float after = invokeFloat(p.have, e);
        if (locks && (after > 0.0F || !Float.isFinite(after))) {
            after = invokeFloat(p.have, e);
            wrote = true;
        }
        HITS.incrementAndGet();
        if (after <= 0.0F) {
            ZEROED.incrementAndGet();
            GuardEvents.reportThrottled("customLife:" + e.getClass().getName() + ":" + e.getUUID(),
                    "[自定义血] " + e.getClass().getSimpleName() + " have " + trim(before) + " → 0"
                            + "（" + (wrote ? "已写" : "读回已为0") + "）");
            return true;
        }
        FAILED.incrementAndGet();
        GuardEvents.reportThrottled("customLifeFail:" + e.getClass().getName() + ":" + e.getUUID(),
                "[自定义血] " + e.getClass().getSimpleName() + " have " + trim(before)
                        + " → 仍 " + trim(after) + "（写入器=" + writerNames(p) + "；可能有静态锁/上限）");
        return false;
    }

    /** 自证行片段。 */
    public static String line() {
        return "自定义血=扫" + SCANS.get() + "/命" + HITS.get() + "/清" + ZEROED.get() + "/败" + FAILED.get();
    }

    /** 【CR88c · A6】只读：这个实体是否有自定义生命（{@code float haveXxx()} 形态）。 */
    public static boolean hasCustomLife(LivingEntity e) {
        return e != null && probeOf(e.getClass()).have != null;
    }

    /** 【CR88c · A6】只读：读自定义生命当前值（没有/失败返回 NaN）。 */
    public static float readCustomLife(LivingEntity e) {
        if (e == null) {
            return Float.NaN;
        }
        Probe p = probeOf(e.getClass());
        return p.have == null ? Float.NaN : invokeFloat(p.have, e);
    }

    private static String writerNames(Probe p) {
        StringBuilder sb = new StringBuilder();
        if (p.damage != null) {
            sb.append("damage:").append(p.damage.getName());
        }
        if (p.give != null) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append("give:").append(p.give.getName());
        }
        if (p.set != null) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append("set:").append(p.set.getName());
        }
        return sb.length() == 0 ? "无" : sb.toString();
    }

    private static Probe probeOf(Class<?> c) {
        Probe cached = CACHE.get(c);
        if (cached != null) {
            return cached;
        }
        Probe built = build(c);
        CACHE.put(c, built);
        return built;
    }

    private static Probe build(Class<?> c) {
        try {
            java.util.List<Method> haves = new java.util.ArrayList<Method>();
            Map<String, Method> writers = new HashMap<String, Method>();
            Class<?> q = c;
            int guard = 0;
            while (q != null && guard++ < 16) {
                for (Method m : q.getDeclaredMethods()) {
                    try {
                        if (m.getParameterCount() == 0 && m.getReturnType() == float.class) {
                            String n = m.getName();
                            if (n.length() > 4 && n.startsWith("have")) {
                                m.setAccessible(true);
                                haves.add(m);
                            }
                        }
                        if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == float.class
                                && m.getReturnType() == void.class) {
                            String n = m.getName().toLowerCase(Locale.ROOT);
                            if (n.startsWith("damage") || n.startsWith("give") || n.startsWith("set")) {
                                m.setAccessible(true);
                                writers.put(n, m);
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 允许：单个方法拿不到句柄不影响其它方法 */
                    }
                }
                q = q.getSuperclass();
            }
            // 【2026-10-26 CR88l】一个类可能有多个 haveXxx（Diexv 同时有 haveDiexv / haveBigDiexv）。
            //   优先选“有对应 writer”的那个；否则会选到 haveBigDiexv，writer=无，永远清不掉。
            Method have = null;
            for (Method h : haves) {
                String token = h.getName().substring(4).toLowerCase(Locale.ROOT);
                if (writers.containsKey("damage" + token) || writers.containsKey("give" + token)
                        || writers.containsKey("set" + token)) {
                    have = h;
                    break;
                }
            }
            if (have == null && !haves.isEmpty()) {
                have = haves.get(0);
            }
            if (have == null) {
                return NONE;
            }
            String token = have.getName().substring(4).toLowerCase(Locale.ROOT);
            return new Probe(have,
                    writers.get("damage" + token),
                    writers.get("give" + token),
                    writers.get("set" + token));
        } catch (Throwable t) {
            SilentWatch.note("CustomLifeProbe.build", t);
            return NONE;
        }
    }

    private static float invokeFloat(Method m, Object target) {
        try {
            Object v = m.invoke(target);
            if (v instanceof Number num) {
                return num.floatValue();
            }
        } catch (Throwable t) {
            SilentWatch.note("CustomLifeProbe.read", t);
        }
        return Float.NaN;
    }

    private static boolean invokeVoid(Method m, Object target, float value) {
        try {
            m.invoke(target, Float.valueOf(value));
            return true;
        } catch (Throwable t) {
            SilentWatch.note("CustomLifeProbe.write", t);
            return false;
        }
    }

    private static String trim(float v) {
        try {
            return String.format(Locale.ROOT, "%.1f", Float.valueOf(v));
        } catch (Throwable ignored) {
            return String.valueOf(v);
        }
    }
}
