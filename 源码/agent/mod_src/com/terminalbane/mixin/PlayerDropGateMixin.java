package com.terminalbane.mixin;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修626-Y · F1】背包外抛拦截：{@code Player.drop(ItemStack, boolean, boolean)}（SRG {@code m_7197_}）。
 * <p>返回 null 是原版允许的语义（原版空物品时也返回 null）⇒ 调用方不会 NPE。
 */
@Mixin(value = Player.class, remap = false)
public class PlayerDropGateMixin {

    @Inject(method = "m_7197_(Lnet/minecraft/world/item/ItemStack;ZZ)Lnet/minecraft/world/entity/item/ItemEntity;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$dropGate(ItemStack stack, boolean flag, boolean flag2,
                                       CallbackInfoReturnable<net.minecraft.world.entity.item.ItemEntity> cir) {
                                           if (!com.terminalbane.core.MixinGate.allow("PlayerDropGateMixin#terminalbane$dropGate")) {
                                               return;
                                           }
        com.terminalbane.core.AppliedMark.hit("PlayerDropGateMixin#dropGate");
        try {
            // 【2026-12-13】死亡物品（自伤测试）禁止被玩家自己丢弃
            if (com.terminalbane.core.BaneConfig.deathTickItemNoDrop
                    && stack != null && !stack.isEmpty()
                    && stack.is(com.terminalbane.TerminalBaneMod.DEATH_TICK_ITEM.get())) {
                cir.setReturnValue(null);
                return;
            }
            if (com.terminalbane.core.SpillGate.shouldBlock((Player) (Object) this)) {
                cir.setReturnValue(null);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:PlayerDropGateMixin#1", ignored);}
    }
}
