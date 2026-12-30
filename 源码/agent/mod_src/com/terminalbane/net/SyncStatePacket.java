package com.terminalbane.net;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.KillStateTable;
import com.terminalbane.core.SilentWatch;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/**
 * 【20261222 · P1-6 / P0-2】服务端 → 客户端状态快照 v3（ERASED 列表 + 灭绝类型/类/命名空间/包列表 + 自愈中和会话）。
 *
 * <p>v2 相比 v1 增加：epoch/seq（防旧包覆盖新包）、分块（chunkIndex/chunkCount，单包过大时按 256 条切分）、
 * 客户端 ack（{@link SyncAckPacket}）；v3 追加 {@code sessions}（{@code 类名|根包}，让客户端本地建中和会话）。
 * 只传纯数据（UUID/entityId/维度/剩余毫秒/类型字符串/类名根包），
 * 不传实体引用、不执行任何客户端击杀；客户端只把它当本地 {@link KillStateTable} 的远端镜像与
 * {@link com.terminalbane.core.ExtinctionStore} 的远端集合。</p>
 */
public final class SyncStatePacket {

    public static final int MAX_ERASED = 2048;
    public static final int MAX_TYPES = 1024;
    public static final int MAX_SESSIONS = 128;
    public static final int CHUNK_ROWS = 256;

    public final long epoch;
    public final long seq;
    public final int chunkIndex;
    public final int chunkCount;
    public final List<KillStateTable.SyncRow> erased;
    public final List<String> extinctTypes;
    /** 【20261222 · P0-2】自愈中和会话行：{@code 类名|根包}（纯数据）。 */
    public final List<String> sessions;

    /** 兼容旧构造（单包、epoch/seq=0）。 */
    public SyncStatePacket(List<KillStateTable.SyncRow> erased, List<String> extinctTypes) {
        this(0L, 0L, 0, 1, erased, extinctTypes, null);
    }

    public SyncStatePacket(long epoch, long seq, int chunkIndex, int chunkCount,
                           List<KillStateTable.SyncRow> erased, List<String> extinctTypes) {
        this(epoch, seq, chunkIndex, chunkCount, erased, extinctTypes, null);
    }

    public SyncStatePacket(long epoch, long seq, int chunkIndex, int chunkCount,
                           List<KillStateTable.SyncRow> erased, List<String> extinctTypes,
                           List<String> sessions) {
        this.epoch = epoch;
        this.seq = seq;
        this.chunkCount = Math.max(1, chunkCount);
        this.chunkIndex = Math.max(0, Math.min(chunkIndex, this.chunkCount - 1));
        this.erased = erased == null ? new ArrayList<KillStateTable.SyncRow>() : erased;
        this.extinctTypes = extinctTypes == null ? new ArrayList<String>() : extinctTypes;
        this.sessions = sessions == null ? new ArrayList<String>() : sessions;
    }

    public static void encode(SyncStatePacket m, FriendlyByteBuf buf) {
        buf.writeLong(m.epoch);
        buf.writeLong(m.seq);
        buf.writeVarInt(m.chunkIndex);
        buf.writeVarInt(m.chunkCount);
        int en = Math.min(m.erased.size(), MAX_ERASED);
        buf.writeVarInt(en);
        for (int i = 0; i < en; i++) {
            KillStateTable.SyncRow r = m.erased.get(i);
            if (r == null || r.uuid == null) {
                buf.writeUUID(new UUID(0L, 0L));
                buf.writeVarInt(-1);
                buf.writeUtf("", 128);
                buf.writeLong(0L);
                buf.writeUtf("", 64);
            } else {
                buf.writeUUID(r.uuid);
                buf.writeVarInt(r.entityId);
                buf.writeUtf(r.dim == null ? "" : r.dim, 128);
                buf.writeLong(r.remainingMs);
                buf.writeUtf(r.why == null ? "" : r.why, 64);
            }
        }
        int tn = Math.min(m.extinctTypes.size(), MAX_TYPES);
        buf.writeVarInt(tn);
        for (int i = 0; i < tn; i++) {
            String t = m.extinctTypes.get(i);
            buf.writeUtf(t == null ? "" : t, 128);
        }
        int sn = Math.min(m.sessions.size(), MAX_SESSIONS);
        buf.writeVarInt(sn);
        for (int i = 0; i < sn; i++) {
            String s = m.sessions.get(i);
            buf.writeUtf(s == null ? "" : s, 256);
        }
    }

    public static SyncStatePacket decode(FriendlyByteBuf buf) {
        long epoch = buf.readLong();
        long seq = buf.readLong();
        int chunkIndex = buf.readVarInt();
        int chunkCount = buf.readVarInt();
        int en = Math.max(0, Math.min(buf.readVarInt(), MAX_ERASED));
        List<KillStateTable.SyncRow> erased = new ArrayList<KillStateTable.SyncRow>(en);
        for (int i = 0; i < en; i++) {
            UUID uuid = buf.readUUID();
            int eid = buf.readVarInt();
            String dim = buf.readUtf(128);
            long rem = buf.readLong();
            String why = buf.readUtf(64);
            if (eid != -1) {
                erased.add(new KillStateTable.SyncRow(uuid, eid, dim, rem, why));
            }
        }
        int tn = Math.max(0, Math.min(buf.readVarInt(), MAX_TYPES));
        List<String> types = new ArrayList<String>(tn);
        for (int i = 0; i < tn; i++) {
            types.add(buf.readUtf(128));
        }
        int sn = Math.max(0, Math.min(buf.readVarInt(), MAX_SESSIONS));
        List<String> sessions = new ArrayList<String>(sn);
        for (int i = 0; i < sn; i++) {
            sessions.add(buf.readUtf(256));
        }
        return new SyncStatePacket(epoch, seq, chunkIndex, chunkCount, erased, types, sessions);
    }

    public static void handle(SyncStatePacket m, Supplier<NetworkEvent.Context> sup) {
        NetworkEvent.Context ctx = sup.get();
        ctx.enqueueWork(() -> {
            try {
                BaneSyncNet.receive(m);
            } catch (Throwable t) {
                SilentWatch.note("SyncStatePacket.handle", t);
            }
        });
        ctx.setPacketHandled(true);
    }
}
