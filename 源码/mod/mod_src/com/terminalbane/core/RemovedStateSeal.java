package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityInLevelCallback;

/**
 * 【修690 A3】**死亡态硬写收尾**：目标被确认除名后，把"还活着"的残留状态按死。
 *
 * <p>借鉴通用做法 的 {@code DeathExecution.enforce}：只摘表不够，对手还能拿同一实例
 * {@code addFreshEntity} 回填。这里补四个字段/方法：
 * {@code removalReason=KILLED}、{@code dead=true}、{@code deathTime=20}、
 * {@code isAddedToWorld=false}、{@code setLevelCallback(NULL)}。
 *
 * <p>安全边界：
 * <ul>
 *   <li>只在**已确认除名**（{@code gone = removed && !stillInLevel}）后调用；</li>
 *   <li>真玩家绝不碰；假玩家可；普通玩家对象一律跳过；</li>
 *   <li>失败只记账，不影响主链；字段名同时试 SRG 与开发名；</li>
 *   <li>开关 {@link BaneConfig#removedStateSeal}（默认 true）。</li>
 * </ul>
 */
public final class RemovedStateSeal {

    /** 成功收尾次数。 */
    public static final AtomicLong SEALED = new AtomicLong();
    /** 字段/方法缺失或拒绝的次数。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private RemovedStateSeal() {
    }

    /** 对已确认除名的目标做死亡态收尾；返回 true = 至少写成一个字段。 */
    public static boolean apply(Entity target) {
        if (!BaneConfig.removedStateSeal || target == null || target.level() == null
                || target.level().isClientSide()) {
            return false;
        }
        if (target instanceof Player p && BaneCore.isRealPlayer(p)) {
            return false;
        }
        boolean changed = false;
        // 【车B-2】字段名只从 WriteSurface 取，避免各处硬编码漂移。
        changed |= setField(target, WriteSurface.REMOVAL_REASON,
                Entity.RemovalReason.KILLED);
        try {
            target.setLevelCallback(EntityInLevelCallback.NULL);
            changed = true;
        } catch (Throwable ignored) {
            /* 允许：字段写不成不影响下面的字段 */
        }
        try {
            target.onRemovedFromWorld(); // 无 SRG 名的 Forge 补丁字段；公开方法最稳
            changed = true;
        } catch (Throwable ignored) {
            /* 允许：退回反射 */
        }
        changed |= setBool(target, new String[]{"isAddedToWorld"}, false);
        // 【修1273 学外部.simpleKillEntity】断根：canUpdate=false + 判定箱归零，防复活后继续 tick/被交互。
        changed |= setBool(target, new String[]{"canUpdate"}, false);
        try {
            Field bb = find(target.getClass(), "f_19828_");
            if (bb == null) {
                bb = find(target.getClass(), "boundingBox");
            }
            if (bb != null) {
                bb.setAccessible(true);
                double x = target.getX(), y = target.getY(), z = target.getZ();
                bb.set(target, new net.minecraft.world.phys.AABB(x, y, z, x, y, z));
                changed = true;
            }
        } catch (Throwable ignored) {
            /* 允许：判定箱写不成不影响主链 */
        }
        if (target instanceof LivingEntity le) {
            changed |= setBool(le, WriteSurface.DEAD, true);
            changed |= setInt(le, WriteSurface.DEATH_TIME, 20);
        }
        if (changed) {
            SEALED.incrementAndGet();
            ActionLedger.record("removedStateSeal",
                    "死亡态收尾：" + target.getClass().getSimpleName() + " #" + target.getId());
        } else {
            SKIPPED.incrementAndGet();
        }
        return changed;
    }

    /**
     * 【修996】抹除后的**冻结**（文档清除链第 10 步）：静止 + 下坐骑 + 卸乘客，再走一遍死亡态硬写。
     * <p>只处理已确认除名的目标；失败逐项记账，不影响主链。
     */
    public static boolean freezeAfterErase(Entity target) {
        boolean changed = false;
        try {
            target.setDeltaMovement(0.0D, 0.0D, 0.0D);
            changed = true;
        } catch (Throwable ignored) {
            /* 允许：字段写不成不影响其它项 */
        }
        try {
            target.stopRiding();
            changed = true;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            for (Entity p : target.getPassengers()) {
                if (p != null) {
                    p.stopRiding();
                }
            }
            changed = true;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        changed |= apply(target);
        return changed;
    }

    private static boolean setField(Object owner, String[] names, Object value) {
        for (String name : names) {
            try {
                Class<?> type = owner.getClass();
                while (type != null && type != Object.class) {
                    try {
                        Field f = type.getDeclaredField(name);
                        f.setAccessible(true);
                        f.set(owner, value);
                        return true;
                    } catch (NoSuchFieldException ignored) {
                        type = type.getSuperclass();
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：换下一个名字 */
            }
        }
        return false;
    }

    private static boolean setBool(Object owner, String[] names, boolean value) {
        for (String name : names) {
            try {
                Field f = find(owner.getClass(), name);
                if (f != null && f.getType() == boolean.class) {
                    f.setAccessible(true);
                    f.setBoolean(owner, value);
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：换下一个名字 */
            }
        }
        return false;
    }

    private static boolean setInt(Object owner, String[] names, int value) {
        for (String name : names) {
            try {
                Field f = find(owner.getClass(), name);
                if (f != null && f.getType() == int.class) {
                    f.setAccessible(true);
                    f.setInt(owner, value);
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：换下一个名字 */
            }
        }
        return false;
    }

    private static Field find(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                /* 继续父类 */
            }
        }
        return null;
    }

    /** 自证行片段。 */
    public static String line() {
        return "死亡态收尾=" + SEALED.get() + "/跳" + SKIPPED.get();
    }

    /** 测试隔离用。 */
    public static void reset() {
        SEALED.set(0L);
        SKIPPED.set(0L);
    }
}
