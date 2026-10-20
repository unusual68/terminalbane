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
                    mm.put(e, 0.0F);
                    zeroed = true;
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
