package com.terminalbane.mixin;

import com.terminalbane.client.HandRenderProbe;
import net.minecraft.client.renderer.ItemInHandRenderer;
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

    // 【修 · 22:32 实机】第一版写了完整形参列表 ⇒ Mixin apply failed（形参/描述符对不上整条失效）。
    //   现在只收 CallbackInfo（Mixin 允许不声明目标形参），物品名从客户端玩家主手取。
    @Inject(method = "m_109367_", at = @At("HEAD"), remap = false)
    private void terminalbane$probeEnter(CallbackInfo ci) {
        String path = null;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                net.minecraft.world.item.ItemStack st = mc.player.getMainHandItem();
                if (st != null && !st.isEmpty()) {
                    path = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                }
            }
        } catch (Throwable ignored) {
            // 允许：取物品名失败不影响计数
        }
        HandRenderProbe.enter(path);
    }

    @Inject(method = "m_109367_", at = @At("RETURN"), remap = false)
    private void terminalbane$probeComplete(CallbackInfo ci) {
        HandRenderProbe.complete();
    }
}
