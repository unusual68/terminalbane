package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1248 · 通用做法】深层移除覆盖（补强"移除被架空"的目标）。
 *
 * <p>参考通用实现中的 RemovalTechniques /
 * EntityRemovalCallbacks / RemovalTechniques.fastRemoveEntry 思路，移植为纯反射 + 标准 API：
 * 不抢 Instrumentation、不用 Unsafe。
 *
 * <p>三路：
 * <ol>
 *   <li><b>全 RemovalReason 回调</b>：对每个原版 RemovalReason 调 levelCallback.onRemove(reason)，
 *       对付"某个 reason 被对手空实现"的情况；</li>
 *   <li><b>levelCallback.onRemove 直调</b>：绕过 setRemoved 覆写，直接对当前回调触发移除通知；</li>
 *   <li><b>fastutil 槽位删除</b>：对 byId/byUuid 表用 find/removeEntry/shiftKeys 反射删（绕过被覆写的 remove）。</li>
 * </ol>
 *
 * <p>安全边界：只在已确认除名后调用（与 RemovedStateSeal.freezeAfterErase 同层）；真玩家绝不碰；
 * 每路独立 try/catch 计数；开关 {@link BaneConfig#deepRemovalCoverage}。
 * 已有 {@link StoragePurger} 负责实体表/段手术，本类只补它没做的"回调 + 槽位"两件事。
 */
public final class DeepRemovalCoverage {

    public static final AtomicLong REASON_CALLS = new AtomicLong();
    public static final AtomicLong CALLBACK_CALLS = new AtomicLong();
    public static final AtomicLong SLOT_REMOVES = new AtomicLong();
    /** 【修1272】摘表后核验仍在表 ⇒ 重摘次数（治"摘完又被重建回表"）。 */
    public static final AtomicLong REPURGES = new AtomicLong();

    /** 对已确认除名的非玩家目标做深层移除收尾。 */
    public static boolean apply(Entity target) {
        if (!BaneConfig.deepRemovalCoverage || target == null || target.level() == null
                || target.level().isClientSide()) {
            return false;
        }
        if (target instanceof net.minecraft.world.entity.player.Player
                && !AttackScope.isAttackTarget(target)) {
            return false; // 非攻击目标：玩家不碰；【只排除自己】显式攻击目标除外
        }
        boolean any = false;
        try {
            any |= allReasonCallbacks(target);
        } catch (Throwable t) {
            SilentWatch.count("DeepRemovalCoverage.reason", t);
        }
        try {
            any |= directLevelCallback(target);
        } catch (Throwable t) {
            SilentWatch.count("DeepRemovalCoverage.callback", t);
        }
        try {
            any |= fastutilSlots(target);
        } catch (Throwable t) {
            SilentWatch.count("DeepRemovalCoverage.slots", t);
        }
        // 【修1272】移除闭环：核验仍在表 ⇒ 同步重摘一轮（治"摘完被实例表/守护线程重建回表"）。
        try {
            any |= verifyAndRepurge(target);
        } catch (Throwable t) {
            SilentWatch.count("DeepRemovalCoverage.repurge", t);
        }
        return any;
    }

    /** 每实体重摘上限，防对手无限重建导致本方法自旋。 */
    private static final int REPURGE_MAX = 3;
    private static final java.util.Map<Integer, Integer> REPURGE_COUNT =
            new java.util.concurrent.ConcurrentHashMap<Integer, Integer>();

    /**
     * 【修1272 学外部 killEntity 的"摘表+通知+重摘"闭环】StoragePurger 摘表后立刻世界核验：
     * 若实体仍在表（被 外部实例表/守护线程重建），再 purge 一轮并计数。带每实体上限防自旋。
     */
    private static boolean verifyAndRepurge(Entity e) {
        if (!BaneConfig.superStyleRemovalLoop || e == null || !(e.level() instanceof net.minecraft.server.level.ServerLevel sl)) {
            return false;
        }
        int key = System.identityHashCode(e);
        Integer prev = REPURGE_COUNT.get(key);
        int used = prev == null ? 0 : prev.intValue();
        if (used >= REPURGE_MAX) {
            return false;
        }
        try {
            if (!com.terminalbane.core.ObjectIdentityPurge.verifyGoneFast(sl, e)) {
                // 仍在表 ⇒ 再摘一轮
                com.terminalbane.core.StoragePurger.purge(sl, e);
                REPURGE_COUNT.put(key, Integer.valueOf(used + 1));
                REPURGES.incrementAndGet();
                return true;
            }
            REPURGE_COUNT.remove(key);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 路径1：对每个 RemovalReason 触发一次 onRemove 回调（对付某 reason 被空实现）。 */
    private static boolean allReasonCallbacks(Entity e) {
        EntityInLevelCallback cb = callbackOf(e);
        if (cb == null || cb == EntityInLevelCallback.NULL) {
            return false;
        }
        int n = 0;
        for (Entity.RemovalReason r : Entity.RemovalReason.values()) {
            try {
                cb.onRemove(r);
                n++;
            } catch (Throwable ignored) {
            }
        }
        if (n > 0) {
            REASON_CALLS.addAndGet(n);
        }
        return n > 0;
    }

    /** 路径2：直接调当前回调的 onRemove(当前 reason)，绕过 setRemoved 覆写。 */
    private static boolean directLevelCallback(Entity e) {
        EntityInLevelCallback cb = callbackOf(e);
        if (cb == null || cb == EntityInLevelCallback.NULL) {
            return false;
        }
        try {
            Entity.RemovalReason reason = e.getRemovalReason();
            if (reason == null) {
                reason = Entity.RemovalReason.KILLED;
            }
            // mojmap: onRemove；运行期 srg 名 m_142472_ —— 用反射兼容两种环境
            try {
                Method m = cb.getClass().getMethod("onRemove", Entity.RemovalReason.class);
                m.setAccessible(true);
                m.invoke(cb, reason);
            } catch (Throwable srgFallback) {
                Method m = cb.getClass().getMethod("m_142472_", Entity.RemovalReason.class);
                m.setAccessible(true);
                m.invoke(cb, reason);
            }
            CALLBACK_CALLS.incrementAndGet();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 路径3：对实体存储里的 fastutil Int2ObjectMap 做原生槽位删除（绕过被覆写的 remove）。 */
    private static boolean fastutilSlots(Entity e) {
        int n = 0;
        int id = e.getId();
        try {
            // 从 level 及其实体管理器里找 Int2ObjectMap（byId 槽），不依赖具体 API 名。
            java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            java.util.ArrayDeque<Object> q = new java.util.ArrayDeque<>();
            q.add(e.level());
            int depth = 0;
            while (!q.isEmpty() && depth++ < 12 && n < 4) {
                Object cur = q.poll();
                if (cur == null || seen.contains(cur)) {
                    continue;
                }
                seen.add(cur);
                for (Field f : fieldsOf(cur.getClass())) {
                    Object v;
                    try {
                        f.setAccessible(true);
                        v = f.get(cur);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (v == null) {
                        continue;
                    }
                    String cn = v.getClass().getName();
                    if (cn.contains("Int2Object") && cn.contains("OpenHashMap")) {
                        // fastutil Int2ObjectMap：尝试 find/removeEntry/shiftKeys(int)
                        try {
                            Method find = v.getClass().getMethod("find", int.class);
                            Object entry = find.invoke(v, id);
                            if (entry != null) {
                                try {
                                    v.getClass().getMethod("removeEntry", int.class).invoke(v, id);
                                } catch (Throwable ignored2) {
                                    v.getClass().getMethod("shiftKeys", int.class).invoke(v, id);
                                }
                                n++;
                            }
                            continue; // 已处理这个 map，不再下钻它
                        } catch (Throwable ignored) {
                        }
                    }
                    // 继续下钻实体管理器/storage
                    String fn = f.getName().toLowerCase(java.util.Locale.ROOT);
                    if (!cn.startsWith("java.") && !cn.startsWith("net.minecraft.")
                            && (fn.contains("entity") || fn.contains("storage") || fn.contains("section")
                            || fn.contains("lookup") || fn.contains("manager"))) {
                        q.add(v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (n > 0) {
            SLOT_REMOVES.addAndGet(n);
        }
        return n > 0;
    }

    /** 取实体的 levelCallback（mojmap levelCallback / srg f_146801_）。 */
    private static EntityInLevelCallback callbackOf(Entity e) {
        try {
            // 优先用公开/反射字段
            for (String name : new String[]{"levelCallback", "f_146801_"}) {
                try {
                    Field f = findField(e.getClass(), name);
                    if (f != null) {
                        f.setAccessible(true);
                        Object v = f.get(e);
                        if (v instanceof EntityInLevelCallback cb) {
                            return cb;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field[] fieldsOf(Class<?> c) {
        try {
            return c.getDeclaredFields();
        } catch (Throwable t) {
            return new Field[0];
        }
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static String line() {
        return "深移除=因" + REASON_CALLS.get() + "/回调" + CALLBACK_CALLS.get()
                + "/槽" + SLOT_REMOVES.get() + "/重摘" + REPURGES.get();
    }
}
