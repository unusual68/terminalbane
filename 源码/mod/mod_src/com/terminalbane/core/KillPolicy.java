package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【20261218 · 加强计划 P0-1】KillPolicy：把"打谁、用哪条链"从各个触发回调里散落的
 * {@code instanceof} 收束到一处，作为触发层→执行层→验证层共用的模式判定。
 *
 * <p>四种模式（与 viberule 定义对齐）：<br>
 * - NORMAL_DEATH：普通生物走正常死亡链（血量三条读法归零即可，允许实体随后被移除）;<br>
 * - ERASE：异常实体、非生物、已列入 ERASED 清单的目标走清除链（要求端到端查无此实体）;<br>
 * - HYBRID：默认混合链——先正常死亡，不达标再清除，验证器接受"三条血归零"或"已消失"任一;<br>
 * - IGNORE：受保护目标（真玩家、受守护实体、PROTECTED 状态）一律不碰。</p>
 */
public final class KillPolicy {

    public enum KillMode {
        NORMAL_DEATH,
        ERASE,
        HYBRID,
        IGNORE
    }

    private KillPolicy() {
    }

    /** 目标模式判定：状态分类优先于实体类型。 */
    public static KillMode choose(Entity target) {
        try {
            if (target == null) {
                return KillMode.IGNORE;
            }
            if (target.level() == null || target.level().isClientSide()) {
                return KillMode.IGNORE;
            }
            if (ProtectionService.isProtected(target)) {
                return KillMode.IGNORE;
            }
            if (KillStateTable.isErased(target)) {
                return KillMode.ERASE;
            }
            if (target instanceof Player p) {
                // 非真玩家（假玩家/壳）不是受保护对象，走清除链
                return BaneCore.isRealPlayer(p) ? KillMode.IGNORE : KillMode.ERASE;
            }
            if (target instanceof LivingEntity) {
                return KillMode.HYBRID;
            }
            return KillMode.ERASE;
        } catch (Throwable t) {
            SilentWatch.note("KillPolicy.choose", t);
            return KillMode.IGNORE;
        }
    }

    public static boolean allowsKill(KillMode mode) {
        return mode != null && mode != KillMode.IGNORE;
    }

    public static boolean acceptsLivingDead(KillMode mode) {
        return mode == KillMode.NORMAL_DEATH || mode == KillMode.HYBRID;
    }

    public static boolean requiresGone(KillMode mode) {
        return mode == KillMode.ERASE;
    }

    public static String describe(Entity target) {
        return "模式=" + choose(target);
    }
}
