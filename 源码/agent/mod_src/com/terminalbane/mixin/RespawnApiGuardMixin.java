package com.terminalbane.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【修937】**服务端 respawn API 闸**（补外部审计指出的 P0）。
 *
 * <p>已有 {@code RespawnGuardMixin} 拦的是**客户端包**（`PERFORM_RESPAWN`）；
 * 但任何模组都可以直接调 `PlayerList.respawn(ServerPlayer, boolean)` 把玩家重新造出来。
 * 这条 API 面以前没有闸 —— 现在补上：
 *
 * <p>判据：玩家**仍在世界且受护**（`!isRemoved() && !allowRespawn()`）⇒ 拒绝重生，原样返回该玩家。
 * 真死/已摘除的玩家照常走原版重生链。
 */
@Mixin(value = PlayerList.class, remap = false)
public class RespawnApiGuardMixin {

    @Inject(method = "m_11236_(Lnet/minecraft/server/level/ServerPlayer;Z)Lnet/minecraft/server/level/ServerPlayer;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardRespawnApi(ServerPlayer player, boolean keepInventory,
                                              CallbackInfoReturnable<ServerPlayer> cir) {
        com.terminalbane.core.AppliedMark.hit("RespawnApiGuardMixin#terminalbane$guardRespawnApi");
        if (!com.terminalbane.core.MixinGate.allow("RespawnApiGuardMixin#terminalbane$guardRespawnApi")) {
            return;
        }
        try {
            if (player == null || player.isRemoved()) {
                return;   // 已经真死/摘除 ⇒ 交给原版
            }
            if (com.terminalbane.core.PlayerLifecycleCoordinator.allowRespawn(player)) {
                return;   // 我方显式允许（剑杀/研究档）
            }
            com.terminalbane.core.GuardEvents.reportThrottled("respawnApi:" + player.getUUID(),
                    "[修937 respawn API 闸] 拒绝服务端直接重生（玩家仍在场且受护）｜"
                            + player.getName().getString());
            cir.setReturnValue(player);
        } catch (Throwable ignored) { /* 允许：闸门自身异常不阻断原版重生 */ com.terminalbane.core.SilentWatch.note("mixin:RespawnApiGuardMixin#1", ignored);}
    }
}
