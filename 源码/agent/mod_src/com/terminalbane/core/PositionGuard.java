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
        /** 【perf653】存维度键对象（ResourceKey 是维度单例），不再每 tick toString() 分配字符串。 */
        final Object dim;
        double x;
        double y;
        double z;

        Snap(Object dim, double x, double y, double z) {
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

    /** P1 生命周期切换后清理旧坐标快照，避免 Clone/换维度被旧位置拉回。 */
    public static void reset(java.util.UUID id) {
        if (id != null) SNAP.remove(id);
    }

    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.positionGuard || server == null) {
                return;
            }
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                try {
                    Object dim = player.level().dimension();
                    double x = player.getX();
                    double y = player.getY();
                    double z = player.getZ();
                    // 【修830·P0-3】原来"持剑 = 放行"是**对手可控条件**（自己给自己发一把剑即可自豁免），
                    // 且字段级写只有这一层兜底 ⇒ 等于字段级改写零门禁零告警。
                    // 现在：只有"持剑 且 是 OP"才放行，而且放行也要留痕；非 OP 持剑照常拉回。
                    boolean sword = com.terminalbane.core.BaneGuard.holding(player);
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
                        if (sword && player.hasPermissions(2)) {
                            SNAP.put(player.getUUID(), new Snap(dim, x, y, z));
                            GuardEvents.reportThrottled("posguard-op-exempt",
                                    "坐标守护：持剑 OP 位移 " + dist + " 格，按传送放行（已留痕）");
                            continue;
                        }
                        if (sword) {
                            GuardEvents.reportThrottled("posguard-holding-nonop",
                                    "坐标守护：非 OP 持剑位移 " + dist + " 格 ⇒ 不再豁免，执行拉回");
                        }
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