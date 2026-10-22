package com.terminalbane.mixin;

import com.terminalbane.client.HandRenderProbe;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【D14 探针 · 2026-10-22】给第一人称手持渲染**分段计数**（只观测，不改任何行为）。
 *
 * <p>注入点：ItemInHandRenderer.renderArmWithItem（SRG m_109367_）的 HEAD 与 RETURN。
 * 配合 HandRenderProbe 可判定「手上空」到底卡在：没进这个方法 / 进了没走完 / 走完了但没画出来。
 *
 * <p>纪律：不 cancel、不 setReturnValue，只加计数 —— 探针本身绝不允许改变渲染结果。
 */
@Mixin(value = ItemInHandRenderer.class, remap = false)
public class ItemInHandProbeMixin {

    @Inject(method = "m_109367_", at = @At("HEAD"), remap = false)
    private void terminalbane$probeEnter(AbstractClientPlayer player, float partialTicks, float pitch,
                                         InteractionHand hand, float swingProgress, ItemStack stack,
                                         float equippedProgress, CallbackInfo ci) {
        String path = null;
        try {
            if (stack != null && !stack.isEmpty()) {
                path = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            }
        } catch (Throwable ignored) {
            // 允许：取物品名失败不影响计数
        }
        HandRenderProbe.enter(path);
    }

    @Inject(method = "m_109367_", at = @At("RETURN"), remap = false)
    private void terminalbane$probeComplete(AbstractClientPlayer player, float partialTicks, float pitch,
                                            InteractionHand hand, float swingProgress, ItemStack stack,
                                            float equippedProgress, CallbackInfo ci) {
        HandRenderProbe.complete();
    }
}
