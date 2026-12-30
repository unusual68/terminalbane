package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ExperienceOrb;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修435 · 现场定因】<b>经验球自动清扫</b>（治"球的渲染和碰撞箱还在"）。
 *
 * <p><b>为什么要它</b>：02:48 那局的现场是 —— 第三方 javaagent（{@code MioLibPatcher}）
 * 反复来"借"我们的 {@link BaneCore#execute} 清球，但被借刀闸门拒了（现已由
 * {@link BorrowGate} 按目标类型修正）；同时我们自己的清球入口（右键清场 / 清掉落物）
 * **只在玩家主动操作时**跑一次，所以"残渣球"会一直留在世界里被渲染、还能被点到（碰撞箱）。
 *
 * <p><b>做法</b>（服务端，每 {@link #EVERY_TICKS} tick 一轮）：
 * 对每个玩家周围半径 {@code r} 内的 {@link ExperienceOrb}：
 * {@code discard()} → {@link StoragePurger#purge}（八表真摘）→ {@link RemovalPacket#broadcast}
 * （把移除同步给客户端，治"客户端还在画"）→ 计数。
 *
 * <p><b>开关</b>：复用既有的 {@link BaneConfig#clearOrbs}（GUI 里就是那个「经验球」开关）——
 * 关掉即完全不扫。半径取 {@link BaneConfig#attackRange}，夹在 8~64 之间。
 *
 * <p>计数进自证行：{@code 扫球=扫N/清M}。
 */
public final class OrbSweep {

    /** 扫行次数。 */
    public static final AtomicLong SWEEPS = new AtomicLong();
    /** 实际清掉的球数。 */
    public static final AtomicLong CLEARED = new AtomicLong();

    /** 每 20 tick（约 1 秒）扫一轮。 */
    private static final int EVERY_TICKS = 20;
    /** 单轮单玩家最多清多少个（防一波刷爆）。 */
    private static final int PER_ROUND = 256;

    private static final AtomicLong TICKS = new AtomicLong();

    private OrbSweep() {
    }

    /** 每 tick 调用（内部自节流）。 */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        try {
            if (!BaneConfig.clearOrbs) {
                return;
            }
        } catch (Throwable t) {
            return;
        }
        long n = TICKS.incrementAndGet();
        if (n % EVERY_TICKS != 0L) {
            return;
        }
        SWEEPS.incrementAndGet();
        double r;
        try {
            r = Math.max(8.0D, Math.min(64.0D, BaneConfig.attackRange));
        } catch (Throwable t) {
            r = 32.0D;
        }
        try {
            for (ServerLevel level : server.getAllLevels()) {
                if (level == null) {
                    continue;
                }
                List<ServerPlayer> players;
                try {
                    players = level.players();
                } catch (Throwable t) {
                    continue;
                }
                for (ServerPlayer p : players) {
                    if (p == null) {
                        continue;
                    }
                    List<ExperienceOrb> orbs = new ArrayList<>();
                    try {
                        orbs.addAll(level.getEntitiesOfClass(ExperienceOrb.class,
                                p.getBoundingBox().inflate(r)));
                    } catch (Throwable ignored) {
                    }
                    int done = 0;
                    for (ExperienceOrb orb : orbs) {
                        if (done >= PER_ROUND) {
                            break;
                        }
                        done++;
                        try {
                            orb.discard();
                            StoragePurger.purge(level, orb);
                            RemovalPacket.broadcast(level, orb);
                            CLEARED.incrementAndGet();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "扫球=扫" + SWEEPS.get() + "/清" + CLEARED.get();
    }
}