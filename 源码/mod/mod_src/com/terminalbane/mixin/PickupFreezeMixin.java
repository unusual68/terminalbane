package com.terminalbane.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 【修960】时停视觉冻结：拾取物/经验的客户端动画与音效在时停里不播。 */
@Mixin(value = ClientPacketListener.class, remap = false)
public class PickupFreezeMixin {

    @Inject(method = "m_8001_(Lnet/minecraft/network/protocol/game/ClientboundTakeItemEntityPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$takeItem(ClientboundTakeItemEntityPacket packet, CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.MixinGate.allow("PickupFreezeMixin#terminalbane$takeItem")) return;
            // 【修1218】不再 cancel 入站包：吞掉 ClientboundTakeItemEntity 会让
            //   服务端已移除的物品在客户端残留（幽灵掉落物/重复拾取）。时停只记一次账，
            //   视觉冻结由渲染侧负责，不能牺牲实体同步。
            if (com.terminalbane.core.ClientVisualFreeze.active()) {
                com.terminalbane.core.AppliedMark.hit("PickupFreezeMixin#terminalbane$takeItem");
                com.terminalbane.core.GuardEvents.reportThrottled("pickupFreezeNoCancel",
                        "[修1218] 时停中的拾取包已放行（避免客户端幽灵物品）");
            }
        } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:PickupFreezeMixin#1", ignored);}
    }
}
