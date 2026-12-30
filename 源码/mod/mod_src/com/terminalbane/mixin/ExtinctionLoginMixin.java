package com.terminalbane.mixin;

import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【v56 · 修1133】玩家级持久化灭绝：拒绝被标记的 UUID 加入服务器。
 *
 * <p>对应 参考实现的 {@code PlayerListExtinctionMixin.canPlayerLogin}。
 * 默认关闭（{@link com.terminalbane.core.BaneConfig#extinctionPersist}=false 且需显式 markPlayer），
 * 只拦被 {@link com.terminalbane.core.ExtinctionStore#markPlayer} 落盘标记的 UUID。
 *
 * <p>SRG 核对（javap 实测 forge-1.20.1-47.4.20-srg.jar）：
 * {@code PlayerList.m_6418_(SocketAddress, GameProfile)Component} = canPlayerLogin。
 */
@Mixin(value = PlayerList.class, remap = false)
public abstract class ExtinctionLoginMixin {

    @Inject(method = "m_6418_(Ljava/net/SocketAddress;Lcom/mojang/authlib/GameProfile;)Lnet/minecraft/network/chat/Component;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$extinctionLogin(java.net.SocketAddress address, com.mojang.authlib.GameProfile profile,
                                              CallbackInfoReturnable<net.minecraft.network.chat.Component> cir) {
        if (!com.terminalbane.core.MixinGate.allow("ExtinctionLoginMixin#terminalbane$extinctionLogin")) {
            return;
        }
        try {
            java.util.UUID id = profile == null ? null : profile.getId();
            if (id != null && com.terminalbane.core.ExtinctionStore.isPlayerBanned(id)) {
                cir.setReturnValue(net.minecraft.network.chat.Component.literal("已被本机拒绝加入"));
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:ExtinctionLoginMixin#1", t);
        }
    }
}
