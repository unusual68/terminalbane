package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【20261218 · 加强计划 P0-4】PROTECTED 五层防御统一入口：分类层→事件层→方法层→同步数据层→周期修复层
 * 共用的判据与登记口。
 *
 * <p>本类只做 facade（门面）：具体拦截仍由 {@link DefensePolicy}/{@link DeathItemGuard} 等既有防线执行，
 * 这里不复制第二套规则，避免出现"两处判定不一致"的老毛病。</p>
 */
public final class ProtectionService {

    private ProtectionService() {
    }

    /** 统一受保护分类：PROTECTED 状态位、受守护实体、真玩家、死亡保护玩家。 */
    public static boolean isProtected(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            // 【只排除自己】正在被我方显式攻击的目标不享受玩家/守护/盟友保护豁免。
            if (AttackScope.isAttackTarget(e)) {
                return false;
            }
            if (KillStateTable.isProtected(e)) {
                return true;
            }
            if (DefensePolicy.isGuarded(e)) {
                return true;
            }
            if (e instanceof Player p) {
                if (BaneCore.isRealPlayer(p)) {
                    return true;
                }
                try {
                    if (DeathItemGuard.protectedPlayer(p)) {
                        return true;
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ProtectionService.protectedPlayer", t);
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.isProtected", t);
            return false;
        }
    }

    /** 登记受保护实体：既有守护名单 + PROTECTED 状态位（与同 UUID 的 ERASED 互斥，后者被覆盖）。 */
    public static void protect(Entity e, String kind) {
        try {
            if (e == null) {
                return;
            }
            DefensePolicy.registerGuarded(e, kind);
            KillStateTable.markProtected(e, kind);
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.protect", t);
        }
    }

    /** 事件层判决：这次对玩家的伤害是否应取消（委托 DefensePolicy/CombatPolicy，无第二套判据）。 */
    public static boolean blockDamage(Player p) {
        try {
            return DefensePolicy.allowsDamageBlock(p);
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.blockDamage", t);
            return false;
        }
    }

    /** 事件层判决：这次死亡事件是否应取消。 */
    public static boolean blockDeath(Player p) {
        try {
            return DefensePolicy.allowsDeathBlock(p);
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.blockDeath", t);
            return false;
        }
    }

    /** 方法层判决：移除请求是否应拒绝。 */
    public static boolean blockRemoval(Entity e, String where) {
        try {
            return DefensePolicy.blockRemoval(e, where);
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.blockRemoval", t);
            return false;
        }
    }

    /** 方法层判决：血量写入是否应拒绝。 */
    public static boolean blockHealthWrite(Entity e, float newValue) {
        try {
            return DefensePolicy.blockHealthWrite(e, newValue);
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.blockHealthWrite", t);
            return false;
        }
    }

    /** 同步数据层判决：实体数据项写入是否应拒绝。 */
    public static boolean blockDataWrite(Entity e, Object key, Object value) {
        try {
            return DefensePolicy.blockDataWrite(e, key, value);
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.blockDataWrite", t);
            return false;
        }
    }

    /** 周期幂等修复：刷新受保护分类状态；返回本轮重标/清理条目数。 */
    public static int maintenance(MinecraftServer server) {
        int changed = 0;
        try {
            if (server == null) {
                return 0;
            }
            for (ServerLevel lv : server.getAllLevels()) {
                if (lv == null) {
                    continue;
                }
                for (Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                    if (e == null) {
                        continue;
                    }
                    boolean mark = DefensePolicy.isGuarded(e)
                            || (e instanceof Player p && (BaneCore.isRealPlayer(p) || DeathItemGuard.protectedPlayer(p)));
                    if (mark && !KillStateTable.isProtected(e)) {
                        KillStateTable.markProtected(e, DefensePolicy.isGuarded(e) ? "guarded" : "player");
                        changed++;
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ProtectionService.maintenance", t);
        }
        return changed;
    }

    public static String line() {
        return "保护=" + KillStateTable.protectedCount() + "/" + KillStateTable.line();
    }
}
