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

    private static long last = 0L;

    private PickupHeal() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "亲取=" + PICKED.get();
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
                    for (Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                        try {
                            if (e == null || e.isRemoved() || e.level() != lv) {
                                continue;
                            }
                            boolean isItem = e instanceof ItemEntity;
                            boolean isOrb = e instanceof ExperienceOrb;
                            if (!isItem && !isOrb) {
                                continue;
                            }
                            for (net.minecraft.server.level.ServerPlayer sp : players) {
                                try {
                                    if (sp == null || sp.isRemoved() || sp.level() != lv) {
                                        continue;
                                    }
                                    if (sp.distanceToSqr(e) > 1.25D * 1.25D) {
                                        continue;
                                    }
                                    if (isItem) {
                                        ItemEntity ie = (ItemEntity) e;
                                        if (ie.hasPickUpDelay()) {
                                            continue;
                                        }
                                        ie.playerTouch(sp);
                                    } else {
                                        ((ExperienceOrb) e).playerTouch(sp);
                                    }
                                    PICKED.incrementAndGet();
                                } catch (Throwable ignored) {
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
