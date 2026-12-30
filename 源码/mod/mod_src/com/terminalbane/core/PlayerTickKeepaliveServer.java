package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1110】服务端玩家补 tick（与客户端 {@code PlayerTickKeepaliveClient} 同一套判据）。
 *
 * <p>12-05 16:43 局实证：客户端与服务端**同时**不动（服务端坐标也 3 分半没变），
 * 而对手 mod 的 {@code net.kele.loli_pickaxe.util.handler.TimeDataHandler} 被直接插进了
 * {@code ServerLevel} / {@code Level} —— 也就是"实体 tick 段被整体跳过"。
 * <p>判据：{@link ServerPlayer#tickCount} 每 tick 必 +1（{@code Entity.baseTick()}）。
 * 同一 tick 内两次采样相等 ⇒ 这个玩家漏 tick 了 ⇒ 补一次。
 * <p>安全边界：已移除 / 已断线（connection=null）/ 被我方 {@link TimeStop} 点名冻结 ⇒ 不补。
 */
public final class PlayerTickKeepaliveServer {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    private static final Map<UUID, Integer> LAST = new ConcurrentHashMap<UUID, Integer>();
    /** 【修1110】服务端"卡死现场"：位置快照（x,y,z,静止起点,上次打印）。 */
    private static final Map<UUID, double[]> SNAP = new ConcurrentHashMap<UUID, double[]>();
    private static int rescued;
    private static int skippedFrozen;
    private static long lastLogAt;
    private static int sweep;
    private static int stuckLines;

    private PlayerTickKeepaliveServer() {
    }

    public static int rescued() {
        return rescued;
    }

    public static void tick(MinecraftServer server) {
        if (!BaneConfig.tickKeepalive || server == null) {
            return;
        }
        try {
            boolean fullSweep = (++sweep % 600) == 0;
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                if (sp == null) {
                    continue;
                }
                try {
                    if (sp.isRemoved() || sp.connection == null) {
                        LAST.remove(sp.getUUID());
                        continue;
                    }
                    if (TimeStop.isFrozen(sp)) {
                        skippedFrozen++;
                        LAST.put(sp.getUUID(), Integer.valueOf(sp.tickCount));
                        continue;
                    }
                    int tc = sp.tickCount;
                    Integer last = LAST.get(sp.getUUID());
                    // 【修1111】本 tick 是否真漏 tick（补之前判断；补完 tickCount 会变，不能补完再判）。
                    boolean missedThisTick = (last != null && last.intValue() == tc);
                    if (last != null && last.intValue() == tc) {
                        // 补之前先把类换回 ServerPlayer：sp.tick() 是虚分派，
                        //   若类还是 ServerLoliPlayer，补的这一次仍跑对手实现（等于没补）。
                        try {
                            if (sp.getClass() != ServerPlayer.class) {
                                com.terminalbane.core.BaneGuard.tryUnswap(sp, ServerPlayer.class);
                            }
                        } catch (Throwable ignored) {
                        }
                        try {
                            sp.tick();
                        } catch (Throwable t) {
                            SilentWatch.note("PlayerTickKeepaliveServer.tick", t);
                        }
                        rescued++;
                        long now = TrustedClock.monoMillis();
                        if (rescued <= 3 || now - lastLogAt >= 30000L) {
                            lastLogAt = now;
                            LOG.warn("[修1110 玩家补tick] 服务端玩家 {} 本 tick **未被 tick**（tickCount 停在 {}，位置=({},{},{})，类={}）"
                                            + " ⇒ 已当场补 1 次｜累计 {}｜冻结跳过 {}",
                                    sp.getName().getString(), tc,
                                    String.format(java.util.Locale.ROOT, "%.2f", sp.getX()),
                                    String.format(java.util.Locale.ROOT, "%.2f", sp.getY()),
                                    String.format(java.util.Locale.ROOT, "%.2f", sp.getZ()),
                                    sp.getClass().getName(), rescued, skippedFrozen);
                            GuardEvents.reportThrottled("tickkeepalive-server",
                                    "【修1110】服务端玩家漏 tick ⇒ 已补（累计 " + rescued + " 次）");
                        }
                    }
                    LAST.put(sp.getUUID(), Integer.valueOf(sp.tickCount));
                    // 【修1110】服务端卡死现场：位置 5 秒不变 ⇒ 10 秒最多落一条（含 tickCount / 类 / 乘客 / Δ）
                    try {
                        long nowS = TrustedClock.monoMillis();
                        double x = sp.getX(), y = sp.getY(), z = sp.getZ();
                        double[] s = SNAP.get(sp.getUUID());
                        if (s == null) {
                            SNAP.put(sp.getUUID(), new double[]{x, y, z, nowS, 0.0D});
                        } else {
                            double mv = Math.abs(x - s[0]) + Math.abs(y - s[1]) + Math.abs(z - s[2]);
                            if (mv > 0.05D) {
                                s[0] = x;
                                s[1] = y;
                                s[2] = z;
                                s[3] = nowS;
                            } else if (nowS - (long) s[3] >= 5000L
                                    && nowS - (long) s[4] >= (missedThisTick ? (stuckLines < 40 ? 10000L : 60000L)
                                            : (stuckLines < 5 ? 60000L : 300000L))) {
                                // 【修1111】tick 正常推进时不再喊「卡死」（12-06 局：玩家在创造物品栏里
                                //   站着翻东西，位置 65 秒不变，被每 10 秒报一次「卡死现场·服」）。
                                //   真漏 tick（missedThisTick）才用 WARN；否则降为 INFO「静立」，且 5 分钟后才再记。
                                s[4] = nowS;
                                stuckLines++;
                                if (!missedThisTick) {
                                    LOG.info("[修1111 静立·服] {} 位置 60 秒未变，但 tickCount 正常推进"
                                                    + "（{}，tickCount={}）⇒ 玩家只是没动，不计卡死",
                                            sp.getName().getString(), sp.getClass().getSimpleName(), sp.tickCount);
                                } else {
                                    LOG.warn("[修1110 卡死现场·服] {} 静={}s 位置=({},{},{}) tickCount={} 类={}"
                                                    + " 乘客={} 落地={} Δ=({},{},{}) 补tick累计={}",
                                            sp.getName().getString(), (nowS - (long) s[3]) / 1000L,
                                            String.format(java.util.Locale.ROOT, "%.2f", x),
                                            String.format(java.util.Locale.ROOT, "%.2f", y),
                                            String.format(java.util.Locale.ROOT, "%.2f", z),
                                            sp.tickCount, sp.getClass().getName(),
                                            sp.isPassenger(), sp.onGround(),
                                            String.format(java.util.Locale.ROOT, "%.3f", sp.getDeltaMovement().x),
                                            String.format(java.util.Locale.ROOT, "%.3f", sp.getDeltaMovement().y),
                                            String.format(java.util.Locale.ROOT, "%.3f", sp.getDeltaMovement().z),
                                            rescued);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("PlayerTickKeepaliveServer.player", ignored);
                }
            }
            if (fullSweep && LAST.size() > 32) {
                // 只做一次廉价清理：把已不在线的 UUID 摘掉（避免长局内存缓慢增长）
                java.util.Set<UUID> online = new java.util.HashSet<UUID>();
                for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                    if (sp != null) {
                        online.add(sp.getUUID());
                    }
                }
                LAST.keySet().retainAll(online);
                SNAP.keySet().retainAll(online);
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerTickKeepaliveServer.tick", t);
        }
    }

    public static String line() {
        return "补tick=" + rescued + "/冻结跳过=" + skippedFrozen;
    }
}
