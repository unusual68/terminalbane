package com.terminalbane.core;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 【修388】手持对账（治「装了对手模组，手上就拿不了剑」的**可见症状**）。
 *
 * <p><b>实机铁证（2026-09-26 局 120）</b>：同一条自检里同时出现
 * <pre>
 * [修266 手持探针] RenderHandEvent 触发 hand=MAIN_HAND item=空 ⇒ 渲染链活；手上仍空
 * [修264 补显条] 快捷栏内容（0:bane_sword，）——HUD 被吞时此条为唯一可见视图
 * </pre>
 * 即**快捷栏0 明明有剑，主手却读作空**。
 *
 * <p><b>两条可能链路（本类同时覆盖）</b>：
 * <ol>
 *   <li><b>选中槽错位</b>：剑在快捷栏某槽，但 {@code inventory.selected} 指向的是**空槽**
 *       ⇒ 主手自然是空（对手可用 {@code FieldHandler} 反射直写 {@code selected} 字段）；</li>
 *   <li><b>假空物品</b>：对手用 {@code EmptyItemStack}（`empty` 全返回 true 的子类）或
 *       `ProtectedNonNullList` 代理把剑“读成空”⇒ 我方一切基于 {@code isEmpty()} 的判据失效。</li>
 * </ol>
 * 对手侧证据：`EmptyPlayerRenderer extends PlayerRenderer`（把手持渲染整个 override 掉）＋
 * `第三方背包代理 extends Inventory`／`ProtectedNonNullList extends NonNullList`（背包被换成它的子类）。
 *
 * <p><b>刀法</b>：
 * <ul>
 *   <li><b>剑槽判据不依赖 isEmpty</b>：直接用 {@code instanceof BaneSwordItem}／注册名（类判据优先）；</li>
 *   <li><b>选中槽归位</b>：快捷栏里有剑、而**当前选中槽是空**时，把 {@code selected} 拨到剑槽并同步
 *       （客户端/服务端各自执行 ⇒ 客户端立刻能看到手持物品）；</li>
 *   <li><b>不跟玩家对着干</b>：只有“选中槽为空”才动；同一玩家 60 秒内只矫正一次（可信时钟节流）。</li>
 * </ul>
 * 只为“手里有剑”这一个目标服务，绝不改物品本身（不改内容、不刷物品）。
 */
public final class HandSwordGuard {

    private static volatile long lastTickMs;
    private static final Map<UUID, Long> LAST_FIX = new HashMap<UUID, Long>();

    private HandSwordGuard() {
    }

    /** 剑判定：类判据优先（**不看 isEmpty**，防“假空物品”），退化到注册名。 */
    private static boolean isSword(ItemStack st) {
        try {
            if (st == null) {
                return false;
            }
            if (st.getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                return true;
            }
            return "terminalbane:bane_sword".equals(String.valueOf(
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem())));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean emptyish(ItemStack st) {
        try {
            return st == null || st.isEmpty();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 玩家会话切换时忘记旧实例的手持修复节流。 */
    public static void forget(UUID id) {
        if (id != null) LAST_FIX.remove(id);
    }

    /** 双端各自运行（由 InventoryGuard.onPlayerTick 驱动，客户端侧也跑）。 */
    public static void tick(Player player) {
        try {
            if (player == null || !DefenseSeal.swordGuard()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastTickMs < 2000L) {
                return;
            }
            lastTickMs = now;
            Inventory inv = player.getInventory();
            if (inv == null) {
                return;
            }
            int swordSlot = -1;
            for (int i = 0; i < 9; i++) {
                if (isSword(inv.getItem(i))) {
                    swordSlot = i;
                    break;
                }
            }
            if (swordSlot < 0) {
                return; // 快捷栏没剑：不插手（剑在主背包的情形由修260 落点矫正负责）
            }
            int sel = inv.selected;
            if (sel == swordSlot) {
                return;
            }
            if (!emptyish(inv.getItem(sel))) {
                return; // 玩家手里握着别的东西（有意的）⇒ 不动
            }
            // 【修404】★不再把“玩家自己切到空槽”当异常★（实机反馈：空手会自动被拨回剑上——因为
            //   原判据只要“选中槽不是剑且为空”就拨）。新判据：**只有出现篡改迹象才拨**：
            //     ① 背包被换成 Inventory 的子类/代理（第三方背包代理 同族）；
            //     ② 选中槽的 ItemStack 被换成 ItemStack 的子类（EmptyItemStack“假空”同族）；
            //     ③ selected 越界/异常值。
            //   三者都不满足 ⇒ 玩家手里真的是空 ⇒ **不干预**。
            boolean tampered = false;
            try {
                if (inv.getClass() != net.minecraft.world.entity.player.Inventory.class) {
                    tampered = true;
                }
            } catch (Throwable ignored) {
            }
            try {
                ItemStack selSt = inv.getItem(sel);
                if (selSt != null && selSt.getClass() != ItemStack.class) {
                    tampered = true; // 假空物品（子类 override isEmpty）
                }
            } catch (Throwable ignored) {
            }
            if (sel < 0 || sel > 8) {
                tampered = true;
            }
            if (!tampered) {
                return; // 【修404】玩家自愿拿空手/别的物品 ⇒ 不插手
            }
            UUID id = player.getUUID();
            Long last = LAST_FIX.get(id);
            if (last != null && now - last.longValue() < 10000L) {
                return; // 【修394】10 秒一次（原 60 秒太久：玩家切到空槽后一直推不上来 ⇒ “拿着剑却看着空手”）
            }
            LAST_FIX.put(id, Long.valueOf(now));
            inv.selected = swordSlot;
            try {
                inv.setChanged();
            } catch (Throwable ignored) {
            }
            try {
                if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.inventoryMenu.broadcastChanges();
                    sp.containerMenu.broadcastChanges();
                }
            } catch (Throwable ignored) {
            }
            GuardEvents.reportThrottled("hand388:" + swordSlot,
                    "[修404 手持对账] 快捷栏" + swordSlot + " 有剑，且检出**篡改迹象**（背包类="
                            + inv.getClass().getSimpleName() + "，选中槽物品类="
                            + (inv.getItem(sel) == null ? "null" : inv.getItem(sel).getClass().getSimpleName())
                            + "）⇒ 已把选中槽拨回剑槽（仅在此类异常时拨，玩家自愿切空手不干预）");
        } catch (Throwable t) {
            SilentWatch.note("HandSwordGuard.tick", t);
        }
    }

    /** 一行摘要（自检行用）。 */
    public static String summary() {
        try {
            int n = LAST_FIX.size();
            if (n == 0) {
                return "手持对账=0";
            }
            return "手持对账=归位" + n + " 人";
        } catch (Throwable t) {
            return "手持对账=?";
        }
    }
}