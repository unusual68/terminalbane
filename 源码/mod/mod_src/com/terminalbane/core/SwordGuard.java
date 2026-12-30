package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 佩剑守护（第31轮修12 · **通用**，B 组 7）。
 * <p>
 * 只在**一个很窄的窗口**里动手：上一秒剑还在**主手**，这一秒剑「整个不见了」
 * （背包任何槽都没有、玩家 4 格内地上也没有）→ 写回一把剑（用上次握持记录的副本，附魔/名字都在）。
 * 主手如果是**第三方物品类**，写回时就地覆盖 = 顺手把塞进来的异物清掉。
 * <p>
 * <b>刻意不做</b>的判定（都是为了不刷物品 / 不误伤）：
 * <ul>
 *   <li>上一秒手里不是剑（比如剑一直放在背包里）→ 全程不管；</li>
 *   <li>剑还在背包别的槽、或者刚被丢在附近地上（玩家自己丢的）→ 不管；</li>
 *   <li>主手只是换成别的**原版**物品、或只是空手而剑仍在 → 不管（玩家自己在换手）。</li>
 * </ul>
 * 开关：{@link BaneConfig#swordGuard}（默认开，可在【清场】页关）。
 */
public final class SwordGuard {

    private static final long INTERVAL_MS = 1000L;

    /** 每个玩家「上次握在手里的剑」副本（写回模板，保留附魔/名字）。 */
    /** 【修806】守卫容器（补发剑的记忆）。 */
    private static final GuardedMap<UUID, ItemStack> LAST_SWORD = new GuardedMap<UUID, ItemStack>();
    /** 上一轮检查时，剑是否在**主手**（决定要不要触发守护）。 */
    private static final Map<UUID, Boolean> HAD_SWORD_IN_MAIN = new HashMap<>();
    private static long lastCheck = 0L;

    private SwordGuard() {
    }

    public static void tick(MinecraftServer server) {
        try {
            if (server == null || !DefenseSeal.swordGuard()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < INTERVAL_MS) {
                return;
            }
            lastCheck = now;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                try {
                    check(player);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void forget(UUID id) {
        try {
            LAST_SWORD.remove(id);
            HAD_SWORD_IN_MAIN.remove(id);
            SwordStashGuard.forget(id);
        } catch (Throwable ignored) {
        }
    }

    /** 【修384】清空**所有**记忆（换世界：旧世界「上次手里那把剑」会在新世界把剑凭空写回 ⇒ 幽灵剑）。 */
    public static void forgetAll() {
        try {
            LAST_SWORD.reset();
            HAD_SWORD_IN_MAIN.clear();
            SwordStashGuard.forgetAll();
        } catch (Throwable ignored) {
        }
    }

    /** 主手或副手持本剑（给「持剑领域」等判定用）。 */
    public static boolean holdingSword(net.minecraft.world.entity.player.Player player) {
        try {
            if (player == null) {
                return false;
            }
            return player.getMainHandItem().is(TerminalBaneMod.BANE_SWORD.get())
                    || player.getOffhandItem().is(TerminalBaneMod.BANE_SWORD.get());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void check(ServerPlayer player) {
        Inventory inventory = player.getInventory();
        if (inventory == null) {
            return;
        }
        UUID id = player.getUUID();
        int selected = inventory.selected;
        ItemStack main = safeGet(inventory, selected);

        // 正常握着剑 → 记副本 + 记「主手有剑」
        if (isSword(main)) {
            LAST_SWORD.put(id, main.copy());
            HAD_SWORD_IN_MAIN.put(id, Boolean.TRUE);
            return;
        }

        boolean had = Boolean.TRUE.equals(HAD_SWORD_IN_MAIN.get(id));
        HAD_SWORD_IN_MAIN.put(id, Boolean.FALSE);
        // 【CR85 · 取长补短】粘性剑契持有人：本局拿过剑 ⇒ 即使主手早就不是剑，也走补剑
        //   （外部模组 的“每 tick 自动续剑”等价物；仍受 SwordStashGuard 的“可能存起来了”闸约束，防复制）
        boolean bound = SwordPact.active(player);
        if (!had && !bound) {
            return; // 上一轮主手不是剑，且没有剑契 → 不干预
        }
        ItemStack known = LAST_SWORD.get(id);
        if (known == null) {
            return;
        }
        // 【修1084】剑顶替签名：主手被换成**第三方物品**且剑不在背包任何槽。
        //   12-02 局实锤：bane_sword 被原地换成 外部模组_lite，脚边还留着掉落剑 ——
        //   旧逻辑被 nearDroppedSword（“刚掉在附近地上”）/looksStored（⑤⑥）双豁免挡死 ⇒ 永不补剑。
        //   对策：顶替签名时不再被“脚边有剑”挡住 —— 先**吸收**脚边我方剑掉落实体（防复制），
        //   再复位主手；容器宽限/创造模式硬闸（containerOrCreative）永不绕。
        boolean foreignMain = SlotRollback.isForeignItem(main);
        if (!foreignMain && (findSwordSlot(inventory) >= 0 || nearDroppedSword(player))) {
            return;
        }
        if (SwordStashGuard.looksStored(player)) {
            if (!foreignMain) {
                return;
            }
            // 顶替签名：⑤⑥（脚边掉落）正是对手的把戏 ⇒ 不豁免；只守硬闸（容器/创造）
            if (SwordStashGuard.containerOrCreative(player)) {
                return;
            }
            absorbOwnSwordDrops(player);
        }
        restore(player, inventory, selected, known,
                foreignMain ? "被第三方物品顶替（顶替签名：已吸收脚边我方剑掉落）" : "凭空消失");
    }

    /**
     * 【修1084】吸收脚边 4 格内的我方剑掉落（含展示框里的）——
     * 顶替签名复位前先收走，避免「写回一把 + 地上还留一把」= 复制。
     */
    private static void absorbOwnSwordDrops(ServerPlayer player) {
        try {
            for (ItemEntity ie : player.level().getEntitiesOfClass(ItemEntity.class,
                    player.getBoundingBox().inflate(4.0D), e -> isSword(e.getItem()))) {
                try {
                    ie.discard();
                } catch (Throwable ignored) {
                }
            }
            for (net.minecraft.world.entity.decoration.ItemFrame fr : player.level()
                    .getEntitiesOfClass(net.minecraft.world.entity.decoration.ItemFrame.class,
                            player.getBoundingBox().inflate(4.0D), f -> isSword(f.getItem()))) {
                try {
                    fr.setItem(ItemStack.EMPTY);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void restore(ServerPlayer player, Inventory inventory, int selected,
                                ItemStack known, String why) {
        try {
            inventory.setItem(selected, known.copy());
            // 【修 · 2026-10-18】写回后同步客户端（否则客户端那一格还是空的）
            try {
                player.inventoryMenu.broadcastChanges();
            } catch (Throwable ignored) {
                /* 允许：同步失败不影响写回本身 */
            }
            // 【P0】写回必须留痕（谁、什么原因、写回哪个槽）——出复制纠纷时这是唯一证据
            ActionLedger.record("swordGuard", "剑" + why + " → 写回槽 " + selected
                    + "（" + player.getName().getString() + "）");
            GuardEvents.report("佩剑守护：剑" + why + " → 已写回（" + player.getName().getString() + "）");
        } catch (Throwable ignored) {
        }
    }

    /** 背包里（含护甲/副手）有没有剑。 */
    private static int findSwordSlot(Inventory inventory) {
        try {
            int size = Math.min(41, inventory.getContainerSize());
            for (int i = 0; i < size; i++) {
                if (isSword(safeGet(inventory, i))) {
                    return i;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 玩家 4 格内有没有一把「刚掉出去的剑」（刚丢的就别写回了，否则等于复制）。 */
    private static boolean nearDroppedSword(ServerPlayer player) {
        try {
            return !player.level().getEntities(player, player.getBoundingBox().inflate(4.0D),
                    e -> e instanceof ItemEntity ie && isSword(ie.getItem())).isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static ItemStack safeGet(Inventory inventory, int slot) {
        try {
            return inventory.getItem(slot);
        } catch (Throwable ignored) {
            return ItemStack.EMPTY;
        }
    }

    private static boolean isSword(ItemStack stack) {
        try {
            return stack != null && !stack.isEmpty() && stack.is(TerminalBaneMod.BANE_SWORD.get());
        } catch (Throwable ignored) {
            return false;
        }
    }
}