package com.terminalbane.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修960】时停视觉冻结：雨/云渲染 tick、雨雪插值。
 * 只读客户端 TimeStall 状态；服务端不受影响。
 */
@Mixin(value = LevelRenderer.class, remap = false)
public class RainFreezeMixin {

    @Inject(method = "m_109769_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$levelTick(CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("RainFreezeMixin#terminalbane$levelTick")) return;
            if (com.terminalbane.core.ClientVisualFreeze.active()) {
                com.terminalbane.core.AppliedMark.hit("RainFreezeMixin#terminalbane$levelTick");
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:RainFreezeMixin#1", ignored);}
    }

    @Inject(method = "m_109693_(Lnet/minecraft/client/Camera;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$tickRain(CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("RainFreezeMixin#terminalbane$tickRain")) return;
            if (com.terminalbane.core.ClientVisualFreeze.active()) {
                com.terminalbane.core.AppliedMark.hit("RainFreezeMixin#terminalbane$tickRain");
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:RainFreezeMixin#2", ignored);}
    }

    @ModifyVariable(method = "m_109703_(Lnet/minecraft/client/renderer/LightTexture;FDDD)V",
            at = @At("HEAD"), argsOnly = true, ordinal = 0, remap = false)
    private float terminalbane$partialTick(float partialTick) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("RainFreezeMixin#terminalbane$partialTick")) return partialTick;
            if (com.terminalbane.core.ClientVisualFreeze.active()) {
                com.terminalbane.core.AppliedMark.hit("RainFreezeMixin#terminalbane$partialTick");
                return 0.0F;
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:RainFreezeMixin#3", ignored);}
        return partialTick;
    }
}
