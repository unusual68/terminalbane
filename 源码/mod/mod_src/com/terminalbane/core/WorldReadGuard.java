package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修359-W25 · 区块 / 读世界守护】（红队第八轮 W25）
 *
 * <p>推演结论：{@code ChunkLoadFreezeMixin} / {@code SpawnFreezeMixin} 只做**冻结生成**，
 * 而 {@code VoidPlatformGuard} / {@code WorldLaws} / {@code BaneSwordItem} 都靠
 * {@code getChunkSource().getChunkNow()} 读世界 ⇒ **没有"区块被换 / 被卸 / 读不到世界"的守护**。
 * 对手让区块反复装卸、或让读世界返回 null ⇒ 我方读世界链**静默失效**
 * （W4 资源哨兵只能看到内存涨，看不到"世界读不到"）。
 *
 * <p>刀法（两条客观判据，每 2 秒）：
 * <ol>
 *   <li>**区块源对象被掉包**：{@code level.getChunkSource()} 的真实类必须是
 *       {@code ServerChunkCache}；不符 ⇒ 告警 ＋ 尝试反换回（与 W23 同款"对象替换"判据）；</li>
 *   <li>**玩家所在区块读不到**（强判据、零误伤）：玩家所在区块**必然**已加载，
 *       {@code getChunkNow(cx, cz) == null} ⇒ 判"区块被卸/被换" ⇒ 告警 ＋ 请求强制加载兜底。</li>
 * </ol>
 */
public final class WorldReadGuard {

    private static final AtomicLong EVENTS = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";

    private WorldReadGuard() {
    }

    /** 每 2 秒一次（由服务端 tick 驱动）。 */
    public static void tickServer(net.minecraft.server.MinecraftServer server) {
        try {
            if (!BaneConfig.worldReadGuard || ModeGate.observationOnly() || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 2000L) {
                return;
            }
            lastCheck = now;
            for (net.minecraft.server.level.ServerLevel lv : server.getAllLevels()) {
                if (lv == null) {
                    continue;
                }
                // ① 区块源对象被掉包
                try {
                    Object cs = lv.getChunkSource();
                    if (cs != null && cs.getClass() != net.minecraft.server.level.ServerChunkCache.class) {
                        note("区块源被掉包：" + cs.getClass().getName());
                        BaneGuard.tryUnswap(cs, net.minecraft.server.level.ServerChunkCache.class);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("WorldReadGuard.src", t);
                }
                // ② 玩家所在区块读不到（正常必然已加载）
                try {
                    for (net.minecraft.server.level.ServerPlayer sp : lv.players()) {
                        try {
                            if (sp == null) {
                                continue;
                            }
                            int cx = sp.getBlockX() >> 4;
                            int cz = sp.getBlockZ() >> 4;
                            if (lv.getChunkSource().getChunkNow(cx, cz) == null) {
                                EVENTS.incrementAndGet();
                                lastNote = "玩家所在区块读不到 (" + cx + "," + cz + ")";
                                GuardEvents.reportThrottled("worldread359",
                                        "[修359-W25 区块读世界] 玩家所在区块读不到（正常必然已加载）"
                                                + " ⇒ 疑区块被卸/被换；已请求强制加载 (" + cx + "," + cz + ")");
                                try {
                                    lv.getChunk(cx, cz);
                                } catch (Throwable t) {
                                    SilentWatch.note("WorldReadGuard.load", t);
                                }
                            }
                        } catch (Throwable t) {
                            SilentWatch.note("WorldReadGuard.player", t);
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("WorldReadGuard.players", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("WorldReadGuard.tick", t);
        }
    }

    private static void note(String what) {
        try {
            EVENTS.incrementAndGet();
            lastNote = what;
            GuardEvents.reportThrottled("worldread359",
                    "[修359-W25 区块读世界] " + what + " ⇒ 已尝试反换回");
        } catch (Throwable t) {
            SilentWatch.note("WorldReadGuard.note", t);
        }
    }

    /** 异常累计次数。 */
    public static long events() {
        return EVENTS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = EVENTS.get();
            if (n == 0L) {
                return "世界读=正常";
            }
            return "区块异常=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "世界读=?";
        }
    }
}