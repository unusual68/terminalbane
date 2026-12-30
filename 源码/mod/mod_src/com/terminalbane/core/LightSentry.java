package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修360-W26 · 光照哨兵】（红队第九轮 W26）
 *
 * <p>推演结论：全工程搜 {@code LightEngine} / {@code getLightEngine} / {@code LightLayer} ⇒ **零命中**，
 * 我方完全不看光照。杀招是「**让你瞎**」：把玩家周围光照抹掉（画面全黑），
 * 游戏逻辑照跑、剑照砍，玩家只会以为"渲染坏了"。
 *
 * <p>刀法（**强判据、零误伤**）：{@code level.canSeeSky(pos)} 为 true（**露天**）时，
 * {@code getBrightness(LightLayer.SKY, pos)} **必然**等于 15；若 &lt; 4 ⇒ 物理上不可能
 * ⇒ 判「天空光被抹 / 光照引擎被改」⇒ 告警 ＋ {@code getLightEngine().checkBlock(pos)} 触发重算兜底。
 * 室内 / 洞穴（{@code canSeeSky=false}）**直接跳过** ⇒ 不误报合法的暗环境。
 *
 * <p>降噪：连续命中 ≥3 次（约 6 秒）才算一次异常，告警本身还有节流。
 */
public final class LightSentry {

    /** 露天时天空光的异常阈值（正常必为 15）。 */
    private static final int MIN_SKY = 4;
    private static final AtomicLong ANOMALY = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";
    private static int streak = 0;

    private LightSentry() {
    }

    /** 每 2 秒一次（由服务端 tick 驱动）。 */
    public static void tickServer(net.minecraft.server.MinecraftServer server) {
        try {
            if (!BaneConfig.lightSentry || ModeGate.observationOnly() || server == null) {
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
                for (net.minecraft.server.level.ServerPlayer sp : lv.players()) {
                    try {
                        if (sp == null) {
                            continue;
                        }
                        net.minecraft.core.BlockPos pos = sp.blockPosition();
                        if (!lv.canSeeSky(pos)) {
                            streak = 0; // 室内/洞穴：合法暗环境，不判
                            continue;
                        }
                        int sky = lv.getBrightness(net.minecraft.world.level.LightLayer.SKY, pos);
                        if (sky < MIN_SKY) {
                            if (++streak < 3) {
                                continue; // 连续 ~6 秒才算（防边界抖动）
                            }
                            ANOMALY.incrementAndGet();
                            lastNote = "露天但天空光=" + sky + " @" + pos.getX() + "," + pos.getZ();
                            GuardEvents.reportThrottled("light360",
                                    "[修360-W26 光照哨兵] 露天却几乎无天空光（正常必为 15）"
                                            + " ⇒ 疑光照引擎被改（画面全黑、逻辑照跑）；已请求重算该点光照 "
                                            + pos.getX() + "," + pos.getZ());
                            try {
                                lv.getLightEngine().checkBlock(pos);
                            } catch (Throwable t) {
                                SilentWatch.note("LightSentry.fix", t);
                            }
                        } else {
                            streak = 0;
                        }
                    } catch (Throwable t) {
                        SilentWatch.note("LightSentry.player", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("LightSentry.tick", t);
        }
    }

    /** 异常累计次数。 */
    public static long anomalies() {
        return ANOMALY.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = ANOMALY.get();
            if (n == 0L) {
                return "光照=正常";
            }
            return "天空光异常=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "光照=?";
        }
    }
}