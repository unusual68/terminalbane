package com.terminalbane.mixin;

import com.terminalbane.core.ServerEntityRoster;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAddPlayerPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1118】把"服务端下发过哪些实体"记进 {@link ServerEntityRoster}。
 *
 * <p>只搭在 <b>包包入口</b>（{@code ClientPacketListener} 的 handle 方法），不碰实体创建逻辑：
 * 包到了就登记，移除包到了就划掉，登录/换维度清空。
 *
 * <p>为什么不用 {@code ClientLevel.addEntity}：那条路<b>客户端本地 spawn 也走</b>，
 * 分不清来源，正是本次要解决的问题。
 */
@Mixin(value = ClientPacketListener.class, remap = false)
public class ClientEntityRosterMixin {

    @Inject(method = "m_6771_(Lnet/minecraft/network/protocol/game/ClientboundAddEntityPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$rosterAddEntity(ClientboundAddEntityPacket packet, CallbackInfo ci) {
        try {
            ServerEntityRoster.hook();
            ServerEntityRoster.mark(packet.getId());
        } catch (Throwable ignored) {
            /* 允许：名册失败不影响收包 */
        }
    }

    @Inject(method = "m_6482_(Lnet/minecraft/network/protocol/game/ClientboundAddPlayerPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$rosterAddPlayer(ClientboundAddPlayerPacket packet, CallbackInfo ci) {
        try {
            ServerEntityRoster.hook();
            ServerEntityRoster.mark(packet.getEntityId());
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    @Inject(method = "m_182047_(Lnet/minecraft/network/protocol/game/ClientboundRemoveEntitiesPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$rosterRemove(ClientboundRemoveEntitiesPacket packet, CallbackInfo ci) {
        try {
            for (int id : packet.getEntityIds()) {
                ServerEntityRoster.unmark(id);
            }
        } catch (Throwable ignored) {
            /* 允许：移除包解析失败，名册自然过期（下次登录清空） */
        }
    }

    @Inject(method = "m_5998_(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$rosterLogin(ClientboundLoginPacket packet, CallbackInfo ci) {
        try {
            ServerEntityRoster.hook();
            ServerEntityRoster.clear();
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    @Inject(method = "m_7992_(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$rosterRespawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        try {
            ServerEntityRoster.clear();
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }
}
