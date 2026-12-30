package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;

/**
 * 【车45FE-H · 修625】掉落物 / 经验「亲取」兜底。
 *
 * <p><b>为什么需要</b>（2026-10-04 实机）：用户报「掉落物和经验都捡不了」。
 * 原版的拾取是**玩家 tick 用 AABB 扫“分区多值索引”**找附近实体（`ItemEntity.playerTouch` /
 * `ExperienceOrb.playerTouch`），而本工程现场的分区账本长期错位
 * （`Entity ... wasn't found in section ... (moving to ...)` 连刷）⇒ **扫不到 ⇒ 踩过去也捡不起来**。
 *
 * <p><b>做法</b>：不依赖分区扫描 —— 直接遍历 `ServerLevel.getAllEntities()` 快照，挑出**玩家 1.25 格内**的
 * `ItemEntity`（且不在拾取冷却）与 `ExperienceOrb`，替原版调一次 `playerTouch(player)`。
 * 语义与原版一致（原版就是这么收的），只是换了“怎么找到它”。
 *
 * <p>节流：全局 500ms 一轮；开关 `pickupHeal`（默认开）。
 */
public final class PickupHeal {

    /** 亲取次数（自证）。 */
    public static final java.util.concurrent.atomic.AtomicLong PICKED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1283】被强行清掉"卡住的拾取延迟"的次数（自证）。 */
    public static final java.util.concurrent.atomic.AtomicLong DELAY_CLEARED =
            new java.util.concurrent.atomic.AtomicLong();

    private static long last = 0L;
    /** 【perf653】每 4 轮（≈2s）做一次全量兜底：AABB 查的是分区索引，索引坏时亲取会失效。 */
    private static long rounds;

    private PickupHeal() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "亲取=" + PICKED.get() + "/去延" + DELAY_CLEARED.get();
    }

    /** 由服务端 tick 调用（内部自带 500ms 节流）。 */
    public static void tick(MinecraftServer server, long now) {
        try {
            if (!BaneConfig.pickupHeal || server == null) {
                return;
            }
            if (now - last < 500L) {
                return;
            }
            last = now;
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    java.util.List<net.minecraft.server.level.ServerPlayer> players =
                            new java.util.ArrayList<net.minecraft.server.level.ServerPlayer>(lv.players());
                    if (players.isEmpty()) {
                        continue;
                    }
                    // 【perf653】快路径：对每个玩家做 1.25 格 AABB 查询，只碰附近 ItemEntity/ExperienceOrb。
                    //   ⚠ 本类治的是「分区索引错位 ⇒ 原版 AABB 扫不到」——索引坏了快路径也会扫不到。
                    //   所以每 4 轮（≈2s）走一次原来的 getAllEntities() 全量兜底；两条路径共用
                    //   tryPickup()（精确 distanceToSqr + hasPickUpDelay 判据完全相同）。
                    boolean fullFallback = (++rounds % 4L == 0L);
                    if (fullFallback) {
                        for (Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                            for (net.minecraft.server.level.ServerPlayer sp : players) {
                                tryPickup(e, sp, lv);
                            }
                        }
                    } else {
                        for (net.minecraft.server.level.ServerPlayer sp : players) {
                            try {
                                if (sp == null || sp.isRemoved() || sp.level() != lv) {
                                    continue;
                                }
                                net.minecraft.world.phys.AABB box = sp.getBoundingBox().inflate(1.25D);
                                for (ItemEntity ie : lv.getEntitiesOfClass(ItemEntity.class, box)) {
                                    tryPickup(ie, sp, lv);
                                }
                                for (ExperienceOrb orb : lv.getEntitiesOfClass(ExperienceOrb.class, box)) {
                                    tryPickup(orb, sp, lv);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修1285·定因】贴脸收不走的原因，每 5 秒一条（不刷屏）。 */
    private static void diag(String why, net.minecraft.server.level.ServerPlayer sp, Entity e) {
        try {
            GuardEvents.reportThrottled("pickupDiag1285", "[修1285 拾取定因] 贴脸却收不走：" + why
                    + "｜物=" + e.getType() + "｜pos=" + ((int) e.getX()) + "," + ((int) e.getY()) + "," + ((int) e.getZ())
                    + "｜玩家tick冻结=" + (com.terminalbane.core.TimeStop.isFrozen(sp)
                    || com.terminalbane.core.TimeStall.isFrozen(sp)));
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 【perf653】两条路径共用：只对 1.25 格内、未移除、未在拾取冷却的 item/orb 调 playerTouch。 */
    private static void tryPickup(Entity e, net.minecraft.server.level.ServerPlayer sp, ServerLevel lv) {
        try {
            if (e == null || sp == null || e.isRemoved() || sp.isRemoved()
                    || e.level() != lv || sp.level() != lv) {
                return;
            }
            if (sp.distanceToSqr(e) > 1.25D * 1.25D) {
                return;
            }
            if (e instanceof ItemEntity ie) {
                // 【修1285·定因】贴脸却收不走时，把"为什么"只讲一次（5 秒节流）：
                //   拾取延迟 / 已 removed / 玩家被时停冻结 / playerTouch 无效 —— 四种原因分得清。
                if (ie.hasPickUpDelay()) {
                    // 【修1283】玩家已经贴脸（≤1 格）却还带拾取延迟 ⇒ 这只物品根本没在 tick
                    //   （分区账本错位 / 被冻结 ⇒ pickupDelay 永远减不到 0），原版和亲取都会一直跳过它。
                    //   0.5 秒的"防瞬间拾取"只是观感，这里直接清零再收。
                    if (sp.distanceToSqr(e) <= 1.0D) {
                        try {
                            ie.setPickUpDelay(0);
                            DELAY_CLEARED.incrementAndGet();
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                    }
                    if (ie.hasPickUpDelay()) {
                        diag("拾取延迟未归零（清过 0 仍为 true ⇒ 物品没在 tick）", sp, e);
                        return;
                    }
                }
                boolean frozen = false;
                try {
                    frozen = com.terminalbane.core.TimeStop.isFrozen(sp)
                            || com.terminalbane.core.TimeStall.isFrozen(sp);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                ie.playerTouch(sp);
                if (!ie.isRemoved() && sp.distanceToSqr(ie) <= 1.0D) {
                    diag("playerTouch 后仍在（时停冻结玩家=" + frozen + "｜背包add未接受或入口被取消）", sp, e);
                }
            } else if (e instanceof ExperienceOrb orb) {
                orb.playerTouch(sp);
            } else {
                return;
            }
            PICKED.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }
}
