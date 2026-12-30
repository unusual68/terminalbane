package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】改血·死亡态续命闸：目标被改血打入死亡态后，短时间内在同位置阻止“同类型新副本”重新进场。
 *
 * <p>为什么需要：只按 UUID 封杀（{@link HardBan}）追不上“死亡时 new 一个新实体、用新 UUID 放回世界”的复活型目标
 * （实机：某内容模组 的 onRemovedFromWorld 每次被移除都会 copy 出一个新 某内容模组 再 addFreshEntity；第一刀后 1 秒内
 * 服务端就出现新 id）。等深层清理（约 8 秒后）再写永久/空间封杀已经晚了好几轮。
 *
 * <p>因此剑·改血在进入死亡态的瞬间就登记一个**短时 等价类+位置窗口**：
 * <ul>
 *   <li>类型必须完全相同（不按父类/包名，不误伤别的生物）；</li>
 *   <li>距离死亡点 ≤ {@value #RADIUS} 格（复制出来的复活体通常在原坐标）；</li>
 *   <li>TTL {@value #TTL_MS} ms，且最多 {@value #MAX} 条，过期自动清；不落盘、重启失效。</li>
 *   <li>【20261226 · task-4】复活分级窗：拦截到**不同实体对象**的新副本时，同位置压制窗按复活次数
 *       升级——首轮 20s 不变；首次拦下新副本 → 60s；第二次及以上 → 600s。宽域 64 格/1.5s 与同真值
 *       血统窗口保持原语义，不因升级而拉长。同一对象重复过闸（WeakReference 记录）不重复计数。</li>
 * </ul>
 * 命中后由 {@link Suppressor#rejectReason(Entity)} 在所有实体登记入口拒绝（含 addEntityWithoutEvent）。
 */
public final class KillQuarantine {

    private static final int MAX = 32;
    private static final long TTL_MS = 20_000L;
    private static final double RADIUS = 6.0D;
    /** 【20261226 · 血统/世代窗口】处决后 1.5 秒内，同类型新副本即使换到别的位置（≤64 格）也拒收。
     *  抓的是“死亡瞬间 new 一个副本”的复制型复活；短窗+同类型，避免长时间封死正常刷怪/重新召唤。 */
    private static final long LINEAGE_TTL_MS = 1_500L;
    private static final double LINEAGE_RADIUS = 64.0D;
    /** 【20261226 · task-4】复活分级窗：首次拦下新副本 → 60s；第二次及以上 → 600s。 */
    private static final long REVIVE_TTL_1_MS = 60_000L;
    private static final long REVIVE_TTL_2_MS = 600_000L;
    /** 每个死亡点最多记住多少个「已计数的新副本对象」（WeakReference，不阻止 GC）。 */
    private static final int COUNTED_MAX = 8;
    /** 每个死亡点登记/刷新时豁免的半径内同族实体 UUID 上限。 */
    private static final int IGNORED_MAX = 64;

    private static final class Spot {
        /** 【20261227 · C-D】死亡目标 UUID：查统一处决点记录（KillSiteSeal）的邻接豁免/合并用。 */
        final UUID targetUuid;
        final String cls;
        final String dim;
        final double x;
        final double y;
        final double z;
        long until;
        long lineageUntil;
        /** 【20261226】分级压制窗终点（0=尚未升级）；与 until 取 max 作为有效窗口。 */
        long suppressUntil;
        /** 【20261226】已拦下的**不同实体对象**的新副本数（同一对象重复过闸不计数）。 */
        int revivals;
        /** 【20261226】已计数的实体对象弱引用环，防同一对象重复计数（不阻止 GC）。 */
        final List<WeakReference<Entity>> counted = new ArrayList<WeakReference<Entity>>(2);
        String truthId;
        final String why;
        /** 死亡目标的实体类型；与精确类名任一匹配即可（同一 EntityType 不同实现类也能命中）。 */
        EntityType<?> entityType;
        /** 登记/刷新时已在半径内的同族非玩家实体 UUID：这些旁观者不触发本死亡点拒收。 */
        final Set<UUID> ignoredUuids;

        Spot(UUID targetUuid, String cls, String dim, double x, double y, double z, long until, long lineageUntil,
             String truthId, String why, EntityType<?> entityType, Set<UUID> ignoredUuids) {
            this.targetUuid = targetUuid;
            this.cls = cls;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.until = until;
            this.lineageUntil = lineageUntil;
            this.truthId = truthId;
            this.why = why;
            this.entityType = entityType;
            this.ignoredUuids = ignoredUuids == null ? new HashSet<UUID>() : ignoredUuids;
        }
    }

    private static final Deque<Spot> SPOTS = new ArrayDeque<Spot>();
    private static final AtomicLong ADDED = new AtomicLong();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong LINEAGE_HITS = new AtomicLong();
    private static final AtomicLong LINEAGE_ID_HITS = new AtomicLong();
    /** 【20261226】分级窗升级次数：升 60s / 升 600s（诊断与 line() 用）。 */
    private static final AtomicLong REVIVE_UPGRADE_1 = new AtomicLong();
    private static final AtomicLong REVIVE_UPGRADE_2 = new AtomicLong();

    /**
     * 【20261225】同帧重复生成闸：同一第三方类在同一位置、~250ms 内被插入第二个**不同对象**时拒收。
     * <p>实机：某实体V2 的召唤物品同时走 addNewEntity + EntityType.spawn，一次点击生成 2 个实例
     * （2798/2801、8211/8213），两者相互“补位”，是假死/半幽灵/重复处决的来源之一。
     * <p>只按“对象身份+类+维度+极近距离+250ms”判：同一对象重复过闸会刷新时间而不误拒；
     * 原版/自家/玩家/掉落物不介入；记录用 WeakReference，不阻止 GC。
     */
    private static final int JOIN_MAX = 16;
    private static final long JOIN_TTL_MS = 250L;
    private static final double JOIN_RADIUS = 0.75D;
    private static final AtomicLong JOIN_DUP = new AtomicLong();

    private static final class JoinSpot {
        final java.lang.ref.WeakReference<Entity> ref;
        final String cls;
        final String dim;
        final double x;
        final double y;
        final double z;
        long until;

        JoinSpot(Entity e, String cls, String dim, long until) {
            this.ref = new java.lang.ref.WeakReference<Entity>(e);
            this.cls = cls;
            this.dim = dim;
            this.x = e.getX();
            this.y = e.getY();
            this.z = e.getZ();
            this.until = until;
        }
    }

    private static final Deque<JoinSpot> JOINS = new ArrayDeque<JoinSpot>();

    private KillQuarantine() {
    }

    /**
     * @return true = 这是同一位置短时间内的第二个不同对象，应拒收
     */
    public static boolean joinDuplicate(Entity e) {
        try {
            if (e == null || e.level() == null || e.level().isClientSide()) {
                return false;
            }
            String cls = e.getClass().getName();
            if (cls.startsWith("net.minecraft.") || cls.startsWith("com.terminalbane.")
                    || ClassOrigin.isSelfClass(e.getClass())) {
                return false;
            }
            if (e instanceof net.minecraft.world.entity.player.Player
                    || e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            String dim = String.valueOf(e.level().dimension().location());
            double x = e.getX();
            double y = e.getY();
            double z = e.getZ();
            synchronized (JOINS) {
                Iterator<JoinSpot> it = JOINS.iterator();
                while (it.hasNext()) {
                    JoinSpot s = it.next();
                    if (s.until < now) {
                        it.remove();
                        continue;
                    }
                    Entity other = s.ref.get();
                    if (other == e) {
                        s.until = now + JOIN_TTL_MS;   // 同一对象重复走闸：不是重复生成
                        return false;
                    }
                    // 【20261225】旧对象已经移除/死亡 ⇒ 不算“同时存活的第二实例”。
                    //   实机：某内容模组 的 onRemovedFromWorld 会立刻 new 一个替代副本（同位置、同族 UUID），
                    //   旧对象已 DISCARDED，旧闸仍把它当重复 ⇒ 拒掉合法替代体 ⇒ 放出的生物立刻消失。
                    if (other != null && (other.isRemoved()
                            || (other instanceof net.minecraft.world.entity.LivingEntity le && le.isDeadOrDying()))) {
                        it.remove();
                        continue;
                    }
                    if (other != null && s.cls.equals(cls) && s.dim.equals(dim)
                            && Math.abs(s.x - x) <= JOIN_RADIUS
                            && Math.abs(s.y - y) <= JOIN_RADIUS
                            && Math.abs(s.z - z) <= JOIN_RADIUS) {
                        JOIN_DUP.incrementAndGet();
                        return true;
                    }
                }
                while (JOINS.size() >= JOIN_MAX) {
                    JOINS.pollLast();
                }
                JOINS.addFirst(new JoinSpot(e, cls, dim, now + JOIN_TTL_MS));
            }
        } catch (Throwable t) {
            SilentWatch.note("KillQuarantine.joinDuplicate", t);
        }
        return false;
    }

    /** 重复生成闸拒收次数（诊断/测试用）。 */
    public static long joinDuplicates() {
        return JOIN_DUP.get();
    }

    /** 记录一个死亡点（短时）。只对第三方实体登记，原版生物/自家实体/真玩家直接跳过。 */
    public static void add(Entity e, String why) {
        try {
            if (e == null || e.level() == null || e.level().isClientSide()) {
                return;
            }
            String cls = e.getClass().getName();
            if (cls.startsWith("net.minecraft.") || cls.startsWith("com.terminalbane.")
                    || ClassOrigin.isSelfClass(e.getClass())) {
                return;
            }
            if (e instanceof net.minecraft.world.entity.player.Player) {
                return;
            }
            long now = TrustedClock.monoMillis();
            String dim = String.valueOf(e.level().dimension().location());
            String truthId = null;
            // 【20261227】通用附着状态身份：若目标有附着生命对象且暴露 UUID 语义，用它做同血统副本拒收。
            try {
                java.util.UUID tid = TruthResolver.ownerIdOf(e);
                if (tid != null) {
                    truthId = tid.toString();
                }
            } catch (Throwable ignored) {
                /* 允许：无附着身份时只按类型/空间 */
            }
            EntityType<?> entityType = null;
            try {
                entityType = e.getType();
            } catch (Throwable ignored) {
                /* 允许：取不到类型时只按类名匹配 */
                SilentWatch.note("KillQuarantine.add.type", ignored);
            }
            UUID targetUuid = null;
            try {
                targetUuid = e.getUUID();
            } catch (Throwable t) {
                SilentWatch.note("KillQuarantine.add.uuid", t);
            }
            // 【20261227 · C-D】统一处决点记录：先登记/合并（邻接豁免/EntityType/精确类/下一 tick 扫尾），
            //   再把同一份 ignored 并入本死亡点；KillSiteSeal.arm 不回调本类/Suppressor，异常自吞。
            KillSiteSeal.arm(e);
            // 登记/刷新 Spot 时收集半径 6 内既有同族非玩家实体（碎石/施法招来的旁观者不当作新副本）
            Set<UUID> ignored = collectIgnored(e, entityType, e.getClass());
            Spot spot = new Spot(targetUuid, cls, dim, e.getX(), e.getY(), e.getZ(), now + TTL_MS,
                    now + LINEAGE_TTL_MS, truthId, why == null ? "-" : why, entityType, ignored);
            synchronized (SPOTS) {
                pruneLocked(now);
                // 同一类型/同 EntityType、同维度、6 格内合并（刷新 TTL），避免连点堆满
                for (Spot s : SPOTS) {
                    boolean sameKind = s.cls.equals(cls)
                            || (s.entityType != null && entityType != null && s.entityType == entityType);
                    if (sameKind && s.dim.equals(dim)
                            && s.x - e.getX() <= RADIUS && e.getX() - s.x <= RADIUS
                            && s.y - e.getY() <= RADIUS && e.getY() - s.y <= RADIUS
                            && s.z - e.getZ() <= RADIUS && e.getZ() - s.z <= RADIUS) {
                        s.until = now + TTL_MS;
                        s.lineageUntil = now + LINEAGE_TTL_MS;
                        // 【20261226】同位置再次处决：只刷新首轮 TTL/宽域窗，**不重置**已升级的
                        //   revivals/suppressUntil（否则连点两次处决就能把分级压制打回 20s）。
                        //   有效窗始终取 max(until, suppressUntil)：刷新后的首轮 20s 自然生效，不缩短已升级窗。
                        if (entityType != null) {
                            s.entityType = entityType;
                        }
                        mergeIgnoredLocked(s, ignored);
                        return;
                    }
                }
                while (SPOTS.size() >= MAX) {
                    SPOTS.pollLast();
                }
                SPOTS.addFirst(spot);
            }
            ADDED.incrementAndGet();
            GuardEvents.reportThrottled("killQuarantine:" + cls,
                    "[改血·续命闸] 已登记死亡点：" + cls + " @ " + (int) e.getX() + "," + (int) e.getY()
                            + "," + (int) e.getZ() + "｜" + TTL_MS + "ms 内拒绝同类型新副本（先 " + LINEAGE_TTL_MS + "ms 宽域 " + (int) LINEAGE_RADIUS + " 格"
                            + (truthId == null ? "" : "+同真值血统") + "；首拦新副本升级 60s / 二拦及以上 600s）｜原因=" + spot.why);
        } catch (Throwable t) {
            SilentWatch.note("KillQuarantine.add", t);
        }
    }

    /**
     * add 登记/刷新 Spot 前，收集目标周围半径 {@link #RADIUS} 内**当时已存在**的同族非玩家实体 UUID。
     * 仅服务端执行，排除目标自身，上限 {@link #IGNORED_MAX}；匹配口径 = 同 EntityType 或同精确类。
     * 这些旁观者不参与本死亡点的拒收（避免处决一只误伤附近同类）。
     */
    private static Set<UUID> collectIgnored(Entity target, EntityType<?> entityType, Class<?> cls) {
        Set<UUID> out = new HashSet<UUID>();
        try {
            if (target == null || entityType == null || cls == null) {
                mergeKillSiteIgnored(target, out);
                return out;
            }
            net.minecraft.world.level.Level level = target.level();
            if (level == null || level.isClientSide()) {
                return out;
            }
            double x = target.getX();
            double y = target.getY();
            double z = target.getZ();
            net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(
                    x - RADIUS, y - RADIUS, z - RADIUS,
                    x + RADIUS, y + RADIUS, z + RADIUS);
            UUID targetId = target.getUUID();
            for (Entity other : level.getEntities(target, area,
                    o -> o != null && !(o instanceof net.minecraft.world.entity.player.Player)
                            && (o.getType() == entityType || o.getClass() == cls))) {
                if (out.size() >= IGNORED_MAX) {
                    break;
                }
                if (other == null || other == target) {
                    continue;
                }
                UUID otherId = other.getUUID();
                if (otherId != null && !otherId.equals(targetId)) {
                    out.add(otherId);
                }
            }
            // 【20261227 · C-D】合并统一处决点记录的邻接豁免（同一份记录多处消费）
            mergeKillSiteIgnored(target, out);
        } catch (Throwable t) {
            SilentWatch.note("KillQuarantine.ignored", t);
            mergeKillSiteIgnored(target, out);
        }
        return out;
    }

    /** 【20261227 · C-D】把统一处决点记录的邻接豁免并入 out（上限 {@link #IGNORED_MAX}；异常只留痕）。 */
    private static void mergeKillSiteIgnored(Entity target, Set<UUID> out) {
        try {
            if (target == null || out == null) {
                return;
            }
            for (UUID id : KillSiteSeal.ignoredFor(target)) {
                if (out.size() >= IGNORED_MAX) {
                    break;
                }
                if (id != null) {
                    out.add(id);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillQuarantine.killSiteIgnored", t);
        }
    }

    /** 合并邻接豁免 UUID（调用方必须持有 SPOTS 锁）；保留原有血缘/升级窗，上限 {@link #IGNORED_MAX}。 */
    private static void mergeIgnoredLocked(Spot s, Set<UUID> extra) {
        try {
            if (s == null || extra == null || extra.isEmpty()) {
                return;
            }
            for (UUID id : extra) {
                if (s.ignoredUuids.size() >= IGNORED_MAX) {
                    break;
                }
                if (id != null) {
                    s.ignoredUuids.add(id);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillQuarantine.mergeIgnored", t);
        }
    }

    /**
     * 【20261226 · task-4】记一次“新副本被拦”的复活计数并升级窗口（调用方必须持有 SPOTS 锁）。
     * <ul>
     *   <li>同一实体对象重复过闸：只在 WeakReference 环里找到自己 → 不计数、不升级（HITS 仍计）；</li>
     *   <li>首次不同对象：revivals=1 → suppressUntil = now+60s；</li>
     *   <li>第二次及以上不同对象：revivals>=2 → suppressUntil = now+600s（只增不减，封顶 600s）。</li>
     * </ul>
     */
    private static void markRevivalLocked(Spot s, Entity e, long now) {
        try {
            for (Iterator<WeakReference<Entity>> it = s.counted.iterator(); it.hasNext();) {
                Entity c = it.next().get();
                if (c == null) {
                    it.remove();
                } else if (c == e) {
                    return; // 同一实体对象重复进入：防重复计数/重复升级
                }
            }
            while (s.counted.size() >= COUNTED_MAX) {
                s.counted.remove(0);
            }
            s.counted.add(new WeakReference<Entity>(e));
            s.revivals++;
            long add;
            if (s.revivals <= 1) {
                add = REVIVE_TTL_1_MS;
                REVIVE_UPGRADE_1.incrementAndGet();
            } else {
                add = REVIVE_TTL_2_MS;
                REVIVE_UPGRADE_2.incrementAndGet();
            }
            s.suppressUntil = Math.max(s.suppressUntil, now + add);
            GuardEvents.reportThrottled("killQuarantineRevive:" + s.cls + ":" + s.revivals,
                    "[改血·续命闸] " + s.cls + " 第 " + s.revivals + " 次新副本被拒 → 同位置压制窗升级到 "
                            + (add / 1000L) + "s（revivals=" + s.revivals + "，不改变 64 格/1.5s 宽域窗）");
        } catch (Throwable t) {
            SilentWatch.note("KillQuarantine.markRevival", t);
        }
    }

    /** 这个新实体是否落在某个刚死亡目标的“同类型+同位置”窗口里。 */
    public static boolean hit(Entity e) {
        try {
            if (e == null || e.level() == null || SPOTS.isEmpty()) {
                return false;
            }
            // 【20261225 修】续命闸只在**服务端**拒绝生成。单人内置服同 JVM 下，客户端也在实体登记时走
            //   Suppressor.rejectReason；旧实现没判 side ⇒ 客户端收到/重建的同位置新副本被拒，随后
            //   “客户端当场摘除”把正在死亡动画的目标删掉，并触发每 2 秒一次的 改血续命闸 洪泛。
            //   客户端是否移除由服务端移除包/幽灵名单决定，这里不拦。
            if (e.level().isClientSide()) {
                return false;
            }
            String cls = e.getClass().getName();
            // 【20261226 · task-4】仅非原版/非玩家/非自家（与 add 同口径；已有死亡点也永不指向这些类型，双保险）。
            if (cls.startsWith("net.minecraft.") || cls.startsWith("com.terminalbane.")
                    || ClassOrigin.isSelfClass(e.getClass())
                    || e instanceof net.minecraft.world.entity.player.Player) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            String dim = String.valueOf(e.level().dimension().location());
            EntityType<?> hitType = null;
            try {
                hitType = e.getType();
            } catch (Throwable ignored) {
                /* 允许：取不到类型时只按类名匹配 */
                SilentWatch.note("KillQuarantine.hit.type", ignored);
            }
            UUID hitId = null;
            boolean hitIdTried = false;
            boolean killSiteActive = KillSiteSeal.active();   // 【20261227 · C-D】统一处决点邻接豁免
            synchronized (SPOTS) {
                pruneLocked(now);
                String newOwner = null;
                boolean ownerChecked = false;
                for (Spot s : SPOTS) {
                    // 【20261226】有效窗 = max(首轮 20s, 分级压制窗)。宽域窗仍只看 lineageUntil，保持原语义。
                    long activeUntil = Math.max(s.until, s.suppressUntil);
                    if (activeUntil <= now || !s.dim.equals(dim)) {
                        continue;
                    }
                    // 同精确类名或同 EntityType 任一命中即可（同一 EntityType 换实现类也追得到）
                    boolean sameKind = s.cls.equals(cls)
                            || (s.entityType != null && hitType != null && hitType == s.entityType);
                    if (!sameKind) {
                        continue;
                    }
                    // 登记/刷新时已在场的同族旁观者：不触发本死亡点拒收（邻接豁免）
                    //   【20261227 · C-D】同时认统一处决点记录（KillSiteSeal）的 ignored，避免各记各的
                    if ((s.ignoredUuids != null && !s.ignoredUuids.isEmpty()) || killSiteActive) {
                        if (!hitIdTried) {
                            hitIdTried = true;
                            try {
                                hitId = e.getUUID();
                            } catch (Throwable ignored) {
                                /* 允许：取不到 UUID 时不做豁免 */
                                SilentWatch.note("KillQuarantine.hit.uuid", ignored);
                            }
                        }
                        if (hitId != null && s.ignoredUuids != null && s.ignoredUuids.contains(hitId)) {
                            continue;
                        }
                        if (hitId != null && KillSiteSeal.isIgnored(s.targetUuid, hitId)) {
                            continue;
                        }
                    }
                    // 【20261227】通用附着状态身份：新副本重新挂到同一 UUID 上 ⇒ 不论位置/时间窗直接拒收。
                    if (s.truthId != null) {
                        if (!ownerChecked) {
                            ownerChecked = true;
                            try {
                                java.util.UUID nid = TruthResolver.ownerIdOf(e);
                                newOwner = nid == null ? null : nid.toString();
                            } catch (Throwable ignored) {
                                /* 允许 */
                            }
                        }
                        if (newOwner != null && s.truthId.equals(newOwner)) {
                            HITS.incrementAndGet();
                            LINEAGE_ID_HITS.incrementAndGet();
                            markRevivalLocked(s, e, now);
                            return true;
                        }
                    }
                    double dx = s.x - e.getX();
                    double dy = s.y - e.getY();
                    double dz = s.z - e.getZ();
                    double d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 <= RADIUS * RADIUS) {
                        HITS.incrementAndGet();
                        markRevivalLocked(s, e, now);
                        return true;
                    }
                    // 【20261226】宽域世代窗口：死亡瞬间复制出的新副本可能换位置（某实体 双实例已见），
                    //   1.5 秒内同类型、同维度、64 格内都按同一血统拒收；超过 1.5 秒回落到 6 格/20 秒旧规则。
                    if (now < s.lineageUntil && d2 <= LINEAGE_RADIUS * LINEAGE_RADIUS) {
                        HITS.incrementAndGet();
                        LINEAGE_HITS.incrementAndGet();
                        markRevivalLocked(s, e, now);
                        return true;
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillQuarantine.hit", t);
        }
        return false;
    }

    private static void pruneLocked(long now) {
        Iterator<Spot> it = SPOTS.iterator();
        while (it.hasNext()) {
            Spot s = it.next();
            // 【20261226】分级窗参与过期判定：suppressUntil 未到前不清理该死亡点。
            if (Math.max(s.until, s.suppressUntil) <= now) {
                it.remove();
            }
        }
    }

    public static String line() {
        int live;
        synchronized (SPOTS) {
            live = SPOTS.size();
        }
        return "续命闸=登记" + ADDED.get() + "/拒" + HITS.get() + "/宽域" + LINEAGE_HITS.get() + "/同真值" + LINEAGE_ID_HITS.get()
                + "/升60s" + REVIVE_UPGRADE_1.get() + "/升600s" + REVIVE_UPGRADE_2.get() + "/在册" + live;
    }

    public static void reset() {
        synchronized (SPOTS) {
            SPOTS.clear();
        }
        ADDED.set(0L);
        HITS.set(0L);
        LINEAGE_HITS.set(0L);
        LINEAGE_ID_HITS.set(0L);
        REVIVE_UPGRADE_1.set(0L);
        REVIVE_UPGRADE_2.set(0L);
    }
}
