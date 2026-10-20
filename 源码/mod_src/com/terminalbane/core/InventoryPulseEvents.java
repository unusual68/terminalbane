package com.terminalbane.core;

import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.living.LivingEquipmentChangeEvent;
import net.minecraftforge.event.entity.player.EntityItemPickupEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 【D7 · 2026-10-20】**背包变更事件** → {@link InventoryPulse#touch}。
 *
 * <p>只做“版本号 +1”，不读物品、不改背包；任何事件出错都吞在守卫内，不影响原版流程。
 * 由 {@code TerminalBaneMod.safeRegister} 注册（与 {@code InventoryGuard} 同一总线）。
 */
public final class InventoryPulseEvents {

    private InventoryPulseEvents() {
    }

    @SubscribeEvent
    public static void onPickup(EntityItemPickupEvent event) {
        try {
            InventoryPulse.touch(event.getEntity());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onToss(ItemTossEvent event) {
        try {
            InventoryPulse.touch(event.getPlayer());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onCraft(PlayerEvent.ItemCraftedEvent event) {
        try {
            InventoryPulse.touch(event.getEntity());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onSmelt(PlayerEvent.ItemSmeltedEvent event) {
        try {
            InventoryPulse.touch(event.getEntity());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onEquip(LivingEquipmentChangeEvent event) {
        try {
            if (event.getEntity() instanceof Player p) {
                InventoryPulse.touch(p);
            }
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onContainerOpen(PlayerContainerEvent.Open event) {
        try {
            InventoryPulse.touch(event.getEntity());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onContainerClose(PlayerContainerEvent.Close event) {
        try {
            InventoryPulse.touch(event.getEntity());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        try {
            InventoryPulse.forget(event.getOriginal().getUUID());
            forgetWorldRepair(event.getOriginal().getUUID());
            InventoryPulse.touch(event.getEntity());
            forgetWorldRepair(event.getEntity().getUUID());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        try {
            InventoryPulse.forget(event.getEntity().getUUID());
            forgetWorldRepair(event.getEntity().getUUID());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        try {
            InventoryPulse.forget(event.getEntity().getUUID());
            forgetWorldRepair(event.getEntity().getUUID());
        } catch (Throwable ignored) {
            /* 允许：脉冲失败只是少一次失效通知 */
        }
    }

    /** 【2026-10-21】重生/换维度/克隆后，世界修复与健康判定必须重新做：
     *  客户端区块会重新加载，旧的 HEALED/TRACKED 会让自愈永远不再触发。 */
    private static void forgetWorldRepair(java.util.UUID id) {
        try {
            VoidPlatformGuard.forget(id);
            ChunkTrackingHeal.forget(id);
            WorldHealthCanary.forget(id);
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响重生/换维度 */
        }
    }
}
