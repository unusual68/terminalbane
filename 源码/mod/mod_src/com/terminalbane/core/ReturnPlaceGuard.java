package com.terminalbane.core;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/**
 * 【20261228】物品归还上限护栏。
 *
 * <p>原版 {@code Inventory.m_150076_}（placeItemBackInInventory）每次循环
 * {@code m_36050_}（getSlotWithRemainingSpace）→ {@code m_41620_}（split）→ {@code m_36040_}（add）。
 * 当背包列表被换成第三方包装后，{@code add} 返回 false 且 {@code split} 不再减量 ⇒ 同一槽位
 * 无限重试，服务端线程卡死（12-28 03:08 实测 46 秒）。本护栏以 HEAD 注入接管：
 * <ol>
 *   <li>最多 {@link BaneConfig#returnPlaceMaxLoops} 次有效循环；</li>
 *   <li>每次循环必须真的减量，否则视为无进展，跳出；</li>
 *   <li>剩余数量原样落地为掉落物（不复制、不吞）；</li>
 *   <li>客户端不接管（原版自己处理）。</li>
 * </ol>
 * 开关：{@link BaneConfig#returnPlaceGuard}。
 */
public final class ReturnPlaceGuard {

    private ReturnPlaceGuard() {
    }

    /**
     * 接管一次归还。返回 true 表示本调用已完整处理（原方法应跳过）。
     * 只处理服务端玩家；其余情况原样放行。
     */
    public static boolean handle(Inventory inventory, ItemStack stack, boolean sendPacket) {
        if (!BaneConfig.returnPlaceGuard || stack == null || stack.isEmpty()) {
            return false;
        }
        if (!(inventory.player instanceof ServerPlayer sp) || sp.level() == null || sp.level().isClientSide()) {
            return false;
        }
        int limit = Math.max(1, BaneConfig.returnPlaceMaxLoops);
        for (int loop = 0; loop < limit && !stack.isEmpty(); loop++) {
            int before = stack.getCount();
            int slot = getSpaceSlot(inventory, stack);
            if (slot < 0) {
                slot = inventory.getFreeSlot();
            }
            if (slot < 0) {
                break; // 没有可用槽位：交掉落
            }
            int room = Math.max(0, stack.getMaxStackSize() - inventory.getItem(slot).getCount());
            if (room <= 0) {
                break;
            }
            ItemStack piece = stack.split(room);
            if (!inventory.add(slot, piece)) {
                // 原版 add 失败时 piece 已被部分吸收则 setCount 已减，剩余留在 piece
                if (!piece.isEmpty()) {
                    drop(sp, piece);
                }
            }
            if (stack.getCount() >= before) {
                break; // 无进展：不再重试同一槽位
            }
        }
        if (!stack.isEmpty()) {
            drop(sp, stack);
            stack.setCount(0);
        }
        return true;
    }

    /** 与原版 m_36050_ 同序：手持 → 副手 → 主背包顺序查找可合并槽。 */
    private static int getSpaceSlot(Inventory inventory, ItemStack stack) {
        int selected = inventory.selected;
        if (hasSpace(inventory, selected, stack)) {
            return selected;
        }
        if (hasSpace(inventory, Inventory.SLOT_OFFHAND, stack)) {
            return Inventory.SLOT_OFFHAND;
        }
        for (int i = 0; i < inventory.items.size(); i++) {
            if (hasSpace(inventory, i, stack)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasSpace(Inventory inventory, int slot, ItemStack incoming) {
        ItemStack current = inventory.getItem(slot);
        return ItemStack.isSameItemSameTags(current, incoming)
                && incoming.isStackable()
                && current.getCount() < Math.min(current.getMaxStackSize(), incoming.getMaxStackSize());
    }

    private static void drop(ServerPlayer player, ItemStack stack) {
        try {
            player.drop(stack, false);
        } catch (Throwable t) {
            SilentWatch.note("ReturnPlaceGuard.drop", t);
        }
    }

    /** 一行摘要。 */
    public static String line() {
        return "归还护栏=" + (BaneConfig.returnPlaceGuard ? "开/上限" + BaneConfig.returnPlaceMaxLoops : "关");
    }
}
