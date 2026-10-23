package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修206】omnimobs 系“面板外血量”破防（对标修195 的 CustomDefenseBreaker）。
 * <p>
 * 实机证据（17:45~17:48 局）：Silverlight 被连续攻击 16 秒不死 —— 拆包确认它的血**不在原版血量**里：
 * <ul>
 *   <li>血存在 {@code flashfur.omnimobs...HealthManager.healthValues}（ProtectedWeakHashMap 静态表）；</li>
 *   <li>它的 {@code hurt()} 先查 iFrames（无敌帧）：iFrames&gt;0 ⇒ 一切掉血/归零请求直接 return false；</li>
 *   <li>即便命中：还要过 resistance 除算 + weakDamageLimit 下限 + damageCap 上限（单次最多掉一个上限值）+ 自回血。</li>
 * </ul>
 * 所以“原版 setHealth(0)”永远杀不死它。本类做三件事（全部反射、失败静默）：
 * <ol>
 *   <li>把 HealthManager 静态表里该实体的血**直接置 0**（绕过它的所有判定）；</li>
 *   <li>把 iFrames / healTimer 字段清零（伤害不再被无敌帧挡、自回血停摆）；</li>
 *   <li>把死亡计时 f_20919_ 拉满并调用它自己的死亡 tick（m_6153_）→ 触发它**自己的**删除链
 *       （区块分区表 / tick 表 / 实体表 / 追踪器 / 客户端移除包）；仍是活体时再用它的
 *       {@code EntityRemovalUtil.deleteEntity} 兜底一次。</li>
 * </ol>
 * 只对 {@code flashfur.omnimobs} 前缀的实体生效；真玩家与自家实体永不触碰。
 */
public final class OmniHealthBreaker {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");
    /** 同一实体的重试节流（毫秒）。 */
    private static final long RETRY_MS = 1000L;
    private static final Map<UUID, Long> LAST = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_LOG = new ConcurrentHashMap<>();
    private static volatile Class<?> healthManagerClass;
    private static volatile Class<?> entityUtilClass;
    private static volatile Class<?> entityRemovalUtilClass;

    private OmniHealthBreaker() {
    }

    public static void strike(Entity e) {
        try {
            if (e == null || BaneCore.isRealPlayer(e)) {
                return;
            }
            String cn = e.getClass().getName();
            if (!cn.startsWith("flashfur.omnimobs")) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Long last = LAST.get(e.getUUID());
            if (last != null && now - last < RETRY_MS) {
                return;
            }
            LAST.put(e.getUUID(), now);
            if (LAST.size() > 256) {
                LAST.entrySet().removeIf(en -> en.getValue() == null || now - en.getValue() > 60_000L);
            }

            // 1) 静态血量表 → 0
            boolean zeroed = false;
            try {
                Class<?> hm = healthManagerClass;
                if (hm == null) {
                    hm = Class.forName("flashfur.omnimobs.entities.anticheat.HealthManager", false, e.getClass().getClassLoader());
                    healthManagerClass = hm;
                }
                Method g = hm.getMethod("getHealthHashMap");
                Object mapObj = g.invoke(null);
                if (mapObj instanceof Map<?, ?> m && m.containsKey(e)) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> mm = (Map<Object, Object>) m;
                    // 【CR85v】普通 put 会被 AccessChecker 栈校验静默吞掉 ⇒ 读回验证 + Unsafe 换表兜底
                    zeroed = zeroInMap(mm, e);
                    if (!zeroed) {
                        try {
                            java.lang.reflect.Field hv = hm.getDeclaredField("healthValues");
                            hv.setAccessible(true);
                            zeroed = replaceMapWithPlainUnsafe(hv, e);
                        } catch (Throwable ignored2) {
                            /* 允许：换表失败就保持旧行为 */
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            // 2) iFrames / healTimer 清 0
            try {
                Field f = findField(e.getClass(), "iFrames");
                if (f != null) {
                    f.setAccessible(true);
                    f.setInt(e, 0);
                }
            } catch (Throwable ignored) {
            }
            try {
                Field f = findField(e.getClass(), "healTimer");
                if (f != null) {
                    f.setAccessible(true);
                    f.setInt(e, 0);
                }
            } catch (Throwable ignored) {
            }

            // 3) 死亡计时拉满 + 触发它自己的死亡 tick
            try {
                Field f = findField(e.getClass(), "f_20919_");
                if (f != null) {
                    f.setAccessible(true);
                    f.setInt(e, Math.max(20, f.getInt(e)));
                }
            } catch (Throwable ignored) {
            }
            boolean invoked = false;
            try {
                Method t = findMethod(e.getClass(), "m_6153_");
                if (t != null) {
                    t.setAccessible(true);
                    t.invoke(e);
                    invoked = true;
                }
            } catch (Throwable ignored) {
            }

            // 3b) 仍是活体 → 用它的删除工具兜底一次（完整删除链：分区表/实体表/追踪器/客户端包）
            boolean still = false;
            try {
                if (e.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                    still = sl.getEntity(e.getId()) != null;
                }
            } catch (Throwable ignored) {
                still = true;
            }
            if (zeroed && (!invoked || still)) {
                try {
                    Class<?> eu = entityUtilClass;
                    if (eu == null) {
                        eu = Class.forName("flashfur.omnimobs.util.EntityUtil", false, e.getClass().getClassLoader());
                        entityUtilClass = eu;
                    }
                    Method fr = eu.getMethod("forceRemove", Entity.class, Entity.RemovalReason.class);
                    fr.invoke(null, e, Entity.RemovalReason.KILLED);
                } catch (Throwable ignored) {
                    try {
                        Class<?> er = entityRemovalUtilClass;
                        if (er == null) {
                            er = Class.forName("flashfur.omnimobs.util.EntityRemovalUtil", false, e.getClass().getClassLoader());
                            entityRemovalUtilClass = er;
                        }
                        Method de = er.getMethod("deleteEntity", Entity.class, net.minecraft.world.level.Level.class, boolean.class);
                        de.invoke(null, e, e.level(), true);
                    } catch (Throwable ignored2) {
                    }
                }
            }

            // 4) 留痕（节流 2 秒 / 实体）
            if (zeroed) {
                Long lg = LAST_LOG.get(e.getUUID());
                if (lg == null || now - lg > 2000L) {
                    LAST_LOG.put(e.getUUID(), now);
                    if (LAST_LOG.size() > 256) {
                        LAST_LOG.entrySet().removeIf(en -> en.getValue() == null || now - en.getValue() > 120_000L);
                    }
                    LOG.info("[TerminalBane] 【破防II】已清“面板外血量”→0（iFrames/healTimer 清 0、自毁链已触发）：{}", cn);
                    GuardEvents.reportThrottled("omnihealth:" + cn, "【破防II】" + cn + " 面板外血量已清零（自毁链触发）");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【CR85v · 2026-10-23】**只改血**版本：把 omnimobs 系的“面板外血量”清零，但**不触发任何自毁/删除**。
     *
     * <p>为什么需要：这个 mod 的 `BossEntity` 被它自己的 coremod 改写了
     * `getHealth / isAlive / isDeadOrDying` 三个方法的**返回值**，全部改读
     * `HealthManager._a/_b/_c`（静态弱表 `healthValues`，默认值取 `getMaxHealth()`）。
     * 因此我们写原版血量、写同步数据项、写字段指纹**统统读不回来**（本局实证：iron_golem 血恒 160），
     * 只改血模式必须先把这个表清零。
     *
     * <p>做法：**优先直接访问私有静态字段 `healthValues`**（方法可能已被 agent 类级封印成“恒返回默认”，
     * 但字段还在），失败再退 `getHealthHashMap()`；顺带清 `iFrames / healTimer`。
     * 不调用 `setHealth`（那条路有 `AccessChecker` 栈校验），也不调 death/remove。
     *
     * @return true = 至少把表/字段写动了
     */
    public static boolean zeroHealthOnly(Entity e) {
        try {
            if (e == null || BaneCore.isRealPlayer(e)) {
                return false;
            }
            String cn = e.getClass().getName();
            if (!cn.startsWith("flashfur.omnimobs")) {
                return false;
            }
            boolean zeroed = false;
            // ① 私有静态字段（绕过可能被封印的方法体）
            try {
                Class<?> hm = healthManagerClass;
                if (hm == null) {
                    hm = Class.forName("flashfur.omnimobs.entities.anticheat.HealthManager", false, e.getClass().getClassLoader());
                    healthManagerClass = hm;
                }
                java.lang.reflect.Field field = null;
                try {
                    field = hm.getDeclaredField("healthValues");
                    field.setAccessible(true);
                } catch (Throwable ignored) {
                    field = null;
                }
                Object mapObj = null;
                if (field != null) {
                    try {
                        mapObj = field.get(null);
                    } catch (Throwable ignored) {
                        mapObj = null;
                    }
                }
                if (!(mapObj instanceof Map<?, ?>)) {
                    try {
                        mapObj = hm.getMethod("getHealthHashMap").invoke(null);
                    } catch (Throwable ignored) {
                        mapObj = null;
                    }
                }
                if (mapObj instanceof Map<?, ?> m) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> mm = (Map<Object, Object>) m;
                    // 【CR85w】① 首选 entrySet().setValue：ProtectedWeakHashMap 只保护 put/remove/clear，
                    //   **没有**覆盖 entrySet ⇒ 直接改 Entry 的值可绕过 AccessChecker 栈校验。
                    zeroed = zeroViaEntry(mm, e);
                    // ② 普通 put + 读回验证（万一没被保护）
                    if (!zeroed) {
                        zeroed = zeroInMap(mm, e);
                    }
                    // ③ 最后才换表（Unsafe 写静态字段）
                    if (!zeroed && field != null) {
                        zeroed = replaceMapWithPlainUnsafe(field, e);
                    }
                    // 【CR85w】诊断（每实体一条/5 秒）：把“为什么没写进去”留证，下一局不用猜
                    try {
                        GuardEvents.reportThrottled("panelZero:" + cn + ":" + e.getUUID(),
                                "[面板血] " + cn + "｜表=" + mm.getClass().getSimpleName()
                                        + "｜entry=" + zeroed + "｜表内值=" + String.valueOf(mm.get(e))
                                        + "｜getHealth=" + trimHealth(e));
                    } catch (Throwable ignored) {
                        /* 允许：诊断失败不影响写血 */
                    }
                } else {
                    // 【CR85w】连表都拿不到：留证（字段在不在 / getHealthHashMap 是否返回 null）
                    try {
                        GuardEvents.reportThrottled("panelZeroNoMap:" + cn + ":" + e.getUUID(),
                                "[面板血·未拿表] " + cn + "｜字段=" + (field != null)
                                        + "｜表=" + (mapObj == null ? "null" : mapObj.getClass().getName())
                                        + "｜getHealth=" + trimHealth(e));
                    } catch (Throwable ignored) {
                        /* 允许：诊断失败不影响写血 */
                    }
                }
            } catch (Throwable t) {
                /* 允许：这条链整体失败也不影响其它写血路径；留一次计数便于下局定位 */
                SilentWatch.note("OmniHealthBreaker.zeroHealthOnly", t);
            }
            // ② 无敌帧 / 自回血计时清 0（否则它自己的 tick 会把血补回来）
            try {
                java.lang.reflect.Field f = findField(e.getClass(), "iFrames");
                if (f != null) {
                    f.setAccessible(true);
                    f.setInt(e, 0);
                    zeroed = true;
                }
            } catch (Throwable ignored) {
                /* 允许：没有 iFrames 字段的目标（非 omnimobs boss）跳过 */
            }
            try {
                java.lang.reflect.Field f = findField(e.getClass(), "healTimer");
                if (f != null) {
                    f.setAccessible(true);
                    f.setInt(e, 0);
                    zeroed = true;
                }
            } catch (Throwable ignored) {
                /* 允许：没有 healTimer 字段的目标跳过 */
            }
            return zeroed;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【CR85w】走 entrySet 的 Entry.setValue：不经过被 AccessChecker 保护的 put。 */
    private static boolean zeroViaEntry(Map<Object, Object> mm, Object key) {
        try {
            for (Map.Entry<Object, Object> en : mm.entrySet()) {
                if (en.getKey() == key) {
                    en.setValue(Float.valueOf(0.0F));
                    Object v = en.getValue();
                    return v instanceof Number n && n.floatValue() <= 0.0F;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：弱表迭代期间被清理是正常的 */
        }
        return false;
    }

    private static String trimHealth(Entity e) {
        try {
            if (e instanceof net.minecraft.world.entity.LivingEntity le) {
                return String.format(java.util.Locale.ROOT, "%.1f", Float.valueOf(le.getHealth()));
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就不显示 */
        }
        return "?";
    }

    /** 普通 put 并**读回验证**（防护盾表把 put 静默吞掉，返回的 value 不是证据）。 */
    private static boolean zeroInMap(Map<Object, Object> mm, Object key) {
        try {
            mm.put(key, Float.valueOf(0.0F));
            Object v = mm.get(key);
            return v instanceof Number n && n.floatValue() <= 0.0F;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【CR85v】**绕过被保护的静态血量表**：把 `HealthManager.healthValues` 这个静态字段整体换成普通
     * `WeakHashMap`（Unsafe 写静态字段，绕开 final 与类型检查），旧条目先原样复制，再把目标血放 0。
     * 之后它自己的 `put/get` 都走普通 map（不再受 AccessChecker 栈校验影响）。
     */
    private static boolean replaceMapWithPlainUnsafe(java.lang.reflect.Field field, Object key) {
        try {
            Object cur = null;
            try {
                cur = field.get(null);
            } catch (Throwable ignored) {
                /* 允许：拿不到旧表就建空表 */
            }
            java.util.WeakHashMap<Object, Object> fresh = new java.util.WeakHashMap<Object, Object>();
            if (cur instanceof Map<?, ?> m) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> mm = (Map<Object, Object>) m;
                    fresh.putAll(mm);
                } catch (Throwable ignored) {
                    /* 允许：旧表读不全就只放目标 */
                }
            }
            fresh.put(key, Float.valueOf(0.0F));
            Class<?> u = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = u.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method base = u.getMethod("staticFieldBase", java.lang.reflect.Field.class);
            java.lang.reflect.Method off = u.getMethod("staticFieldOffset", java.lang.reflect.Field.class);
            java.lang.reflect.Method putObj = u.getMethod("putObject", Object.class, long.class, Object.class);
            Object b = base.invoke(unsafe, field);
            long o = ((Long) off.invoke(unsafe, field)).longValue();
            putObj.invoke(unsafe, b, o, fresh);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修210】客户端模型残留清除：对 omnimobs 系实体调用它自家的完整删除链（含 ClientLevel 分支）。 */
    public static boolean clientDelete(Entity e) {
        try {
            if (e == null || e.level() == null) {
                return false;
            }
            String cn = e.getClass().getName();
            if (!cn.startsWith("flashfur.omnimobs")) {
                return false;
            }
            Class<?> er = entityRemovalUtilClass;
            if (er == null) {
                er = Class.forName("flashfur.omnimobs.util.EntityRemovalUtil", false, e.getClass().getClassLoader());
                entityRemovalUtilClass = er;
            }
            Method de = er.getMethod("deleteEntity", Entity.class, net.minecraft.world.level.Level.class, boolean.class);
            de.invoke(null, e, e.level(), true);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> c = type;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method findMethod(Class<?> type, String name) {
        Class<?> c = type;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredMethod(name);
            } catch (NoSuchMethodException ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }
}
