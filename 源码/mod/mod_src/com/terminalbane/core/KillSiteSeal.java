package com.terminalbane.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261227 · 缺口补齐 C-D】处决点封禁 MC 包装（统一处决点记录 + 邻接豁免 + 下一 tick 扫尾）。
 *
 * <p>与 {@link Suppressor.Seal} / {@link KillQuarantine.Spot} / {@link RespawnCrusher.Grave} 各自为政的
 * 初轮实现不同：处决收尾只登记 <b>一份</b> {@link KillSiteSealTable} 记录（{@link #arm}），
 * 各处再消费同一份（ignored / 精确类或 EntityType / 半径 / TTL）。本类负责：
 * <ul>
 *   <li>{@link #arm(Entity)}：服务端线程、开关开、非玩家/自家/盟友/掉落物时，记录精确类名
 *       （{@link Suppressor#normType} 归一化隐藏类）、EntityType 注册名（字符串 typeKey）、维度、坐标、
 *       ok（{@link Suppressor#isReviverLikely}）、TTL、半径，并扫描半径内既有同族非玩家写入 ignored；
 *       同目标重复 arm 由表合并（幂等，保留首次位置、TTL 取 max）；</li>
 *   <li>{@link #reject(Entity)}：实体加入闸门预检（{@link AddGuard} 调用），命中计数 + 节流日志；
 *       服务端/客户端边界与玩家/自家/盟友/掉落物/ok 原版例外在这里与表里判；</li>
 *   <li>{@link #tick(MinecraftServer)}：GuardTicker 每 tick 调用；服务器/世界变化清空；对下一 tick
 *       到期的记录扫描该维度半径内匹配且非 ignored 的活体，跳过目标自身/玩家/自家/盟友/已移除/已死，
 *       每 tick 最多 {@code killSiteSealSweepPerTick} 个送达 {@link BaneCore#execute}。</li>
 * </ul>
 *
 * <p>全部入口 try/catch + {@link SilentWatch} 留痕；判定异常一律 fail-safe（不拦/不杀），
 * 不影响旧链。业务计数：{@code SWEPT}/{@code SWEEPS}（扫尾送达/扫尾记录数）、{@code REJECTED}（拒新副本）。
 * 本开关独立于 {@code suppressKill}，关掉处决压制时仍可预检/扫尾。
 */
public final class KillSiteSeal {

    private static final double DEF_RADIUS = 12.0D;
    private static final double MIN_RADIUS = 2.0D;
    private static final double MAX_RADIUS = 32.0D;
    private static final int DEF_TTL_MS = 30_000;
    private static final int MIN_TTL_MS = 1_000;
    private static final int MAX_TTL_MS = 600_000;
    private static final int DEF_SWEEP_PER_TICK = 4;
    private static final int MIN_SWEEP_PER_TICK = 1;
    private static final int MAX_SWEEP_PER_TICK = 16;
    /** 邻接豁免扫描上限（与表一致）。 */
    private static final int MAX_IGNORED = KillSiteSealTable.MAX_IGNORED;

    private static final AtomicLong ARMED = new AtomicLong();
    private static final AtomicLong REJECTED = new AtomicLong();
    private static final AtomicLong SWEPT = new AtomicLong();
    private static final AtomicLong SWEEPS = new AtomicLong();
    /** 无 server 引用时 arm 的本地 tick 兜底（正常路径用 server.getTickCount()）。 */
    private static final AtomicLong INTERNAL_TICK = new AtomicLong();

    /** 当前/上一次见到的服务器与主世界（换服/换世界清空记录）。 */
    private static volatile MinecraftServer LAST_SERVER;
    private static volatile ServerLevel LAST_WORLD;

    private KillSiteSeal() {
    }

    private static double radius() {
        double v = BaneConfig.killSiteSealRadius;
        return (v >= MIN_RADIUS && v <= MAX_RADIUS) ? v : DEF_RADIUS;
    }

    private static int ttlMs() {
        int v = BaneConfig.killSiteSealTtlMs;
        return (v >= MIN_TTL_MS && v <= MAX_TTL_MS) ? v : DEF_TTL_MS;
    }

    private static int sweepPerTick() {
        int v = BaneConfig.killSiteSealSweepPerTick;
        return (v >= MIN_SWEEP_PER_TICK && v <= MAX_SWEEP_PER_TICK) ? v : DEF_SWEEP_PER_TICK;
    }

    /**
     * 登记一处决点（服务端线程；幂等合并）。
     *
     * <p>在 {@code BaneConfig.killSiteSeal} 开、非玩家/自家/盟友/掉落物时：记录目标类名/EntityType/维度/
     * 坐标/ok/TTL/半径，扫描半径内既有同族非玩家（同 EntityType 或同精确类）为 ignored，并预约
     * 下一 server tick 扫尾。日志+计数只在新建记录时发一条（节流）。异常只留痕，不影响处决链。
     */
    public static void arm(Entity target) {
        try {
            if (target == null || !BaneConfig.killSiteSeal) {
                return;
            }
            if (!(target.level() instanceof ServerLevel sl)) {
                return;
            }
            if (sl.isClientSide()) {
                return;
            }
            MinecraftServer srv = null;
            try {
                srv = sl.getServer();
            } catch (Throwable t) {
                SilentWatch.count("KillSiteSeal.arm.server", t);
            }
            if (srv != null && !srv.isSameThread()) {
                SilentWatch.count("KillSiteSeal.arm.offThread");
                return;
            }
            if (isExcludedArmed(target)) {
                return;
            }
            UUID targetId = target.getUUID();
            if (targetId == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            double radius = radius();
            int ttl = ttlMs();
            String cls = normClass(target);
            String typeKey = typeKeyOf(target);
            String dim = dimKey(sl);
            if (dim == null) {
                return;
            }
            double x = target.getX();
            double y = target.getY();
            double z = target.getZ();
            Set<UUID> ignored = collectNeighbors(sl, target, radius);
            long tick = srv != null ? srv.getTickCount() : INTERNAL_TICK.get();
            KillSiteSealTable.Arm arm = new KillSiteSealTable.Arm();
            arm.targetUuid = targetId;
            arm.targetId = targetId.toString();
            arm.dim = dim;
            arm.x = x;
            arm.y = y;
            arm.z = z;
            arm.cls = cls;
            arm.typeKey = typeKey;
            arm.ok = Suppressor.isReviverLikely(target);
            arm.radius = radius;
            arm.until = now + ttl;
            arm.now = now;
            arm.sweepAtTick = tick + 1L;
            arm.ignored.addAll(ignored);
            KillSiteSealTable.ArmResult result = KillSiteSealTable.armRecord(arm);
            if (result == null || !result.created) {
                return;
            }
            ARMED.incrementAndGet();
            GuardEvents.reportThrottled("killsiteArm:" + (typeKey != null ? typeKey : cls),
                    "[处决点封禁] 已登记处决点 " + cls + "（type=" + (typeKey == null ? "-" : typeKey)
                            + "）@ " + dim + " " + pos(x, y, z) + "｜半径 " + radius
                            + "｜TTL " + ttl + "ms｜邻接豁免 " + result.ignoredCount
                            + "｜原版可封=" + arm.ok + "｜下一 tick 扫尾");
        } catch (Throwable t) {
            SilentWatch.note("KillSiteSeal.arm", t);
        }
    }

    /**
     * 实体加入闸门预检（所有加入闸门经 {@link AddGuard} 调用）：命中处决点封禁返回 true。
     *
     * <p>仅服务端、开关开；玩家/自家/盟友/掉落物/经验球一律放行（由表按 ok 门处置原版例外）。
     * 命中计 {@code REJECTED} 并节流日志；异常只留痕（放行）。
     */
    public static boolean reject(Entity e) {
        try {
            if (e == null || !BaneConfig.killSiteSeal) {
                return false;
            }
            if (e.level() == null || e.level().isClientSide()) {
                return false;
            }
            if (isExcludedCandidate(e, true)) {
                return false;
            }
            String dim = dimKey(e.level());
            if (dim == null) {
                return false;
            }
            UUID uid = e.getUUID();
            if (uid == null) {
                return false;
            }
            String cls = normClass(e);
            String typeKey = typeKeyOf(e);
            long now = TrustedClock.monoMillis();
            if (!KillSiteSealTable.match(cls, typeKey, dim,
                    e.getX(), e.getY(), e.getZ(), uid, now)) {
                return false;
            }
            long n = REJECTED.incrementAndGet();
            GuardEvents.reportThrottled("killsiteReject:" + (typeKey != null ? typeKey : cls),
                    "[处决点封禁] 拒绝新副本 " + cls + "（type=" + (typeKey == null ? "-" : typeKey)
                            + "）@ " + dim + " " + pos(e.getX(), e.getY(), e.getZ())
                            + "｜累计拒 " + n);
            return true;
        } catch (Throwable t) {
            SilentWatch.note("KillSiteSeal.reject", t);
            return false;
        }
    }

    /**
     * GuardTicker 每 tick 调用（Lead 接线）：扫下一 tick 到期的处决点记录。
     *
     * <p>服务器/主世界变化时清空记录；对待扫记录扫描该维度半径内匹配且非 ignored 的活体
     * （跳过目标自身 UUID、玩家、自家、盟友、掉落物、已 removed、已死）；每 tick 最多
     * {@code killSiteSealSweepPerTick} 个目标送 {@link BaneCore#execute}（先 {@link KillContext#nextTrigger}
     * 声明来源 {@code killsite}，attacker 取该维度最近玩家）。日志 {@code [处决点扫尾]} 节流，
     * 计数 {@code SWEPT}/{@code SWEEPS}；异常只留痕。
     */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            ServerLevel ow = null;
            try {
                ow = server.overworld();
            } catch (Throwable t) {
                SilentWatch.note("KillSiteSeal.tick.overworld", t);
            }
            if (server != LAST_SERVER || (ow != null && ow != LAST_WORLD)) {
                boolean had = LAST_SERVER != null || LAST_WORLD != null || KillSiteSealTable.size() > 0;
                LAST_SERVER = server;
                LAST_WORLD = ow;
                if (had) {
                    KillSiteSealTable.clear();
                }
            }
            INTERNAL_TICK.incrementAndGet();
            if (!BaneConfig.killSiteSeal) {
                return;
            }
            if (!server.isSameThread()) {
                SilentWatch.count("KillSiteSeal.tick.offThread");
                return;
            }
            if (KillSiteSealTable.size() == 0) {
                return;
            }
            long now = TrustedClock.monoMillis();
            KillSiteSealTable.prune(now);
            if (KillSiteSealTable.size() == 0) {
                return;
            }
            long serverTick = server.getTickCount();
            List<KillSiteSealTable.Sweep> due = KillSiteSealTable.dueSweeps(serverTick);
            if (due == null || due.isEmpty()) {
                return;
            }
            int budget = sweepPerTick();
            if (budget < 1) {
                return;
            }
            int delivered = 0;
            Set<UUID> done = new LinkedHashSet<UUID>();
            for (KillSiteSealTable.Sweep s : due) {
                if (delivered >= budget) {
                    break;
                }
                boolean budgetHit = false;
                try {
                    ServerLevel level = findLevel(server, s.dim);
                    if (level == null || !level.isLoaded(BlockPos.containing(s.x, s.y, s.z))) {
                        finishSweep(s.seq, serverTick);
                        continue;
                    }
                    String dim = s.dim;
                    AABB box = new AABB(s.x, s.y, s.z, s.x, s.y, s.z).inflate(s.radius);
                    List<? extends Entity> found = level.getEntities((Entity) null, box,
                            c -> sweepCandidate(s, dim, c, now) && !done.contains(c.getUUID()));
                    if (found != null) {
                        for (Entity c : found) {
                            if (delivered >= budget) {
                                budgetHit = true;
                                break;
                            }
                            UUID cid = c.getUUID();
                            if (cid == null || !done.add(cid)) {
                                continue;
                            }
                            delivered++;
                            SWEPT.incrementAndGet();
                            ServerPlayer sp = nearestPlayer(level, s.x, s.y, s.z);
                            GuardEvents.reportThrottled("killsiteSweep:" + s.dim + ":" + s.primaryClass(),
                                    "[处决点扫尾] 处决点 " + pos(s.x, s.y, s.z) + " 发现同族新副本 "
                                            + c.getClass().getName() + " @ " + pos(c.getX(), c.getY(), c.getZ())
                                            + " ⇒ 送回处决链｜累计送达 " + SWEPT.get());
                            try {
                                KillContext.nextTrigger("killsite");
                                BaneCore.execute(c, sp);
                            } catch (Throwable t) {
                                SilentWatch.count("KillSiteSeal.execute", t);
                            }
                        }
                    }
                    if (!budgetHit) {
                        finishSweep(s.seq, serverTick);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("KillSiteSeal.sweep", t);
                    // 单条记录扫描异常不留在待扫位反复重试（实体/区块/维度状态异常时宁可不扫）
                    finishSweep(s.seq, serverTick);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillSiteSeal.tick", t);
        }
    }

    private static void finishSweep(long seq, long serverTick) {
        try {
            if (KillSiteSealTable.markSwept(seq, serverTick)) {
                SWEEPS.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.finishSweep", t);
        }
    }

    /**
     * target 对应的处决点邻接豁免 UUID（不可变拷贝；开关关/无记录返回空集）。
     * <p>供 {@link Suppressor#refreshSeal} / {@link KillQuarantine#add} / {@link RespawnCrusher} 合并。
     */
    public static Set<UUID> ignoredFor(Entity target) {
        try {
            if (target == null || !BaneConfig.killSiteSeal) {
                return java.util.Collections.emptySet();
            }
            return KillSiteSealTable.ignoredFor(target.getUUID());
        } catch (Throwable t) {
            SilentWatch.note("KillSiteSeal.ignoredFor", t);
            return java.util.Collections.emptySet();
        }
    }

    /** targetUuid 对应的记录是否把 candidateUuid 记成邻接豁免（开关关/空表直接 false）。 */
    public static boolean isIgnored(UUID targetUuid, UUID candidateUuid) {
        try {
            if (targetUuid == null || candidateUuid == null || !BaneConfig.killSiteSeal) {
                return false;
            }
            return KillSiteSealTable.isIgnored(targetUuid, candidateUuid);
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.isIgnored", t);
            return false;
        }
    }

    /** 是否处于生效态（开关开且有记录）——供热路径先短路。 */
    public static boolean active() {
        try {
            return BaneConfig.killSiteSeal && KillSiteSealTable.size() > 0;
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.active", t);
            return false;
        }
    }

    /** 在册处决点目标 UUID 总数（诊断/自证）。 */
    public static int targetCount() {
        try {
            return KillSiteSealTable.targetCount();
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.targetCount", t);
            return 0;
        }
    }

    public static String line() {
        try {
            return "处决点封禁=登记" + ARMED.get() + "/拒新" + REJECTED.get()
                    + "/扫尾" + SWEEPS.get() + "/送达" + SWEPT.get()
                    + "｜" + KillSiteSealTable.line();
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.line", t);
            return "处决点封禁=异常";
        }
    }

    /** 自证计数（界面/诊断用）。 */
    public static long rejectedCount() {
        return REJECTED.get();
    }

    public static long sweptCount() {
        return SWEPT.get();
    }

    public static long sweepCount() {
        return SWEEPS.get();
    }

    /** 清空记录与计数、忘掉服务器/世界绑定（换世界/退出/自测用）。 */
    public static void reset() {
        try {
            KillSiteSealTable.reset();
            ARMED.set(0L);
            REJECTED.set(0L);
            SWEPT.set(0L);
            SWEEPS.set(0L);
            INTERNAL_TICK.set(0L);
            LAST_SERVER = null;
            LAST_WORLD = null;
        } catch (Throwable t) {
            SilentWatch.note("KillSiteSeal.reset", t);
        }
    }

    // ---------------------------------------------------------------- 内部

    private static boolean isExcludedArmed(Entity e) {
        try {
            return e instanceof Player || BaneCore.isStructuralRealPlayerRaw(e)
                    || e instanceof ItemEntity || e instanceof ExperienceOrb
                    || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e);
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.excludedArmed", t);
            return true;
        }
    }

    private static boolean isExcludedCandidate(Entity e, boolean drops) {
        try {
            if (e instanceof Player || BaneCore.isStructuralRealPlayerRaw(e)) {
                return true;
            }
            if (drops && (e instanceof ItemEntity || e instanceof ExperienceOrb)) {
                return true;
            }
            return ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e);
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.excludedCandidate", t);
            return true;
        }
    }

    /**
     * 扫描处决点半径内既有的同族非玩家（同 EntityType 或同精确类），排除目标自身与已移除/死亡者，
     * 上限 {@link #MAX_IGNORED}。异常只留痕。
     */
    private static Set<UUID> collectNeighbors(ServerLevel level, Entity target, double radius) {
        Set<UUID> out = new LinkedHashSet<UUID>();
        try {
            UUID targetId = target.getUUID();
            EntityType<?> targetType = target.getType();
            String targetCls = normClass(target);
            AABB box = new AABB(target.getX() - radius, target.getY() - radius, target.getZ() - radius,
                    target.getX() + radius, target.getY() + radius, target.getZ() + radius);
            List<? extends Entity> near = level.getEntities(target, box, o -> {
                try {
                    return o != null && o != target && o.isAlive() && !o.isRemoved()
                            && !(o instanceof LivingEntity le && le.isDeadOrDying())
                            && !(o instanceof Player)
                            && !ClassOrigin.isSelfClass(o.getClass()) && !AllyMods.isAllyEntity(o)
                            && (o.getType() == targetType || normClass(o).equals(targetCls));
                } catch (Throwable t) {
                    SilentWatch.count("KillSiteSeal.collectNeighbors.self", t);
                    return false;
                }
            });
            if (near == null) {
                return out;
            }
            for (Entity o : near) {
                if (out.size() >= MAX_IGNORED) {
                    break;
                }
                if (o == null || o == target) {
                    continue;
                }
                UUID id = o.getUUID();
                if (id != null && !id.equals(targetId)) {
                    out.add(id);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillSiteSeal.collectNeighbors", t);
        }
        return out;
    }

    /** 扫尾候选判定（活体、非目标自身、非玩家/自家/盟友/掉落物、已 removed/已死不扫、匹配封禁记录）。 */
    private static boolean sweepCandidate(KillSiteSealTable.Sweep s, String dim, Entity c, long now) {
        try {
            if (c == null || c.isRemoved() || !c.isAlive()) {
                return false;
            }
            if (c instanceof LivingEntity le && le.isDeadOrDying()) {
                return false;
            }
            if (c instanceof Player || BaneCore.isStructuralRealPlayerRaw(c)) {
                return false;
            }
            if (c instanceof ItemEntity || c instanceof ExperienceOrb) {
                return false;
            }
            UUID id = c.getUUID();
            if (id == null || s.targetUuids.contains(id)) {
                return false;
            }
            if (!s.matches(normClass(c), typeKeyOf(c), dim, c.getX(), c.getY(), c.getZ(), id, now)) {
                return false;
            }
            return !ClassOrigin.isSelfClass(c.getClass()) && !AllyMods.isAllyEntity(c);
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.sweepCandidate", t);
            return false;
        }
    }

    private static ServerLevel findLevel(MinecraftServer server, String dim) {
        try {
            if (server == null || dim == null) {
                return null;
            }
            for (ServerLevel l : server.getAllLevels()) {
                if (l != null && dim.equals(dimKey(l))) {
                    return l;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.findLevel", t);
        }
        return null;
    }

    private static ServerPlayer nearestPlayer(ServerLevel level, double x, double y, double z) {
        try {
            ServerPlayer best = null;
            double bestD = Double.MAX_VALUE;
            for (ServerPlayer p : level.players()) {
                if (p == null || p.isRemoved()) {
                    continue;
                }
                double d = p.distanceToSqr(x, y, z);
                if (d < bestD) {
                    bestD = d;
                    best = p;
                }
            }
            return best;
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.nearestPlayer", t);
            return null;
        }
    }

    private static String normClass(Entity e) {
        try {
            return Suppressor.normType(e.getClass().getName());
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.normClass", t);
            return e.getClass().getName();
        }
    }

    private static String typeKeyOf(Entity e) {
        try {
            EntityType<?> type = e.getType();
            if (type == null) {
                return null;
            }
            ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            return key == null ? null : key.toString();
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.typeKey", t);
            return null;
        }
    }

    private static String dimKey(net.minecraft.world.level.Level level) {
        try {
            if (level == null) {
                return null;
            }
            return level.dimension().location().toString();
        } catch (Throwable t) {
            SilentWatch.count("KillSiteSeal.dimKey", t);
            return null;
        }
    }

    private static String pos(double x, double y, double z) {
        return String.format(Locale.ROOT, "%.1f,%.1f,%.1f", x, y, z);
    }
}
