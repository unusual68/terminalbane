package com.terminalbane.mixin;

import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * P0：保护中的玩家不接受客户端自动重生包。
 *
 * <p>客户端死亡自救不能替代服务端生命周期裁决。若免死闸已经拦下
 * {@code ServerPlayer.die}，旧实体仍在玩家列表中时再处理 PERFORM_RESPAWN
 * 会创建同 UUID 克隆，破坏实体追踪/区块分区，最终表现为搜不到自己且无法移动。
 * 真正已经被移除的玩家不满足本闸条件，仍交给原版重生链。</p>
 */
@Mixin(value = ServerGamePacketListenerImpl.class, remap = false)
public class RespawnGuardMixin {
    @Shadow @Final
    private net.minecraft.server.level.ServerPlayer f_9743_;

    @Inject(method = "m_6272_(Lnet/minecraft/network/protocol/game/ServerboundClientCommandPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardRespawn(
            ServerboundClientCommandPacket packet, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("RespawnGuardMixin#terminalbane$guardRespawn")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("RespawnGuardMixin#terminalbane$guardRespawn");
        try {
            if (packet == null
                    || packet.getAction() != ServerboundClientCommandPacket.Action.PERFORM_RESPAWN) {
                return;
            }
            net.minecraft.server.level.ServerPlayer player = this.f_9743_;
            // 【2026-12-13】自伤测试：允许重生，别把“保护态自动重生包”拦下来
            if (player != null && com.terminalbane.core.SelfKillPass.active(player)) {
                return;
            }
            // 只拦“服务端仍认为玩家在场”的保护态伪重生；真死/已摘除仍走原版。
            // 自家剑命中属于显式允许真死的反面对照，必须放行其重生请求。
            if (player != null && !player.isRemoved()
                    && !com.terminalbane.core.PlayerLifecycleCoordinator.allowRespawn(player)) {
                com.terminalbane.core.GuardEvents.reportThrottled(
                        "respawnGuard:" + player.getUUID(),
                        "玩家死亡保护：拒绝保护态自动重生包，避免同 UUID 克隆/追踪断链");
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:RespawnGuardMixin#1", ignored);}
    }
}
