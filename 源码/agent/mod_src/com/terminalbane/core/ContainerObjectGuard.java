package com.terminalbane.core;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修363-W29 · 容器 / 物品栏对象守护】（红队第十轮 W29）
 *
 * <p>推演结论：{@code player.getInventory()} / {@code containerMenu} / {@code inventoryMenu} 被
 * {@code InventoryGuard}／{@code SlotRollback}／{@code BaneGuard} 大量使用
 * （{@code sendAllDataToRemote()}／{@code broadcastChanges()}／{@code setItem()}），
 * 但**没有对象替换检测**——把 {@code Inventory} 或菜单换成伪造子类，
 * 我方「补剑 / 回滚 / 强同步」会**调用成功但无效**（与 W23 的 {@code connection} 同族，
 * 而且直击"剑被清"这条主线）。
 *
 * <p>刀法（每 2 秒，两类判据）：
 * <ol>
 *   <li>**物品栏对象**：{@code sp.getInventory()} 的真实类必须是 {@code Inventory}；类不符 ⇒ 反换回；
 *       **实例身份**变化（同类型换实例）⇒ 记账告警；</li>
 *   <li>**背包菜单对象**：{@code sp.inventoryMenu} 的真实类必须是 {@code InventoryMenu}；同上处理。</li>
 * </ol>
 *
 * <p>附带**观测**（只记账、不改行为）：统计我方剑 {@code ItemStack} 上 NBT 的**键数量种类**
 * ——剑身份判据走注册名（{@code terminalbane:bane_sword}）**不依赖 NBT**，
 * 而附魔等**合法**写入也会产生 NBT ⇒ 故这里**不告警**，只作为线索暴露在摘要里。
 */
public final class ContainerObjectGuard {

    private static final AtomicLong SWAPS = new AtomicLong();
    private static volatile String lastNote = "";
    private static volatile int swordNbtKinds = 0;
    // 【2026-10-21 · 评审 P0-2】★基线必须按玩家分桶★：
    //   旧版是 static 单例 ⇒ 重生后新 ServerPlayer/Inventory 被永久判“同类型实例被换”；
    //   多人时第二个玩家必然误报。这里按 UUID 存，并在玩家对象/维度变化时清空。
    private static final java.util.Map<UUID, Object> BASE_INV = new ConcurrentHashMap<UUID, Object>();
    private static final java.util.Map<UUID, Object> BASE_MENU = new ConcurrentHashMap<UUID, Object>();
    private static final java.util.Map<UUID, net.minecraft.server.level.ServerPlayer> BASE_PLAYER =
            new ConcurrentHashMap<UUID, net.minecraft.server.level.ServerPlayer>();
    private static final java.util.Map<UUID, String> BASE_DIM = new ConcurrentHashMap<UUID, String>();
    private static final java.util.Map<UUID, Long> LAST_CHECK = new ConcurrentHashMap<UUID, Long>();
    private static final java.util.Set<String> NBT_SHAPES = new java.util.HashSet<String>();

    private ContainerObjectGuard() {
    }

    /** 每 2 秒一次（由 BaneGuard 的玩家 tick 驱动）。 */
    public static void tick(net.minecraft.server.level.ServerPlayer sp) {
        try {
            if (!BaneConfig.containerObjectGuard || sp == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            UUID id = sp.getUUID();
            Long last = LAST_CHECK.get(id);
            if (last != null && now - last.longValue() < 2000L) {
                return;
            }
            LAST_CHECK.put(id, Long.valueOf(now));
            // 重生/换维度/换 ServerPlayer 实例 ⇒ 旧基线立即作废（这是正常生命周期，不是“被掉包”）。
            String dim;
            try {
                dim = sp.level().dimension().location().toString();
            } catch (Throwable t) {
                dim = "?";
            }
            net.minecraft.server.level.ServerPlayer prevPlayer = BASE_PLAYER.put(id, sp);
            String prevDim = BASE_DIM.put(id, dim);
            if (prevPlayer != sp || !dim.equals(prevDim)) {
                BASE_INV.remove(id);
                BASE_MENU.remove(id);
            }
            String hit = null;
            // ---- ① 物品栏 ----
            try {
                Object inv = sp.getInventory();
                if (inv != null && inv.getClass() != net.minecraft.world.entity.player.Inventory.class) {
                    hit = "inventory=" + inv.getClass().getName();
                    BaneGuard.tryUnswap(inv, net.minecraft.world.entity.player.Inventory.class);
                } else if (inv != null) {
                    Object base = BASE_INV.putIfAbsent(id, inv);
                    if (base != null && inv != base) {
                        hit = "inventory 实例被换（同类型）";
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("ContainerObjectGuard.inv", t);
            }
            // ---- ② 背包菜单（InventoryMenu）----
            try {
                Object im = sp.inventoryMenu;
                if (im != null && im.getClass() != net.minecraft.world.inventory.InventoryMenu.class) {
                    hit = (hit == null ? "" : hit + "; ") + "inventoryMenu=" + im.getClass().getName();
                    BaneGuard.tryUnswap(im, net.minecraft.world.inventory.InventoryMenu.class);
                } else if (im != null) {
                    Object base = BASE_MENU.putIfAbsent(id, im);
                    if (base != null && im != base) {
                        hit = (hit == null ? "" : hit + "; ") + "inventoryMenu 实例被换（同类型）";
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("ContainerObjectGuard.menu", t);
            }
            // ---- ③（观测）我方剑的 NBT 键形状种类：只统计、不告警 ----
            try {
                int seen = 0;
                net.minecraft.world.entity.player.Inventory inv = sp.getInventory();
                for (int i = 0; i < inv.getContainerSize() && seen < 40; i++) {
                    net.minecraft.world.item.ItemStack st = inv.getItem(i);
                    if (st == null || st.isEmpty() || !st.is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get())) {
                        continue;
                    }
                    seen++;
                    String shape;
                    try {
                        net.minecraft.nbt.CompoundTag tag = st.getTag();
                        shape = (tag == null || tag.isEmpty()) ? "<空>" : new java.util.TreeSet<String>(tag.getAllKeys()).toString();
                    } catch (Throwable t) {
                        shape = "<?>";
                    }
                    synchronized (NBT_SHAPES) {
                        NBT_SHAPES.add(shape);
                        swordNbtKinds = NBT_SHAPES.size();
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("ContainerObjectGuard.nbt", t);
            }
            if (hit != null) {
                SWAPS.incrementAndGet();
                lastNote = hit;
                GuardEvents.reportThrottled("containerobj363:" + id,
                        "[修363-W29 容器对象守护] 物品栏 / 菜单对象被掉包 ⇒ 已按需反换回：" + hit
                                + "（否则补剑 / 回滚 / 强同步会「调用成功但无效」）");
            }
        } catch (Throwable t) {
            SilentWatch.note("ContainerObjectGuard.tick", t);
        }
    }

    /** 被掉包累计次数。 */
    public static long swaps() {
        return SWAPS.get();
    }

    /** 清掉某玩家的基线（重生/换维度/登出时调用；tick 也会按玩家对象变化自动清）。 */
    public static void reset(UUID id) {
        if (id == null) {
            return;
        }
        BASE_INV.remove(id);
        BASE_MENU.remove(id);
        BASE_PLAYER.remove(id);
        BASE_DIM.remove(id);
        LAST_CHECK.remove(id);
    }

    /** 测试/换局用：清全部基线（不动累计计数）。 */
    public static void resetAll() {
        BASE_INV.clear();
        BASE_MENU.clear();
        BASE_PLAYER.clear();
        BASE_DIM.clear();
        LAST_CHECK.clear();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = SWAPS.get();
            String tail = swordNbtKinds > 0 ? "｜剑NBT形状=" + swordNbtKinds + "种（观测）" : "";
            if (n == 0L) {
                return "容器对象=正常" + tail;
            }
            return "容器对象被换=" + n + "（最近：" + lastNote + "）" + tail;
        } catch (Throwable t) {
            return "容器对象=?";
        }
    }
}