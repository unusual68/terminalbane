package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.PartEntity;

/**
 * **剑自带判定**（第31轮修49）。
 * <p>
 * 为什么需要：对手可以让**原版的准星选中判定**根本选不到它 ——
 * 例如 `isPickable()=false`、判定箱为 0、或者它把自己的 `hurt()` 取消掉。
 * 那样你按左键时原版算出来"没打中任何实体"，客户端连攻击包都不会发 ⇒ **剑打不中她**（实测）。
 * <p>
 * 服务端主手挥剑：优先取准星射线可见的第一个碰撞箱，未直指时回退到近身视锥。
 * 可选水平扇形单独选取多个目标。两条路径均按实际命中的零件定位，按本体结算左键模式。
 */
public final class SwordSweep {

    /** 未命中日志全局节流；实际挥剑冷却由 SwordEntry 按玩家维护。 */
    private static final long MISS_LOG_INTERVAL_MS = 3_000L;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");
    private static volatile long LAST_MISS_LOG;

    private SwordSweep() {
    }

    /**
     * 【20261225】一次挥剑的未命中诊断累计（在同一遍扫描里累加，不额外重扫）。
     * 候选=本次快照实体总数（含零件）；拒绝按视线、扇形各自的筛选结果累计。
     */
    private static final class SweepDiag {
        final int candidates;
        int removed;
        int nonLiving;
        int technical;
        int outOfRange;
        int angle;
        int occluded;
        int budget;
        boolean claimed;

        SweepDiag(int candidates) {
            this.candidates = candidates;
        }
    }

    /** 由 {@code SwordSweepMixin} 在每次挥剑时调用。 */
    public static void onSwing(LivingEntity self, InteractionHand hand) {
        try {
            if (hand != InteractionHand.MAIN_HAND) {
                return;
            }
            if (self instanceof ServerPlayer sp) {
                sweepNow(sp);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * **立刻做一次"自带判定"**（服务端）。
     * <p>由服务端主手挥剑触发，与直接命中共享认领记录。右键清场不走此入口。
     *
     * @return 是否有目标被处理（已认领的重复命中不计）
     */
    public static boolean sweepNow(ServerPlayer sp) {
        try {
            // 【2026-10-20】安全/研究档：不自动选目标、不拆边界容器；研究档要的是普通剑基线。
            if (ModeGate.noIntervention() || !BaneConfig.combatMaster) {
                return false;
            }
            if (!BaneConfig.swordSweep || sp == null) {
                return false;
            }
            // 【CR86a · 2026-10-24】左键攻击方式不是“全链处决”时，自带判定**不得**再跑处决链。
            //   实机（09:02 局）：切成 HEALTH_PIN 后左键仍出现 killTrace 全链（拆甲/破壁/真伤/die/移除）——
            //   就是这里：挥剑触发的自带判定直接调 BaneCore.execute，完全绕过了 leftClickMode。
            if (!BaneConfig.leftClickKill) {
                return false;
            }
            if (!sp.getMainHandItem().is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get())) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (!SwordEntry.sweepReady(sp, now)) {
                return false;
            }
            // 【20261225 外壳实体】部分外壳控制器的“真身”不是 Entity（由静态集合/事件驱动），
            //   代理只是壳且可能不在实体表或不可命中；挥剑时按“玩家附近 + 水平夹角”让通用外壳收容
            //   先尝试一次（清控制器/摘代理/关 BossBar），不调用会被参数闸拦的第三方距离查询。
            //   即使普通 targets 为空也必须先做这一步。
            int shellKills = 0;
            try {
                shellKills = ShellBossCustody.trySwingKill(sp, BaneConfig.swordSectorRange, BaneConfig.swordSectorAngle);
            } catch (Throwable t) {
                SilentWatch.count("SwordSweep.shellBoss", t);
            }
            List<Entity> all = snapshotAll(sp);
            List<Entity> targets = new ArrayList<>();
            SweepDiag diag = new SweepDiag(all.size());
            // 先结算瞄准目标。若直接左键已处理它，单体模式不能转打旁边的生物。
            Entity single = null;
            try {
                single = pick(sp, all, diag);
                if (single != null) {
                    if (SwordEntry.alreadyClaimed(sp, single)) diag.claimed = true;
                    else targets.add(single);
                }
            } catch (Throwable t) {
                SilentWatch.count("SwordSweep.pick", t);
            }
            if (BaneConfig.swordSectorSweep) {
                try {
                    addSector(sp, all, diag, single, targets);
                } catch (Throwable t) {
                    SilentWatch.count("SwordSweep.sector", t);
                }
            }
            if (targets.isEmpty() && shellKills == 0) {
                if (!diag.claimed) reportMiss(sp, diag);
                return false;
            }
            SwordEntry.noteSweep(sp, now);
            boolean any = shellKills > 0;
            if (shellKills > 0) {
                HitLedger.hit(HitLedger.Path.SWEEP, shellKills);
            }
            for (Entity target : targets) {
                try {
                    if (strike(sp, target)) {
                        any = true;
                        com.terminalbane.item.BaneSwordItem.autoDrop(target, sp);
                    }
                } catch (Throwable t) {
                    SilentWatch.count("SwordSweep.strike", t);
                }
            }
            if (any) {
                LAST_HIT_LOG = now;
            }
            return any;
        } catch (Throwable t) {
            SilentWatch.count("SwordSweep.sweepNow", t);
            return false;
        }
    }

    /**
     * 【20261225】未命中诊断：本次挥剑 targets 为空且外壳未命中时，每 3 秒最多一行（避免刷屏）。
     * 计数来自同一遍扫描的 {@link SweepDiag}，不额外重扫；只做诊断，不影响选敌/处决链。
     */
    private static void reportMiss(ServerPlayer sp, SweepDiag d) {
        try {
            if (sp == null || d == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - LAST_MISS_LOG < MISS_LOG_INTERVAL_MS) {
                return;
            }
            LAST_MISS_LOG = now;
            String held = sp.getMainHandItem().isEmpty() ? "empty" : String.valueOf(sp.getMainHandItem().getItem());
            LOG.info("[剑自带判定·未命中] 候选=" + d.candidates
                    + " 拒绝{已移除=" + d.removed + "/非生物=" + d.nonLiving
                    + "/技术=" + d.technical + "/距离外=" + d.outOfRange
                    + "/角度外=" + d.angle + "/遮挡=" + d.occluded + "/预算=" + d.budget
                    + "} 位置=(" + String.format(java.util.Locale.ROOT, "%.1f", sp.getX()) + ", "
                    + String.format(java.util.Locale.ROOT, "%.1f", sp.getY()) + ", "
                    + String.format(java.util.Locale.ROOT, "%.1f", sp.getZ()) + ") 手持=" + held);
        } catch (Throwable t) {
            SilentWatch.count("SwordSweep.reportMiss", t);
        }
    }

    /** 对单个目标走既有处决链（从旧 sweepNow 原样抽出，供单目标与扇形多目标共用）。 */
    private static boolean strike(ServerPlayer sp, Entity target) {
        // 【自伤保护】只排除攻击者本人：对象相同或同 UUID 的 Player 绝不进入挥剑处决链。
        if (target == null || isSelfPlayer(target, sp) || isTechnicalNonTarget(target)) {
            return false;
        }
        // 扇形和视线已将零件映射到本体。先认领，再触发范围效果、血量观察和掉落。
        if (!SwordEntry.claim(sp, target, "sweep")) {
            return false;
        }
        // 命中零件时，本体可能远离准星；日志不应再查询本体距离或中断本次认领。
        LOG.info("[TerminalBane] 剑自带判定命中：{}", target.getClass().getName());
        // 【修1270 通用做法】命中后：可选广域按比例削血（学外部模组阶段机制，默认关）。
        //   自带开关 + try/catch，失败绝不影响主处决链；只削非我方、非真玩家的敌对活体。
        try {
            com.terminalbane.core.AdaptiveCombat.areaDecay(
                    (net.minecraft.server.level.ServerLevel) sp.level(), target, BaneConfig.superStyleAreaRadius, null, sp);
            com.terminalbane.core.AdaptiveCombat.areaExecute(
                    (net.minecraft.server.level.ServerLevel) sp.level(), target, BaneConfig.superStyleAreaExecuteRadius, sp);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.count("SwordSweep.superStyle", t);
        }
        // 【20261225】剑自带判定不再附带全返回（全返回只保留在独立控制器/G 键）。
        boolean healthMode = BaneConfig.leftClickMode == BaneConfig.LeftClickMode.HEALTH_CHANGE;
        // 【20261224 · 统一改血】命中即 strike 全量写血 + strikePin 起钉/读锁 + 死亡态。
        if (healthMode) {
            if (!HealthOnlyAttack.changeHealth(target, sp, "sweep")) {
                KillContext.nextTrigger("sweep"); // 【修1131】标注出手来源
                BaneCore.execute(target, sp); // 【修963】改血/起钉都没命中 ⇒ 回落全链
            }
            HitLedger.hit(HitLedger.Path.SWEEP, 1);
            return true;
        }
        KillContext.nextTrigger("sweep"); // 【修1131】标注出手来源
        return BaneCore.execute(target, sp);
    }

    /** 返回眼睛→方块撞点的距离平方；没撞到方块返回 -1（调用方交给 AttackGeometry.clearPath）。 */
    private static double blockHitD2(ServerLevel level, Vec3 eye, double dx, double dy, double dz, ServerPlayer sp) {
        try {
            Vec3 end = eye.add(dx, dy, dz);
            BlockHitResult bh = level.clip(new ClipContext(eye, end,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
            if (bh != null && bh.getType() == HitResult.Type.BLOCK) {
                return bh.getLocation().distanceToSqr(eye);
            }
        } catch (Throwable t) {
            SilentWatch.count("SwordSweep.blockHitD2", t);
        }
        return -1.0D;
    }

    /** 上次命中的时刻（供诊断显示）。 */
    private static volatile long LAST_HIT_LOG;

    /** 上次"自带判定"出手的时刻（供诊断显示）。 */
    public static long lastHitAt() {
        return LAST_HIT_LOG;
    }

    /** 【自伤保护】目标是否就是攻击者本人（对象或 UUID）；仅排除自己，其他玩家仍按原口径。 */
    private static boolean isSelfPlayer(Entity e, ServerPlayer sp) {
        if (e == null || sp == null) {
            return false;
        }
        if (e == sp) {
            return true;
        }
        return e instanceof Player p && sp.getUUID() != null && sp.getUUID().equals(p.getUUID());
    }

    /**
     * 【修1285】技术性非战斗目标：掉落物/经验球/自家实体。
     * <p>剑的扇形自带判定会扫到所有实体；以前这里把掉落物和自家实体也当目标，
     * 一挥手就把刚挖出来的掉落物和自家实体一起处决（随后被永久封杀/同类收尾）。
     * <p>这里只排除非战斗的技术实体；其他玩家/盟友/生物仍按「只排除攻击者本人」口径，
     * 不改变显式左键或右键范围清除的行为。
     */
    private static boolean isTechnicalNonTarget(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return true;
            }
            return ClassOrigin.isSelfClass(e.getClass());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Forge 的零件表独立于普通实体表；先取零件，避免大世界截断时它们总排在末尾。 */
    private static List<Entity> snapshotAll(ServerPlayer sp) {
        List<Entity> all = new ArrayList<>();
        if (!(sp.level() instanceof ServerLevel level)) return all;
        try {
            all.addAll(level.getPartEntities());
        } catch (Throwable t) {
            SilentWatch.count("SwordSweep.parts", t);
        }
        try {
            for (Entity e : level.getEntities().getAll()) all.add(e);
        } catch (Throwable t) {
            SilentWatch.count("SwordSweep.snapshot", t);
        }
        return all;
    }

    /** 位置和碰撞箱看命中的部位，身份和准入看本体。不能让旧维度残留零件引向另一个世界。 */
    private static Entity owner(Entity part, ServerPlayer sp, SweepDiag diag) {
        if (part == null || part.level() != sp.level() || (part.isRemoved() && !BaneCore.stillInLevel(part))) {
            diag.removed++;
            return null;
        }
        Entity body = part instanceof PartEntity<?> p ? p.getParent() : part;
        if (body == null || (body != part && (body.level() != sp.level()
                || (body.isRemoved() && !BaneCore.stillInLevel(body))))) {
            diag.removed++;
            return null;
        }
        if (isSelfPlayer(body, sp)) return null;
        if (isTechnicalNonTarget(body)) {
            diag.technical++;
            return null;
        }
        return body;
    }

    static boolean passesAlivePass(boolean alive, boolean removed, boolean present, boolean fallback) {
        return fallback ? (!removed && present) : alive;
    }

    /** 同一遍扫描内：正常活体优先，同档准星直指优先，最后比实际交点（或锥内中心）距离。 */
    private static Entity pick(ServerPlayer sp, List<Entity> all, SweepDiag diag) {
        if (!(sp.level() instanceof ServerLevel level) || all.isEmpty()) return null;
        Vec3 eye = sp.getEyePosition();
        Vec3 look = sp.getLookAngle().normalize();
        double range = Math.max(2.0D, BaneConfig.sweepRange);
        if (!Double.isFinite(range) || !(look.lengthSqr() > 0.0D)) return null;
        // AABB.clip 不包含线段终点。只延长求交线段，实际距离仍按原半径复核。
        Vec3 end = eye.add(look.scale(range + 1.0E-6D));
        Entity best = null;
        int bestRank = Integer.MAX_VALUE;
        double bestD2 = Double.POSITIVE_INFINITY;
        long deadline = TimeBudget.deadline(8);
        int scanned = 0;
        for (Entity part : all) {
            if ((++scanned & 31) == 0 && TimeBudget.expired(deadline)) {
                diag.budget++;
                GuardEvents.reportThrottled("swordPickBudget", "[剑自带判定] 视线扫描 8ms 预算用尽：" + scanned + "/" + all.size());
                break;
            }
            try {
                Entity body = owner(part, sp, diag);
                if (body == null) continue;
                if (!(body instanceof LivingEntity living)) {
                    diag.nonLiving++;
                    continue;
                }
                AABB box = part.getBoundingBox();
                Vec3 hit = null;
                if (box != null && Double.isFinite(box.getSize()) && box.distanceToSqr(eye) <= range * range) {
                    hit = box.contains(eye) ? eye : box.clip(eye, end).orElse(null);
                }
                boolean direct = hit != null;
                double dx = (direct ? hit.x : part.getX()) - eye.x;
                double dy = (direct ? hit.y : part.getY() + part.getBbHeight() * 0.5D) - eye.y;
                double dz = (direct ? hit.z : part.getZ()) - eye.z;
                double d2 = AttackGeometry.distanceSq(dx, dy, dz);
                if (!AttackGeometry.withinRange(d2, range) || (!direct && d2 < 1.0E-6D)) {
                    diag.outOfRange++;
                    continue;
                }
                if (!direct && !inCone(dx, dy, dz, eye, look, box)) {
                    diag.angle++;
                    continue;
                }
                boolean alive = living.isAlive();
                int rank = (alive ? 0 : 2) + (direct ? 0 : 1);
                if (rank > bestRank || (rank == bestRank && d2 >= bestD2)) continue;
                if (!alive && !passesAlivePass(false, living.isRemoved(), BaneCore.stillInLevel(living), true)) {
                    diag.removed++;
                    continue;
                }
                // 只有可能胜出的候选才发方块射线。遮挡、距离和排序使用同一个交点。
                if (d2 > 0 && !AttackGeometry.clearPath(blockHitD2(level, eye, dx, dy, dz, sp), d2)) {
                    diag.occluded++;
                    continue;
                }
                best = body;
                bestRank = rank;
                bestD2 = d2;
            } catch (Throwable t) {
                SilentWatch.count("SwordSweep.pickCandidate", t);
            }
        }
        return best;
    }

    /** 没直指时保留 ±60° 容错，零尺寸箱仍可按实体中心命中。 */
    private static boolean inCone(double dx, double dy, double dz, Vec3 eye, Vec3 look, AABB box) {
        double dot = AttackGeometry.facingDot(dx, dy, dz, look.x, look.y, look.z);
        if (dot >= AttackGeometry.DEFAULT_MIN_DOT) return true;
        if (box != null) {
            double nx = Math.max(box.minX, Math.min(eye.x, box.maxX)) - eye.x;
            double ny = Math.max(box.minY, Math.min(eye.y, box.maxY)) - eye.y;
            double nz = Math.max(box.minZ, Math.min(eye.z, box.maxZ)) - eye.z;
            if (AttackGeometry.facingDot(nx, ny, nz, look.x, look.y, look.z) >= AttackGeometry.DEFAULT_MIN_DOT) {
                return true;
            }
        }
        return AttackGeometry.facing(dot, AttackGeometry.DEFAULT_MIN_DOT);
    }

    private static final class SectorHit {
        final Entity body;
        final boolean fallback;
        double distanceSq;

        SectorHit(Entity body, boolean fallback, double distanceSq) {
            this.body = body;
            this.fallback = fallback;
            this.distanceSq = distanceSq;
        }
    }

    /** 水平扇形仍不查方块遮挡。以最近合格部位的距离排序，不用远处本体坐标二次淘汰。 */
    private static void addSector(ServerPlayer sp, List<Entity> all, SweepDiag diag,
                                  Entity single, List<Entity> targets) {
        double range = Math.max(2.0D, BaneConfig.swordSectorRange);
        double halfRad = Math.toRadians(Math.max(1.0D, Math.min(180.0D, BaneConfig.swordSectorAngle)));
        double yaw = Math.toRadians(sp.getYRot());
        if (!Double.isFinite(range) || !Double.isFinite(halfRad) || !Double.isFinite(yaw)) return;
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double x = sp.getX(), y = sp.getY(), z = sp.getZ();
        int cap = Math.max(1, Math.min(1024, BaneConfig.swordSectorMax));
        IdentityHashMap<Entity, SectorHit> byBody = new IdentityHashMap<>();
        List<SectorHit> hits = new ArrayList<>();
        boolean hasLiving = false;
        long deadline = TimeBudget.deadline(8);
        int scanned = 0;
        for (Entity part : all) {
            if ((++scanned & 31) == 0 && TimeBudget.expired(deadline)) {
                diag.budget++;
                GuardEvents.reportThrottled("swordSectorBudget", "[剑自带判定] 扇形扫描 8ms 预算用尽：" + scanned + "/" + all.size());
                break;
            }
            try {
                Entity body = owner(part, sp, diag);
                if (body == null) continue;
                double dx = part.getX() - x, dy = part.getY() - y, dz = part.getZ() - z;
                double d2 = AttackGeometry.distanceSq(dx, dy, dz);
                if (!Double.isFinite(d2) || d2 > range * range) {
                    diag.outOfRange++;
                    continue;
                }
                double horiz = Math.sqrt(dx * dx + dz * dz);
                if (horiz > 1.0E-6D) {
                    double dot = (dx * fx + dz * fz) / horiz;
                    double width = Math.max(part.getBbWidth() * 0.5D, 0.25D);
                    double angle = Math.min(Math.PI, halfRad + Math.atan2(width, Math.max(horiz, 0.25D)));
                    if (!Double.isFinite(width) || dot + 1.0E-12D < Math.cos(angle)) {
                        diag.angle++;
                        continue;
                    }
                }
                SectorHit previous = byBody.get(body);
                if (previous != null) {
                    previous.distanceSq = Math.min(previous.distanceSq, d2);
                    continue;
                }
                boolean fallback = body instanceof LivingEntity living && !living.isAlive();
                if (fallback && !passesAlivePass(false, body.isRemoved(), BaneCore.stillInLevel(body), true)) {
                    diag.removed++;
                    continue;
                }
                if (!fallback && body instanceof LivingEntity) hasLiving = true;
                SectorHit hit = new SectorHit(body, fallback, d2);
                byBody.put(body, hit);
                hits.add(hit);
            } catch (Throwable t) {
                SilentWatch.count("SwordSweep.sectorCandidate", t);
            }
        }
        hits.sort(Comparator.comparingDouble(hit -> hit.distanceSq));
        int used = 0;
        for (SectorHit hit : hits) {
            // 有正常活体时仅补入 16 格内仍在世界的回退目标。旧逻辑用本体距离，容易漏掉近处的头/翼。
            if (hit.fallback && hasLiving && hit.distanceSq > 16.0D * 16.0D) continue;
            if (SwordEntry.alreadyClaimed(sp, hit.body)) {
                diag.claimed = true;
                continue;
            }
            // 仍是「扇形前 N 个 + 独立视线补选」的并集，入围的准星目标只占一个位置。
            if (hit.body != single) targets.add(hit.body);
            if (++used == cap) break;
        }
    }
}