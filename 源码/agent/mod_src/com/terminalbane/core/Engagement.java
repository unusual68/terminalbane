package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 【本局修复】玩家主动交战记录。
 *
 * <p>问题：{@link OpponentLedger#isOpponent(Entity)} 只要类名进过旧台账，且实体满足
 * “存活 ≥100 tick + Mob 有目标”，就会被 {@link EntityPressure} 自动清血、被 tick 冻结。
 * 玩家刚刷出的超级史蒂夫（几秒后就满足条件）因此在自己没动手的情况下自动死亡。
 *
 * <p>修法：把“算不算对手”再加一道<b>玩家主动出手</b>门槛——只有玩家用剑/全返回控制器/清场
 * 真正命中过、或处决链处理过的实体才登记为已交战。新生成、玩家未动手的实体不再被自动处理。
 * 该名单只存在内存中（按 UUID），世界重开后自然清空，不落盘。
 */
public final class Engagement {

    /** 上限：避免长时间挂机积累过多 UUID；满员按最久未访问淘汰。 */
    private static final int MAX = 4096;

    private static final Map<UUID, Long> ENGAGED =
            Collections.synchronizedMap(new LinkedHashMap<UUID, Long>(256, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<UUID, Long> eldest) {
                    return size() > MAX;
                }
            });

    private Engagement() {
    }

    /**
     * 标记实体已被玩家主动交战（服务端调用；客户端实体不记）。
     * 只在玩家出手的入口调用：剑左键/挥剑判定/右键全维清除/全返回控制器/处决链。
     */
    public static void mark(Entity e) {
        try {
            if (e == null || e.level() == null || e.level().isClientSide()) {
                return;
            }
            UUID id = e.getUUID();
            if (id != null) {
                ENGAGED.put(id, Long.valueOf(TrustedClock.monoMillis()));
            }
        } catch (Throwable ignored) {
            /* 记录失败最多让该实体保持“未交战”，不连累出手 */
        }
    }

    /** 该实体本局是否已被玩家主动交战过。 */
    public static boolean isEngaged(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            UUID id = e.getUUID();
            return id != null && ENGAGED.containsKey(id);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 清空（世界卸载/测试用）。 */
    public static void clear() {
        try {
            ENGAGED.clear();
        } catch (Throwable ignored) {
        }
    }

    /** 诊断用：当前已交战实体数。 */
    public static int size() {
        return ENGAGED.size();
    }
}
