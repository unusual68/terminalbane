package com.terminalbane.core;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * 清场套件（第31轮修12 · **通用**，C 组）：清非原版实体 / 非原版方块 / 持剑领域净化。
 * <p>
 * 全部走「**来源判定**」——只看类名是不是 {@code net.minecraft.} / {@code net.minecraftforge.} /
 * 我们自己，不看是哪个 mod、也不看名字。
 * <ul>
 *   <li>{@link BaneConfig#purgeForeignEntities}：持剑时每 2 秒清掉周围半径内的**第三方实体**；</li>
 *   <li>{@link BaneConfig#purgeForeignBlocks}：持剑时每 3 秒扫描周围（±16 格 / Y±8）里的
 *       **第三方方块**并移除（带预算，单次最多 4096 个，避免卡顿）；</li>
 *   <li>{@link BaneConfig#fieldPurge}：**持剑领域**——更小半径（8 格）、更高频（每 1 秒）净化，
 *       默认关（想开就开）。</li>
 * </ul>
 * 三个开关都只在**手上（主手/副手）拿着本剑**时才工作 —— 这就是「剑的领域」。
 */
public final class PurgeKit {

    /** 实体清理周期。 */
    private static final long ENTITY_INTERVAL_MS = 2000L;
    /** 方块扫描周期。 */
    private static final long BLOCK_INTERVAL_MS = 3000L;
    /** 领域净化周期。 */
    private static final long FIELD_INTERVAL_MS = 1000L;
    /** 单次方块移除预算（防卡顿）。 */
    private static final int BLOCK_BUDGET = 4096;

    private static long lastEntity = 0L;
    private static long lastBlock = 0L;
    private static long lastField = 0L;

    private PurgeKit() {
    }

    public static void tick(MinecraftServer server) {
        try {
            if (server == null || BaneConfig.safeMode || BaneConfig.labMode) {
                return;
            }
            long now = TrustedClock.monoMillis();
            boolean doEntity = BaneConfig.purgeForeignEntities && now - lastEntity >= ENTITY_INTERVAL_MS;
            boolean doBlock = BaneConfig.purgeForeignBlocks && now - lastBlock >= BLOCK_INTERVAL_MS;
            boolean doField = BaneConfig.fieldPurge && now - lastField >= FIELD_INTERVAL_MS;
            if (!doEntity && !doBlock && !doField) {
                return;
            }
            if (doEntity) {
                lastEntity = now;
            }
            if (doBlock) {
                lastBlock = now;
            }
            if (doField) {
                lastField = now;
            }
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!SwordGuard.holdingSword(player)) {
                    continue; // 只有持剑者才有「领域」
                }
                try {
                    // 三个清场是**并列**的：领域净化额外叠加（不是替换）
                    if (doEntity) {
                        int e = purgeEntities(player, 24.0D);
                        if (e > 0) {
                            GuardEvents.reportThrottled("purge:ent",
                                    "代码根除：移除 " + e + " 个第三方实体");
                        }
                    }
                    if (doBlock) {
                        int b = purgeBlocks(player, 16.0D, 1, BLOCK_BUDGET);
                        if (b > 0) {
                            GuardEvents.reportThrottled("purge:blk",
                                    "代码根除：移除 " + b + " 个第三方方块");
                        }
                    }
                    if (doField) {
                        double r = 8.0D;
                        int e = purgeEntities(player, r);
                        int b = purgeBlocks(player, r, 2, BLOCK_BUDGET / 4);
                        if (e + b > 0) {
                            GuardEvents.reportThrottled("field:" + player.getUUID(),
                                    "持剑领域净化：第三方实体 " + e + " · 第三方方块 " + b);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 手动清场（右键剑时调用）：一次清掉周围第三方实体 + 方块。 */
    public static int[] sweepOnce(ServerPlayer player) {
        try {
            // 【2026-10-20】安全/研究档：右键不拆第三方实体/方块。
            if (BaneConfig.safeMode || BaneConfig.labMode) {
                return new int[]{0, 0};
            }
            // 【修626-BW】原为 "if (!<常量>) { … }" 的死块（常量恒真 ⇒ 永不执行），已移除
            double r = Math.max(8.0D, BaneConfig.attackRange);
            int e = purgeEntities(player, r);
            int b = purgeBlocks(player, r, 1, BLOCK_BUDGET);
            if (e > 0 || b > 0) {
                GuardEvents.report("手动代码根除：第三方实体 " + e + " · 第三方方块 " + b);
            }
            return new int[]{e, b};
        } catch (Throwable ignored) {
            return new int[]{0, 0};
        }
    }

    // ------------------------------------------------------------------ 实体

    /** 清掉玩家半径内的第三方实体（不碰玩家、不碰我们的东西）。 */
    public static int purgeEntities(ServerPlayer player, double radius) {
        int n = 0;
        try {
            if (BaneConfig.safeMode || BaneConfig.labMode) {
                return 0;
            }
            if (!(player.level() instanceof ServerLevel level)) {
                return 0;
            }
            List<Entity> targets = new ArrayList<>();
            // 【车45ET · 修610】自家硬闸：即使来源判据哪天再出误判，自家实体（傀儡/自研闪电）也不会被自家清场
            for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(radius),
                    e -> e != null && !(e instanceof Player)
                            && !ClassOrigin.isSelfClass(e.getClass()) && isForeign(e.getClass()))) {
                targets.add(entity);
            }
            targets = StoragePurger.copyAll(targets); // 【修242 b5】防御性快照（本就列表；统一口径）
            // 【第32轮修208】批量模式：逐实体日志折叠，收尾只出一条汇总
            java.util.LinkedHashMap<String, Integer> byClass = new java.util.LinkedHashMap<>();
            // 【第32轮修238】批量支路的“案底”账本：类型去重喂“越打越多”计数、统计复活型。
            java.util.HashSet<String> hitTypes238 = new java.util.HashSet<>();
            int reviver238 = 0;
            try {
                DeepCleanup.beginBatch();
                for (Entity entity : targets) {
                    try {
                        // 【第32轮修238】批量支路与“剑挥处决”**同权**：先登记案底，再摘容器。
                        // 原来这里只 discard+purge（不登记）⇒ 首只猫从这条支路溜掉：没有压制名单/幽灵名单/
                        // 类型清场的案底 ⇒ 下一只（新 UUID）来时闸门“查无此案”（模型残留、再生放行都是它）。
                        // register() 内部：压制名单 + 生成封印 + 幽灵名单 +（复活型 ⇒ 首刀总攻/类型清场）。
                        try {
                            Suppressor.register(entity);
                            if (hitTypes238.add(Suppressor.normType(entity.getClass().getName()))) {
                                Suppressor.noteTypeHit(entity, TrustedClock.monoMillis()); // 【修622】实体版：原版/普通生物不自动入案
                            }
                            if (Suppressor.isReviverLikely(entity)) {
                                reviver238++;
                            }
                        } catch (Throwable ignored) {
                        }
                        entity.discard();
                        StoragePurger.purge(level, entity);
                        String sc = entity.getClass().getName();
                        int dot = sc.lastIndexOf('.');
                        String simple = dot >= 0 ? sc.substring(dot + 1) : sc;
                        byClass.merge(simple, 1, Integer::sum);
                        n++;
                    } catch (Throwable ignored) {
                    }
                }
            } finally {
                DeepCleanup.endBatch();
            }
            if (n > 0) {
                try {
                    StringBuilder sb = new StringBuilder();
                    int shown = 0;
                    for (java.util.Map.Entry<String, Integer> en : byClass.entrySet()) {
                        if (shown >= 3) {
                            sb.append("…");
                            break;
                        }
                        if (shown > 0) {
                            sb.append('、');
                        }
                        sb.append(en.getKey()).append('×').append(en.getValue());
                        shown++;
                    }
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                            "[TerminalBane] 批量清理：第三方实体 {} 个（{}）{}", n, sb,
                            reviver238 > 0 ? "（其中复活型 " + reviver238 + " 个 → 已首刀总攻+登记）" : "");
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    // ------------------------------------------------------------------ 方块

    /**
     * 扫描玩家周围的原版之外方块并移除。
     *
     * @param radius   水平半径
     * @param yRange   上下各扫多少格
     * @param budget   单次移除上限
     * @return 移除数量
     */
    public static int purgeBlocks(ServerPlayer player, double radius, int yRange, int budget) {
        int removed = 0;
        try {
            if (BaneConfig.safeMode || BaneConfig.labMode) {
                return 0;
            }
            if (!(player.level() instanceof ServerLevel level)) {
                return 0;
            }
            int r = (int) Math.ceil(radius);
            int px = player.getBlockX();
            int pz = player.getBlockZ();
            int y0 = Math.max(level.getMinBuildHeight(), player.getBlockY() - yRange);
            int y1 = Math.min(level.getMaxBuildHeight() - 1, player.getBlockY() + yRange);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int y = y0; y <= y1 && removed < budget; y++) {
                for (int x = -r; x <= r && removed < budget; x++) {
                    for (int z = -r; z <= r && removed < budget; z++) {
                        try {
                            pos.set(px + x, y, pz + z);
                            BlockState state = level.getBlockState(pos);
                            if (state.isAir()) {
                                continue;
                            }
                            String cls = state.getBlock().getClass().getName();
                            if (!isForeign(cls)) {
                                continue;
                            }
                            level.removeBlock(pos, false);
                            removed++;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    // ------------------------------------------------------------------ 判定

    /** 来源判定：这个类是不是「第三方」（不看 mod 名字）。 */
    public static boolean isForeign(String className) {
        try {
            if (className == null) {
                return false;
            }
            if (className.startsWith("net.minecraft.") || className.startsWith("net.minecraftforge.")) {
                return false;
            }
            return !className.startsWith("com.terminalbane.");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【第32轮修241 b4】Class 版来源判定：类名前缀 + codeSource <b>双判据</b>（防包名伪装）。
     * <p>对手把实体类放进 {@code net.minecraft.x}（jar 在 /mods/）⇒ 旧版按名字判"原版"直接豁免 ——
     * 现在按 {@link ClassOrigin#disguised} 判"包名伪装 ⇒ 第三方"。实体场景一律走这个重载。
     */
    public static boolean isForeign(Class<?> cls) {
        try {
            if (cls == null) {
                return false;
            }
            String n = cls.getName();
            if (n.startsWith("com.terminalbane.") || n.startsWith("net.minecraft.")
                    || n.startsWith("net.minecraftforge.")) {
                // 名字像原版/我方 ⇒ 只有"来源铁证说它伪装"才算第三方（普通 mod 不会被误伤）
                return ClassOrigin.disguised(n, cls);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}