package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45DW · 修590】<b>出包对偶闸</b>（V3-1；只审计）。
 *
 * <p>挂 {@code Connection#send(Packet)}（SRG {@code m_129512_}）的 HEAD：
 * 当包是 {@code Serverbound*} 且栈里有第三方帧 ⇒ 记 {@code [车45DW 出包闸]}（2s 节流）。
 * <b>不取消</b>（出向包拦截破坏协议同步）。真实网络路径（Netty 栈）不记。
 */
@Mixin(value = net.minecraft.network.Connection.class, remap = false)
public class ClientOutboundGateMixin {

    @Inject(method = "m_129512_(Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$outbound(net.minecraft.network.protocol.Packet packet, CallbackInfo ci) {
        try {
            com.terminalbane.core.OutboundGate.check(packet);
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientOutboundGateMixin#1", ignored);}
    }
}