package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import com.terminalbane.core.GuardEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Predicate;

/**
 * 背包守护（第27轮修2）：注入 {@code Inventory.clear()}（SRG：{@code m_6211_}）——
 * 仅当"调用栈里出现对手模组"（= 对手发起的清包，如"结构之神"那种）时取消；玩家自己清包 / 正常逻辑不受影响。
 * （defaultRequire=0：目标名变化时静默跳过，不影响游戏。）
 */
@Mixin(value = net.minecraft.world.entity.player.Inventory.class, remap = false)
public class InventoryGuardMixin {

    @Inject(method = "m_6211_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardClear(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#terminalbane$guardClear")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("InventoryGuardMixin#terminalbane$guardClear");
        try {
            // 第31轮修7：通用判定——不看是哪家 mod，只看"是不是第三方发起的清包"
            if (!com.terminalbane.core.DefenseSeal.invGuard()) {
                return;
            }
            if (BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                ci.cancel();
                // 【修626-AH】★补调用者★：原来这条日志不带调用者 ⇒ 排查时只能靠时间猜
                //   （实机教训：16:08 那 1800 次清包，我先猜成篡改型Boss，实际是 外部模组 的死亡程序）。
                String caller626ah = com.terminalbane.core.SpillGate.thirdPartyCaller();
                GuardEvents.report("背包守护：拦截了一次第三方清包"
                        + (caller626ah == null ? "" : "（调用者=" + caller626ah + "）"));
                try {
                    com.terminalbane.core.ActionLedger.record("invClear",
                            "拦下第三方清包" + (caller626ah == null ? "（调用者未知）" : "｜调用者=" + caller626ah));
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#1", ignored);}
                // 【修626-AI】拦下之后**把它的物品从我背包里清出去**（用户需求：断根，别一直拦）
                try {
                    // 【2026-10-21 · 专用服定因】不能符号引用 Minecraft：生产专用服会在 Mixin
                    //   preprocess 阶段尝试解析 client 类 ⇒ ClassMetadataNotFoundException 崩启动。
                    //   ClientReflect 在专用服直接返回 null（不加载 client 类）。
                    Object pl626ai = com.terminalbane.core.ClientReflect.player();
                    if (pl626ai instanceof net.minecraft.world.entity.player.Player p) {
                        com.terminalbane.core.ItemQuarantine.purgeFrom(p, caller626ah, "清你的背包", false); // 【修718】反制不要求证据
                    }
                } catch (Throwable ignored) { /* 允许：拿不到客户端玩家时只跳过“清物品”，不影响拦包 */ com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#2", ignored);}
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#3", ignored);}
    }

    // ===================== 【20261227】剑类直接移除/清空拦截（窄版） =====================
    // 只拦“第三方调用栈”对“我方剑”的单件移除/替换/按谓词清空；玩家自己 Q、存容器、创造模式清包
    // 仍由既有 SwordStashGuard/SwordGuard 放行。补的是 0.4–1 秒快照回写之前的同步窗口。
    private static boolean terminalbane$isSword(ItemStack st) {
        try {
            return st != null && !st.isEmpty() && st.is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean terminalbane$thirdPartySwordGuard() {
        try {
            return com.terminalbane.core.DefenseSeal.invGuard()
                    && com.terminalbane.core.BaneModRegistry.fromThirdParty(
                            com.terminalbane.core.BaneModRegistry.snapshotStack());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static ItemStack terminalbane$slot(Inventory inv, int slot) {
        try {
            return slot >= 0 && slot < inv.getContainerSize() ? inv.getItem(slot) : ItemStack.EMPTY;
        } catch (Throwable ignored) {
            return ItemStack.EMPTY;
        }
    }

    private static void terminalbane$reportSwordBlock(String what) {
        try {
            String caller = com.terminalbane.core.SpillGate.thirdPartyCaller();
            com.terminalbane.core.GuardEvents.reportThrottled("invSword:" + what,
                    "背包守护：拦截第三方对剑的" + what + (caller == null ? "" : "（调用者=" + caller + "）"));
            com.terminalbane.core.ActionLedger.record("invSword",
                    "拦下第三方" + what + (caller == null ? "" : "｜调用者=" + caller));
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#report", ignored);
        }
    }

    @Inject(method = "m_36022_(Ljava/util/function/Predicate;ILnet/minecraft/world/Container;)I",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardSwordClearMatching(Predicate<ItemStack> predicate, int maxCount,
                                                      net.minecraft.world.Container craftSlots,
                                                      CallbackInfoReturnable<Integer> cir) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#guardSwordRemoval")) {
            return;
        }
        try {
            if (predicate == null) {
                return;
            }
            Inventory inv = (Inventory) (Object) this;
            for (int slot = 0; slot < inv.getContainerSize(); slot++) {
                ItemStack st = inv.getItem(slot);
                if (terminalbane$isSword(st) && predicate.test(st.copy())) {
                    if (!terminalbane$thirdPartySwordGuard()) {
                        return; // 玩家/原版命令自己的清空放行（如 /clear）
                    }
                    terminalbane$reportSwordBlock("按条件清空（clearOrCountMatchingItems）");
                    cir.setReturnValue(0);
                    return;
                }
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#clearMatching", ignored);
        }
    }

    @Inject(method = "m_7407_(II)Lnet/minecraft/world/item/ItemStack;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardSwordRemoveSlot(int slot, int count, CallbackInfoReturnable<ItemStack> cir) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#guardSwordRemoval")) {
            return;
        }
        try {
            Inventory inv = (Inventory) (Object) this;
            if (terminalbane$isSword(terminalbane$slot(inv, slot)) && terminalbane$thirdPartySwordGuard()) {
                terminalbane$reportSwordBlock("按槽位移除（removeItem）");
                cir.setReturnValue(ItemStack.EMPTY);
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#removeSlot", ignored);
        }
    }

    @Inject(method = "m_36057_(Lnet/minecraft/world/item/ItemStack;)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardSwordRemoveStack(ItemStack stack, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#guardSwordRemoval")) {
            return;
        }
        try {
            if (terminalbane$isSword(stack) && terminalbane$thirdPartySwordGuard()) {
                terminalbane$reportSwordBlock("按物品移除（removeItem）");
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#removeStack", ignored);
        }
    }

    @Inject(method = "m_8016_(I)Lnet/minecraft/world/item/ItemStack;",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardSwordRemoveNoUpdate(int slot, CallbackInfoReturnable<ItemStack> cir) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#guardSwordRemoval")) {
            return;
        }
        try {
            Inventory inv = (Inventory) (Object) this;
            if (terminalbane$isSword(terminalbane$slot(inv, slot)) && terminalbane$thirdPartySwordGuard()) {
                terminalbane$reportSwordBlock("无同步移除（removeItemNoUpdate）");
                cir.setReturnValue(ItemStack.EMPTY);
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#removeNoUpdate", ignored);
        }
    }

    @Inject(method = "m_6836_(ILnet/minecraft/world/item/ItemStack;)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardSwordSetItem(int slot, ItemStack stack, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#guardSwordRemoval")) {
            return;
        }
        try {
            Inventory inv = (Inventory) (Object) this;
            ItemStack old = terminalbane$slot(inv, slot);
            if (terminalbane$isSword(old) && !terminalbane$isSword(stack) && terminalbane$thirdPartySwordGuard()) {
                terminalbane$reportSwordBlock("槽位替换（setItem）");
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#setItem", ignored);
        }
    }

    /**
     * 【20261228 · 归还护栏】接管 {@code Inventory.placeItemBackInInventory}
     * （SRG {@code m_150076_}）HEAD：第三方包装列表导致原版循环无进展时，
     * 由 {@link com.terminalbane.core.ReturnPlaceGuard} 限时处理并把剩余掉在脚下。
     */
    @Inject(method = "m_150076_(Lnet/minecraft/world/item/ItemStack;Z)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void terminalbane$guardReturnPlace(net.minecraft.world.item.ItemStack stack, boolean sendPacket,
                                               CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryGuardMixin#returnPlaceGuard")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("InventoryGuardMixin#returnPlaceGuard");
        try {
            if (com.terminalbane.core.ReturnPlaceGuard.handle((Inventory) (Object) this, stack, sendPacket)) {
                ci.cancel();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#returnPlace", t);
        }
    }

    /**
     * 【车45DE · 修577】槽位写取证（观测；不改行为）：
     * {@code setItem}（SRG {@code m_6836_}）HEAD ⇒ 2s 节流 + 第三方判定 ⇒
     * {@code [车45DE 写入者取证] 槽位写：setItem(slot=…, …)｜写入者=类#方法:行}。
     */
    @Inject(method = "m_6836_", at = @At("HEAD"), remap = false)
    private void terminalbane$traceSetItem(int slot, net.minecraft.world.item.ItemStack stack, CallbackInfo ci) {
        try {
            String it = (stack == null || stack.isEmpty())
                    ? "空"
                    : ("x" + stack.getCount() + " " + stack.getItem().getClass().getSimpleName());
            com.terminalbane.core.TracePoint.noteThirdParty("槽位写", "setItem(slot=" + slot + ", " + it + ")",
                    "slot", 2000L, com.terminalbane.core.TracePoint.SLOT);
            // 【修718】第三方写槽 ⇒ 记“证据”：后续清包只清证据新鲜（60 秒）的物品，
            //   玩家自己捡的战利品（没有第三方 setItem 调用栈）不再被连带清掉。
            if (com.terminalbane.core.BaneModRegistry.fromThirdParty(
                    com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                com.terminalbane.core.ItemQuarantine.noteSeen(stack);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:InventoryGuardMixin#4", ignored);}
    }
}
