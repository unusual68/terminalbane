package com.terminalbane.core;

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
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";
    private static volatile int swordNbtKinds = 0;
    private static Object baseInventory;
    private static Object baseInvMenu;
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
            if (now - lastCheck < 2000L) {
                return;
            }
            lastCheck = now;
            String hit = null;
            // ---- ① 物品栏 ----
            try {
                Object inv = sp.getInventory();
                if (inv != null && inv.getClass() != net.minecraft.world.entity.player.Inventory.class) {
                    hit = "inventory=" + inv.getClass().getName();
                    BaneGuard.tryUnswap(inv, net.minecraft.world.entity.player.Inventory.class);
                } else if (inv != null) {
                    if (baseInventory == null) {
                        baseInventory = inv;
                    } else if (inv != baseInventory) {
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
                    if (baseInvMenu == null) {
                        baseInvMenu = im;
                    } else if (im != baseInvMenu) {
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
                GuardEvents.reportThrottled("containerobj363",
                        "[修363-W29 容器对象守护] 物品栏 / 菜单对象被掉包 ⇒ 已尝试反换回：" + hit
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