package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45DE · 修577】<b>服务端→客户端包取证</b>（观测；不改行为）。
 *
 * <p>注入 {@code Connection.send} 的两个重载（SRG {@code m_129512_} / {@code m_243124_}）HEAD：
 * 只看关注名单包型（BossEvent/实体数据/装备/容器/属性/效果/实体增删等，判据在
 * {@code TracePoint.notePacket}），命中且第三方发起才记账 ⇒
 * {@code [车45DE 写入者取证] 服务端→客户端包：…｜发出者=类#方法:行}。
 *
 * <p>热路径纪律：包类名过滤零分配（getName 缓存字符串 contains），之后才 2s 节流 + 拍栈。
 */
@Mixin(value = net.minecraft.network.Connection.class, remap = false)
public class ConnectionSendTraceMixin {

    @Inject(method = "m_129512_", at = @At("HEAD"), remap = false)
    private void terminalbane$traceSend1(net.minecraft.network.protocol.Packet packet, CallbackInfo ci) {
        com.terminalbane.core.TracePoint.notePacket(packet);
    }

    @Inject(method = "m_243124_", at = @At("HEAD"), remap = false)
    private void terminalbane$traceSend2(net.minecraft.network.protocol.Packet packet, net.minecraft.network.PacketSendListener listener, CallbackInfo ci) {
        com.terminalbane.core.TracePoint.notePacket(packet);
    }
}