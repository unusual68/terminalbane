package com.terminalbane.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** P0：显式落到 ServerPlayer 覆写层，避免多目标 Mixin/覆写链让玩家 die 闸静默缺位。 */
@Mixin(value = ServerPlayer.class, remap = false, priority = 12000)
public class ServerPlayerDieMixin {
    @Inject(method = "m_6667_(Lnet/minecraft/world/damagesource/DamageSource;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$wardServerPlayerDie(DamageSource source, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("ServerPlayerDieMixin#terminalbane$wardServerPlayerDie");
        // 【修751】主权封印：玩家被盖章期间直接否决 die。
        if (com.terminalbane.core.SovereigntySeal.protects((ServerPlayer) (Object) this)) {
            ci.cancel();
            return;
        }
        if (!com.terminalbane.core.MixinGate.allow("ServerPlayerDieMixin#terminalbane$wardServerPlayerDie")) {
            return;
        }
        try {
            ServerPlayer player = (ServerPlayer) (Object) this;
            if (com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(player)) return;
            if (!com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(player, source)) {
                return;
            }
            com.terminalbane.core.HolderWard.noteBlocked();
            ci.cancel();
            com.terminalbane.core.GuardEvents.reportThrottled("wardServerPlayerDie:" + player.getId(),
                    "持剑神躯：已拦下 ServerPlayer.die（死亡来源="
                            + (source == null ? "?" : source.getMsgId()) + "）");
        } catch (Throwable t) {
            // 【修1218】fail-open：判据异常不能让 ServerPlayer 永生/无死亡界面
            com.terminalbane.core.SilentWatch.note("mixin:ServerPlayerDieMixin#judge", t);
            com.terminalbane.core.GuardEvents.reportThrottled("wardServerPlayerDie:error:" + ((ServerPlayer) (Object) this).getId(),
                    "持剑神躯：死亡判据异常 ⇒ 按原版死亡链放行（不再 fail-closed）");
        }
    }
}
