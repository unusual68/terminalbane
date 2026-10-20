package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 坐标守护（第31轮修11 · **通用**）。
 * <p>
 * 每 tick 记录每个在线玩家的坐标；若**同维度内**发生「异常大位移」（单 tick 超过 {@link #MAX_JUMP} 格，
 * 正常走路 / 鞘翅都不可能）→ 视为「被第三方拉走」，直接 {@code teleportTo} 拉回原位并记录。
 * <p>
 * 跨维度（传送门 / 维度切换）→ 重置快照、放行。
 */
public final class PositionGuard {

    /** 单 tick 允许的最大位移（格）。正常移动 < 5；鞘翅 < 5；传送 = 瞬间大位移。 */
    private static final double MAX_JUMP = 64.0D;

    private static final class Snap {
        final String dim;
        double x;
        double y;
        double z;

        Snap(String dim, double x, double y, double z) {
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private static final java.util.Map<java.util.UUID, Snap> SNAP = new java.util.concurrent.ConcurrentHashMap<>();

    /** 第31轮修19：被拉回的累计次数（供「移动体检」诊断显示）。 */
    private static final java.util.concurrent.atomic.AtomicLong REVERTS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 第31轮修19：坐标守护拉回次数。 */
    public static long revertCount() {
        return REVERTS.get();
    }

    private PositionGuard() {
    }

    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.positionGuard || server == null) {
                return;
            }
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                try {
                    String dim = player.level().dimension().location().toString();
                    double x = player.getX();
                    double y = player.getY();
                    double z = player.getZ();
                    // 【修281】持剑玩家传送放行：/tp 大位移不算“被拉走”（坐标守护让路）
                    if (com.terminalbane.core.BaneGuard.holding(player)) {
                        SNAP.put(player.getUUID(), new Snap(dim, x, y, z));
                        continue;
                    }
                    Snap snap = SNAP.get(player.getUUID());
                    if (snap == null || !snap.dim.equals(dim)) {
                        SNAP.put(player.getUUID(), new Snap(dim, x, y, z));
                        continue;
                    }
                    double dx = x - snap.x;
                    double dy = y - snap.y;
                    double dz = z - snap.z;
                    double dist2 = dx * dx + dy * dy + dz * dz;
                    if (dist2 > MAX_JUMP * MAX_JUMP) {
                        int dist = (int) Math.sqrt(dist2);
                        player.teleportTo(snap.x, snap.y, snap.z);
                        REVERTS.incrementAndGet(); // 第31轮修19：计数（「移动体检」会显示）
                        GuardEvents.reportThrottled("posguard",
                                "坐标守护：异常位移 " + dist + " 格，已拉回");
                    } else {
                        snap.x = x;
                        snap.y = y;
                        snap.z = z;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
}