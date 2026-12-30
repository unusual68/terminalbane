package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修195】**“自定义体系”破防**（攻）。
 * <p>
 * 一些“强敌”把生死与伤害规则搬进了自己的体系：血量存在自己的同步数据里（编码/加密）、
 * 伤害按比例结算、还带一层“无敌墙”冷却（打一下要等墙消）。通用处决管线（写血 0 / die / 摘除）
 * 对“壳”有效，但对“藏在自定义体系里的血量 / 无敌墙”够不着 —— 本类专门拆这两件：
 * <ol>
 *   <li>**自定义无敌墙**：目标自己类层级里 {@code int/long} 字段、名字含 {@code invulnerab / invincib}
 *       （如 {@code iInvulnerableTime}）→ 归零（拆掉“打一下要等冷却”的墙）；</li>
 *   <li>**自定义血量**：目标提供公开的 {@code ssSetHealth(float)}（配合 {@code ssGetHealth()}）这一
 *       “自定义血量 API 形状”→ 反射调用置 0（对齐它自己的编码 / 同步；随后它的 isAlive / 死亡 /
 *       掉落等**它自己的判定**都会按 0 血走）。</li>
 * </ol>
 * 边界（与全项目一致）：只扫 **mod 自己的类层级**（越界到 net.minecraft / java 就停）；玩家永远跳过；
 * 无任何具体类名 / 名单（按字段名形状与 API 形状判定）；全程 try/catch；类级缓存、0 血不重复写。
 */
public final class CustomDefenseBreaker {

    private CustomDefenseBreaker() {
    }

    private static final Field[] NO_FIELDS = new Field[0];
    private static final Object ABSENT = new Object();

    private static final Map<Class<?>, Field[]> INVULN_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Object> SS_SET_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Object> SS_GET_CACHE = new ConcurrentHashMap<>();

    /** 对目标执行“破防”。返回是否命中（改了点什么）。 */
    public static boolean strike(Entity e) {
        try {
            // 【2026-12-14 自伤放行】死亡物品持有者是真玩家，但自伤窗口内允许破其自定义防御/无敌墙。
            if (e == null || !BaneConfig.breakCustomDefense
                    || (BaneCore.isRealPlayer(e) && !SelfKillPass.active(e))) {
                return false;
            }
            // 【第32轮修207】减压：同一目标 800ms 内只破防一次
            if (!Suppressor.rateLimit("cdb:" + e.getUUID(), 800L)) {
                return false;
            }
            int inv = zeroInvuln(e);
            boolean hp = zeroCustomHealth(e);
            boolean dataRev = false;
            // 【第32轮修199】对方还会把目标“数据类”换掉（Safe/Hurt 子类）→ 一并换回
            try {
                if (e instanceof net.minecraft.world.entity.LivingEntity le199
                        && le199.getEntityData().getClass() != net.minecraft.network.syncher.SynchedEntityData.class) {
                    com.terminalbane.core.BaneGuard.tryUnswap(le199.getEntityData(),
                            net.minecraft.network.syncher.SynchedEntityData.class);
                    dataRev = true;
                }
            } catch (Throwable ignored) {
            }
            if (inv > 0 || hp || dataRev) {
                GuardEvents.reportThrottled("break195:" + e.getClass().getName(),
                        "【破防】已压制自定义防御（" + (inv > 0 ? "无敌墙×" + inv : "")
                                + (inv > 0 && (hp || dataRev) ? "，" : "") + (hp ? "自定义血量→0" : "")
                                + ((inv > 0 || hp) && dataRev ? "，" : "") + (dataRev ? "数据类换回" : "") + "）");
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【第32轮修199】目标是否提供“自定义血量 API”（ssSetHealth(float)）—— 供“复活型目标”判据用。 */
    public static boolean hasCustomHealth(Entity e) {
        try {
            return e != null && cachedMethod(SS_SET_CACHE, e.getClass(), "ssSetHealth", float.class) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 只扫“mod 自己的类层级”。 */
    private static boolean ours(Class<?> c) {
        if (c == null) {
            return false;
        }
        String n = c.getName();
        return !(n.startsWith("net.minecraft") || n.startsWith("java") || n.startsWith("jdk")
                || n.startsWith("sun") || n.startsWith("com.mojang") || n.startsWith("org.spongepowered"));
    }

    /** 命中的“无敌墙”字段（类级缓存）。 */
    private static Field[] invulnFields(Class<?> cls) {
        try {
            Field[] cached = INVULN_CACHE.get(cls);
            if (cached != null) {
                return cached;
            }
            List<Field> out = new ArrayList<>();
            for (Class<?> c = cls; ours(c) && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        Class<?> t = f.getType();
                        if (t != int.class && t != long.class) {
                            continue;
                        }
                        String n = f.getName();
                        if (n.startsWith("f_")) {
                            continue; // 原版 SRG 字段（原版无敌帧另有处理）
                        }
                        String low = n.toLowerCase(Locale.ROOT);
                        if (low.contains("invulnerab") || low.contains("invincib")) {
                            f.setAccessible(true);
                            out.add(f);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            Field[] arr = out.isEmpty() ? NO_FIELDS : out.toArray(new Field[0]);
            INVULN_CACHE.put(cls, arr);
            return arr;
        } catch (Throwable t) {
            return NO_FIELDS;
        }
    }

    /** ① 无敌墙归零。 */
    private static int zeroInvuln(Entity e) {
        int n = 0;
        try {
            for (Field f : invulnFields(e.getClass())) {
                try {
                    if (f.getType() == int.class) {
                        if (f.getInt(e) != 0) {
                            f.setInt(e, 0);
                            n++;
                        }
                    } else {
                        if (f.getLong(e) != 0L) {
                            f.setLong(e, 0L);
                            n++;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 类级方法缓存（含继承的公开方法；找不到用 ABSENT 负缓存）。 */
    private static Method cachedMethod(Map<Class<?>, Object> cache, Class<?> cls, String name, Class<?>... params) {
        Object v = cache.get(cls);
        if (v == null) {
            try {
                Method m = cls.getMethod(name, params);
                m.setAccessible(true);
                v = m;
            } catch (Throwable ignored) {
                v = ABSENT;
            }
            cache.put(cls, v);
        }
        return v == ABSENT ? null : (Method) v;
    }

    /** ② 自定义血量归零（按“API 形状”：ssSetHealth(float) [+ ssGetHealth()]）。 */
    private static boolean zeroCustomHealth(Entity e) {
        try {
            Class<?> cls = e.getClass();
            Method set = cachedMethod(SS_SET_CACHE, cls, "ssSetHealth", float.class);
            if (set == null) {
                return false;
            }
            Method get = cachedMethod(SS_GET_CACHE, cls, "ssGetHealth");
            if (get != null) {
                try {
                    Object cur = get.invoke(e);
                    if (cur instanceof Float f && f <= 0.0F) {
                        return false; // 已经是 0：无需重复写（节流用）
                    }
                } catch (Throwable ignored) {
                }
            }
            set.invoke(e, 0.0F);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
