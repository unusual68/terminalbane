package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 【修755】点名 tick 冻结：由 EntityTickGate/LivingEntityTickGate/ServerPlayerTimeStop 读取。 */
public final class TimeStop {
    private static final Map<UUID, Long> FROZEN = new ConcurrentHashMap<>();

    private TimeStop() {}

    /**
     * 【修858】**按对象引用**的冻结表（抗"冻结期间改 UUID 解冻"）。
     *
     * <p>与 {@code HealthTakeover.PINNED_OBJ} 同一个教训：只按 UUID 记，对方一次 {@code setUUID} 就能脱身。
     */
    // 【修1028 · P3】强引用会永久钉住被移除实体（旧对象表只在查询时清理）⇒ 换弱引用；
    //   键用对象身份（WeakHashMap 用 equals，Entity 未覆写 equals ⇒ 等价于引用身份）。
    private static final java.util.Map<Entity, Long> FROZEN_OBJ =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Entity, Long>());

    public static void freeze(Entity e, long ms) {
        if (e == null || !BaneConfig.timeStopEnabled) return;
        long until = TrustedClock.monoMillis() + Math.max(250L, ms);
        FROZEN.put(e.getUUID(), until);
        FROZEN_OBJ.put(e, Long.valueOf(until));
        if (FROZEN.size() > 512) FROZEN.clear();
    }

    /**
     * 【修867】**区域冻结**：以 center 为球心、radius 为半径，把范围内所有实体一起冻住。
     *
     * <p>与单目标 {@link #freeze} 的区别：一次调用就把"一片战场"停住，不用逐个点。
     * 半径按**球体**算（用距离平方比较，避免 sqrt）。
     */
    public static int freezeArea(net.minecraft.world.entity.Entity center, double radius, long ms) {
        if (center == null || !BaneConfig.timeStopEnabled || center.level() == null) {
            return 0;
        }
        int n = 0;
        double r2 = radius * radius;
        try {
            for (net.minecraft.world.entity.Entity e : center.level().getEntities(center,
                    center.getBoundingBox().inflate(radius + 8.0D), x -> x != center)) {
                if (e.distanceToSqr(center) <= r2) {
                    // 【修916】范围冻结不碰 Player（真玩家/假玩家一律跳过；我方裸靶可以冻）
                    if (e instanceof net.minecraft.world.entity.player.Player
                            && !EntityRole.isBare(e)) {
                        continue;
                    }
                    freeze(e, ms);
                    n++;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：单个失败不影响其它 */
        }
        return n;
    }

    public static boolean isFrozen(Entity e) {
        if (e == null || !BaneConfig.timeStopEnabled) return false;
        // 【修858】先查对象引用（抗改 UUID）
        Long byObj = FROZEN_OBJ.get(e);
        if (byObj != null) {
            if (byObj.longValue() >= TrustedClock.monoMillis()) {
                return true;
            }
            FROZEN_OBJ.remove(e);
        }
        Long until = FROZEN.get(e.getUUID());
        if (until == null) return false;
        if (until < TrustedClock.monoMillis()) {
            FROZEN.remove(e.getUUID());
            return false;
        }
        return true;
    }

    public static boolean any() {
        if (!BaneConfig.timeStopEnabled) return false;
        long now = TrustedClock.monoMillis();
        FROZEN.entrySet().removeIf(en -> en.getValue() == null || en.getValue() < now);
        // 【修1028 · P3】对象冻结表也要清过期项（否则弱表里过期 Long 条目长期占位）
        try {
            FROZEN_OBJ.entrySet().removeIf(en -> en.getValue() == null || en.getValue() < now);
        } catch (Throwable t) {
            SilentWatch.note("TimeStop.anyPurgeObj", t);
        }
        return !FROZEN.isEmpty();
    }

    public static int count() {
        any();
        return FROZEN.size();
    }

    public static String line() {
        return "tick冻结=" + count();
    }
}
