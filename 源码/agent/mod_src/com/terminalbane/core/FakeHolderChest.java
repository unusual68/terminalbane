package com.terminalbane.core;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

/**
 * 【修827】右键我方假玩家 → 打开他的背包（用来放剑/装备测防御）。
 *
 * <p>为什么不改 NBT：用户要的是"放东西进去"，不是改数据。这里把一个 3 行箱子菜单
 * **直接绑到假玩家的 `Inventory`** 上，放进去就是真的进他背包，{@link FakeHolderSwordWard}
 * 下一次判定立刻能看到。
 *
 * <p>只对 {@link FakeHolderSpawner#isOurs} 的假玩家生效；右键真玩家/别的实体不受影响。
 */
public final class FakeHolderChest {

    private FakeHolderChest() {
    }

    /** 打开假玩家背包（3 行 27 格，映射到他的主背包）。 */
    public static boolean open(ServerPlayer viewer, Player holder) {
        if (viewer == null || holder == null) {
            return false;
        }
        try {
            viewer.openMenu(new SimpleMenuProvider(
                    (id, inv, p) -> ChestMenu.threeRows(id, inv, holder.getInventory()),
                    Component.literal("§b" + holder.getName().getString() + " 的背包")
            ));
            ActionLedger.record("修827 开背包", viewer.getName().getString() + " 打开 "
                    + holder.getName().getString() + " 的背包");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderChest.open", t);
            GuardEvents.reportThrottled("fakeChest", "打开假玩家背包失败：" + t);
            return false;
        }
    }

    /** 右键实体事件：只拦我方假玩家。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        try {
            if (!(event.getTarget() instanceof Player target)) {
                return;
            }
            if (!FakeHolderSpawner.isOurs(target)) {
                return;
            }
            if (!(event.getEntity() instanceof ServerPlayer viewer)) {
                return;
            }
            if (open(viewer, target)) {
                event.setCanceled(true);
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderChest.event", t);
        }
    }
}
