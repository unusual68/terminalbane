package com.terminalbane.core;

import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * 【修626-AX · 2026-10-11】**假连接**：让"真·假玩家"能进**玩家列表**（于是客户端能看见它）。
 *
 * <p>原理：服务端把"在线玩家"的可见性交给 **玩家列表 + 区块追踪** —— 只要玩家进了列表，
 * 服务端就会给周围玩家发 {@code AddPlayer}/{@code Move}/{@code SetEquipment} 等包 ⇒ **客户端就能看见**。
 * 假玩家不需要真的客户端，所以这里：
 * <ol>
 *   <li>给它一条**真 Connection**（外面套 {@code EmbeddedChannel}，`channel()` 可用、永不作废）；</li>
 *   <li>{@link #send} 等出站方法**全部丢弃**（没有真实客户端在收，也不能让队列涨爆内存）。</li>
 * </ol>
 */
public class FakeConnListener extends ServerGamePacketListenerImpl {

    public FakeConnListener(MinecraftServer server, Connection connection, ServerPlayer player) {
        super(server, connection, player);
    }

    /** 单包出站：丢弃（没有真实客户端）。 */
    @Override
    public void send(Packet<?> packet) {
        // 丢弃
    }

    /** 带监听器的出站：丢弃（但仍回调成功，避免上层挂住）。 */
    @Override
    public void send(Packet<?> packet, PacketSendListener listener) {
        try {
            if (listener != null) {
                listener.onSuccess();
            }
        } catch (Throwable ignored) {
        }
    }
}
