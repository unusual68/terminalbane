package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修364-W30 · 世界生成 / 种子守护】（红队第十轮 W30）
 *
 * <p>推演结论：{@code getSeed()} / {@code getChunkSource().getGenerator()} 全工程**只有**
 * {@code VoidPlatformGuard} 读过一次生成器类型（{@code instanceof FlatLevelSource}）；
 * {@code getBiome} **零命中**。⇒ 世界生成层基本没人看。
 *
 * <p>刀法（两条**一生不变**的强判据，每 2 秒，按维度记录）：
 * <ol>
 *   <li>**种子**：{@code ServerLevel.getSeed()} 一生不变；与基线不同 ⇒ 告警
 *       （新旧区块接不上＝世界像撕裂），并把新值登记为基线（防刷屏）；</li>
 *   <li>**生成器**：{@code getChunkSource().getGenerator()} 的**实例身份**与**类名**首次记基线，
 *       之后相变 ⇒ 告警。</li>
 * </ol>
 *
 * <p>**诚实边界**：生物群系（{@code getBiome}）被改与"合法变化"混淆，**无可靠判据** ⇒ 本类**不做**，
 * 不虚报；种子 / 生成器都**只告警、不强行还原**（进程内没有安全的还原手段）。
 */
public final class WorldGenGuard {

    private static final AtomicLong SEED_CHANGES = new AtomicLong();
    private static final AtomicLong GEN_CHANGES = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";
    /** 【2026-10-21 · 日志定因】换世界/重开存档会换种子；不重置基线就会把"新世界"误报成"种子被改"。 */
    private static volatile Object lastServer;
    private static volatile String lastWorldName;
    private static final java.util.Map<String, Long> SEED = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final java.util.Map<String, Object> GEN = new java.util.concurrent.ConcurrentHashMap<String, Object>();
    private static final java.util.Map<String, String> GEN_CLS = new java.util.concurrent.ConcurrentHashMap<String, String>();

    private WorldGenGuard() {
    }

    /** 每 2 秒一次（由服务端 tick 驱动）。 */
    public static void tickServer(net.minecraft.server.MinecraftServer server) {
        try {
            if (!BaneConfig.worldGenGuard || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 2000L) {
                return;
            }
            lastCheck = now;
            String worldName = "?";
            try {
                worldName = server.getWorldData().getLevelName();
            } catch (Throwable ignored) {
                /* 允许：读不到世界名时按 server 身份判换世界 */
            }
            if (server != lastServer || (lastWorldName != null && !lastWorldName.equals(worldName))) {
                SEED.clear();
                GEN.clear();
                GEN_CLS.clear();
                lastServer = server;
                lastWorldName = worldName;
            }
            for (net.minecraft.server.level.ServerLevel lv : server.getAllLevels()) {
                if (lv == null) {
                    continue;
                }
                try {
                    String dim = lv.dimension().location().toString();
                    // ① 种子（一生不变）
                    long seed = lv.getSeed();
                    Long b = SEED.get(dim);
                    if (b == null) {
                        SEED.put(dim, Long.valueOf(seed));
                    } else if (b.longValue() != seed) {
                        SEED_CHANGES.incrementAndGet();
                        lastNote = dim + " 种子 " + b + "→" + seed;
                        GuardEvents.reportThrottled("worldgen364",
                                "[修364-W30 世界生成] 世界种子被改（一生不变 ⇒ 新旧区块接不上、世界像撕裂）："
                                        + lastNote);
                        SEED.put(dim, Long.valueOf(seed)); // 更新基线，防刷屏
                    }
                    // ② 生成器（实例 / 类名，一生不变）
                    Object gen = lv.getChunkSource().getGenerator();
                    if (gen != null) {
                        String cls = gen.getClass().getName();
                        Object bgen = GEN.get(dim);
                        String bcls = GEN_CLS.get(dim);
                        if (bgen == null) {
                            GEN.put(dim, gen);
                            GEN_CLS.put(dim, cls);
                        } else if (bgen != gen || (bcls != null && !bcls.equals(cls))) {
                            GEN_CHANGES.incrementAndGet();
                            lastNote = dim + " 生成器 " + bcls + "→" + cls;
                            GuardEvents.reportThrottled("worldgen364",
                                    "[修364-W30 世界生成] 区块生成器被掉包 / 变类：" + lastNote);
                            GEN.put(dim, gen);
                            GEN_CLS.put(dim, cls);
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("WorldGenGuard.level", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("WorldGenGuard.tick", t);
        }
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long s = SEED_CHANGES.get();
            long g = GEN_CHANGES.get();
            if (s == 0L && g == 0L) {
                return "世界生成=正常";
            }
            return "种子被改=" + s + "｜生成器被换=" + g
                    + (lastNote.isEmpty() ? "" : "（最近：" + lastNote + "）");
        } catch (Throwable t) {
            return "世界生成=?";
        }
    }
}