package com.terminalbane.mixin;

import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 【修755】ServerPlayer 覆写 tick，单独短路，保证时间暂停对玩家也生效。 */
@Mixin(value = ServerPlayer.class, remap = false)
public class ServerPlayerTimeStopMixin {

    @Inject(method = "m_8119_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezePlayerTick(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerPlayerTimeStopMixin#terminalbane$freezePlayerTick")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerPlayerTimeStopMixin#terminalbane$freezePlayerTick");
        try {
            if (com.terminalbane.core.TimeStop.isFrozen((ServerPlayer) (Object) this)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：冻结失败不影响主链 */ com.terminalbane.core.SilentWatch.note("mixin:ServerPlayerTimeStopMixin#1", ignored);}
    }
}
