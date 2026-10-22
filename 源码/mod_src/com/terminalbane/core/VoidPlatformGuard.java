package com.terminalbane.core;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;

/**
 * 虚空出生平台守护（第31轮修14 · **通用**）——修**坐标溢出** + 兜底铺平台。
 * <p>
 * 背景：虚空 / 超平坦世界里，原版靠 {@code VoidStartPlatformFeature}（placed_feature:
 * {@code minecraft:void_start_platform}）在原点铺一块 33×33 的石头，免得你出生就掉虚空。
 * 它的实现（从官方 jar 反读）是：
 * <pre>
 *   PLATFORM_POS = (8, 3, 8)      // 平台锚点；实际 y = 特征原点 y + 3
 *   CHUNK_POS    = chunk(0,0)     // 只服务原点周围 3×3 区块（切比雪夫距离 &gt; 1 直接返回）
 *   radius       = 16             // 半径 16 → 33×33
 *   方块          = 石头（锚点那一格是圆石）
 * </pre>
 * <b>溢出点</b>：它的坐标全是 int 运算（{@code ChunkPos.getMinBlockX()} = {@code chunkX << 4}、
 * {@code 8 + 半径}），一旦特征原点被算成极端值（我们日志里见过
 * {@code pos: BlockPos{x=-2147483648, y=-64, z=2147483616}}），坐标就会溢出到
 * {@code ±2147483648}，Forge 便刷 {@code Detected setBlock in a far chunk} —— 平台被扔到天边、
 * 出生点脚下空空（"进去没有石头、直接掉虚空"）。
 * <p>
 * 本类做两件事（都能在【护体】页用 {@link BaneConfig#voidPlatformFix} 一键开关）：
 * <ol>
 *   <li>{@link #placeSafe} —— <b>接管世界生成期的平台铺设</b>：全部用 {@code long} 运算 + 合法范围校验，
 *       结构上不可能溢出；由 {@code VoidPlatformMixin} 注入原版方法 HEAD，处理成功就 cancel 原版；</li>
 *   <li>{@link #tick} —— <b>世界加载后的兜底</b>：只对「超平坦/虚空」世界，检查并**只补空气格**地铺齐平台
 *       （所以绝不会覆盖玩家建筑；真实地形世界里 y 很低的地方本来就有方块，等于什么都不做），
 *       并在出生点悬空时把出生点挪到平台上。</li>
 * </ol>
 * 半径由 {@link BaneConfig#voidPlatformRadius} 控制（原版 16 = 33×33）：生成期最多按 24 用
 * （再大就要跨区块写"正在生成的区块"，那正是 Forge 报 far chunk 的场景），更大尺寸交给加载后兜底。
 */
public final class VoidPlatformGuard {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 【修 · 2026-10-20】已经补过 updatePlayerStatus(true) 的 维度:UUID（防重复补）。 */
    private static final java.util.Set<String> TRACKED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 原版 PLATFORM_POS 的 y：平台高度 = 特征原点 y + 3。 */
    private static final int PLATFORM_Y = 3;
    /** 原版半径（33×33）。 */
    public static final int VANILLA_RADIUS = 16;
    /** 世界生成期允许的最大半径（再大会跨区块写生成中的区块）。 */
    private static final int MIXIN_RADIUS_MAX = 24;
    /** 加载后兜底允许的最大半径。 */
    private static final int ENSURE_RADIUS_MAX = 128;
    /** Minecraft 世界坐标硬边界（±30,000,000）。 */
    private static final long COORD_LIMIT = 30_000_000L;
    /** 兜底推迟多少 tick（等出生区块完全就绪）。 */
    private static final int ENSURE_DELAY_TICKS = 100;
    /** 第31轮修22：半空卡死判定的采样间隔与阈值。 */
    private static final int RESCUE_INTERVAL_TICKS = 20;
    private static final long STUCK_MS = 4000L;
    /** 【2026-10-20】上一次执行修复/救援的服务端 tick（按 tick 去重，不按调用次数）。 */
    private static long lastRescueTick = Long.MIN_VALUE;
    /** 玩家 → [x,y,z,上次"动过"的时间]（半空卡死救援用）。 */
    private static final java.util.Map<java.util.UUID, double[]> LAST_MOVE =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 【第32轮修193】“动不了”解冻：玩家位置缓存 [x,y,z,未变起点,上次刷新]。 */
    private static final java.util.Map<java.util.UUID, double[]> STUCK193 =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 已经兜底过的维度（本次游戏会话内只做一次）。 */
    private static final Set<String> ENSURED = new HashSet<>();
    /** 是否已经打过"已接管"的日志。 */
    private static boolean loggedTakeover = false;

    private VoidPlatformGuard() {
    }

    // ------------------------------------------------------------------ 一、世界生成期（修溢出）

    /**
     * 用安全实现替代原版 {@code VoidStartPlatformFeature#place}。
     *
     * @return {@code true} = 已接管（调用方应 cancel 掉原版方法）
     */
    public static boolean placeSafe(WorldGenLevel level, BlockPos origin) {
        try {
            if (level == null || origin == null || BaneConfig.safeMode || !BaneConfig.voidPlatformFix) {
                return false; // 开关关掉/安全模式 → 完全交回原版（包括它自己的 bug）
            }
            // ① 坐标合法性：一律 long 运算，绝无溢出；越界只吞不写
            long cx = Math.floorDiv((long) origin.getX(), 16L);
            long cz = Math.floorDiv((long) origin.getZ(), 16L);
            // 【修 · 2026-10-18 · 实机回归】原判据 `|cx|>1 || |cz|>1` 把**正常世界出生点**当"非法坐标"：
            //   世界出生 (-16,-32) ⇒ chunkZ = -2 ⇒ 直接 return true（一块都不放）⇒ 玩家生成在虚空里坠落。
            //   这里只拦**真正的世界边界**（30,000,000 / 16 = 1,875,000），正常出生点一律照常铺平台。
            if (Math.abs(cx) > 1_875_000L || Math.abs(cz) > 1_875_000L) {
                GuardEvents.reportThrottled("voidplat:far",
                        "虚空出生平台：坐标接近世界边界，已跳过（溢出防护）origin="
                                + origin.getX() + "," + origin.getZ());
                return true;
            }
            if (Math.abs(origin.getX()) > COORD_LIMIT || Math.abs(origin.getZ()) > COORD_LIMIT) {
                GuardEvents.reportThrottled("voidplat:limit",
                        "虚空出生平台：坐标超世界边界，已跳过（溢出防护）");
                return true;
            }
            // ② 平台高度：原版不夹，极端 y 也会算飞；我们把"算不出合法高度"的输入直接吞掉
            long wantY = (long) origin.getY() + PLATFORM_Y;
            if (wantY < level.getMinBuildHeight() || wantY > level.getMaxBuildHeight() - 1L) {
                GuardEvents.reportThrottled("voidplat:y",
                        "虚空出生平台：平台高度不合法（y=" + wantY + "），已跳过（溢出防护）");
                return true;
            }
            int y = (int) wantY;
            int radius = clampInt(BaneConfig.voidPlatformRadius, 0, MIXIN_RADIUS_MAX);
            int placed = fill(level, level, false, cx, cz, y, radius);
            if (!loggedTakeover) {
                loggedTakeover = true;
                LOG.info("[TerminalBane] 虚空出生平台：已接管原版生成（安全实现；半径 {}, 当前层 y={}, 本区块 {} 格）",
                        radius, y, placed);
            }
            return true;
        } catch (Throwable t) {
            // 出任何意外 → 交回原版（宁可它自己错，也别我们吞掉平台）
            return false;
        }
    }

    // ------------------------------------------------------------------ 二、加载后兜底

    /** 【2026-10-20 拆分】世界修复：补平台 + 补区块追踪，**不受** voidRescue/voidDescent 控制。 */
    public static void repairAll(MinecraftServer server) {
        if (server == null) {
            return;
        }
        try {
            if (BaneConfig.safeMode || !BaneConfig.voidPlatformFix) {
                return;
            }
            long now = TrustedClock.monoMillis();
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    if (level != null) {
                        ensureVoidPlatform(level, now);
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个维度修复失败不影响其余维度 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许：修复失败由下一轮重试 */
        }
    }

    /** 服务端 tick（由 {@link EntityPurge#onServerTick} 调用）。 */
    public static void tick(MinecraftServer server) {
        try {
            // 【2026-10-21】★拆分开关语义★：voidPlatformFix 只管“补平台/补区块”，voidRescue 只管“拉回玩家”。
            //   原实现只要 !voidPlatformFix 就整体 return ⇒ 用户关掉补平台时，连“掉虚空拉回”也一起失效。
            if (server == null || BaneConfig.safeMode
                    || (!BaneConfig.voidPlatformFix && !BaneConfig.voidRescue)) {
                return;
            }
            // 第31轮修22：半空卡死救援（每 20 tick 采样一次）
            // 【2026-10-20】★按服务端 tick 去重，不按调用次数★：
            //   原来 ++rescueCounter 数的是调用次数，而 tick 被 EntityPurge/ServerLevel/每个玩家分别调用
            //   ⇒ 单人 5 次/tick ⇒ rescue 约 5 Hz。现在无论谁调、调几次，一个 tick 只跑一次。
            int nowTick = server.getTickCount();
            if (nowTick % RESCUE_INTERVAL_TICKS == 0 && nowTick != lastRescueTick) {
                lastRescueTick = nowTick;
                // 【2026-10-20 拆分】**修复**永远先跑：补平台/补区块追踪不受 voidRescue / voidDescent 影响。
                //   实机根因：玩家带着剑时 rescue() 在 voidDescent 处全局早退，
                //   ensureVoidPlatform / ChunkTrackingHeal 一次都没执行（CR63/64 无 [区块追踪] 的来源）。
                if (BaneConfig.voidPlatformFix) {
                    try {
                        repairAll(server);
                    } catch (Throwable ignored) {
                        /* 允许：单轮修复失败，下一轮重试 */
                    }
                }
                // **救援**（拉回玩家）仍受 voidRescue / voidDescent 控制，避免破坏“持剑跳虚空”的叙事。
                if (BaneConfig.voidRescue) {
                    try {
                        rescue(server);
                    } catch (Throwable ignored) {
                        /* 允许：单轮救援失败，下一轮重试 */
                    }
                }
            }
            if (server.getTickCount() < ENSURE_DELAY_TICKS) {
                return;
            }
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    if (level == null) {
                        continue;
                    }
                    String key = level.dimension().location().toString();
                    if (ENSURED.contains(key)) {
                        continue;
                    }
                    // 只管「超平坦 / 虚空」世界：别的世界没有这个问题，也不该被我们动
                    if (!(level.getChunkSource().getGenerator() instanceof FlatLevelSource)) {
                        ENSURED.add(key);
                        continue;
                    }
                    ENSURED.add(key);
                    // 【第32轮修82】ensure 返回 -1 = 「还有区块没加载」→ 不去强行生成（避免卡 tick），下轮再试
                    int made = ensure(level);
                    if (made < 0) {
                        ENSURED.remove(key);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 兜底：平台缺失（例如那次坐标溢出把它写飞了）→ 补齐。
     * <p>
     * <b>只补空气格</b>：任何已有方块（玩家建筑、原版平台、别的 mod 的方块）都不动。
     */
    public static int ensure(ServerLevel level) {
        int placed = 0;
        try {
            if (level == null || !BaneConfig.voidPlatformFix) {
                return 0;
            }
            int y = (int) clamp((long) level.getMinBuildHeight() + PLATFORM_Y,
                    level.getMinBuildHeight() + 1L, level.getMaxBuildHeight() - 2L);
            int radius = clampInt(BaneConfig.voidPlatformRadius, VANILLA_RADIUS, ENSURE_RADIUS_MAX);
            int chunks = (radius / 16) + 1;
            // 【第32轮修82】旧写法 level.getChunk(cx, cz) 是**阻塞式**的（区块没加载就当场生成 ⇒ 卡 tick）。
            // 现在只补「已经加载」的区块；任何一个还没加载就整轮放弃（返回 -1，下轮再试）。
            for (int cx = -chunks; cx <= chunks; cx++) {
                for (int cz = -chunks; cz <= chunks; cz++) {
                    try {
                        if (level.getChunkSource().getChunkNow(cx, cz) == null) {
                            return -1;
                        }
                    } catch (Throwable t) {
                        return -1;
                    }
                }
            }
            placed = fill(level, level, true, 0L, 0L, y, radius);
            // 出生点悬空（脚下是空气）→ 挪到平台面上，免得一进世界就掉虚空
            if (placed > 0) {
                try {
                    BlockPos spawn = level.getSharedSpawnPos();
                    if (spawn != null && level.getBlockState(spawn.below()).isAir()) {
                        level.setDefaultSpawnPos(new BlockPos(8, y + 1, 8), 0.0F);
                    }
                } catch (Throwable ignored) {
                }
                LOG.info("[TerminalBane] 虚空出生平台：已兜底补齐 {} 格（半径 {} · y={}）——原本缺失或没铺全",
                        placed, radius, y);
                GuardEvents.report("虚空出生平台：已补齐 " + placed + " 格（原版平台缺失/被溢出丢掉）");
            }
        } catch (Throwable ignored) {
        }
        return placed;
    }

    /** 本次会话是否已经兜底过某维度（测试/展示用）。 */
    public static boolean alreadyEnsured(String dimensionKey) {
        return ENSURED.contains(dimensionKey);
    }

    /** 【2026-10-20】玩家登出：清掉该玩家的追踪/卡死/平台缓存，重登可重新自愈。 */
    public static void forget(java.util.UUID id) {
        if (id == null) {
            return;
        }
        try {
            TRACKED.removeIf(k -> k != null && k.endsWith(":" + id));
            ENSURED_PLAYER.remove(id);
            LAST_MOVE.remove(id);
            STUCK193.remove(id);
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响登出 */
        }
    }

    /** 【2026-10-21】维度卸载：清掉该维度的平台/追踪缓存（同名新世界不能继承旧结论）。 */
    public static void forgetDimension(String dim) {
        if (dim == null || dim.isEmpty()) {
            return;
        }
        try {
            ENSURED.remove(dim);
            ENSURED_WORLD.remove(dim);
            String prefix = dim + ":";
            TRACKED.removeIf(k -> k != null && k.startsWith(prefix));
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响维度重载 */
        }
    }

    /** 【2026-10-20】换世界/服务端停止：清空跨局静态缓存（ENSURED 原来只因维度名相同就跳过新世界）。 */
    public static void resetWorld() {
        try {
            ENSURED.clear();
            ENSURED_WORLD.clear();
            ENSURED_PLAYER.clear();
            TRACKED.clear();
            LAST_MOVE.clear();
            STUCK193.clear();
            lastRescueTick = Long.MIN_VALUE;
            loggedTakeover = false;
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响世界停止 */
        }
    }

    /**
     * 第31轮修22：**虚空救援** —— 半空卡死 / 掉出平台时把玩家拉回平台面。
     * <p>
     * 实测卡死场景：虚空世界里被 {@code /tp} 到半空（例如 y=65），脚下没有任何方块 →
     * 客户端一直下坠、服务端的"传送确认"永远过不去 → 双方把坐标反复按回同一点
     * ⇒ 看着在掉、位置永远不变 = 「动不了」。
     * <p>
     * 判定（只对超平坦/虚空世界）：玩家 **不在**地面 / 不在载具 / 不在飞行 / 不是旁观，
     * 且 **坐标 4 秒没变**（半空卡死）**或** 低于平台面（掉出平台）→ 传送到平台面上。
     */
    public static void rescue(MinecraftServer server) {
        try {
            if (server == null || !BaneConfig.voidRescue) {
                return;
            }
            // 【修275】虚空放行：有持剑玩家在场 ⇒ 本轮救援整体让路（不拉回/不救卡死），
            // 其余玩家的救援顺延到下一轮（保证「拿剑能跳下虚空」）。
            if (BaneConfig.voidDescent) {
                boolean descend275 = false;
                for (ServerLevel lv275 : server.getAllLevels()) {
                    try {
                        for (ServerPlayer sp275 : lv275.players()) {
                            if (sp275 != null && !sp275.isSpectator() && BaneGuard.holding(sp275)) {
                                descend275 = true;
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (descend275) {
                        break;
                    }
                }
                if (descend275) {
                    return;
                }
            }
            long now = TrustedClock.monoMillis();
            // 【第32轮修187】绝对底线（全维度）：低于世界底部 8 格 → 立即拉回出生点（旁观除外）
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    if (level == null) {
                        continue;
                    }
                    double floor187 = level.getMinBuildHeight() - 8.0D;
                    for (ServerPlayer sp : level.players()) {
                        try {
                            // 【第32轮修193】“动不了”解冻：坐标 10 秒未变 → 原地传送刷新（仅带剑玩家；每 15 秒最多一次）
                            try {
                                double[] s193 = STUCK193.computeIfAbsent(sp.getUUID(),
                                        k -> new double[]{sp.getX(), sp.getY(), sp.getZ(), now, 0.0D});
                                if (Math.abs(sp.getX() - s193[0]) > 0.05D || Math.abs(sp.getY() - s193[1]) > 0.05D
                                        || Math.abs(sp.getZ() - s193[2]) > 0.05D) {
                                    s193[0] = sp.getX();
                                    s193[1] = sp.getY();
                                    s193[2] = sp.getZ();
                                    s193[3] = now;
                                } else if (now - (long) s193[3] >= 10_000L && now - (long) s193[4] >= 15_000L) {
                                    s193[4] = now;
                                    // 【修 · 2026-10-20】不再只限“带剑玩家”：虚空/超平坦世界里
                                    //   没剑的新角色也会卡在 EntitySection 错位里（“动不了”）。
                                    if (BaneGuard.holding(sp) || voidWorld(level)) {
                                        try {
                                            sp.connection.teleport(sp.getX(), sp.getY(), sp.getZ(), sp.getYRot(), sp.getXRot());
                                        } catch (Throwable ignored) {
                                        }
                                        GuardEvents.reportThrottled("stuck193", "【解冻】位置长时间未变 → 已发送位置刷新（治“动不了”）");
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                            if (sp.isSpectator() || sp.getY() >= floor187) {
                                continue;
                            }
                            if (BaneConfig.voidDescent && BaneGuard.holding(sp)) {
                                continue; // 【修275】虚空放行：持剑跳虚空不救（叙事下坠直到注销）
                            }
                            net.minecraft.core.BlockPos spawn187 = level.getSharedSpawnPos();
                            double ty187 = Math.max(spawn187.getY(), level.getMinBuildHeight() + 4.0D);
                            sp.teleportTo(spawn187.getX() + 0.5D, ty187, spawn187.getZ() + 0.5D);
                            sp.setDeltaMovement(0.0D, 0.0D, 0.0D);
                            LOG.warn("[TerminalBane] 虚空救援（底线）：{} 已跌破世界底部，拉回出生点", sp.getName().getString());
                            GuardEvents.reportThrottled("voidfloor187", "虚空救援：已把你从世界底部拉回");
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // 【2026-10-20 拆分】rescue 只做“拉回”；补平台/补追踪已由 repairAll() 独立执行（不受 voidDescent 影响）。
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    pullBackLevel(level);
                } catch (Throwable ignored) {
                    /* 允许：单个维度失败不影响救援逻辑 */
                }
            }
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    if (!(level.getChunkSource().getGenerator() instanceof FlatLevelSource)) {
                        continue;
                    }
                    double py = level.getMinBuildHeight() + PLATFORM_Y + 1; // 平台石头上表面（虚空世界 = -60）
                    for (ServerPlayer sp : level.players()) {
                        try {
                            double x = sp.getX();
                            double y = sp.getY();
                            double z = sp.getZ();
                            double[] last = LAST_MOVE.get(sp.getUUID());
                            if (last == null) {
                                // 【2026-10-21】首次见到时不再无条件在脚下补平台：
                                //   玩家可能只是站在平台上方跳跃/飞行，y > 平台面 ⇒ 补出来的只是
                                //   “半空石板”，会变成新的隐形墙。只在已跌到平台面或以下时补。
                                if (y <= py) {
                                    ensureUnderPlayer(level, sp, y);
                                }
                                LAST_MOVE.put(sp.getUUID(), new double[]{x, y, z, now});
                                continue;
                            }
                            boolean moved = Math.abs(x - last[0]) > 0.05D
                                    || Math.abs(y - last[1]) > 0.05D || Math.abs(z - last[2]) > 0.05D;
                            if (moved) {
                                last[0] = x;
                                last[1] = y;
                                last[2] = z;
                                last[3] = now;
                            }
                            if (sp.onGround() || sp.isPassenger() || sp.getAbilities().flying || sp.isSpectator()) {
                                last[3] = now;
                                continue;
                            }
                            boolean fallen = y < py - 0.5D;                    // 掉出平台
                            boolean stuck = (now - (long) last[3]) >= STUCK_MS; // 4 秒没动过
                            if (!fallen && !stuck) {
                                continue;
                            }
                            // 卡住/掉落时也补一遍（防"隐形的墙"与"嵌在方块里"）
                            ensureUnderPlayer(level, sp, y);
                            double tx = x;
                            double tz = z;
                            if (Math.abs(x - 8.5D) > 24.0D || Math.abs(z - 8.5D) > 24.0D) {
                                tx = 8.5D; // 已经离开平台范围 → 回平台中心
                                tz = 8.5D;
                            }
                            sp.teleportTo(tx, py, tz);
                            last[0] = tx;
                            last[1] = py;
                            last[2] = tz;
                            last[3] = now;
                            LOG.warn("[TerminalBane] 虚空救援：{} 在 y={} 卡住（{}），已拉回平台 ({}, {}, {})",
                                    sp.getName().getString(), (int) y,
                                    fallen ? "掉出平台" : "半空卡死", (int) tx, (int) py, (int) tz);
                            GuardEvents.report("虚空救援：已把玩家从半空/虚空拉回平台");
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修 · 2026-10-20】是否“出生点在地面以下”的虚空/超平坦世界（救援限域，避免正常世界误伤）。 */
    private static boolean voidWorld(ServerLevel level) {
        try {
            BlockPos s = level == null ? null : level.getSharedSpawnPos();
            return s != null && s.getY() < 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 在「原点 3×3 区块」中的一个区块里铺平台（与平台正方形求交）。
     *
     * @param reader  读当前方块（{@code onlyAir} 时用）
     * @param writer  写入目标（世界生成期传 WorldGenLevel，加载后传 ServerLevel）
     * @param onlyAir 只补空气格（兜底路径用；生成期不用——那时区块本来就是空的）
     * @return 实际写入格数
     */
    private static int fill(LevelReader reader, Object writer, boolean onlyAir,
                            long cx, long cz, int y, int radius) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        long minX = cx * 16L;
        long minZ = cz * 16L;
        // 【修 · 2026-10-18】圆心必须是**本区块中心**：原来写死 |x-8|/|z-8|（世界坐标 8），
        //   区块一偏离 (0,0) 就整块被跳过 ⇒ 出生点 (-16,-32) 只铺出 64 格。
        long centerX = minX + 8L;
        long centerZ = minZ + 8L;
        int placed = 0;
        for (long x = minX; x <= minX + 15L; x++) {
            if (Math.abs(x) > COORD_LIMIT) {
                continue;
            }
            for (long z = minZ; z <= minZ + 15L; z++) {
                if (Math.abs(z) > COORD_LIMIT) {
                    continue;
                }
                if (Math.abs(x - centerX) > radius || Math.abs(z - centerZ) > radius) {
                    continue; // 平台以**本区块中心**为圆心、半径 radius 的正方形
                }
                BlockPos pos = new BlockPos((int) x, y, (int) z);
                try {
                    if (onlyAir && !reader.getBlockState(pos).isAir()) {
                        continue;
                    }
                    BlockState state = (x == 8L && z == 8L) ? cobble : stone;
                    // 【修 · 2026-10-18】flags 用 3（邻居 + **客户端**）：2 只带客户端，
                    //   生成期写入容易在区块已发送后才落盘 ⇒ 客户端看不见平台（"隐形的墙"）。
                    if (writer instanceof WorldGenLevel worldGen) {
                        worldGen.setBlock(pos, state, 3);
                    } else if (writer instanceof ServerLevel serverLevel) {
                        serverLevel.setBlock(pos, state, 3);
                    } else {
                        return placed;
                    }
                    placed++;
                } catch (Throwable ignored) {
                }
            }
        }
        return placed;
    }

    /** 【修 · 2026-10-19】★生成器无关的虚空平台保底★：
     *  实机：世界生成期的平台被铺在 chunk (0,0)，玩家出生在 chunk (-1,-1) ⇒ 脚下什么都没有；
     *  而旧的 `tick` 兜底被 `FlatLevelSource` 判断挡住 ⇒ 从来没跑。
     *  这里只按"玩家 y&lt;0 且脚下是空气"判定（正常世界踩在实地上，不会触发），
     *  直接在**玩家脚下**铺平台并清出站位；`flags=3` ⇒ 客户端会收到方块更新。
     *
     * @return 实际写入格数
     */
    private static int ensurePlatformFor(ServerLevel level, double x, double z, int topY, int radius) {
        int placed = 0;
        try {
            int px = (int) Math.floor(x);
            int pz = (int) Math.floor(z);
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = new BlockPos(px + dx, topY, pz + dz);
                    if (level.getBlockState(pos).isAir()) {
                        level.setBlock(pos, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);
                        placed++;
                    }
                }
            }
            int feet = topY + 1;
            for (int dy = 0; dy <= 2; dy++) {
                BlockPos air = new BlockPos(px, feet + dy, pz);
                if (!level.getBlockState(air).isAir()) {
                    level.setBlock(air, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("VoidPlatformGuard.ensure", t);
        }
        return placed;
    }

    /** 已经做过"生成器无关兜底"的世界/玩家（防每 tick 刷日志与重铺）。 */
    private static final java.util.Set<String> ENSURED_WORLD = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<java.util.UUID> ENSURED_PLAYER = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修 · 2026-10-19】生成器无关**修复**：出生点 + 玩家脚下（只在 y&lt;0 且脚下是空气时动手）。
     *  <p>【2026-10-20】只修复、不拉回：拉回在 {@link #pullBackLevel(ServerLevel)}，由 rescue() 控制。
     *  这样 voidDescent/voidRescue 不会再把“补平台/补追踪”一起挡掉。 */
    private static void ensureVoidPlatform(ServerLevel level, double now) {
        try {
            // A) 世界出生点（y<0 的虚空世界才做）
            BlockPos spawn = level.getSharedSpawnPos();
            String dim = level.dimension().location().toString();
            if (spawn != null && spawn.getY() < 0 && ENSURED_WORLD.add(dim)) {
                // 【修 · 2026-10-20】半径 5 → 12~16：出生点可能被放在平台边缘之外
                //   （实机：玩家登录在 (2.5,-60,6.5)，z=6.5 刚好在旧 11×11 平台外 ⇒ 直接坠落）。
                int spawnR = Math.max(12, Math.min(16, BaneConfig.voidPlatformRadius));
                int placed = ensurePlatformFor(level, spawn.getX() + 0.5D, spawn.getZ() + 0.5D, spawn.getY() - 1, spawnR);
                LOG.info("[TerminalBane] 虚空平台保底（出生点）：已铺 {} 格 @ ({},{},{})｜生成器={}",
                        placed, spawn.getX(), spawn.getY() - 1, spawn.getZ(),
                        level.getChunkSource().getGenerator().getClass().getName());
                GuardEvents.reportThrottled("voidplat:spawn",
                        "虚空平台保底：已在出生点铺 " + placed + " 格（客户端会收到方块更新）");
            }
            // B) 每个玩家脚下（y<0 且脚下空气 ⇒ 虚空里）；只修复，不拉回。
            for (ServerPlayer sp : level.players()) {
                try {
                    // 【2026-10-20】只有“出生点在地面以下”的虚空世界才做逐玩家追踪/补平台；
                    //   正常世界不强制 move / updatePlayerStatus / 直发区块（避免 49 区块抖动）。
                    if (spawn == null || spawn.getY() >= 0) {
                        continue;
                    }
                    // 【修 · 2026-10-20】直接自愈：补 updatePlayerStatus + 直接下发中心/区块（不依赖 tick 是否被驱动）
                    try { com.terminalbane.core.ChunkTrackingHeal.heal(sp); } catch (Throwable ignored) {
                        /* 允许：区块自愈失败不影响平台修复 */
                    }
                    // 【修 · 2026-10-20】强制刷新区块跟踪：服务端有区块、客户端收不到时，
                    //   主动调一次 ServerChunkCache.move + ChunkMap.updatePlayerStatus(true)。
                    //   ★不能放在 if (tickCount % 20 == 0) 里：ensureVoidPlatform 本身每 20 tick 调一次，
                    //     tickCount 与调用点同余 ⇒ 可能永远进不去（CR62 实机一次都没打日志的真因）。
                    {
                        try {
                            level.getChunkSource().move(sp);
                        } catch (Throwable ignored) {
                            /* 允许：追踪刷新失败不影响救援 */
                        }
                        // 【修 · 2026-10-20】**补登录/追踪调用**：ChunkMap.updatePlayerStatus(player, true)
                        //   才是“把玩家放进 PlayerMap/DistanceManager 并排区块发送”的入口；
                        //   ChunkMap.move 只做 section 迁移。实机：客户端 0,0 区块一直空、DistanceManager 无记录，
                        //   就是这一句从来没跑。每维度每玩家补一次（幂等，失败重试）。
                        try {
                            String key = level.dimension().location() + ":" + sp.getUUID();
                            if (!TRACKED.contains(key)) {
                                Object cs = level.getChunkSource();
                                java.lang.reflect.Field f = cs.getClass().getDeclaredField("f_8325_");
                                f.setAccessible(true);
                                Object cm = f.get(cs);
                                if (cm != null) {
                                    java.lang.reflect.Method m;
                                    try {
                                        m = cm.getClass().getDeclaredMethod("m_140192_", ServerPlayer.class, boolean.class);
                                    } catch (NoSuchMethodException ns) {
                                        m = cm.getClass().getDeclaredMethod("updatePlayerStatus", ServerPlayer.class, boolean.class);
                                    }
                                    m.setAccessible(true);
                                    m.invoke(cm, sp, Boolean.TRUE);
                                    TRACKED.add(key);
                                    LOG.info("[区块追踪] 已补 updatePlayerStatus(true)：{} @ {}", sp.getName().getString(), sp.blockPosition());
                                }
                            }
                        } catch (Throwable t) {
                            LOG.warn("[区块追踪] 补 updatePlayerStatus 失败：{}", t.toString());
                        }
                    }
                    if (sp.getY() >= 0.0D || sp.isSpectator() || sp.isPassenger() || sp.getAbilities().flying) {
                        continue;
                    }
                    // 【2026-10-21】只修“已经跌到平台面或以下”的玩家；玩家在平台上方跳跃/飞行时
                    //   脚下是空气，旧逻辑会每 20 tick 在 y-1 铺一块新石板 ⇒ 越垫越高、变成隐形墙。
                    double platformTop = level.getMinBuildHeight() + PLATFORM_Y + 1;
                    if (sp.getY() > platformTop) {
                        continue;
                    }
                    BlockPos below = sp.blockPosition().below();
                    if (!level.getBlockState(below).isAir()) {
                        ENSURED_PLAYER.remove(sp.getUUID());
                        continue;   // 脚下有实块 ⇒ 已能站
                    }
                    int topY = Math.max(level.getMinBuildHeight(), (int) Math.floor(sp.getY()) - 1);
                    int placed = ensurePlatformFor(level, sp.getX(), sp.getZ(), topY, 3);
                    if (placed > 0 && ENSURED_PLAYER.add(sp.getUUID())) {
                        LOG.info("[TerminalBane] 虚空平台保底（玩家）：已在你脚下铺 {} 格 @ ({},{},{})｜生成器={}",
                                placed, (int) Math.floor(sp.getX()), topY, (int) Math.floor(sp.getZ()),
                                level.getChunkSource().getGenerator().getClass().getName());
                        GuardEvents.reportThrottled("voidplat:player",
                                "虚空平台保底：已在你脚下铺 " + placed + " 格（修复'看不见的墙'）");
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个玩家失败不影响其他人 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("VoidPlatformGuard.ensureVoid", t);
        }
    }


    /** 【2026-10-20】只做“平台下方拉回”：受 voidRescue/voidDescent 控制，不影响 repairAll。 */
    private static void pullBackLevel(ServerLevel level) {
        try {
            BlockPos spawnB = level.getSharedSpawnPos();
            if (spawnB == null || spawnB.getY() >= 0) {
                return; // 非虚空世界不拉回
            }
            int standY = Math.max(level.getMinBuildHeight() + 1, spawnB.getY());
            for (ServerPlayer sp : level.players()) {
                try {
                    if (sp.getY() >= 0.0D || sp.isSpectator() || sp.isPassenger() || sp.getAbilities().flying) {
                        continue;
                    }
                    if (sp.getY() >= standY - 0.5D) {
                        continue;
                    }
                    double tx = sp.getX();
                    double tz = sp.getZ();
                    double sx = spawnB.getX() + 0.5D;
                    double sz = spawnB.getZ() + 0.5D;
                    if (Math.abs(tx - sx) > 24.0D || Math.abs(tz - sz) > 24.0D) {
                        tx = sx;
                        tz = sz;
                    }
                    int topY = Math.max(level.getMinBuildHeight(), standY - 1);
                    ensurePlatformFor(level, tx, tz, topY, 5);
                    sp.teleportTo(tx, standY, tz);
                    sp.setDeltaMovement(0.0D, 0.0D, 0.0D);
                    sp.fallDistance = 0.0F;
                    try {
                        if (sp.connection != null) {
                            // 双保险：显式发一次位置包（治客户端 EntitySection 停在上一个 section ⇒ “动不了”）
                            sp.connection.teleport(tx, standY, tz, sp.getYRot(), sp.getXRot());
                        }
                    } catch (Throwable ignored) {
                        /* 允许：发包失败仍以服务端 teleportTo 为准 */
                    }
                    LOG.warn("[TerminalBane] 虚空平台救援（通用）：{} 在 y={} 掉到平台下方 ⇒ 已拉回平台面 y={}",
                            sp.getName().getString(), (int) sp.getY(), standY);
                    GuardEvents.reportThrottled("voidplat:rescue:" + sp.getUUID(),
                            "虚空平台救援：已把你从平台下方拉回（修复“看不见石头/动不了”）");
                } catch (Throwable ignored) {
                    /* 允许：单个玩家失败不影响其他人 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("VoidPlatformGuard.pullBack", t);
        }
    }

    /** 【修 · 2026-10-18】在玩家脚下铺 5×5 石头（flags=3 ⇒ 客户端收到）并清出 3 格站位。
     *  治：客户端没收到平台方块 ⇒ 看不见却走不动（服务端把它按在"隐形的墙"里）。 */
    private static void ensureUnderPlayer(ServerLevel level, ServerPlayer sp, double y) {
        try {
            double py = level.getMinBuildHeight() + PLATFORM_Y + 1;
            if (y > py + 4.0D || y < py - 16.0D) {
                return;   // 只在平台高度附近补（别在正常世界里乱铺石头）
            }
            int by = (int) Math.floor(py) - 1;
            int px = (int) Math.floor(sp.getX());
            int pz = (int) Math.floor(sp.getZ());
            int placed = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos ground = new BlockPos(px + dx, by, pz + dz);
                    if (level.getBlockState(ground).isAir()) {
                        level.setBlock(ground, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);
                        placed++;
                    }
                }
            }
            // 清出玩家站位（否则"嵌在石头里"⇒ 走不动）
            int feet = (int) Math.floor(sp.getY());
            for (int dy = 0; dy <= 2; dy++) {
                BlockPos air = new BlockPos(px, feet + dy, pz);
                if (!level.getBlockState(air).isAir()) {
                    level.setBlock(air, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                }
            }
            if (placed > 0) {
                GuardEvents.reportThrottled("voidplat:ensure",
                        "虚空出生平台：已在你脚下补铺 " + placed + " 格并同步客户端（修复'隐形的墙'）");
            }
        } catch (Throwable ignored) {
            /* 允许：补铺失败不影响救援逻辑 */
        }
    }

    private static long clamp(long v, long min, long max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static int clampInt(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }
}