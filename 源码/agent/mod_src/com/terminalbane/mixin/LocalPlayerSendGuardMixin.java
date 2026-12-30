package com.terminalbane.mixin;

import com.terminalbane.client.PositionSanityClient;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1299】客户端发移动包前的最后一道坐标/朝向护栏。
 *
 * <p>SRG 核对：{@code LocalPlayer.m_108640_()V = sendPosition}（1.20.1 srg jar javap）。
 * 第三方模组 {@code VanillaEvent#onLivingTick:198} 可能直接写坏 LocalPlayer 字段（绕过 setPos/moveTo 方法闸），
 * 在 sendPosition HEAD 先修复；修不好就取消本次发包，避免原版服务端
 * {@code containsInvalidValues} 直接踢出世界。
 */
@Mixin(value = LocalPlayer.class, remap = false)
public class LocalPlayerSendGuardMixin {

    @Inject(method = "m_108640_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSendPosition(CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("LocalPlayerSendGuardMixin#terminalbane$guardSendPosition");
        if (!com.terminalbane.core.MixinGate.allow("LocalPlayerSendGuardMixin#terminalbane$guardSendPosition")) {
            return;
        }
        try {
            LocalPlayer self = (LocalPlayer) (Object) this;
            if (!PositionSanityClient.ensureValidForSend(self)) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:LocalPlayerSendGuardMixin", ignored);
        }
    }
}
