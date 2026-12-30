package com.terminalbane.net;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * 【修945】裸靶幻影通道（`terminalbane:ghost`）。
 *
 * <p>只做一件事：把"**客户端要显示哪个 id 的玩家幻影**"告诉真客户端。
 * 与战场指令无关，也不需要任何权限 —— 它只让客户端**看见**服务端已经存在的裸靶子。
 */
public final class GhostNet {

    private static final String PROTO = "1";
    private static SimpleChannel CHANNEL;
    private static boolean inited;
    private static final java.util.concurrent.atomic.AtomicLong SENT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1104】幽灵实锤下发计数。 */
    private static final java.util.concurrent.atomic.AtomicLong MISS_SENT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1104】同 entityId 的反馈节流（3 秒一条）：幽灵被打会连点，不节流就是每剑一包。 */
    private static final java.util.Map<Integer, Long> MISS_COOL =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    private static final long MISS_COOL_MS = 3_000L;

    private GhostNet() {
    }

    public static synchronized void register() {
        if (inited) {
            return;
        }
        inited = true;
        try {
            CHANNEL = NetworkRegistry.newSimpleChannel(
                    new ResourceLocation("terminalbane", "ghost"),
                    () -> PROTO, PROTO::equals, PROTO::equals);
            CHANNEL.registerMessage(0, GhostSpawnPacket.class,
                    GhostSpawnPacket::encode, GhostSpawnPacket::decode, GhostSpawnPacket::handle,
                    java.util.Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            // 【修1104】幽灵实锤反馈（服务端→客户端）：交互目标在服务端实体表里查无此人时下发
            CHANNEL.registerMessage(1, GhostMissPacket.class,
                    GhostMissPacket::encode, GhostMissPacket::decode, GhostMissPacket::handle,
                    java.util.Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            com.terminalbane.core.GuardEvents.reportThrottled("ghostNetRegister",
                    "[修946 裸靶幻影] 通道已注册：terminalbane:ghost（含修1104 幽灵实锤反馈）");
        } catch (Throwable t) {
            CHANNEL = null;   // 注册失败只影响幻影，不影响主逻辑
            com.terminalbane.core.SilentWatch.note("GhostNet.register", t);
            com.terminalbane.core.GuardEvents.reportThrottled("ghostNetRegisterFail",
                    "[修946 裸靶幻影] 通道注册失败：" + t.getClass().getSimpleName());
        }
    }

    /**
     * 【修1104】广播"这个 entityId 在服务端查无此实体"给所有在线真玩家。
     * <p>由 {@code InteractGhostProbeMixin}（getTarget RETURN == null）触发；
     * 同 id 3 秒节流（连点不刷包），通道未注册/无玩家时静默跳过。
     */
    public static void broadcastGhostMiss(int entityId) {
        try {
            if (CHANNEL == null || entityId <= 0) {
                return;
            }
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            Long until = MISS_COOL.get(Integer.valueOf(entityId));
            if (until != null && now < until.longValue()) {
                return;
            }
            MISS_COOL.put(Integer.valueOf(entityId), Long.valueOf(now + MISS_COOL_MS));
            if (MISS_COOL.size() > 256) {
                MISS_COOL.clear();
            }
            GhostMissPacket p = new GhostMissPacket(entityId);
            int n = 0;
            net.minecraft.server.MinecraftServer srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null) {
                return;
            }
            for (ServerPlayer viewer : srv.getPlayerList().getPlayers()) {
                if (viewer == null || viewer.connection == null || viewer.connection.connection == null) {
                    continue;
                }
                CHANNEL.sendTo(p, viewer.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
                n++;
            }
            MISS_SENT.incrementAndGet();
            if (n > 0) {
                com.terminalbane.core.GuardEvents.reportThrottled("ghostMiss:" + entityId,
                        "[修1104 幽灵实锤] 服务端按 id=" + entityId + " 查交互目标 ⇒ 实体表查无此人"
                                + " ⇒ 已广播反馈给 " + n + " 个客户端");
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("GhostNet.broadcastGhostMiss", t);
        }
    }

    /** 把某个裸靶子的幻影发给所有真玩家（不含假玩家自己）。 */
    public static void broadcastGhost(MinecraftServer srv, ServerPlayer fp) {
        broadcastGhost(srv, fp, fp == null ? null : fp.getUUID());
    }

    /**
     * 【修947】带 uuid 快照的版本：服务端假人的 UUID 在 01:27:25 被换过
     * （26284eeb → 2d0dd625），如果这里再读一次 {@code fp.getUUID()}，
     * 客户端拿到的 uuid 会和 PlayerInfo/AddPlayer 不是同一个 ⇒ 实体表里对不上。
     */
    public static void broadcastGhost(MinecraftServer srv, ServerPlayer fp, java.util.UUID uid) {
        try {
            if (CHANNEL == null || srv == null || fp == null) {
                return;
            }
            java.util.UUID use = uid != null ? uid : fp.getUUID();
            GhostSpawnPacket p = new GhostSpawnPacket(use, fp.getName().getString(),
                    fp.getId(), fp.getX(), fp.getY(), fp.getZ(), fp.getYRot(), fp.getXRot());
            int n = 0;
            for (ServerPlayer viewer : srv.getPlayerList().getPlayers()) {
                if (viewer == fp || viewer.connection == null) {
                    continue;
                }
                CHANNEL.sendTo(p, viewer.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
                n++;
            }
            SENT.incrementAndGet();
            // 【修947】把"实体 uuid / 档案 uuid 是否一致"一起打出来：
            //   01:27:25 那局实体=26284eeb、档案=2d0dd625 —— 原版 AddPlayer 取的是**档案 id**，
            //   而 PlayerInfo 条目取的是**实体 uuid**，两个包因此永远对不上（见 FakeHolderSpawner 修947）。
            java.util.UUID prof = null;
            try {
                prof = fp.getGameProfile() == null ? null : fp.getGameProfile().getId();
            } catch (Throwable ignored) {
                /* 允许：档案读不到就按"未知"报 */
            }
            boolean same = prof != null && prof.equals(use);
            com.terminalbane.core.GuardEvents.reportThrottled("ghost:" + fp.getId() + ":" + use + ":" + same,
                    "[修947 裸靶幻影] 已下发幻影｜id=" + fp.getId()
                            + "｜实体uuid=" + use
                            + "｜档案uuid=" + String.valueOf(prof)
                            + "｜一致=" + (same ? "是" : "否")
                            + "｜客户端=" + n);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("GhostNet.broadcastGhost", t);
        }
    }

    public static String line() {
        return "裸靶幻影=下发" + SENT.get() + "｜幽灵实锤=下发" + MISS_SENT.get()
                + (CHANNEL == null ? "（通道未注册）" : "");
    }
}
