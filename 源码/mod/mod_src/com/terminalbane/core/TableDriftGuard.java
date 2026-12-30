package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261222 · P0-2】表漂移守卫：用身份锚点直接复核实体表，发现 ERASED/中和/灭绝目标
 * 仍躺在 EntityLookup / EntitySection / tick 表 / ChunkMap 里就再摘一次。
 *
 * <p>为什么不复用 {@link ErasedState#sweep}：后者遍历所有可见实体并合并锚点；本类只看锚点，
 * 用 {@link EntityTablePurge#directPresent} 的**直接字段**判据（不信任可被对手包装的 getter），
 * 专门兜住“读面被替换/表被重建/移除返回成功但残影仍在”的情况。只在服务端主线程、每 1 秒节流一次；
 * 异常一律吞掉并留痕，不阻塞主 tick。</p>
 */
public final class TableDriftGuard {

    private static final long SCAN_INTERVAL_MS = 1000L;
    private static final long LOG_INTERVAL_MS = 5000L;

    public static final AtomicLong SCANS = new AtomicLong();
    public static final AtomicLong DRIFTS = new AtomicLong();
    public static final AtomicLong REPURGED = new AtomicLong();
    public static final AtomicLong STILL_PRESENT = new AtomicLong();

    private static volatile long lastScanMs;
    private static volatile long lastLogMs;

    private TableDriftGuard() {
    }

    public static void tick(MinecraftServer server) {
        try {
            if (server == null || !server.isSameThread()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastScanMs < SCAN_INTERVAL_MS) {
                return;
            }
            lastScanMs = now;
            SCANS.incrementAndGet();
            List<EntityAnchors.Anchor> snap = EntityAnchors.snapshot();
            if (snap.isEmpty()) {
                return;
            }
            for (EntityAnchors.Anchor a : snap) {
                Entity e = a == null ? null : a.entity;
                if (e == null || e instanceof Player) {
                    continue;
                }
                try {
                    if (!EntityReadFilter.isStateHidden(e)) {
                        continue;
                    }
                    if (!(e.level() instanceof ServerLevel lv) || lv.getServer() != server) {
                        continue;
                    }
                    // 直接字段并集：byId/byUuid + 段存储 + tick active/passive/iterated + ChunkMap 追踪表
                    if (!EntityTablePurge.directPresent(lv, e)) {
                        continue;
                    }
                    DRIFTS.incrementAndGet();
                    // 【20261222 · P0-1c】残影又回表 ⇒ 扫活跃自愈根包里谁在写实体存储/tick 表字段
                    try {
                        KeepAliveSever.scanFieldWritersAllRoots(
                                "net/minecraft/client/multiplayer/ClientLevel#f_171631_"
                                        + ";net/minecraft/world/level/entity/TransientEntitySectionManager#f_157637_"
                                        + ";net/minecraft/world/level/entity/TransientEntitySectionManager#f_157638_",
                                "表漂移");
                    } catch (Throwable ignored) {
                    }
                    int stripped = 0;
                    try {
                        stripped = EntityTablePurge.purge(lv, e, 2);
                    } catch (Throwable t) {
                        SilentWatch.note("TableDriftGuard.purge", t);
                    }
                    try {
                        RemovalPacket.broadcast(lv, e);
                    } catch (Throwable ignored) {
                        /* 允许：广播失败不阻断再摘 */
                    }
                    try {
                        BossBarPurge.noteDead(e);
                    } catch (Throwable ignored) {
                        /* 允许：血条清理失败不阻断再摘 */
                    }
                    boolean still = false;
                    try {
                        still = EntityTablePurge.directPresent(lv, e);
                    } catch (Throwable ignored) {
                        still = true;
                    }
                    if (still) {
                        try {
                            RemovalLadder.run(lv, e, 20);
                        } catch (Throwable t) {
                            SilentWatch.note("TableDriftGuard.ladder", t);
                        }
                        try {
                            still = EntityTablePurge.directPresent(lv, e);
                        } catch (Throwable ignored) {
                            still = true;
                        }
                    }
                    if (still) {
                        STILL_PRESENT.incrementAndGet();
                    } else {
                        REPURGED.incrementAndGet();
                    }
                    if (now - lastLogMs > LOG_INTERVAL_MS) {
                        lastLogMs = now;
                        GuardEvents.reportThrottled("tableDriftGuard",
                                "[20261222 表漂移守卫] 发现残影目标仍在直接表 ⇒ 已再摘｜"
                                        + label(e) + "｜strip=" + stripped + "｜still=" + still
                                        + "｜累计漂移=" + DRIFTS.get() + "/再清=" + REPURGED.get());
                    }
                    ActionLedger.record("表漂移守卫",
                            label(e) + " strip=" + stripped + " still=" + still);
                } catch (Throwable t) {
                    SilentWatch.note("TableDriftGuard.item", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("TableDriftGuard.tick", t);
        }
    }

    private static String label(Entity e) {
        try {
            UUID id = e.getUUID();
            return e.getName().getString() + "(" + e.getId() + "," + id + ")";
        } catch (Throwable ignored) {
            return e.getClass().getSimpleName();
        }
    }

    public static String line() {
        return "表漂移=扫" + SCANS.get() + "/漂" + DRIFTS.get() + "/再清" + REPURGED.get()
                + "/仍存" + STILL_PRESENT.get();
    }
}
