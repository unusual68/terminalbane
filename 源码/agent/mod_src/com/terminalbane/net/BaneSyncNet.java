package com.terminalbane.net;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.ExtinctionStore;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.KillStateTable;
import com.terminalbane.core.NeutralizeSession;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.TrustedClock;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * 【20261222 · P1-6】状态快照通道 v2（`terminalbane:sync`）。
 *
 * <p>登录/换维度/重生时给该玩家发一份全量快照；服务端每 5 秒（有状态时）向在线玩家广播。
 * 快照按 {@value SyncStatePacket#CHUNK_ROWS} 条分块，带 epoch/seq 与 chunkIndex/chunkCount；
 * 客户端收齐后应用并回 {@link SyncAckPacket}。客户端忽略旧 epoch/seq，避免重连/乱序旧包覆盖新状态。
 * 只读同步，不授予任何权限。</p>
 */
public final class BaneSyncNet {

    private static final String PROTO = "3";
    private static SimpleChannel CHANNEL;
    private static boolean inited;
    private static final AtomicLong SENT = new AtomicLong();
    private static final AtomicLong SNAPSHOTS_SENT = new AtomicLong();
    private static final AtomicLong CHUNKS_SENT = new AtomicLong();
    private static final AtomicLong ACKS = new AtomicLong();
    private static final AtomicLong STALE_IGNORED = new AtomicLong();
    private static final long PERIOD_MS = 5000L;
    private static final long EPOCH = System.currentTimeMillis();
    private static final AtomicLong SEQ = new AtomicLong();
    private static volatile long lastBroadcastMs;
    private static volatile long lastAckEpoch;
    private static volatile long lastAckSeq;
    private static volatile long lastAppliedEpoch;
    private static volatile long lastAppliedSeq;
    private static volatile String last = "-";

    /** 客户端分块重组缓冲：key=epoch:seq。 */
    private static final Map<String, Pending> PENDING = new HashMap<String, Pending>();
    private static final int MAX_PENDING = 8;

    private static final class Pending {
        final long epoch;
        final long seq;
        final int count;
        final SyncStatePacket[] parts;

        Pending(long epoch, long seq, int count) {
            this.epoch = epoch;
            this.seq = seq;
            this.count = count;
            this.parts = new SyncStatePacket[count];
        }
    }

    private BaneSyncNet() {
    }

    public static synchronized void register() {
        if (inited) {
            return;
        }
        inited = true;
        try {
            CHANNEL = NetworkRegistry.newSimpleChannel(
                    new ResourceLocation("terminalbane", "sync"),
                    () -> PROTO, PROTO::equals, PROTO::equals);
            CHANNEL.registerMessage(0, SyncStatePacket.class,
                    SyncStatePacket::encode, SyncStatePacket::decode, SyncStatePacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            CHANNEL.registerMessage(1, SyncAckPacket.class,
                    SyncAckPacket::encode, SyncAckPacket::decode, SyncAckPacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_SERVER));
            GuardEvents.reportThrottled("baneSyncRegister",
                    "[20261222 状态同步 v2] 通道已注册：terminalbane:sync（分块/epoch/seq/ack）");
        } catch (Throwable t) {
            CHANNEL = null;
            SilentWatch.note("BaneSyncNet.register", t);
            GuardEvents.reportThrottled("baneSyncRegisterFail",
                    "[20261222 状态同步] 通道注册失败：" + t.getClass().getSimpleName());
        }
    }

    /** 给单个玩家发一份全量快照（登录/换维度/重生时）。 */
    public static void snapshotTo(ServerPlayer player) {
        try {
            if (player == null || CHANNEL == null) {
                return;
            }
            if (player.connection == null || player.connection.connection == null) {
                return;
            }
            List<SyncStatePacket> packets = buildPackets();
            for (SyncStatePacket p : packets) {
                CHANNEL.sendTo(p, player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
                CHUNKS_SENT.incrementAndGet();
                SENT.incrementAndGet();
            }
            SNAPSHOTS_SENT.incrementAndGet();
            last = "单发 " + player.getGameProfile().getName() + " 块=" + packets.size();
        } catch (Throwable t) {
            SilentWatch.note("BaneSyncNet.snapshotTo", t);
        }
    }

    /** 向所有在线玩家广播全量快照（服务端主线程调用）。 */
    public static void broadcast(MinecraftServer server) {
        try {
            if (server == null || CHANNEL == null) {
                return;
            }
            if (server.getPlayerList() == null) {
                return;
            }
            List<SyncStatePacket> packets = buildPackets();
            int n = 0;
            for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
                if (viewer == null || viewer.connection == null || viewer.connection.connection == null) {
                    continue;
                }
                for (SyncStatePacket p : packets) {
                    CHANNEL.sendTo(p, viewer.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
                    CHUNKS_SENT.incrementAndGet();
                    SENT.incrementAndGet();
                }
                SNAPSHOTS_SENT.incrementAndGet();
                n++;
            }
            if (n > 0) {
                last = "广播 " + n + " 人 块=" + packets.size();
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneSyncNet.broadcast", t);
        }
    }

    /** 服务端 tick 驱动：5 秒节流，无状态时不发。 */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null || CHANNEL == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastBroadcastMs < PERIOD_MS) {
                return;
            }
            lastBroadcastMs = now;
            if (KillStateTable.quickEmpty() && ExtinctionStore.snapshotTypes().isEmpty()
                    && NeutralizeSession.snapshotSessions().isEmpty()) {
                return;
            }
            broadcast(server);
        } catch (Throwable t) {
            SilentWatch.note("BaneSyncNet.tick", t);
        }
    }

    /** 生成当前状态的分块快照；每块行数 ≤ CHUNK_ROWS，类型/会话同块切片（v3）。 */
    private static List<SyncStatePacket> buildPackets() {
        List<KillStateTable.SyncRow> rows = KillStateTable.snapshotErasedForSync();
        List<String> types = ExtinctionStore.snapshotTypes();
        List<String> sessions = NeutralizeSession.snapshotSessions();
        int rc = (rows.size() + SyncStatePacket.CHUNK_ROWS - 1) / SyncStatePacket.CHUNK_ROWS;
        int tc = (types.size() + SyncStatePacket.CHUNK_ROWS - 1) / SyncStatePacket.CHUNK_ROWS;
        int sc = (sessions.size() + SyncStatePacket.CHUNK_ROWS - 1) / SyncStatePacket.CHUNK_ROWS;
        int count = Math.max(1, Math.max(rc, Math.max(tc, sc)));
        long seq = SEQ.incrementAndGet();
        List<SyncStatePacket> out = new ArrayList<SyncStatePacket>(count);
        for (int i = 0; i < count; i++) {
            int rs = i * SyncStatePacket.CHUNK_ROWS;
            int re = Math.min(rows.size(), rs + SyncStatePacket.CHUNK_ROWS);
            int ts = i * SyncStatePacket.CHUNK_ROWS;
            int te = Math.min(types.size(), ts + SyncStatePacket.CHUNK_ROWS);
            int ss = i * SyncStatePacket.CHUNK_ROWS;
            int se = Math.min(sessions.size(), ss + SyncStatePacket.CHUNK_ROWS);
            List<KillStateTable.SyncRow> rPart = rs < rows.size()
                    ? new ArrayList<KillStateTable.SyncRow>(rows.subList(rs, re)) : new ArrayList<KillStateTable.SyncRow>();
            List<String> tPart = ts < types.size()
                    ? new ArrayList<String>(types.subList(ts, te)) : new ArrayList<String>();
            List<String> sPart = ss < sessions.size()
                    ? new ArrayList<String>(sessions.subList(ss, se)) : new ArrayList<String>();
            out.add(new SyncStatePacket(EPOCH, seq, i, count, rPart, tPart, sPart));
        }
        return out;
    }

    /** 客户端收到一块：重组完整后应用并 ack；旧 epoch/seq 直接丢弃。 */
    public static void receive(SyncStatePacket m) {
        try {
            if (m == null) {
                return;
            }
            if (m.epoch < lastAppliedEpoch
                    || (m.epoch == lastAppliedEpoch && m.seq < lastAppliedSeq)) {
                STALE_IGNORED.incrementAndGet();
                return;
            }
            if (m.chunkCount <= 1) {
                apply(m.epoch, m.seq, m.erased, m.extinctTypes, m.sessions);
                sendAck(m.epoch, m.seq);
                return;
            }
            String key = m.epoch + ":" + m.seq;
            Pending pend = PENDING.get(key);
            if (pend == null || pend.count != m.chunkCount) {
                if (PENDING.size() >= MAX_PENDING) {
                    PENDING.clear();
                }
                pend = new Pending(m.epoch, m.seq, m.chunkCount);
                PENDING.put(key, pend);
            }
            if (m.chunkIndex < 0 || m.chunkIndex >= pend.count) {
                return;
            }
            pend.parts[m.chunkIndex] = m;
            for (int i = 0; i < pend.count; i++) {
                if (pend.parts[i] == null) {
                    return;
                }
            }
            List<KillStateTable.SyncRow> allRows = new ArrayList<KillStateTable.SyncRow>();
            List<String> allTypes = new ArrayList<String>();
            List<String> allSessions = new ArrayList<String>();
            for (int i = 0; i < pend.count; i++) {
                SyncStatePacket p = pend.parts[i];
                allRows.addAll(p.erased);
                allTypes.addAll(p.extinctTypes);
                allSessions.addAll(p.sessions);
            }
            PENDING.remove(key);
            apply(m.epoch, m.seq, allRows, allTypes, allSessions);
            sendAck(m.epoch, m.seq);
        } catch (Throwable t) {
            SilentWatch.note("BaneSyncNet.receive", t);
        }
    }

    private static void apply(long epoch, long seq, List<KillStateTable.SyncRow> rows,
                              List<String> types, List<String> sessions) {
        KillStateTable.applyRemoteErased(rows);
        ExtinctionStore.applyRemoteTypes(types);
        NeutralizeSession.applyRemoteSessions(sessions);
        lastAppliedEpoch = epoch;
        lastAppliedSeq = seq;
        GuardEvents.reportThrottled("syncStateRecv",
                "[20261222 状态同步 v3] 应用服务端快照：epoch=" + epoch + " seq=" + seq
                        + " ERASED=" + (rows == null ? 0 : rows.size())
                        + " 类型=" + (types == null ? 0 : types.size())
                        + " 会话=" + (sessions == null ? 0 : sessions.size()));
    }

    private static void sendAck(long epoch, long seq) {
        try {
            if (CHANNEL != null) {
                CHANNEL.sendToServer(new SyncAckPacket(epoch, seq));
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneSyncNet.sendAck", t);
        }
    }

    /** 服务端收到客户端 ack（由 SyncAckPacket 在主线程调用）。 */
    public static void noteAck(long epoch, long seq) {
        try {
            if (epoch > lastAckEpoch || (epoch == lastAckEpoch && seq > lastAckSeq)) {
                lastAckEpoch = epoch;
                lastAckSeq = seq;
            }
            ACKS.incrementAndGet();
            GuardEvents.reportThrottled("syncAck",
                    "[20261222 状态同步 v2] 客户端已确认：epoch=" + epoch + " seq=" + seq);
        } catch (Throwable t) {
            SilentWatch.note("BaneSyncNet.noteAck", t);
        }
    }

    public static String line() {
        return "状态同步v3=发送" + SENT.get() + "/块" + CHUNKS_SENT.get() + "/快照" + SNAPSHOTS_SENT.get()
                + "/确认" + ACKS.get() + "/旧包" + STALE_IGNORED.get()
                + (CHANNEL == null ? "（通道未注册）" : "") + "｜" + last;
    }
}
