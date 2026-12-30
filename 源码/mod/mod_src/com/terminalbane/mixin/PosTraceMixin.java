package com.terminalbane.mixin;

import com.terminalbane.client.PosTrace;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 位置包追踪（第31轮修23）：客户端收到「服务端把我的坐标改成 X」时前后各打一行。
 * <p>
 * SRG 核对（对 1.20.1 运行时 srg jar 的 {@code javap -p -s}）：
 * {@code ClientPacketListener.m_5682_(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V}
 * = {@code handleMovePlayer} ✓ 存在。
 */
@Mixin(value = ClientPacketListener.class, remap = false)
public class PosTraceMixin {

    @Inject(method = "m_5682_(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$beforePosPacket(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("PosTraceMixin#terminalbane$beforePosPacket");
        PosTrace.markPacket("收到服务端位置包（处理前）");
    }

    @Inject(method = "m_5682_(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V",
            at = @At("RETURN"), remap = false)
    private void terminalbane$afterPosPacket(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("PosTraceMixin#terminalbane$afterPosPacket");
        PosTrace.markPacket("收到服务端位置包（已应用）");
    }
}
