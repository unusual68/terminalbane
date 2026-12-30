package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 世界法则接管（第31轮修4）：**直接接管 MC 的各个系统**。
 * <ul>
 *   <li><b>时间系统</b>（{@link BaneConfig#lockTime}）：{@code daylightCycle=false}（时间停滞；关掉时恢复 true）；</li>
 *   <li><b>天气系统</b>（{@link BaneConfig#lockWeather}）：{@code doWeatherCycle=false} + 清掉当前雨/雷暴；</li>
 *   <li><b>刷怪系统</b>（{@link BaneConfig#noMobSpawn}）：{@code doMobSpawning=false}；</li>
 *   <li><b>拾取光环</b>（{@link BaneConfig#haloPickup}）：持剑时自动吸收周围（8 格）掉落物（由 BaneGuard 节流驱动）。</li>
 * </ul>
 * 全部经游戏规则（gamerule）实现——由本 mod 的规则守护（GuardTicker）同步保障其不被外部改回。
 */
public final class WorldLaws {

    /** 上一轮各锁的状态（用于"关掉时恢复"）。 */
    private static boolean lastTimeLock;
    private static boolean lastWeatherLock;
    private static boolean lastMobLock;
    /** 第31轮修6：keepInventory 原值（-1 = 未记录）。 */
    private static int keepInvPrev = -1;
    /** 第31轮修6：系统节流计数。 */
    private static long sysCounter;
    /** 第31轮修6：ItemEntity.age 反射（SRG f_31985_）。 */
    private static final java.lang.reflect.Field ITEM_AGE = resolveItemAge();

    /**
     * 【第32轮修82】区块护航：记录「我们挂过保活（强制加载）票」的区块（按维度分组），
     * 便于玩家走开 / 开关关掉时**释放**，不至于一直强留。
     */
    private static final Map<net.minecraft.resources.ResourceKey<Level>, java.util.Set<Long>> HEARTBEAT =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 第31轮修21：反射是否解析成功（供「启动自检」判断，避免功能静默失效）。 */
    public static boolean itemAgeReady() {
        return ITEM_AGE != null;
    }

    private static java.lang.reflect.Field resolveItemAge() {
        try {
            for (String name : new String[]{"age", "f_31985_"}) {
                try {
                    java.lang.reflect.Field f = ItemEntity.class.getDeclaredField(name);
                    f.setAccessible(true);
                    return f;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private WorldLaws() {
    }

    /** 每 tick 由服务端驱动（空开关时零开销；只操作主世界的机制）。 */
    public static void tick(MinecraftServer server) {
        try {
            // 【2026-10-20】安全/研究档：不接管时间/天气/刷怪/区块/掉落物。
            if (ModeGate.noIntervention()) {
                return;
            }
            if (server == null) {
                return;
            }
            // ===== 第31轮修6：死亡结算 / 世界更新 / 掉落物 =====
            try {
                // 死亡保护（keepInventory 强制 / 恢复原值）
                GameRules rules = server.overworld().getGameRules();
                GameRules.BooleanValue keepInv = rules.getRule(GameRules.RULE_KEEPINVENTORY);
                if (BaneConfig.noDeathPenalty) {
                    if (keepInvPrev < 0) {
                        keepInvPrev = keepInv.get() ? 1 : 0;
                    }
                    if (!keepInv.get()) {
                        keepInv.set(true, server);
                    }
                } else if (keepInvPrev >= 0) {
                    if (keepInvPrev == 0 && keepInv.get()) {
                        keepInv.set(false, server);
                    }
                    keepInvPrev = -1;
                }
            } catch (Throwable ignored) {
            }
            try {
                long n = ++sysCounter;
                // 区块护航（玩家周围 3×3 保活）
                if (n % 40 == 0 && BaneConfig.chunkHeartbeat) {
                    for (net.minecraft.server.level.ServerPlayer p : server.getPlayerList().getPlayers()) {
                        try {
                            if (p.level() instanceof ServerLevel lv) {
                                net.minecraft.world.level.ChunkPos cp = p.chunkPosition();
                                java.util.Set<Long> want = new java.util.HashSet<>();
                                for (int dx = -1; dx <= 1; dx++) {
                                    for (int dz = -1; dz <= 1; dz++) {
                                        int x = cp.x + dx;
                                        int z = cp.z + dz;
                                        try {
                                            // 【第32轮修82】旧写法 lv.getChunk(x, z) 是**阻塞式**取区块：
                                            // 会在服务端线程当场生成区块 ⇒ tick 卡死几十秒
                                            // （线程快照实证：2026-09-19 20:31 服务端 tick 停 32s，
                                            //  栈顶就是 BaneSwordItem→getChunk→ServerChunkCache）。
                                            // 现在：先**非阻塞**看它加载了没（getChunkNow），加载了才挂「强制加载」票。
                                            if (lv.getChunkSource().getChunkNow(x, z) != null) {
                                                lv.setChunkForced(x, z, true);
                                                want.add(net.minecraft.world.level.ChunkPos.asLong(x, z));
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                                // 释放：我们挂过、但这轮已不在窗口里的
                                java.util.Set<Long> prev = HEARTBEAT.computeIfAbsent(lv.dimension(),
                                        k -> java.util.concurrent.ConcurrentHashMap.newKeySet());
                                for (Long key : new java.util.ArrayList<>(prev)) {
                                    if (!want.contains(key)) {
                                        try {
                                            lv.setChunkForced(net.minecraft.world.level.ChunkPos.getX(key),
                                                    net.minecraft.world.level.ChunkPos.getZ(key), false);
                                        } catch (Throwable ignored) {
                                        }
                                        prev.remove(key);
                                    }
                                }
                                prev.addAll(want);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } else if (!BaneConfig.chunkHeartbeat && !HEARTBEAT.isEmpty()) {
                    // 开关关掉 → 把我们挂过的保活票全部释放
                    for (ServerLevel lv : server.getAllLevels()) {
                        java.util.Set<Long> prev = HEARTBEAT.remove(lv.dimension());
                        if (prev == null) {
                            continue;
                        }
                        for (Long key : prev) {
                            try {
                                lv.setChunkForced(net.minecraft.world.level.ChunkPos.getX(key),
                                        net.minecraft.world.level.ChunkPos.getZ(key), false);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }// 【修626-BV】原"掉落物永生（age 归零）"整块被 `&& false` 永久关死（且其配置键 lootImmortal 已删，值=false）
                //   ⇒ 死代码，已整块移除。要恢复请重新实现并给它一个 config 开关。
            } catch (Throwable ignored) {
            }
            // ===== 第31轮修4：法则锁 =====
            boolean any = BaneConfig.lockTime || BaneConfig.lockWeather || BaneConfig.noMobSpawn;
            if (!any) {
                if (lastTimeLock || lastWeatherLock || lastMobLock) {
                    // 全部关掉 → 恢复原机制
                    setBool(server, GameRules.RULE_DAYLIGHT, true);
                    setBool(server, GameRules.RULE_WEATHER_CYCLE, true);
                    setBool(server, GameRules.RULE_DOMOBSPAWNING, true);
                    lastTimeLock = lastWeatherLock = lastMobLock = false;
                }
                return;
            }
            if (BaneConfig.lockTime) {
                setBool(server, GameRules.RULE_DAYLIGHT, false);
                lastTimeLock = true;
            }
            if (BaneConfig.lockWeather) {
                setBool(server, GameRules.RULE_WEATHER_CYCLE, false);
                lastWeatherLock = true;
                for (ServerLevel level : server.getAllLevels()) {
                    try {
                        if (level.dimension() == Level.OVERWORLD
                                && (level.isRaining() || level.isThundering())) {
                            level.setWeatherParameters(6000, 0, false, false);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
if (BaneConfig.noMobSpawn) {
                setBool(server, GameRules.RULE_DOMOBSPAWNING, false);
                lastMobLock = true;
            } else {
                // 第31轮修32：**允许刷怪**（noMobSpawn 优先）
                // 【接手轮 2026-10-16】原来这里**无条件**强制 true；现在受真开关 sysAllowSpawn 管
                //   （默认 true ⇒ 行为与以前一致；关掉它 = 不再强制，交还世界原本规则）。
                if (BaneConfig.sysAllowSpawn) {
                    setBool(server, GameRules.RULE_DOMOBSPAWNING, true);
                }
            }
            // 第31轮修32：可配置的「MC 系统」（gamerule 级；每 20 tick 应用一次）
            applySystemRules(server);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 第31轮修32：MC 系统开关
    /** 记录我们自己改过的规则原值（关掉开关时恢复）。 */
    private static final Map<String, Boolean> SYS_PREV = new LinkedHashMap<>();

    /**
     * 可配置的 MC 系统规则（控制台【MC生存 / MC世界 / MC杂项】三页）：
     * 死亡不掉落 / 生物不破坏地形 / 关闭摔落伤害 / 关闭自然回血 / 关闭火蔓延 /
     * 关闭幻翼 / 立即重生 / 生物不掉落 / 藤蔓不蔓延。
     * <p>
     * 用"原值记录"的方式：打开开关 → 改成目标值并记下原值；关掉开关 → 恢复原值。
     * 改完通知 {@link GuardTicker#refreshSnapshot} （否则「规则守护」会把它改回去）。
     */
    private static void applySystemRules(MinecraftServer server) {
        boolean changed = false;
        changed |= sysRule(server, "keepInventory", GameRules.RULE_KEEPINVENTORY, true, BaneConfig.sysKeepInventory);
        changed |= sysRule(server, "mobGriefing", GameRules.RULE_MOBGRIEFING, false, BaneConfig.sysNoMobGriefing);
        changed |= sysRule(server, "fallDamage", GameRules.RULE_FALL_DAMAGE, false, BaneConfig.sysNoFallDamage);
        changed |= sysRule(server, "naturalRegeneration", GameRules.RULE_NATURAL_REGENERATION, false, BaneConfig.sysNoRegen);
        changed |= sysRule(server, "doFireTick", GameRules.RULE_DOFIRETICK, false, BaneConfig.sysNoFireTick);
        changed |= sysRule(server, "doInsomnia", GameRules.RULE_DOINSOMNIA, false, BaneConfig.sysNoInsomnia);
        changed |= sysRule(server, "doImmediateRespawn", GameRules.RULE_DO_IMMEDIATE_RESPAWN, true, BaneConfig.sysImmediateRespawn);
        changed |= sysRule(server, "doMobLoot", GameRules.RULE_DOMOBLOOT, false, BaneConfig.sysNoMobLoot);
        changed |= sysRule(server, "doVinesSpread", GameRules.RULE_DO_VINES_SPREAD, false, BaneConfig.sysNoVinesSpread);
        if (changed) {
            try {
                GuardTicker.refreshSnapshot(server);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 单个系统规则：开关开 → 目标值；开关关 → 恢复记录的原值。返回是否发生了改动。 */
    private static boolean sysRule(MinecraftServer server, String name,
                                   GameRules.Key<GameRules.BooleanValue> key, boolean target, boolean on) {
        try {
            GameRules rules = server.overworld().getGameRules();
            GameRules.BooleanValue rule = rules.getRule(key);
            if (on) {
                if (!SYS_PREV.containsKey(name)) {
                    SYS_PREV.put(name, rule.get());
                }
                if (rule.get() != target) {
                    rule.set(target, server);
                    return true;
                }
            } else if (SYS_PREV.containsKey(name)) {
                Boolean prev = SYS_PREV.remove(name);
                if (prev != null && rule.get() != prev) {
                    rule.set(prev, server);
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 写一条布尔 gamerule（只在真的不同才写）。 */
    private static void setBool(MinecraftServer server, GameRules.Key<GameRules.BooleanValue> key, boolean value) {
        try {
            GameRules rules = server.overworld().getGameRules();
            GameRules.BooleanValue rule = rules.getRule(key);
            if (rule.get() != value) {
                rule.set(value, server);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 拾取光环（由 {@link BaneGuard} 每 20 tick 调一次；服务端/持剑时）。 */
    public static void pickupHalo(Player player) {
        try {
            if (!BaneConfig.haloPickup || player == null) {
                return;
            }
            double r = 8.0D;
            for (net.minecraft.world.entity.Entity entity : player.level().getEntities(player,
                    player.getBoundingBox().inflate(r), e -> e instanceof ItemEntity)) {
                try {
                    ItemEntity it = (ItemEntity) entity;
                    // 【修1283】贴着玩家还带拾取延迟 = 它没在 tick（延迟永不递减）⇒ 清零再收
                    if (it.hasPickUpDelay() && player.distanceToSqr(it) <= 1.0D) {
                        it.setPickUpDelay(0);
                    }
                    it.playerTouch(player);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
}