package com.terminalbane.net;

import java.util.function.Supplier;

import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/**
 * 【20261222 · P1-6】客户端确认包：收到一版完整快照后回 ack（epoch+seq）。
 * 仅用于服务端自证/排障，不参与任何权限或状态判定。
 */
public final class SyncAckPacket {
    public final long epoch;
    public final long seq;

    public SyncAckPacket(long epoch, long seq) {
        this.epoch = epoch;
        this.seq = seq;
    }

    public static void encode(SyncAckPacket m, FriendlyByteBuf buf) {
        buf.writeLong(m.epoch);
        buf.writeLong(m.seq);
    }

    public static SyncAckPacket decode(FriendlyByteBuf buf) {
        return new SyncAckPacket(buf.readLong(), buf.readLong());
    }

    public static void handle(SyncAckPacket m, Supplier<NetworkEvent.Context> sup) {
        NetworkEvent.Context ctx = sup.get();
        ctx.enqueueWork(() -> {
            try {
                BaneSyncNet.noteAck(m.epoch, m.seq);
            } catch (Throwable t) {
                SilentWatch.note("SyncAckPacket.handle", t);
            }
        });
        ctx.setPacketHandled(true);
    }
}
