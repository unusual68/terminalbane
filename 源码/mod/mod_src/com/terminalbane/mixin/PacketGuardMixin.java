package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import com.terminalbane.core.GuardEvents;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 数据包守护（第31轮修12 · **通用**，B 组 8）：
 * 注入 {@code ClientPacketListener#m_5682_}（handleMovePlayer，服务端位置同步包）。
 * <p>
 * 当且仅当**调用栈来自第三方**（{@link BaneModRegistry#fromThirdParty}）→ 取消这次位置校正，
 * 防止第三方用伪造的位置包把你**硬拉走 / 拉进虚空**。
 * <p>
 * 原版联机 / 反作弊 / 我们自己 → 栈里没有第三方帧 → 一律放行（正常同步不受影响）。
 */
@Mixin(value = ClientPacketListener.class, remap = false)
public class PacketGuardMixin {

    @Inject(method = "m_5682_(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardMovePacket(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PacketGuardMixin#terminalbane$guardMovePacket")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("PacketGuardMixin#terminalbane$guardMovePacket");
        try {
            if (!BaneConfig.packetGuard) {
                return;
            }
            // P1 安全子集：只拦明确非法的 NaN/Infinity，不干扰正常手机移动、传送和重生同步。
            double px = packet == null ? Double.NaN : packet.getX();
            double py = packet == null ? Double.NaN : packet.getY();
            double pz = packet == null ? Double.NaN : packet.getZ();
            if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(pz)) {
                ci.cancel();
                GuardEvents.reportThrottled("packetguard-nonfinite", "位置包守护：拦截非有限坐标");
                return;
            }
            if (BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack())) {
                ci.cancel();
                GuardEvents.reportThrottled("packetguard", "数据包守护：已拦截第三方位置包（防硬拉）");
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:PacketGuardMixin#1", ignored);}
    }
}
