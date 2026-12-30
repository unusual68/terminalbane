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
            if (server == null || ModeGate.noIntervention()) {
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
            // 【修1043】PurgeKit 单次硬预算 ≤8ms（峰 292ms）：超时只跳过剩余清场，下一轮周期继续。
            TimeBudget.beginScope(8);
            try {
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
                    if (doField && !TimeBudget.scopeExpired()) {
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
                if (TimeBudget.scopeExpired()) {
                    TimeBudget.trip("PurgeKit.tick");
                    break;
                }
            }
            } finally {
                TimeBudget.endScope();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 手动清场（右键剑时调用）：一次清掉周围第三方实体 + 方块。 */
    public static int[] sweepOnce(ServerPlayer player) {
        TimeBudget.beginScope(8);   // 【修1043】右键手动清场单次 ≤8ms
        try {
            // 【2026-10-20】安全/研究档：右键不拆第三方实体/方块。
            if (ModeGate.noIntervention()) {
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
        } finally {
            TimeBudget.endScope();
        }
    }

    // ------------------------------------------------------------------ 实体

    /** 清掉玩家半径内的第三方实体（不碰玩家、不碰我们的东西）。 */
    public static int purgeEntities(ServerPlayer player, double radius) {
        int n = 0;
        try {
            if (ModeGate.noIntervention()) {
                return 0;
            }
            if (!(player.level() instanceof ServerLevel level)) {
                return 0;
            }
            List<Entity> targets = new ArrayList<>();
            // 【车45ET · 修610】自家硬闸：即使来源判据哪天再出误判，自家实体（傀儡/自研闪电）也不会被自家清场
            for (Entity entity : level.getEntities(player, player.getBoundingBox().inflate(radius),
                    e -> e != null && !(e instanceof Player)
                            && !ClassOrigin.isSelfClass(e.getClass()) && isForeignEntity(e))) {
                targets.add(entity);
            }
            targets = StoragePurger.copyAll(targets); // 【修242 b5】防御性快照（本就列表；统一口径）
            // 【第32轮修208】批量模式：逐实体日志折叠，收尾只出一条汇总
            java.util.LinkedHashMap<String, Integer> byClass = new java.util.LinkedHashMap<>();
            // 【第32轮修238】批量支路的“案底”账本：类型去重喂“越打越多”计数、统计复活型。
            java.util.HashSet<String> hitTypes238 = new java.util.HashSet<>();
            int reviver238 = 0;
            int __pk = 0;
            try {
                DeepCleanup.beginBatch();
                int capped = 0;
                for (Entity entity : targets) {
                    // 【修1284·性能】单次最多处理 16 个：某状态模组 这类模组会一次放出几十个实体，
                    //   每个都要跑"三层容器清扫 + DeepCleanup"，不设上限就是一个右键卡 1~2 秒。
                    if (++capped > 16) {
                        break;
                    }
                    // 【修1284】掉落物/经验球不走这条链：这里会 discard + 容器深摘 + 记幽灵，
                    //   结果就是"地上的东西既捡不到、客户端也被摘掉"。掉落物由 clearDroppedItems 单独处理。
                    if (entity instanceof net.minecraft.world.entity.item.ItemEntity
                            || entity instanceof net.minecraft.world.entity.ExperienceOrb) {
                        continue;
                    }
                    if ((++__pk & 7) == 0 && TimeBudget.scopeExpired()) {
                        TimeBudget.trip("PurgeKit.entities");
                        break;
                    }
                    try {
                        // 【修653】先用登记前的证据判定复刷，再登记案底、摘容器。
                        // register 会把当前 UUID 写进 GHOSTS；若先登记再判，就会把每只首次清理都当成复活。
                        // 类型去重只消耗有效命中：同轮前面的普通实体不能遮住后面的真实复活实体。
                        // register 仍保留压制名单 + 生成封印 + 幽灵名单 + 复活型首刀总攻。
                        try {
                            String hitType238 = Suppressor.normType(entity.getClass().getName());
                            // 【修1284】类型连坐只统计"**复活型**（清掉又回来）"，普通生物被范围清场扫到不算。
                            //   实机：右键清场扫到 外部模组/某状态模组 的普通生物 → 8 次后整类连坐 90 秒 ⇒
                            //   它们再也生成不出来（"放出来没渲染 / 打不中"）。
                            if (!hitTypes238.contains(hitType238)
                                    && Suppressor.isReviverLikely(entity)
                                    && TypePurge.noteTypeHit(entity, TrustedClock.monoMillis())) {
                                hitTypes238.add(hitType238);
                            }
                            Suppressor.register(entity);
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
        // 【审查修复 P0-2】删了什么必须留证：removeBlock(pos,false) 不留掉落、不可撤销，
        //   至少把 registry 名 + 坐标写进操作账本，事后能人工恢复。
        StringBuilder sample = new StringBuilder();
        try {
            if (ModeGate.noIntervention()) {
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
                if (TimeBudget.scopeExpired()) {
                    TimeBudget.trip("PurgeKit.blocks");
                    break;
                }
                for (int x = -r; x <= r && removed < budget; x++) {
                    for (int z = -r; z <= r && removed < budget; z++) {
                        try {
                            pos.set(px + x, y, pz + z);
                            BlockState state = level.getBlockState(pos);
                            if (state.isAir()) {
                                continue;
                            }
                            if (!isForeignBlock(state)) {
                                continue;
                            }
                            level.removeBlock(pos, false);
                            removed++;
                            if (sample.length() < 480) {
                                sample.append(sample.length() == 0 ? "" : "、")
                                        .append(blockId(state)).append('@')
                                        .append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ());
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (removed > 0) {
            try {
                ActionLedger.record("purgeBlock", "移除 " + removed + " 个方块｜" + sample
                        + (removed * 1L > 32L ? "…" : ""));
            } catch (Throwable ignored) {
            }
        }
        return removed;
    }

    // ------------------------------------------------------------------ 判定
    //
    // 【审查修复 P0-2 · 2026-12-01】旧判据是「非 net.minecraft. / net.minecraftforge. 即敌」——
    //   在原版里，任何模组方块/实体的类名都形如 com.simibubi.create...，
    //   于是"持剑站在自家基地"＝每 3 秒删掉周围 16 格内所有模组方块（不可逆、无掉落、无快照）。
    //   现改为 **注册命名空间黑名单**：只有用户在 purgeModBlacklist 里点名的模组才会被清理；
    //   名单为空 ⇒ 一律不清场（fail-closed）。另保留"包名伪装"这一窄例外（见下）。

    /** 方块 → 注册名（用于账本与判定；失败返回 "?"）。 */
    private static String blockId(BlockState state) {
        try {
            net.minecraft.resources.ResourceLocation id =
                    net.minecraftforge.registries.ForgeRegistries.BLOCKS.getKey(state.getBlock());
            return id == null ? "?" : id.toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /**
     * 实体是否属于「用户显式点名的清理目标」。
     * <p>判据：① 注册命名空间在 {@link BaneConfig#purgeModBlacklist} 内；
     * ② 或类名冒充原版但 codeSource 不是 MC/Forge（{@link ClassOrigin#disguised}，防包名伪装）。
     * <p>名单为空且非伪装 ⇒ false（不动手）。
     */
    public static boolean isForeignEntity(Entity e) {
        try {
            if (e == null || e instanceof Player) {
                return false;
            }
            net.minecraft.resources.ResourceLocation id =
                    net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
            if (id != null && BaneConfig.purgeTargets(id.getNamespace())) {
                return true;
            }
            String n = e.getClass().getName();
            boolean looksVanilla = n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.");
            return looksVanilla && ClassOrigin.disguised(n, e.getClass());
        } catch (Throwable ignored) {
            return false;   // 判不出来就不动手
        }
    }

    /** 方块是否属于「用户显式点名的清理目标」；判据同 {@link #isForeignEntity(Entity)}。 */
    public static boolean isForeignBlock(BlockState state) {
        try {
            if (state == null || state.isAir()) {
                return false;
            }
            net.minecraft.resources.ResourceLocation id =
                    net.minecraftforge.registries.ForgeRegistries.BLOCKS.getKey(state.getBlock());
            if (id != null && BaneConfig.purgeTargets(id.getNamespace())) {
                return true;
            }
            String n = state.getBlock().getClass().getName();
            boolean looksVanilla = n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.");
            return looksVanilla && ClassOrigin.disguised(n, state.getBlock().getClass());
        } catch (Throwable ignored) {
            return false;
        }
    }
}