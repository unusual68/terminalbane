package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Random;

/**
 * 【CR85b · 取长补短】**砧板之剑右键动作**（反编译 `EndlessChaos.ManaitaSwordGod` 复刻）。
 *
 * <p>原版动作（`ManaitaSwordGod.m_7203_`）：
 * <ol>
 *   <li>以玩家为中心随机召唤 80 道彩虹闪电（半径 5～65，纯视觉）；</li>
 *   <li>遍历**整个维度**的实体，跳过玩家 / 彩虹闪电，逐个强杀；</li>
 *   <li>潜行时额外掉战利品；</li>
 *   <li>把 150 格内的掉落物吸到玩家脚下；</li>
 *   <li>进入 BLOCK 使用姿态（`UseAnim.BLOCK`，时长 MAX）。</li>
 * </ol>
 *
 * <p>本类只复刻“右键清场 + 吸物品 + 闪电演出”；**跳过玩家/自家实体/掉落物/经验球**，
 * 并加每 tick 时间预算，避免一次右键把服务端卡死。真正的“掉落加成”未复刻（会与 KillFinish 的掉落链打架）。
 *
 * <p>开关：`swordManaitaRightClick`（默认开）；闪电数/预算可配。
 */
public final class SwordPurge {

    private static final Random RNG = new Random();

    private SwordPurge() {
    }

    /**
     * 右键清场。
     *
     * @return 实际处理的实体数
     */
    public static int purge(ServerPlayer player, boolean sneaking) {
        if (player == null) {
            return 0;
        }
        try {
            ServerLevel level = player.serverLevel();
            if (level == null) {
                return 0;
            }
            int bolts = Math.max(0, Math.min(200, BaneConfig.swordManaitaBolts));
            for (int i = 0; i < bolts; i++) {
                try {
                    double angle = RNG.nextDouble() * Math.PI * 2.0D;
                    double distance = 5.0D + RNG.nextDouble() * 60.0D;
                    double x = player.getX() + Math.cos(angle) * distance;
                    double z = player.getZ() + Math.sin(angle) * distance;
                    LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
                    if (bolt == null) {
                        continue;
                    }
                    bolt.setVisualOnly(true);
                    bolt.moveTo(x, player.getY(), z);
                    level.addFreshEntity(bolt);
                } catch (Throwable t) {
                    SilentWatch.note("SwordPurge.bolt", t);
                }
            }

            long deadline = System.nanoTime()
                    + Math.max(0, Math.min(200, BaneConfig.swordManaitaBudgetMs)) * 1_000_000L;
            int n = 0;
            List<Entity> all = StoragePurger.copyAll(level.getAllEntities());
            for (Entity e : all) {
                if (e == null || e == player || e.isRemoved()) {
                    continue;
                }
                if (e instanceof Player || e instanceof ItemEntity || e instanceof ExperienceOrb
                        || e instanceof LightningBolt) {
                    continue;
                }
                // 自家傀儡 / 自研闪电 / 自家实体绝不进清场
                if (ClassOrigin.isSelfClass(e.getClass())) {
                    continue;
                }
                if (System.nanoTime() > deadline) {
                    ActionLedger.record("manaitaBudget", "右键清场达到时间预算，剩余目标留给下一次");
                    break;
                }
                try {
                    if (BaneCore.execute(e, player)) {
                        n++;
                    }
                } catch (Throwable t) {
                    SilentWatch.note("SwordPurge.kill", t);
                }
            }

            attractItems(level, player);
            ActionLedger.record("manaitaRightClick",
                    "砧板右键：闪电 " + bolts + " 道 · 清除 " + n + " 个目标"
                            + (sneaking ? "（潜行：掉落加成未复刻）" : ""));
            return n;
        } catch (Throwable t) {
            SilentWatch.note("SwordPurge.purge", t);
            return 0;
        }
    }

    /** 把 150 格内的掉落物吸到玩家脚下（照 `ManaitaSwordGod.attractItems`）。 */
    private static void attractItems(ServerLevel level, ServerPlayer player) {
        try {
            double range = Math.max(8.0D, Math.min(256.0D, BaneConfig.swordManaitaAttractRange));
            List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class,
                    player.getBoundingBox().inflate(range));
            Vec3 pos = player.position();
            for (ItemEntity item : items) {
                try {
                    item.setPos(pos.x, pos.y, pos.z);
                    item.setDeltaMovement(Vec3.ZERO);
                    item.setNoGravity(true);
                    item.setPickUpDelay(0);
                } catch (Throwable t) {
                    SilentWatch.note("SwordPurge.attract", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordPurge.attractAll", t);
        }
    }

    public static String line() {
        return "砧板右键=" + (BaneConfig.swordManaitaRightClick ? "ON" : "OFF")
                + "/" + BaneConfig.swordManaitaBolts + " 道";
    }
}
