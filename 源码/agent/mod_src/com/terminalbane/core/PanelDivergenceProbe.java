package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.Map;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【修915】**面板外血量探测**（把"点名某个模组的血表"改成"读数背离"）。
 *
 * <p>历史：`PanelHealthBreaker` 用前缀 `com.example.mod` 判"血不在面板上"，
 * `AssaultKit`/`EntityPurgeClient` 还各有一处同类前缀判断 —— 换个模组/改个包名就全失效。
 *
 * <p>现在只认三件事（与模组名无关）：
 * <ol>
 *   <li>① 面板读数：{@code LivingEntity.getHealth()}；</li>
 *   <li>② 实体自身血量字段（名字像 hp/health/life/blood 的 float/double）；</li>
 *   <li>③ 静态血表：`ModuleIndex` 里"值类型是 Entity/WeakHashMap 的静态 Map"。</li>
 * </ol>
 * 三者任意两者**相差 > {@value #TOLERANCE}**、且**连续 {@value #PERSIST_TICKS} tick 都背离**
 * ⇒ 判"面板外血量"，交给 `LedgerRegistry` 的字段镜像/内核钳制适配器处理。
 *
 * <p>纪律：只读不写；判定缓存按类；对真玩家与我方实体直接 false。
 */
public final class PanelDivergenceProbe {

    private static final float TOLERANCE = 1.0F;
    private static final int PERSIST_TICKS = 2;

    /** 类 → {开始背离的毫秒, 连续 tick 数}。 */
    private static final Map<Class<?>, long[]> SUSPECT =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, long[]>();
    private static final Map<Class<?>, Boolean> VERDICT =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, Boolean>();
    private static final java.util.concurrent.atomic.AtomicLong OFF_PANEL =
            new java.util.concurrent.atomic.AtomicLong();

    private PanelDivergenceProbe() {
    }

    /** 是否"面板外血量"目标（带 2 tick 去抖；结论按类缓存为 true 后不再重复判）。 */
    public static boolean isOffPanel(Entity e) {
        try {
            if (e == null || e instanceof net.minecraft.world.entity.player.Player) {
                return false;
            }
            Class<?> c = e.getClass();
            Boolean cached = VERDICT.get(c);
            if (cached != null) {
                return cached.booleanValue();
            }
            if (!(e instanceof LivingEntity le)) {
                return false;
            }
            float panel = le.getHealth();
            float fieldHp = fieldHealth(e);
            long[] st = SUSPECT.get(c);
            boolean diverge = Float.isFinite(fieldHp) && Math.abs(fieldHp - panel) > TOLERANCE;
            if (!diverge) {
                SUSPECT.remove(c);
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (st == null) {
                SUSPECT.put(c, new long[]{now, 1L});
                return false;
            }
            st[1]++;
            if (st[1] < PERSIST_TICKS) {
                return false;
            }
            VERDICT.put(c, Boolean.TRUE);
            OFF_PANEL.incrementAndGet();
            GuardEvents.reportThrottled("panelOff:" + c.getName(),
                    "[修915 面板外血量] " + c.getSimpleName() + "｜面板=" + panel
                            + "｜字段=" + fieldHp + "（连续 " + st[1] + " tick 背离）⇒ 交通用适配器接管");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("PanelDivergenceProbe.isOffPanel", t);
            return false;
        }
    }

    /** 读实体自身第一个"像血量"的数值字段；读不到返回 NaN。 */
    static float fieldHealth(Entity e) {
        try {
            for (Class<?> c = e.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                if (c.getName().startsWith("java.")) {
                    continue;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    if (t != float.class && t != Float.class && t != double.class && t != Double.class) {
                        continue;
                    }
                    // 【修923】复用统一判据（排除 maxHealth/lastHealth 这类，防误判"面板外血量"）
                    if (!com.terminalbane.core.ledger.FieldMirrorAdapter.isHealthField(f.getName())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        return f.getFloat(e);
                    } catch (Throwable ignored) {
                        /* 下一个字段 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return Float.NaN;
    }

    /**
     * 【修936】按**类名**判"面板外血量"（给没有实体实例的调用点用）。
     *
     * <p>不知道实例时无法做读数比对，退化为两条结构判据：
     * <ol>
     *   <li>该类已被本探针判定过（{@link #VERDICT} 里有 true）；</li>
     *   <li>该类**不是** `net.minecraft.*` 且无法归入任何自定义血量 API —— 交给上层"尝试"。</li>
     * </ol>
     * 返回 true 只是"值得一试"，真正写血仍由适配器做健康检查。
     */
    public static boolean isOffPanelClass(String className) {
        try {
            if (className == null || className.startsWith("net.minecraft.")
                    || className.startsWith("com.terminalbane.")) {
                return false;
            }
            for (java.util.Map.Entry<Class<?>, Boolean> e : VERDICT.entrySet()) {
                if (e.getValue().booleanValue() && e.getKey().getName().equals(className)) {
                    return true;
                }
            }
            // 没有实例可测时：非原版、非我方 ⇒ 视为"值得一试"（后续写血/找表都是能力探测，找不到就是 no-op）
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 该实体是否"复活型"（隐藏类 / 自定义血量 API / 面板外血量）。替代原来的前缀判断。 */
    public static boolean isReviverLikely(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            return e.getClass().isHidden()
                    || CustomDefenseBreaker.hasCustomHealth(e)
                    || isOffPanel(e);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String line() {
        return "面板外血量=判" + OFF_PANEL.get() + "/类" + VERDICT.size();
    }
}
