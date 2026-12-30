package com.terminalbane.core;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修1059】复活粉碎（攻击盲区 A5）。
 *
 * <h2>为什么要有它</h2>
 * 攻防审查确认：我方全链没有"防复活"刀。对手 mod 可以自己 hook 它实体的死亡事件
 * {@code setCanceled(true)}（对称免死），或把状态存自己的存储、处决后原地重建实体——
 * 杀完会再站起来，玩家只能手动再打。
 *
 * <h2>做法</h2>
 * <ul>
 *   <li>{@link #noteKill}：处决链收尾（{@code KillFinish.finish} 之后）登记
 *       「维度 + 实体类型 + 位置 + 时间」；</li>
 *   <li>{@link #tick}：GuardTicker 每 2 秒扫一遍登记——同维度、同位置 8 格内出现
 *       <b>同类且活体</b>的新实体（不同 UUID）⇒ 判为"复活"，自动送回处决链
 *       {@link BaneCore#execute}（闸链在 execute 内部，本类不自行判定目标合法性之外的任何事）。</li>
 *   <li>【20261227】登记（{@link #noteKill}）时把半径内<b>已经存在</b>的同类型活体 UUID 记入该坟的
 *       豁免集合，{@link #tick} 扫描时跳过它们：它们是原有一族，不是处决后生出来的复活副本。</li>
 * </ul>
 *
 * <h2>克制</h2>
 * 每座"坟"最多粉碎 respawnCrusherMaxPerGrave（默认 3）次、每轮全服最多 respawnCrusherMaxPerRound
 * （默认 4）个、登记 respawnCrusherTtlSec（默认 300s）过期；粉碎前后都留台账（可 grep {@code 修1059}）。
 * 判定异常宁可漏杀（fail-safe，与 MassKill 同口径）。
 */
public final class RespawnCrusher {

    /**
     * 【修1067】参数改走配置（旧版全部写死、无法调优）：
     * {@code respawnCrusherMaxPerGrave}/{@code respawnCrusherMaxPerRound}/
     * {@code respawnCrusherTtlSec}/{@code respawnCrusherRadius}。
     * 越界值按默认值处理（防配置写炸导致每 tick 团灭）。
     */
    private static final int DEF_PER_GRAVE = 3;
    private static final int DEF_PER_ROUND = 4;
    private static final long DEF_TTL_MS = 300_000L; // 5 分钟
    private static final double DEF_RADIUS = 8.0D;

    private static int maxPerGrave() {
        int v = BaneConfig.respawnCrusherMaxPerGrave;
        return (v >= 1 && v <= 64) ? v : DEF_PER_GRAVE;
    }

    private static int maxPerRound() {
        int v = BaneConfig.respawnCrusherMaxPerRound;
        return (v >= 1 && v <= 64) ? v : DEF_PER_ROUND;
    }

    private static long graveTtlMs() {
        long v = BaneConfig.respawnCrusherTtlSec;
        return (v >= 10 && v <= 3_600_000) ? v * 1000L : DEF_TTL_MS;
    }

    private static double scanRadius() {
        double v = BaneConfig.respawnCrusherRadius;
        return (v >= 2.0D && v <= 64.0D) ? v : DEF_RADIUS;
    }

    /** 豁免集合上限：8 格内同族通常个位数；只防极端堆积拖内存/时间，不影响正常判定。 */
    private static final int MAX_EXEMPT = 64;

    private static final class Grave {
        final UUID uuid;
        final ServerLevel level;
        final EntityType<?> type;
        final double x, y, z;
        final long bornAt;
        int crushed;
        volatile long lastSeenAt;
        /** 【20261227】登记时已在半径内的同类型活体 UUID：扫描时豁免，不算复活副本。 */
        final java.util.Set<UUID> exempt = java.util.concurrent.ConcurrentHashMap.newKeySet();

        Grave(Entity e) {
            this.uuid = e.getUUID();
            this.level = e.level() instanceof ServerLevel sl ? sl : null;
            this.type = e.getType();
            this.x = e.getX();
            this.y = e.getY();
            this.z = e.getZ();
            this.bornAt = TrustedClock.monoMillis();
            this.lastSeenAt = this.bornAt;
        }

        /**
         * 【20261227】快照登记点半径内“已经存在的同类型活体”UUID。
         * <p>处决前就在场的同族不是复活副本；若不豁免，扫描会把它们当复活送回处决链（误杀围观同类）。
         * 扫描条件与 {@link #tick} 的复活判据保持一致（同类型、同半径、活体、未移除、非本次目标对象）。
         * 异常只留痕，不影响登记本身。
         */
        void rememberNeighbors(Entity self) {
            if (this.level == null) {
                return;
            }
            try {
                // 【20261227 · C-D】先并入统一处决点记录的邻接豁免（同一份记录多处消费）
                addExempt(KillSiteSeal.ignoredFor(self));
                AABB box = new AABB(this.x, this.y, this.z, this.x, this.y, this.z).inflate(scanRadius());
                List<? extends Entity> near = this.level.getEntities(this.type, box,
                        e -> e != null && e != self && e.isAlive() && !e.isRemoved());
                if (near == null) {
                    return;
                }
                for (Entity e : near) {
                    if (exempt.size() >= MAX_EXEMPT) {
                        break;
                    }
                    UUID id = e.getUUID();
                    if (id != null) {
                        exempt.add(id);
                    }
                }
            } catch (Throwable t) {
                SilentWatch.count("RespawnCrusher.rememberNeighbors", t);
            }
        }

        /** 【20261227 · C-D】把统一处决点记录的邻接豁免并入本坟（上限内；异常只留痕）。 */
        void addExempt(java.util.Set<UUID> ids) {
            try {
                if (ids == null || ids.isEmpty()) {
                    return;
                }
                for (UUID id : ids) {
                    if (exempt.size() >= MAX_EXEMPT) {
                        break;
                    }
                    if (id != null) {
                        exempt.add(id);
                    }
                }
            } catch (Throwable t) {
                SilentWatch.count("RespawnCrusher.addExempt", t);
            }
        }
    }

    private static final Map<UUID, Grave> GRAVES = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong CRUSHED = new java.util.concurrent.atomic.AtomicLong();

    private RespawnCrusher() {
    }

    /** 处决收尾登记（BaneCore 修447 收尾后调用；异常全吞，绝不连累处决链）。 */
    public static void noteKill(Entity target) {
        try {
            if (target == null || !(target.level() instanceof ServerLevel)) {
                return;
            }
            // 【20261227 · C-D】统一处决点记录（邻接豁免/EntityType/精确类/下一 tick 扫尾）共享登记；
            //   KillSiteSeal.arm 内部已 try/catch，不会回调本类，重复调用由表幂等合并。
            try {
                KillSiteSeal.arm(target);
            } catch (Throwable t) {
                SilentWatch.note("RespawnCrusher.noteKill.killSite", t);
            }
            Grave g = new Grave(target);
            g.rememberNeighbors(target);   // 【20261227】先记下处决点原有同族，供扫描豁免
            GRAVES.put(target.getUUID(), g);
            // 顺手过期清扫，防长局膨胀
            long now = TrustedClock.monoMillis();
            GRAVES.values().removeIf(x -> now - x.lastSeenAt > graveTtlMs());
        } catch (Throwable t) {
            // 【20261227 · C-D】登记失败只失去复活粉碎，不影响处决本身；改为留痕计数
            SilentWatch.note("RespawnCrusher.noteKill", t);
        }
    }

    /** GuardTicker 周期调用（2 秒一次；异常全吞）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null || GRAVES.isEmpty()) {
                return;
            }
            if (ModeGate.skip("RespawnCrusher.tick") || ModeGate.noIntervention() || !BaneConfig.combatMaster
                    || !BaneConfig.respawnCrusherEnabled) {   // 【修1078】复活粉碎分段开关
                return; // 与 MassKill 同款闸：只记录不动手/总闸关闭时全部停
            }
            long now = TrustedClock.monoMillis();
            int round = 0;
            for (Grave g : GRAVES.values()) {
                if (round >= maxPerRound()) {
                    break;
                }
                if (now - g.lastSeenAt > graveTtlMs() || g.crushed >= maxPerGrave()) {
                    continue;
                }
                if (g.level == null || !g.level.isLoaded(BlockPos.containing(g.x, g.y, g.z))) {
                    continue; // 区块未加载：无从谈"原地复活"
                }
                List<? extends Entity> revived;
                try {
                    AABB box = new AABB(g.x, g.y, g.z, g.x, g.y, g.z).inflate(scanRadius());
                    revived = g.level.getEntities(g.type, box,
                            e -> e != null && e.isAlive() && !e.isRemoved()
                                    && !e.getUUID().equals(g.uuid)
                                    && !g.exempt.contains(e.getUUID())   // 【20261227】原有同族豁免
                                    && !KillSiteSeal.isIgnored(g.uuid, e.getUUID()));   // 【20261227 · C-D】统一记录豁免
                } catch (Throwable t) {
                    SilentWatch.count("RespawnCrusher.scan", t);
                    continue;
                }
                if (revived == null || revived.isEmpty()) {
                    continue;
                }
                // 找离坟最近的玩家作为处决链的 attacker（复活的对手要由玩家视角重新走全链闸）
                // 【修1066】旧实现 get(0)：多人服上 1 号玩家不在场时(或离得远)处决链的视角/闸门判定全歪。
                ServerPlayer sp = nearestPlayer(g.level, g.x, g.y, g.z);
                for (Entity e : revived) {
                    if (round >= maxPerRound()) {
                        break;
                    }
                    g.lastSeenAt = now;
                    g.crushed++;
                    round++;
                    CRUSHED.incrementAndGet();
                    GuardEvents.reportThrottled("respawn1059:" + g.uuid,
                            "[修1059 复活粉碎] 处决过的 " + g.type.toShortString() + " 原地复活（"
                                    + String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f", e.getX(), e.getY(), e.getZ())
                                    + "，第 " + g.crushed + "/" + maxPerGrave() + " 次）⇒ 送回处决链");
                    try {
                        KillContext.nextTrigger("respawn"); // 【修1131】标注出手来源
                        BaneCore.execute(e, sp);
                    } catch (Throwable t) {
                        SilentWatch.count("RespawnCrusher.execute", t);
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：粉碎周期异常不影响 GuardTicker 其它任务 */
        }
    }

    /**
     * 【修1066】离坟最近的在线玩家（attacker 视角）：旧实现固定取玩家列表第 0 个，
     * 多人服上视角/闸门判定全歪。找不到玩家返回 null（BaneCore.execute 自行处理空 attacker）。
     */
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
            SilentWatch.count("RespawnCrusher.nearestPlayer", t);
            return null;
        }
    }

    /** 自证行片段（体检页）。 */
    public static String line() {
        return "复活粉碎=登记 " + GRAVES.size() + "｜累计再杀 " + CRUSHED.get();
    }
}
