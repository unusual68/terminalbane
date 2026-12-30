package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45EL · 修601】鼠标输入留痕：鼠标**真的产生位移**时，给 {@code client/CameraGuard} 打点。
 * <p>判“无输入被迫转向”的对照面；只打点，不改逻辑。
 */
@Mixin(value = net.minecraft.client.MouseHandler.class, remap = false)
public class MouseInputTraceMixin {

    @Inject(method = "m_91561_(JDD)V", at = @At("HEAD"), remap = false)
    private void terminalbane$mouseInput(long window, double dx, double dy, CallbackInfo ci) {
        try {
            com.terminalbane.core.AppliedMark.hit("MouseInputTraceMixin#terminalbane$mouseInput");
            if (dx != 0.0D || dy != 0.0D) {
                com.terminalbane.client.CameraGuard.markMouseInput();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:MouseInputTraceMixin#1", ignored);}
    }
}
