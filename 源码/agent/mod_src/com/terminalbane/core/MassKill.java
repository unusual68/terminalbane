package com.terminalbane.core;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 【654d/654e】右键「全维度清除」。
 *
 * <p>与 {@link BaneCore#domain(net.minecraft.world.level.Level, Player, boolean)} 的半径斩杀不同：
 * 这里以 {@link ServerLevel#getAllEntities()} 为唯一来源（等价于 {@code /forge entity list} 能列出的
 * 该维度已加载实体），因此掉落物、箭、船、画、方块实体载体等**非生物**也会被处理。
 *
 * <p>护栏：
 * <ul>
 *   <li>真玩家（{@code ServerPlayer} 且 {@code connection != null}）永不处理；其余 {@link Player} 本轮也一律不杀；</li>
 *   <li>{@link ClassOrigin#isSelfClass(Class)} 自家实体、已 removed 的实体一律跳过；</li>
 *   <li>生物只走 {@link BaneCore#execute(Entity, Player)}（保留调用者/真玩家/A5 对账等既有护栏）；
 *       强档升级也只复用既有强杀路径，不反射写字段；</li>
 *   <li>非生物走 {@code discard() + StoragePurger.purge(...)}；</li>
 *   <li>每 tick 最多 {@link #BATCH} 个，用 {@link MinecraftServer#execute(Runnable)} 续跑；
 *       玩家下线 / 换维度 / 该维度卸载立即停。</li>
 * </ul>
 *
 * <p>强度档（{@link BaneConfig#swordRightClickPower}）：
 * <ul>
 *   <li>0 = 普通：每个生物只调一次 {@code execute}，非生物 discard + purge，不复核（654d 行为）；</li>
 *   <li>1 = 强（默认）：每批末复核 {@code isRemoved()} / {@code level.getEntity(id)==null}；
 *       没清掉的目标按既有强杀链升级：
 *       {@link KillService#eraseAndReport(Entity, boolean)} →
 *       {@link HealthOnlyAttack#strikePin(Entity, Player)}（仅生物）→
 *       {@link Suppressor#escalate(Entity, int, boolean)}（L1~L4，heavy=true）→
 *       {@link Suppressor#register(Entity)}（进压制名单续压）。
 *       每次升级计入 {@code escalated}，最终汇总「已清除 X/Y（其中强杀升级 Z，失败 W）」。</li>
 * </ul>
 *
 * <p>本类只被服务端主线程调用；{@link #sweep(ServerPlayer)} 返回**本轮计划处理总数**，
 * 完成（或中断）时在聊天栏给一行汇总，并写一条 {@link ActionLedger}。
 */
public final class MassKill {

    /** 每 tick 最多处理的目标数（分帧预算；强档升级只发生在批末，不改变每帧预算）。 */
    public static final int BATCH = 64;

    /** 强度档：0 = 普通（654d 行为）。 */
    public static final int POWER_NORMAL = 0;
    /** 强度档：1 = 强（默认；复核 + 强杀升级）。 */
    public static final int POWER_STRONG = 1;

    /**
     * 强档逐目标阶梯的深度：L1 拆壳 / L2 写血+die+setRemoved+DeepCleanup /
     * L3 全维度容器深摘 / L4 断骑乘后再摘。
     * 不用 L5/L6：那是「整个类型」连坐，不属于单目标清除的语义。
     */
    private static final int STRONG_LADDER_LEVEL = 4;

    /** 【修1043】全维度清除入口冷却 500ms（防 5 连发把第三方 tick 表打坏/单 tick 堆爆）。 */
    private static final long MIN_INTERVAL_MS = 500L;
    private static volatile long lastKernelMs;
    public static final java.util.concurrent.atomic.AtomicLong COOLDOWN_SKIPS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1081-M13】stillInLevel 兜底遍历被预算截断的次数（按"已不在世界"处理，宁可漏杀）。 */
    public static final java.util.concurrent.atomic.AtomicLong SWEEP_FALLBACK_SKIPS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 同一玩家只允许一轮在跑：连点右键不能把每 tick 预算翻倍。 */
    private static final com.terminalbane.core.CanonicalMap<Sweep> ACTIVE = new com.terminalbane.core.CanonicalMap<Sweep>();

    /** 最近一轮的统计快照（指令回执用；只保留每个玩家最后一条）。 */
    private static final com.terminalbane.core.CanonicalMap<Result> LAST = new com.terminalbane.core.CanonicalMap<Result>();

    private MassKill() {
    }

    /**
     * 对该玩家所在维度发起一轮全维度清除（保留 654d/654e 原有语义）。
     *
     * @return 本轮计划处理总数（0 = 被模式/配置闸门拦下、无可处理目标，或上一轮尚未结束）
     */
    public static int sweep(ServerPlayer player) {
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.MassKill")) {
            CallerGuard.report("MassKill", "批量攻击入口拒绝非本模组来源");
            return 0;
        }
        // 模式闸：safeMode / labMode 必须“只记录不动手”（入口第一句）。
        if (ModeGate.skip("MassKill.sweep")) {
            return 0;
        }
        // 功能闸：攻击总闸 + 本功能开关（关掉 = 退回原半径行为）。
        if (!BaneConfig.combatMaster || !BaneConfig.swordRightClickAll) {
            return 0;
        }
        // 【修1057】"全维度清除"名副其实：快照扫 server 全部维度（旧实现只扫玩家所在维度，
        //   对手把本体/分身放下界/末地就完全够不到）。
        // 【20261222 · 建议 7.6】跨维度与上限改为显式配置（默认保留跨维；0=不设上限）。
        final boolean cross = BaneConfig.swordReleaseCrossDimension;
        return sweepWhere(player, e -> true, cross ? "全维度清除" : "当前维度清除", "massKill654e",
                true, cross, BaneConfig.swordReleaseMaxTargets);
    }

    /**
     * 通用清除内核：与 {@link #sweep(ServerPlayer)} 完全相同的快照/分帧/续跑/汇总，
     * 只把“哪些实体进入计划”交给 {@code filter}。
     *
     * <p>这是新增指令式攻击面的统一入口：{@code /tbk all|type|radius|aim|retaliate} 最终都走这里；
     * 玩家/自家实体/已 removed 的过滤仍由 {@link #isEligible(Entity, ServerPlayer)} 统一兜底，
     * 任何 {@code filter} 都不可能绕过它。
     *
     * @param filter 额外目标过滤（null = 不过滤；异常按“不匹配”处理，宁可漏杀）
     * @param label  聊天栏/台账里的动作名（例如“类型清除”“视线锁定”）
     * @return 本轮计划处理总数
     */
    public static int sweepWhere(ServerPlayer player, Predicate<Entity> filter, String label) {
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.MassKill")) {
            CallerGuard.report("MassKill", "批量攻击入口拒绝非本模组来源");
            return 0;
        }
        if (ModeGate.skip("MassKill.sweepWhere")) {
            return 0;
        }
        // safeMode / labMode 是“只记录不动手”；combatMaster 是攻击总闸。三者任一关闭都不发车。
        if (ModeGate.noIntervention() || !BaneConfig.combatMaster) {
            return 0;
        }
        // 【修1057】通用入口保持"玩家所在维度"语义（视线锁定/半径清除用）；全维度由显式入口声明。
        return sweepWhere(player, filter, label, "massKillAttack654f", false, false);
    }

    /** 全维度按实体类型清除：只清 {@code type}，其它类型保留。
     *  【修1057】走全维度快照（旧实现名承诺"全维度"实际只扫本维度）。 */
    public static int sweepType(ServerPlayer player, EntityType<?> type) {
        if (type == null) {
            return 0;
        }
        // 【修1285】按类型清掉落物/经验球：走专用路径（只 discard，原版会正常发移除包），
        //   不再经过批量清场内核（那条路的 isEligible 现在会拒收它们）。
        try {
            Class<?> tc = type.getBaseClass();
            if (tc != null && (net.minecraft.world.entity.item.ItemEntity.class.isAssignableFrom(tc)
                    || net.minecraft.world.entity.ExperienceOrb.class.isAssignableFrom(tc))) {
                int n = 0;
                for (net.minecraft.server.level.ServerLevel lv : player.getServer().getAllLevels()) {
                    for (Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                        if (e == null || e.isRemoved() || !sameType(e, type)) {
                            continue;
                        }
                        try {
                            e.discard();
                            n++;
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                    }
                }
                return n;
            }
        } catch (Throwable ignored) {
            /* 允许：退回通用路径 */
        }
        return sweepWhere(player, e -> sameType(e, type), "类型清除", "massKillAttack654f", false, true);
    }

    /** 以玩家为中心的球形范围清除（0 &lt; r &lt;= 256；中心在发起时冻结）。 */
    public static int sweepRadius(ServerPlayer player, double radius) {
        if (!(radius > 0.0D) || radius > 256.0D) {
            return 0;
        }
        final Vec3 center;
        try {
            center = player.position();
        } catch (Throwable t) {
            SilentWatch.note("MassKill.radiusCenter", t);
            return 0;
        }
        final double radiusSq = radius * radius;
        return sweepWhere(player, e -> withinRadius(e, center, radiusSq), "半径清除");
    }

    /**
     * 视线锁定：从玩家眼睛沿视线找最近实体，只处理命中的那一个。
     *
     * <p>{@code throughWalls=false} 时先用 {@link ServerLevel#clip(ClipContext)} 截断到方块命中点，
     * 墙后的实体不可见；{@code true} 时忽略方块遮挡，但命中的若是玩家/自家实体仍拒绝。
     *
     * @return 1 = 已发起对单个目标的清除；0 = 未命中/被拒/闸门拦下
     */
    public static int aim(ServerPlayer player, double range, boolean throughWalls) {
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.MassKill")) {
            CallerGuard.report("MassKill", "批量攻击入口拒绝非本模组来源");
            return 0;
        }
        if (ModeGate.skip("MassKill.aim")) {
            return 0;
        }
        if (ModeGate.noIntervention() || !BaneConfig.combatMaster) {
            return 0;
        }
        if (!(range > 0.0D) || range > 256.0D) {
            return 0;
        }
        Entity raw = player;
        if (!(raw instanceof ServerPlayer sp) || sp.connection == null) {
            return 0;
        }
        ServerLevel level;
        try {
            level = sp.serverLevel();
        } catch (Throwable t) {
            SilentWatch.note("MassKill.aimLevel", t);
            return 0;
        }
        if (level == null || level.isClientSide()) {
            return 0;
        }
        MinecraftServer server = level.getServer();
        if (server == null) {
            return 0;
        }
        if (!server.isSameThread()) {
            server.execute(() -> aim(sp, range, throughWalls));
            return 0;
        }

        Entity target;
        try {
            target = aimTarget(sp, level, range, throughWalls);
        } catch (Throwable t) {
            SilentWatch.note("MassKill.aimTarget", t);
            return 0;
        }
        if (target == null) {
            tell(sp, "§c§l[元设定权柄] §r§7视线锁定：未命中实体（范围 " + trim(range) + "）");
            return 0;
        }
        // 【只排除自己】视线锁定不再按玩家/自家实体类型拒绝；攻击者本人由 aimTarget 排除。
        // 只把命中对象交给通用内核：过滤条件恒等于“就是它”，不会波及第二个实体。
        // 【修899 · 车B/A1】服务端瞄准命中来源记账（返回值就是本轮处决数）
        int __aimN = sweepWhere(sp, e -> e == target, "视线锁定", "massKillAttack654f", false, false);
        HitLedger.hit(HitLedger.Path.AIM, __aimN);
        return __aimN;
    }

    /** 【654f】反击：清掉攻击者账本里记录过的实体（按 UUID 精确匹配，不误伤同类型其它实体）。
     *  【修1057】反击走全维度：打我的分身可能藏在别的维度。 */
    public static int sweepRetaliate(ServerPlayer player) {
        return sweepWhere(player, e -> {
            try {
                return e != null && AttackerLedger.contains(e.getUUID());
            } catch (Throwable t) {
                return false;
            }
        }, "反击清除", "massKillAttack654f", false, true);
    }

    /** 【654f】侦察：按 EntityType 统计当前维度实体数，返回 "类型×数量" 的可读摘要。 */
    public static String describeTypes(ServerPlayer player, int top) {
        try {
            java.util.Map<String, Integer> m = new java.util.HashMap<String, Integer>();
            if (player == null || player.serverLevel() == null) {
                return "（没有维度）";
            }
            for (Entity e : player.serverLevel().getAllEntities()) {
                if (e == null) {
                    continue;
                }
                String k = String.valueOf(net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(e.getType()));
                Integer v = m.get(k);
                m.put(k, v == null ? 1 : v + 1);
            }
            java.util.List<java.util.Map.Entry<String, Integer>> list =
                    new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(m.entrySet());
            list.sort((a, b) -> b.getValue().compareTo(a.getValue()));
            StringBuilder sb = new StringBuilder("共 ").append(list.size()).append(" 种 / ").append(
                    list.stream().mapToInt(java.util.Map.Entry::getValue).sum()).append(" 个：");
            int n = Math.min(Math.max(1, top), list.size());
            for (int i = 0; i < n; i++) {
                java.util.Map.Entry<String, Integer> en = list.get(i);
                sb.append(' ').append(en.getKey()).append('×').append(en.getValue());
            }
            return sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("MassKill.describeTypes", t);
            return "（统计失败）";
        }
    }

    /** 当前/最近一轮的统计（给指令回执用；没有记录返回 null）。 */
    public static Result resultFor(ServerPlayer player) {
        try {
            if (player == null) {
                return null;
            }
            UUID id = player.getUUID();
            Sweep active = ACTIVE.get(id);
            if (active != null) {
                return new Result(active.planned.size(), active.cursor, active.cleared,
                        active.failed, active.escalated, false);
            }
            return LAST.get(id);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 指令回执用的只读统计快照。 */
    public static final class Result {
        public final int planned;
        public final int processed;
        public final int cleared;
        public final int failed;
        public final int escalated;
        public final boolean done;

        Result(int planned, int processed, int cleared, int failed, int escalated, boolean done) {
            this.planned = planned;
            this.processed = processed;
            this.cleared = cleared;
            this.failed = failed;
            this.escalated = escalated;
            this.done = done;
        }
    }

    /** 通用内核（兼容旧签名，不设目标上限）。 */
    private static int sweepWhere(ServerPlayer player, Predicate<Entity> filter, String label,
                                  String ledgerTag, boolean legacy, boolean allLevels) {
        return sweepWhere(player, filter, label, ledgerTag, legacy, allLevels, 0);
    }

    /**
     * 【20261222 · 建议 7.6】通用内核 + 快照上限：{@code maxTargets > 0} 时每轮最多纳入该数，
     * 超出按预算截断留痕（防止极端实体数把一次右键拆成过多批次）。
     */
    private static int sweepWhere(ServerPlayer player, Predicate<Entity> filter, String label,
                                  String ledgerTag, boolean legacy, boolean allLevels, int maxTargets) {
        // 【修1081-H1】闸门下沉到内核：sweepType/sweepRetaliate 曾直接调本内核，绕过
        //   CallerGuard/ModeGate/combatMaster（安全模式/研究档/攻击总闸全关时照样全维度处决，
        //   且 public 可被第三方反射借刀）。公共入口（sweep/aim）已查过同样的闸，重复判定幂等无害。
        try {
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.MassKill")) {
                CallerGuard.report("MassKill.sweepWhere", label == null ? "" : label);
                return 0;
            }
        } catch (Throwable t) {
            SilentWatch.count("MassKill.guard", t);
        }
        if (ModeGate.noIntervention() || !BaneConfig.combatMaster) {
            COOLDOWN_SKIPS.incrementAndGet();
            return 0;
        }
        Entity raw = player;
        if (!(raw instanceof ServerPlayer sp) || sp.connection == null) {
            return 0;
        }
        ServerLevel level;
        MinecraftServer server;
        try {
            level = sp.serverLevel();
            if (level == null || level.isClientSide()) {
                return 0;
            }
            server = level.getServer();
        } catch (Throwable t) {
            SilentWatch.note("MassKill.sweep", t);
            return 0;
        }
        if (server == null) {
            return 0;
        }
        // 实体遍历必须在服务端主线程做；万一从别的线程调用，先排队再重进（本次返回 0）。
        if (!server.isSameThread()) {
            server.execute(() -> sweepWhere(sp, filter, label, ledgerTag, legacy, allLevels, maxTargets));
            return 0;
        }
        // 【修1043】500ms 冷却：短时间连发（21:43:57–58 的 5 连发）会把第三方 tick 表/容器打坏。
        long nowMs = TrustedClock.monoMillis();
        if (nowMs - lastKernelMs < MIN_INTERVAL_MS) {
            COOLDOWN_SKIPS.incrementAndGet();
            return 0;
        }
        lastKernelMs = nowMs;

        // 先做快照：之后新增/移除的实体不影响本轮计划数量，也避免边遍历边改容器。
        // 【修1043】快照单次预算 8ms：实体极多时先清理已规划的，余下随下一轮（不阻塞 tick）。
        final List<Entity> planned = new ArrayList<>();
        long snapshotDeadline = TimeBudget.deadline(8);
        int scanned = 0;
        boolean truncated = false;
        final java.util.Map<String, Integer> rejected = new java.util.LinkedHashMap<>();
        try {
            // 【修1057】allLevels=true：扫 server 全部维度（共享同一 8ms 预算）；false：只扫玩家所在维度。
            final Iterable<net.minecraft.server.level.ServerLevel> levels = allLevels
                    ? server.getAllLevels()
                    : java.util.Collections.singletonList(level);
            outer:
            for (net.minecraft.server.level.ServerLevel lv : levels) {
                // 【20261225 通用外壳Boss】有些第三方 Boss 的真身不是 Entity（静态集合里的控制器），
                //   实体只是代理壳；必须先把控制器从静态集合移除，否则只摘代理会留下 isAlive 仍 true 的
                //   “看不见的 Boss 还在渲染”幽灵。仅发现到该结构时才动作；没有/未加载零成本返回。
                try {
                    ShellBossCustody.clearAll(lv);
                } catch (Throwable t) {
                    SilentWatch.count("MassKill.shellBoss", t);
                }
                // 【修1297】多源并集：不读可被 某状态模组/Shenqi 过滤的 getAllEntities() 读面，
                // 直接反射并集（可见表 + 玩家 + lookup byId/byUuid + 段存储 + tickList），
                // 避免「实体存在但清除扫表看不见 ⇒ 右键永远无目标」。
                java.util.List<Entity> batch;
                try {
                    batch = EntityTablePurge.allEntities(lv);
                } catch (Throwable tt) {
                    SilentWatch.note("MassKill.snapshot.union", tt);
                    batch = new ArrayList<>();
                }
                if (batch.isEmpty()) {
                    try {
                        for (Entity ee : lv.getAllEntities()) {
                            batch.add(ee);
                        }
                    } catch (Throwable tt) {
                        SilentWatch.note("MassKill.snapshot.visibleFallback", tt);
                    }
                }
                for (Entity e : batch) {
                    scanned++;
                    if (TimeBudget.expired(snapshotDeadline)) {
                        truncated = true;
                        TimeBudget.trip("MassKill.snapshot");
                        // 【修1056】快照预算截断 ⇒ 本轮 planned 不完整：留痕，防回执虚报"已发起全部"。
                        GuardEvents.reportThrottled("massKillSnap:" + (sp == null ? "?" : sp.getUUID()),
                                "[修1056 清除快照] 8ms 预算内扫了 " + scanned + " 个实体、纳入 "
                                        + planned.size() + " 个目标 ⇒ 本轮只处理这些（快照截断，非全部"
                                        + (allLevels ? "｜全维度扫描" : "") + "）");
                        break outer;
                    }
                    if (matches(filter, e)) {
                        if (isEligible(e, sp)) {
                            if (maxTargets > 0 && planned.size() >= maxTargets) {
                                truncated = true;
                                GuardEvents.reportThrottled("massKillMaxTargets:" + (label == null ? "?" : label),
                                        "[20261222 清除上限] 本轮已达 " + maxTargets + " 个目标，剩余跳过（配置 swordReleaseMaxTargets，0=不限）");
                                break outer;
                            }
                            planned.add(e);
                        } else if (scanned <= 256) {
                            String r = rejectReason(e, sp);
                            if (r != null) {
                                Integer old = rejected.get(r);
                                rejected.put(r, Integer.valueOf(old == null ? 1 : old.intValue() + 1));
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("MassKill.snapshot", t);
            GuardEvents.reportThrottled("massKillSnapshotError:" + (label == null ? "?" : label),
                    "[修1297 清除扫表异常] " + t.getClass().getSimpleName() + ": " + t.getMessage());
            return 0;
        }
        if (planned.isEmpty()) {
            // 【修1297】空结果必须留证：扫了多少、哪些被拒、是否截断，直接钉在日志里（不再静默 0）。
            GuardEvents.reportThrottled("massKillEmpty:" + (label == null ? "?" : label),
                    "[修1297 清除扫表] 模式=" + label + " 扫描=" + scanned + " 纳=0"
                            + " 拒因=" + (rejected.isEmpty() ? "无(全部未过过滤)" : rejected.toString())
                            + (truncated ? " 截断=是" : " 截断=否")
                            + (allLevels ? "｜全维度" : "｜单维度")
                            + " 维度=" + dimensionName(level));
            return 0;
        }

        UUID id;
        try {
            id = sp.getUUID();
        } catch (Throwable t) {
            SilentWatch.note("MassKill.uuid", t);
            return 0;
        }
        // 档位在发起时冻结：一轮之内改配置不会让前后半轮语义不同。
        final int power = BaneConfig.swordRightClickPower >= POWER_STRONG ? POWER_STRONG : POWER_NORMAL;
        Sweep sweep = new Sweep(id, sp, level, planned, dimensionName(level), power,
                label == null || label.isEmpty() ? "清除" : label,
                ledgerTag == null || ledgerTag.isEmpty() ? "massKillAttack654f" : ledgerTag, legacy);
        // 上一轮还在跑：本轮不再叠加（否则每 tick 预算会成倍增长）。
        if (ACTIVE.putIfAbsent(id, sweep) != null) return 0;
        Sweep task = sweep;
        sweep.lease = ModeSession.begin(ModeSession.Scope.ATTACK, "MassKill", reason -> {
            task.cancelled = true;
            task.cancelReason = reason;
            try {
                server.execute(() -> finish(task, reason));
            } catch (Throwable ignored) {
                ACTIVE.remove(task.playerId, task);
            }
        });
        if (!sweep.lease.active()) {
            finish(sweep, "攻击会话不可用");
            return 0;
        }
        runBatch(sweep);
        return planned.size();
    }

    /** 【修1297】准入失败原因（诊断用）：与 {@link #isEligible} 条件同序。 */
    private static String rejectReason(Entity e, ServerPlayer c) {
        try {
            if (e == null) {
                return "null";
            }
            if (e == c) {
                return "self";
            }
            if (e.isRemoved() && !BaneCore.stillInLevel(e)) {
                return "removed";
            }
            // 【20261225 通用外壳Boss】符合“代理持有 Boss 控制器 + 控制器被静态集合持有”的实体
            //   只是外壳：真身在静态集合里，当普通实体摘表会让 proxy.isAlive() 继续为 true
            //   ⇒ 控制器不再重建代理（看不见的 Boss 幽灵）。只能走 ShellBossCustody 清控制器；
            //   Custody 失败或未识破时这里也拒收，避免直接摘表制造幽灵。
            if (ShellBossCustody.isShellProxy(e)) {
                return "shellBoss";
            }
            if (e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return "item";
            }
            if (!CombatPolicy.mayAttack(c, e)) {
                return "policy";
            }
            // 【只排除自己】不再按 player/ours 排除。
        } catch (Throwable t) {
            return "checkError:" + t.getClass().getSimpleName();
        }
        return "eligible";
    }

    /** 类型过滤：同一注册实例（EntityType 在 1.20.1 是单例）；null 永不匹配。 */
    private static boolean sameType(Entity e, EntityType<?> type) {
        try {
            return e != null && type != null && e.getType() == type;
        } catch (Throwable t) {
            SilentWatch.count("MassKill.typeFilter", t);
            return false;
        }
    }

    /** 球形范围：以实体脚底坐标到冻结中心的距离平方比较。 */
    private static boolean withinRadius(Entity e, Vec3 center, double radiusSq) {
        try {
            return e != null && center != null && e.position().distanceToSqr(center) <= radiusSq;
        } catch (Throwable t) {
            SilentWatch.count("MassKill.radiusFilter", t);
            return false;
        }
    }

    /** 通用过滤：异常按不匹配处理（宁可漏杀，不可误杀）。 */
    private static boolean matches(Predicate<Entity> filter, Entity e) {
        try {
            return filter == null || filter.test(e);
        } catch (Throwable t) {
            SilentWatch.count("MassKill.filterPredicate", t);
            return false;
        }
    }

    /**
     * 视线锁定核心：最近命中（按 AABB 与视线线段的交点距离）。
     * <p>候选包含玩家（这样“最近的是玩家”能被识别并拒绝），只排除调用者自己；
     * 方块遮挡只在 {@code throughWalls=false} 时生效。
     */
    private static Entity aimTarget(ServerPlayer player, ServerLevel level, double range, boolean throughWalls) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        if (eye == null || look == null) {
            return null;
        }
        Vec3 end = eye.add(look.scale(range));
        if (!throughWalls) {
            BlockHitResult blockHit = level.clip(new ClipContext(eye, end,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
            if (blockHit != null && blockHit.getType() != HitResult.Type.MISS) {
                Vec3 loc = blockHit.getLocation();
                if (loc != null) {
                    end = loc;
                }
            }
        }
        AABB search = new AABB(eye, end).inflate(1.0D);
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : level.getEntities(player, search, candidate -> candidate != null && candidate != player)) {
            if (e == null || (e.isRemoved() && !BaneCore.stillInLevel(e))) {
                continue;
            }
            Optional<Vec3> hit;
            try {
                AABB box = e.getBoundingBox().inflate(Math.max(0.0F, e.getPickRadius()));
                hit = box.clip(eye, end);
            } catch (Throwable t) {
                SilentWatch.count("MassKill.aimBox", t);
                continue;
            }
            if (hit.isEmpty()) {
                continue;
            }
            double d = eye.distanceToSqr(hit.get());
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    private static String trim(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    /** 给玩家发一条系统聊天（失败不影响动作）。 */
    private static void tell(ServerPlayer player, String text) {
        try {
            if (player != null && player.connection != null) {
                player.displayClientMessage(Component.literal(text), false);
            }
        } catch (Throwable t) {
            SilentWatch.note("MassKill.tell", t);
        }
    }

    /** 【自伤保护】目标是否就是发起清除的攻击者本人（对象或 UUID）；仅排除自己。 */
    private static boolean isCasterSelf(Entity e, ServerPlayer caster) {
        if (e == null || caster == null) {
            return false;
        }
        if (e == caster) {
            return true;
        }
        return e instanceof Player p && caster.getUUID() != null && caster.getUUID().equals(p.getUUID());
    }

    /** 可处理判定：排除调用者/已 removed；玩家/自家实体按"只排除自己"口径处理。 */
    private static boolean isEligible(Entity e, ServerPlayer caster) {
        try {
            if (isCasterSelf(e, caster)) {
                return false;
            }
            // 【修654g · 审计 K-01】半幽灵仍可处理；只有"字段写过且世界表里也没有"才算死透。
            if (e.isRemoved() && !BaneCore.stillInLevel(e)) {
                return false;
            }
            // 【20261225 通用外壳Boss】外壳代理（真身不是实体）不按普通实体直接摘表
            //   （否则制造 isAlive 仍 true 的幽灵）。控制器由 sweepWhere 快照前调用的
            //   ShellBossCustody.clearAll 负责清掉。
            if (ShellBossCustody.isShellProxy(e)) {
                return false;
            }
            // 【修1285】掉落物 / 经验球**永不进批量清场**。
            //   实机定因：右键松手无条件调 MassKill.sweep(...)→ predicate `e -> true` 扫**全维度**，
            //   把地上每个 ItemEntity 都 discard+purge ⇒ 玩家"没攻击也捡不到东西"（每次举剑/收剑都清一遍）。
            //   它们的清理由"清掉落物"那条独立路径负责（有明确入口与范围），不走全维度清除。
            if (e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return false;
            }
            if (!CombatPolicy.mayAttack(caster, e)) {
                return false;
            }
            // 【只排除自己】不再按 player/ours 排除。
            return true;
        } catch (Throwable t) {
            // 判定异常时宁可漏杀，不可误杀（尤其是玩家/自家实体）。
            SilentWatch.count("MassKill.filter", t);
            return false;
        }
    }

    /**
     * 升级前再判一次“能不能动它”：与 {@link #isEligible(Entity, ServerPlayer)} 同口径，
     * 但**不排除 isRemoved()**——半幽灵（removalReason 已写、却仍留在 level）正是强档要升级处理的对象。
     * 玩家/自家实体永远返回 false。
     */
    private static boolean isEscalationSafe(Entity e, ServerPlayer caster) {
        try {
            if (isCasterSelf(e, caster)) {
                return false;
            }
            // 【只排除自己】不再按 player/ours 排除。
            return true;
        } catch (Throwable t) {
            SilentWatch.count("MassKill.escalateFilter", t);
            return false; // 判定异常宁可漏杀
        }
    }

    /**
     * 玩家保护：真玩家（ServerPlayer + 非空连接）与 BaneCore 同判据；
     * 其余 Player（含 connection == null 的假玩家）本轮也一律不杀。
     */
    private static boolean isProtectedPlayer(Entity e) {
        try {
            if (e instanceof ServerPlayer sp && sp.connection != null) {
                return true; // 真玩家（与 BaneCore.execute 同判据）
            }
        } catch (Throwable ignored) {
            // 判定异常按玩家处理（保守）
            return true;
        }
        return e instanceof Player; // 其余玩家（含 connection==null 的假玩家）本轮一律不杀
    }

    /** 处理一批；还有剩余就 server.execute 续到下一 tick。 */
    private static void runBatch(Sweep sweep) {
        if (sweep == null || sweep.done) return;
        try {
            if (sweep.cancelled || !authorized(sweep, null)) {
                finish(sweep, sweep.cancelReason == null ? "攻击会话/授权失效" : sweep.cancelReason);
                return;
            }
            if (!stillValid(sweep)) {
                finish(sweep, "玩家离线/换维度");
                return;
            }
            int end = Math.min(sweep.cursor + BATCH, sweep.planned.size());
            // 强档的复核对象：本批实际下过手的目标（批末统一复核，避免“调用返回 true 但当帧没摘掉”漏判）。
            List<Entity> batch = sweep.power == POWER_STRONG ? new ArrayList<>() : null;
            boolean interrupted = false;
            // 【修1056】批内时间预算（与修1051 的 40ms 同口径）：强目标一次 execute 可达数秒，
            //   64 个目标串行（含强档复核升级）会把单 tick 卡死。超预算 ⇒ 立即收手，
            //   剩余目标走既有续排（cursor < planned.size() ⇒ 下一 tick server.execute 续跑），
            //   不置 interrupted、不计失败——预算收手不是错误，只是分帧。
            long batchDeadline = TimeBudget.deadline(40);
            while (sweep.cursor < end) {
                if (TimeBudget.expired(batchDeadline)) {
                    TimeBudget.trip("MassKill.batch");
                    break;
                }
                // 批内也检查：玩家在 64 个目标处理途中下线/换维度 ⇒ 立即收手，不再多杀一个。
                if (sweep.cancelled || !authorized(sweep, null) || !stillValid(sweep)) {
                    interrupted = true;
                    break;
                }
                Entity e = sweep.planned.get(sweep.cursor++);
                // 快照之后可能已被别的路径杀掉/清理：再按同一口径过滤一次。
                // 【修1056】资格失效（已被其它路径清掉/不再可清）⇒ 跳过它继续处理余下目标。
                //   原实现 break + interrupted=true 会把整轮按"玩家离线/换维度"收场：
                //   剩余目标全部漏杀且回执错误（批量清除中目标被 execute 连锁清掉是常态）。
                //   authorized=false（授权/会话失效）才是真安全闸 ⇒ 保持中断语义。
                if (!authorized(sweep, e)) {
                    sweep.failed++;
                    interrupted = true;
                    break;
                }
                if (!isEligible(e, sweep.player)) {
                    sweep.failed++;
                    continue;
                }
                if (batch != null) {
                    batch.add(e);
                }
                if (e instanceof LivingEntity living) {
                    boolean ok;
                    try {
                        KillContext.nextTrigger("mass"); // 【修1131】标注出手来源
                        ok = BaneCore.execute(living, sweep.player);
                    } catch (Throwable t) {
                        ok = false;
                        SilentWatch.count("MassKill.execute", t);
                    }
                    // 【20261224】右键全维度清除（玩家仍持剑）：对本次处理过的活体补剑读锁，
                    //   防止 BaneCore/写血没穿后残留读层旧血；getter 闸/改调用据此接管死亡链。
                    try {
                        SwordHealthGate.armIfSwordHeld(living, sweep.player, "mass");
                    } catch (Throwable ignored) {
                        /* 允许：接线失败不影响批量清除 */
                    }
                    // 【2026-12-18 · 外部模组对照】处决必掉：被抹除后未走原版死亡的目标补掉落表。
                    if (ok) {
                        try {
                            com.terminalbane.item.BaneSwordItem.autoDrop(living, sweep.player);
                        } catch (Throwable t) {
                            SilentWatch.count("MassKill.autoDrop", t);
                        }
                    }
                    // 【修654g · 审计 K-09】普通档也要复核：execute 返回 true 不等于真的没了。
                    if (batch == null) {
                        if (ok && isCleared(sweep.level, e, true)) {
                            sweep.cleared++;
                            sweep.firstPass++;
                        } else {
                            sweep.failed++;
                        }
                    }
                } else {
                    if (!authorized(sweep, e)) { sweep.failed++; interrupted = true; break; }
                    try {
                        e.discard();
                        boolean purged = StoragePurger.purge(sweep.level, e);
                        // 【修654g · 审计 K-09】purge=false 不能算成功；以实体存储查询为准。
                        if (batch == null) {
                            if (isCleared(sweep.level, e, false)) {
                                sweep.cleared++;
                                sweep.firstPass++;
                            } else {
                                sweep.failed++;
                            }
                        }
                    } catch (Throwable t) {
                        if (batch == null) {
                            sweep.failed++;
                        }
                        SilentWatch.count("MassKill.discard", t);
                    }
                }
            }
            // 强档批末复核：已清除的计首次；没清掉的立即升级（中断时不再升级——玩家已经走了）。
            if (batch != null) {
                verifyStrongBatch(sweep, batch, !interrupted && !sweep.cancelled
                        && authorized(sweep, null) && stillValid(sweep));
            }
            if (sweep.cancelled || !authorized(sweep, null)) {
                finish(sweep, sweep.cancelReason == null ? "攻击模式关闭" : sweep.cancelReason);
                return;
            }
            if (interrupted || !stillValid(sweep)) {
                finish(sweep, "玩家离线/换维度");
                return;
            }
            if (sweep.cursor < sweep.planned.size()) {
                MinecraftServer server = sweep.level.getServer();
                if (server == null) {
                    finish(sweep, "服务端不可用");
                    return;
                }
                server.execute(() -> runBatch(sweep));
            } else {
                finish(sweep, "完成");
            }
        } catch (Throwable t) {
            SilentWatch.count("MassKill.batch", t);
            finish(sweep, "异常");
        }
    }

    /** 强档批末复核 + 升级。{@code allowEscalation=false} 只结算本批，不再动手。 */
    private static void verifyStrongBatch(Sweep sweep, List<Entity> batch, boolean allowEscalation) {
        // 【修1081-M13】复核原在 40ms 批预算之外执行；给复核自身加 10ms 预算，
        //   超时后剩余目标按 failed 结算（宁可漏杀，不钉死 tick）。
        final long deadline = TimeBudget.deadline(10);
        for (Entity e : batch) {
            boolean living = e instanceof LivingEntity;
            if (isCleared(sweep.level, e, living)) {
                sweep.cleared++;
                sweep.firstPass++;
                continue;
            }
            if (!allowEscalation || sweep.cancelled || !stillValid(sweep) || !authorized(sweep, e)) {
                sweep.failed++;
                continue;
            }
            if (TimeBudget.expired(deadline)) {
                sweep.failed++;
                continue;
            }
            if (!isEscalationSafe(e, sweep.player)) {
                // 理论上进不了这里（快照/批内都过滤过）；真进了就宁可漏杀。
                sweep.failed++;
                continue;
            }
            if (sweep.cancelled || !authorized(sweep, e)) { sweep.failed++; continue; }
            sweep.escalated++;
            if (escalateStrong(sweep, e, living)) {
                sweep.cleared++;
            } else {
                sweep.failed++;
            }
        }
    }

    /**
     * 强档升级链：只复用既有强杀路径，按“由轻到重”逐层尝试；每层后都重新复核。
     *
     * <ol>
     *   <li>{@link KillService#eraseAndReport(Entity, boolean)}：干净移除路径（自带真玩家/借刀面/幂等/留痕）；</li>
     *   <li>{@link HealthOnlyAttack#strikePin(Entity, Player)}：改血（生物；让原版 deathTime 走移除）；</li>
     *   <li>{@link Suppressor#escalate(Entity, int, boolean)}：L1~L4 最深逐目标阶梯
     *       （heavy=true 含全维度容器深摘、断骑乘；L5 类型连坐不在此处使用）；</li>
     *   <li>{@link Suppressor#register(Entity)}：还没清掉就进压制名单，后续每 100ms 继续阶梯。</li>
     * </ol>
     *
     * @return 本次升级后是否已确认清除（{@code isRemoved()} 且 level 查不到；非生物只认 level 查不到）
     */
    private static boolean escalateStrong(Sweep sweep, Entity e, boolean living) {
        if (!authorized(sweep, e)) return false;
        // ① 干净移除路径.
        try {
            KillService.eraseAndReport(e, false);
        } catch (Throwable t) {
            SilentWatch.count("MassKill.escalate.erase", t);
        }
        if (isCleared(sweep.level, e, living)) {
            return true;
        }
        // ② 改血：异步死亡链，先把血钉住，让下面的 die/移除更容易落地。
        if (living && authorized(sweep, e)) {
            try {
                HealthOnlyAttack.strikePin(e, sweep.player);
            } catch (Throwable t) {
                SilentWatch.count("MassKill.escalate.pin", t);
            }
            if (isCleared(sweep.level, e, living)) {
                return true;
            }
        }
        // ③ 最深逐目标阶梯（L1~L4；heavy=true）。
        if (!authorized(sweep, e)) return false;
        try {
            Suppressor.escalate(e, STRONG_LADDER_LEVEL, true);
        } catch (Throwable t) {
            SilentWatch.count("MassKill.escalate.ladder", t);
        }
        if (isCleared(sweep.level, e, living)) {
            return true;
        }
        // ④ 进压制名单：本轮没清掉也不放手，后续继续按阶梯处理。
        if (!authorized(sweep, e)) return false;
        try {
            Suppressor.register(e);
        } catch (Throwable t) {
            SilentWatch.count("MassKill.escalate.register", t);
        }
        return isCleared(sweep.level, e, living);
    }

    /**
     * 复核目标是否真的从该维度消失。
     * <p>生物：{@code isRemoved()} 且 {@code level.getEntity(id)==null}（半幽灵仍算未清除，继续升级）；
     * 非生物：{@code level.getEntity(id)==null}（以实体存储的查询结果为准）。
     */
    private static boolean authorized(Sweep sweep, Entity target) {
        try {
            return sweep != null && !sweep.cancelled && sweep.lease != null && sweep.lease.active()
                    && ModeSession.allowed(ModeSession.Scope.ATTACK) && BaneConfig.combatMaster
                    && !ModeGate.noIntervention()
                    && (target == null || CombatPolicy.mayAttack(sweep.player, target));
        } catch (Throwable t) { return false; }
    }

    private static boolean isCleared(ServerLevel level, Entity e, boolean living) {
        try {
            if (e == null) {
                return true;
            }
            if (living && !e.isRemoved()) {
                return false;
            }
            // 【修1057】用实体**自己所在**的维度查表：全维度快照后 sweep.level 是玩家维度，
            //   拿它查别的维度的实体永远查不到 ⇒ 误判"已清"跳过处决（跨维度目标一条都杀不掉）。
            ServerLevel own = level;
            try {
                if (e.level() instanceof ServerLevel sl && !sl.isClientSide()) {
                    own = sl;
                }
            } catch (Throwable ignored) {
                /* 允许：取不到实体维度就按旧语义用 sweep 维度（宁漏勿误） */
            }
            return !stillInLevel(own, e);
        } catch (Throwable t) {
            SilentWatch.count("MassKill.verify", t);
            return false; // 复核异常保守按“未清除”处理 ⇒ 继续升级
        }
    }

    /** 实体是否仍在该维度的实体存储里（{@code level.getEntity(id)==e}；异常按仍在处理）。 */
    private static boolean stillInLevel(ServerLevel level, Entity e) {
        try {
            if (level.getEntity(e.getId()) == e) {
                return true;
            }
            // 【P0-4】getId 可被目标改写：UUID/整数 id 查不到时用身份快照兜底。
            // 【修1081-M13】兜底遍历加预算：批量复核时每目标都可能走到这里，
            //   数千实体 × 每目标 3-4 次 isCleared ⇒ 单 tick 被钉死。预算截断时按"已不在"处理
            //   （与全类"宁可漏杀"口径一致），并留计数。
            try {
                int scanned = 0;
                for (Entity x : level.getAllEntities()) {
                    if (x == e) {
                        return true;
                    }
                    if (++scanned >= 1500) {
                        SWEEP_FALLBACK_SKIPS.incrementAndGet();
                        return false;
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：身份快照遍历失败时由外层 fail-closed 处理 */
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.count("MassKill.stillInLevel", t);
            return true;
        }
    }

    /** 中途停手条件：玩家连接还在、仍在玩家列表、没换维度、该维度仍加载。 */
    private static boolean stillValid(Sweep sweep) {
        try {
            if (sweep.player == null || sweep.player.connection == null) {
                return false;
            }
            MinecraftServer server = sweep.level.getServer();
            if (server == null) {
                return false;
            }
            if (server.getPlayerList().getPlayer(sweep.playerId) != sweep.player) {
                return false;
            }
            if (sweep.player.serverLevel() != sweep.level) {
                return false;
            }
            return server.getLevel(sweep.level.dimension()) == sweep.level;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 只结算一次：聊天栏汇总 + 台账一行 + 释放 ACTIVE。 */
    private static void finish(Sweep sweep, String reason) {
        if (sweep == null || sweep.done) {
            return;
        }
        sweep.done = true;
        ACTIVE.remove(sweep.playerId, sweep);
        if (sweep.lease != null) sweep.lease.close();
        LAST.put(sweep.playerId, new Result(sweep.planned.size(), sweep.cursor,
                sweep.cleared, sweep.failed, sweep.escalated, true));
        String summary = sweep.power == POWER_STRONG
                ? "已清除 " + sweep.cleared + "/" + sweep.planned.size()
                        + "（其中强杀升级 " + sweep.escalated + "，失败 " + sweep.failed + "）"
                : "已清除 " + sweep.cleared + "/" + sweep.planned.size()
                        + "（失败 " + sweep.failed + "）";
        try {
            if (sweep.player != null && sweep.player.connection != null) {
                String title = sweep.legacy ? "全维度清除" : sweep.label;
                String text = "完成".equals(reason)
                        ? "§c§l[元设定权柄] §r§f" + title + "完成：" + summary
                        : "§c§l[元设定权柄] §r§7" + title + "中断（" + reason + "）：" + summary;
                sweep.player.displayClientMessage(Component.literal(text), false);
            }
        } catch (Throwable t) {
            SilentWatch.note("MassKill.finishMsg", t);
        }
        try {
            String action = sweep.legacy ? "" : "动作=" + sweep.label + "｜";
            ActionLedger.record(sweep.ledgerTag, action + "维度=" + sweep.dimension
                    + "｜强度=" + (sweep.power == POWER_STRONG ? "强" : "普通")
                    + "｜计划=" + sweep.planned.size()
                    + "｜已清除=" + sweep.cleared
                    + "｜首次=" + sweep.firstPass
                    + "｜升级=" + sweep.escalated
                    + "｜失败=" + sweep.failed
                    + "｜状态=" + reason);
        } catch (Throwable ignored) {
            /* 允许：台账失败不影响清除结果 */
        }
    }

    private static String dimensionName(ServerLevel level) {
        try {
            return String.valueOf(level.dimension().location());
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 一轮清除的续跑状态。 */
    private static final class Sweep {
        final UUID playerId;
        final ServerPlayer player;
        final ServerLevel level;
        final List<Entity> planned;
        final String dimension;
        final int power;
        final String label;
        final String ledgerTag;
        final boolean legacy;
        volatile boolean cancelled;
        volatile String cancelReason;
        ModeSession.Lease lease;
        int cursor;
        int cleared;
        int firstPass;
        int escalated;
        int failed;
        boolean done;

        Sweep(UUID playerId, ServerPlayer player, ServerLevel level,
              List<Entity> planned, String dimension, int power,
              String label, String ledgerTag, boolean legacy) {
            this.playerId = playerId;
            this.player = player;
            this.level = level;
            this.planned = planned;
            this.dimension = dimension;
            this.power = power;
            this.label = label;
            this.ledgerTag = ledgerTag;
            this.legacy = legacy;
        }
    }
}
