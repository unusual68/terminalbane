package com.terminalbane.core;

import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddPlayerPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.PacketDistributor;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;

/**
 * 【修942】**镜像连接**：假玩家"有自己的 ServerPlayer"，但出站包**转发给真正的房主客户端**。
 *
 * <p>为什么重写：之前假玩家的连接是"垃圾桶"（`send()` 全部丢弃），所以原版的可见性链路
 * （`PlayerList` 发 PlayerInfo、`ChunkMap.TrackedEntity` 发 AddPlayer）对假玩家**全部空转**，
 * 只能靠我们手写补包 —— 顺序/时机一旦偏一点，客户端 `handleAddPlayer` 里
 * `playerInfoMap.get(uuid)` 拿到 null 就静默 return（这就是"裸靶子看不见"的根因）。
 *
 * <p>现在：假玩家的出站包**按白名单**转发给房主，原版链路自然生效（PlayerInfo 先、AddPlayer 后）。
 * 白名单只放"实体/玩家外观与状态"类包，**绝不转发**：断开/踢人、资源包、登录握手、聊天、命令树。
 *
 * <p>安全：转发目标为 null（房主下线）时丢弃；单个包转发异常只记一次，不影响其它包。
 */
public class MirrorConnListener extends FakeConnListener {

    /** 只转发这些包（其余一律丢弃）。 */
    private static boolean forwardable(Packet<?> p) {
        return p instanceof ClientboundPlayerInfoUpdatePacket
                || p instanceof ClientboundPlayerInfoRemovePacket
                || p instanceof ClientboundAddPlayerPacket
                || p instanceof ClientboundRemoveEntitiesPacket
                || p instanceof ClientboundSetEntityDataPacket
                || p instanceof ClientboundTeleportEntityPacket
                || p instanceof ClientboundRotateHeadPacket
                || p instanceof ClientboundMoveEntityPacket
                || p instanceof ClientboundSetEquipmentPacket
                || p instanceof ClientboundSetHealthPacket
                || p instanceof ClientboundEntityEventPacket
                || p instanceof ClientboundSetPassengersPacket;
    }

    private final java.util.UUID ownerId;
    /** 【修1081-M6】构造参数直存：旧 server() 反射 f_9742_（那是 player 字段，ServerPlayer 不是
     *  MinecraftServer，instanceof 恒 false）⇒ server()/owner() 恒 null，镜像转发整体空转；
     *  且每次 send 都反射一次。这里改为构造期快照，零反射。 */
    private final MinecraftServer srvRef;

    public MirrorConnListener(MinecraftServer server, Connection connection, ServerPlayer player,
                              java.util.UUID ownerId) {
        super(server, connection, player);
        this.ownerId = ownerId;
        this.srvRef = server;
    }

    private ServerPlayer owner() {
        try {
            return srvRef == null || ownerId == null ? null : srvRef.getPlayerList().getPlayer(ownerId);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void send(Packet<?> packet) {
        try {
            if (packet == null || !forwardable(packet)) {
                return;
            }
            ServerPlayer o = owner();
            if (o == null || o.connection == null || (Object) o.connection == (Object) this) {
                return;
            }
            o.connection.send(packet);
        } catch (Throwable t) {
            SilentWatch.count("MirrorConnListener.send", t);
        }
    }

    @Override
    public void send(Packet<?> packet, net.minecraft.network.PacketSendListener listener) {
        send(packet);
        try {
            if (listener != null) {
                listener.onSuccess();
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }
}
