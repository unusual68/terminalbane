package com.terminalbane.mixin;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修626-Y · F1】背包外抛拦截：{@code Inventory.dropAll()}（SRG {@code m_36071_}）。
 * <p>只有"**第三方 mod 在替神躯/傀儡清包**"时才拦（用调用栈判定），玩家自己按 Q / 原版逻辑不受影响。
 */
@Mixin(value = Inventory.class, remap = false)
public class InventoryDropAllGateMixin {

    @Inject(method = "m_36071_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$dropAllGate(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("InventoryDropAllGateMixin#terminalbane$dropAllGate")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("InventoryDropAllGateMixin#dropAllGate");
        try {
            Inventory inv = (Inventory) (Object) this;
            Player p = inv.player;
            if (com.terminalbane.core.SpillGate.shouldBlock(p)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
