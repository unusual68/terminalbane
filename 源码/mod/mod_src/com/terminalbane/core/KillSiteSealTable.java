package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 【20261227 · 缺口补齐 C-D】处决点封禁纯表（无 MC 依赖，可离线自测）。
 *
 * <p>一处处决点只保留一份记录：维度、首次位置、精确类名/EntityType 注册名（字符串键）、
 * 是否允许封禁原版类型（ok，取“复活型”语义）、TTL、半径、登记时已在场的同族 UUID（ignored）、
 * 下一 tick 扫尾时刻（sweepAtTick/lastSweepTick）。{@link Suppressor} / {@link KillQuarantine} /
 * {@link RespawnCrusher} / {@link AddGuard} 全部消费这一份记录，避免各记各的。
 *
 * <p>合并规则：
 * <ul>
 *   <li>同 target UUID：无论距离都并入同一条记录（保留首次位置/维度，TTL 取 max，ignored 并集上限
 *       {@value #MAX_IGNORED}，类/类型并集，ok 取或，半径取 max）；</li>
 *   <li>不同 target UUID 但同维度、两者位置相距 ≤ {@value #MERGE_DISTANCE} 格：同样合并
 *       （典型：范围处决同点连杀；每个目标 UUID 都保留在记录的 targetUuids 里）；</li>
 *   <li>已并入的目标 UUID 会从 ignored 里剔除（被处决目标自身绝不豁免）；</li>
 *   <li>记录上限 {@value #MAX_RECORDS}，满时淘汰最旧一条；被拒绝/合并的结果有审计计数。</li>
 * </ul>
 *
 * <p>匹配口径：同 typeKey 或同精确类名 + 非 ignored + 同维度 + 半径内 + 未过期（now &lt; until）；
 * {@code ok=false} 且候选是原版/框架类名时跳过（原版普通生物不因普通处决点被封）。
 * 本类只做数据判定，不读配置、不碰世界；服务端/客户端边界与实体过滤由 {@link KillSiteSeal} 负责。
 */
public final class KillSiteSealTable {

    /** 记录上限（防长局无限增长）；满时淘汰最旧一条。 */
    public static final int MAX_RECORDS = 64;
    /** 每条记录 ignored UUID 上限。 */
    public static final int MAX_IGNORED = 64;
    /** 每条记录类名/EntityType 键各自并集上限。 */
    public static final int MAX_FAMILY = 8;
    /** 单条记录最多合并多少个不同目标 UUID（超过后新目标另起记录）。 */
    public static final int MAX_TARGETS_PER_RECORD = 16;
    /** 不同目标“同位置邻近合并”的最大距离（格）。 */
    public static final double MERGE_DISTANCE = 2.0D;
    /** sweepAtTick/lastSweepTick 的“无”哨兵。 */
    public static final long NO_SWEEP = -1L;

    private KillSiteSealTable() {
    }

    /** armRecord 请求（表内部只做快照，不持有调用方集合）。 */
    public static final class Arm {
        public UUID targetUuid;
        public String targetId;
        public String dim;
        public double x;
        public double y;
        public double z;
        public String cls;
        public String typeKey;
        public boolean ok;
        public double radius;
        public long until;
        public long now;
        public long sweepAtTick = NO_SWEEP;
        public final Set<UUID> ignored = new LinkedHashSet<UUID>();
    }

    /** armRecord 结果；拒绝（参数无效/已过期）返回 null。 */
    public static final class ArmResult {
        public final long seq;
        public final boolean created;
        public final boolean merged;
        public final int ignoredCount;

        ArmResult(long seq, boolean created, boolean merged, int ignoredCount) {
            this.seq = seq;
            this.created = created;
            this.merged = merged;
            this.ignoredCount = ignoredCount;
        }
    }

    /** 一条待扫记录的快照（由 {@link #dueSweeps(long)} 产出；与表内记录解耦）。 */
    public static final class Sweep {
        public final long seq;
        public final long sweepAtTick;
        public final long until;
        public final String dim;
        public final double x;
        public final double y;
        public final double z;
        public final double radius;
        public final boolean ok;
        public final List<String> classes;
        public final List<String> typeKeys;
        public final Set<UUID> ignored;
        public final Set<UUID> targetUuids;

        Sweep(Record r) {
            this.seq = r.seq;
            this.sweepAtTick = r.sweepAtTick;
            this.until = r.until;
            this.dim = r.dim;
            this.x = r.x;
            this.y = r.y;
            this.z = r.z;
            this.radius = r.radius;
            this.ok = r.ok;
            this.classes = Collections.unmodifiableList(new ArrayList<String>(r.classNames));
            this.typeKeys = Collections.unmodifiableList(new ArrayList<String>(r.typeKeys));
            this.ignored = Collections.unmodifiableSet(new LinkedHashSet<UUID>(r.ignored));
            this.targetUuids = Collections.unmodifiableSet(new LinkedHashSet<UUID>(r.targetUuids));
        }

        /** 与 {@link KillSiteSealTable#match} 同口径的单条记录判定（不记审计计数）。 */
        public boolean matches(String cls, String typeKey, String dim,
                               double x, double y, double z, UUID uuid, long now) {
            return matchFields(classes, typeKeys, ok, until, radius, this.dim,
                    this.x, this.y, this.z, ignored, cls, typeKey, dim, x, y, z, uuid, now);
        }

        public String primaryClass() {
            return classes.isEmpty() ? "-" : classes.get(0);
        }
    }

    private static final class Record {
        final long seq;
        final UUID targetUuid;
        final String targetId;
        final String dim;
        final double x;
        final double y;
        final double z;
        final Set<UUID> targetUuids = new LinkedHashSet<UUID>();
        final Set<String> classNames = new LinkedHashSet<String>();
        final Set<String> typeKeys = new LinkedHashSet<String>();
        final Set<UUID> ignored = new LinkedHashSet<UUID>();
        boolean ok;
        long until;
        double radius;
        long sweepAtTick = NO_SWEEP;
        long lastSweepTick = NO_SWEEP;

        Record(long seq, Arm arm) {
            this.seq = seq;
            this.targetUuid = arm.targetUuid;
            this.targetId = arm.targetId == null || arm.targetId.isEmpty()
                    ? arm.targetUuid.toString() : arm.targetId;
            this.dim = arm.dim;
            this.x = arm.x;
            this.y = arm.y;
            this.z = arm.z;
            this.ok = arm.ok;
            this.until = arm.until;
            this.radius = arm.radius;
            this.sweepAtTick = arm.sweepAtTick;
            targetUuids.add(arm.targetUuid);
            addFamily(arm.cls, arm.typeKey);
            addIgnored(arm);
        }

        boolean hasTarget(UUID id) {
            return id != null && targetUuids.contains(id);
        }

        void addFamily(String cls, String typeKey) {
            if (cls != null && !cls.isEmpty() && classNames.size() < MAX_FAMILY) {
                classNames.add(cls);
            }
            if (typeKey != null && !typeKey.isEmpty() && typeKeys.size() < MAX_FAMILY) {
                typeKeys.add(typeKey);
            }
        }

        void addIgnored(Arm arm) {
            // 已并入的目标 UUID 绝不放在 ignored 里（否则它的新副本会被自己豁免）
            ignored.removeAll(targetUuids);
            if (arm == null || arm.ignored == null || arm.ignored.isEmpty()) {
                return;
            }
            for (UUID id : arm.ignored) {
                if (id == null || targetUuids.contains(id)) {
                    continue;
                }
                if (ignored.size() >= MAX_IGNORED) {
                    break;
                }
                ignored.add(id);
            }
        }

        void merge(Arm arm) {
            targetUuids.add(arm.targetUuid);
            addFamily(arm.cls, arm.typeKey);
            ok = ok || arm.ok;
            if (arm.until > until) {
                until = arm.until;
            }
            if (arm.radius > radius) {
                radius = arm.radius;
            }
            addIgnored(arm);
            // 合并保持“首次位置/维度/主目标”；扫尾只排一次到期：取更早的待扫时刻，已扫过才重新排
            if (arm.sweepAtTick != NO_SWEEP
                    && (sweepAtTick == NO_SWEEP || arm.sweepAtTick < sweepAtTick)) {
                sweepAtTick = arm.sweepAtTick;
            }
        }

        boolean matches(String cls, String typeKey, String dim,
                        double x, double y, double z, UUID uuid, long now) {
            return matchFields(classNames, typeKeys, ok, until, radius, this.dim,
                    this.x, this.y, this.z, ignored, cls, typeKey, dim, x, y, z, uuid, now);
        }
    }

    private static final List<Record> RECORDS = new ArrayList<Record>();
    private static long SEQ = 0L;
    private static long ARMS = 0L;
    private static long MERGES = 0L;
    private static long MATCH_HITS = 0L;
    private static long PRUNED = 0L;
    private static long EVICTED = 0L;
    private static long SWEEP_DUE = 0L;
    private static long SWEEP_DONE = 0L;
    private static long CLEARED = 0L;

    /**
     * 登记/合并一条处决点记录。
     *
     * @return 合并或新建的结果；参数无效、已过期（until &lt;= now）、无类/类型键时返回 null（不写入）
     */
    public static synchronized ArmResult armRecord(Arm arm) {
        if (arm == null || arm.targetUuid == null) {
            return null;
        }
        if (arm.dim == null || arm.dim.isEmpty()) {
            return null;
        }
        if (!finite(arm.x) || !finite(arm.y) || !finite(arm.z)) {
            return null;
        }
        if (!finite(arm.radius) || arm.radius <= 0.0D) {
            return null;
        }
        if (arm.until <= arm.now) {
            return null;
        }
        boolean hasCls = arm.cls != null && !arm.cls.isEmpty();
        boolean hasType = arm.typeKey != null && !arm.typeKey.isEmpty();
        if (!hasCls && !hasType) {
            return null;
        }
        pruneLocked(arm.now);
        Record hit = null;
        for (Record r : RECORDS) {
            if (r.hasTarget(arm.targetUuid)) {
                hit = r;
                break;
            }
        }
        if (hit == null) {
            for (Record r : RECORDS) {
                if (r.targetUuids.size() >= MAX_TARGETS_PER_RECORD) {
                    continue;
                }
                if (!r.dim.equals(arm.dim)) {
                    continue;
                }
                double dx = r.x - arm.x;
                double dy = r.y - arm.y;
                double dz = r.z - arm.z;
                if (dx * dx + dy * dy + dz * dz <= MERGE_DISTANCE * MERGE_DISTANCE) {
                    hit = r;
                    break;
                }
            }
        }
        if (hit != null) {
            hit.merge(arm);
            MERGES++;
            return new ArmResult(hit.seq, false, true, hit.ignored.size());
        }
        if (RECORDS.size() >= MAX_RECORDS) {
            RECORDS.remove(0);
            EVICTED++;
        }
        Record r = new Record(++SEQ, arm);
        RECORDS.add(r);
        ARMS++;
        return new ArmResult(r.seq, true, false, r.ignored.size());
    }

    /**
     * 处决点封禁匹配：同 typeKey 或同精确类名 + 非 ignored + 同维度 + 半径内 + 未过期；
     * {@code ok=false} 且候选类名为原版/框架类名时跳过。命中会记一次审计计数。
     */
    public static synchronized boolean match(String cls, String typeKey, String dim,
                                             double x, double y, double z, UUID uuid, long now) {
        if (RECORDS.isEmpty()) {
            return false;
        }
        for (Record r : RECORDS) {
            if (r.matches(cls, typeKey, dim, x, y, z, uuid, now)) {
                MATCH_HITS++;
                return true;
            }
        }
        return false;
    }

    /** 目标 UUID 的记录是否把 candidateUuid 记成邻接豁免（老实体不受封禁）。 */
    public static synchronized boolean isIgnored(UUID targetUuid, UUID candidateUuid) {
        if (targetUuid == null || candidateUuid == null) {
            return false;
        }
        for (Record r : RECORDS) {
            if (r.hasTarget(targetUuid) && r.ignored.contains(candidateUuid)) {
                return true;
            }
        }
        return false;
    }

    /** targetUuid 对应记录的邻接豁免集合（不可变拷贝；无记录返回空集）。 */
    public static synchronized Set<UUID> ignoredFor(UUID targetUuid) {
        if (targetUuid == null || RECORDS.isEmpty()) {
            return Collections.emptySet();
        }
        LinkedHashSet<UUID> out = new LinkedHashSet<UUID>();
        for (Record r : RECORDS) {
            if (r.hasTarget(targetUuid)) {
                out.addAll(r.ignored);
            }
        }
        return out.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(out);
    }

    /** 清掉已过期记录（now &gt;= until），返回清掉的条数。 */
    public static synchronized int prune(long now) {
        return pruneLocked(now);
    }

    private static int pruneLocked(long now) {
        int removed = 0;
        for (int i = RECORDS.size() - 1; i >= 0; i--) {
            if (now >= RECORDS.get(i).until) {
                RECORDS.remove(i);
                removed++;
            }
        }
        if (removed > 0) {
            PRUNED += removed;
        }
        return removed;
    }

    /** 到期的扫尾记录快照（sweepAtTick != NO_SWEEP 且 &lt;= serverTick），按到期 tick/seq 升序。 */
    public static synchronized List<Sweep> dueSweeps(long serverTick) {
        if (RECORDS.isEmpty()) {
            return Collections.emptyList();
        }
        List<Sweep> out = new ArrayList<Sweep>();
        for (Record r : RECORDS) {
            if (r.sweepAtTick != NO_SWEEP && r.sweepAtTick <= serverTick) {
                out.add(new Sweep(r));
            }
        }
        if (out.size() > 1) {
            out.sort((a, b) -> {
                int c = Long.compare(a.sweepAtTick, b.sweepAtTick);
                return c != 0 ? c : Long.compare(a.seq, b.seq);
            });
        }
        SWEEP_DUE += out.size();
        return out;
    }

    /** 标记一条记录的扫尾已做（扫尾时刻记入 lastSweepTick，清掉待扫位）；返回是否确实标记。 */
    public static synchronized boolean markSwept(long seq, long serverTick) {
        for (Record r : RECORDS) {
            if (r.seq == seq) {
                if (r.sweepAtTick == NO_SWEEP) {
                    return false;
                }
                r.lastSweepTick = serverTick;
                r.sweepAtTick = NO_SWEEP;
                SWEEP_DONE++;
                return true;
            }
        }
        return false;
    }

    /** 清空全部记录（保留审计计数），返回清掉的条数。 */
    public static synchronized int clear() {
        int n = RECORDS.size();
        RECORDS.clear();
        CLEARED += n;
        return n;
    }

    /** 记录 + 审计计数全部归零（换世界/自测用）。 */
    public static synchronized void reset() {
        RECORDS.clear();
        SEQ = 0L;
        ARMS = 0L;
        MERGES = 0L;
        MATCH_HITS = 0L;
        PRUNED = 0L;
        EVICTED = 0L;
        SWEEP_DUE = 0L;
        SWEEP_DONE = 0L;
        CLEARED = 0L;
    }

    public static synchronized int size() {
        return RECORDS.size();
    }

    /** 在册的目标 UUID 总数（合并记录按并集计）。 */
    public static synchronized int targetCount() {
        int n = 0;
        for (Record r : RECORDS) {
            n += r.targetUuids.size();
        }
        return n;
    }

    public static synchronized int pendingSweepCount() {
        int n = 0;
        for (Record r : RECORDS) {
            if (r.sweepAtTick != NO_SWEEP) {
                n++;
            }
        }
        return n;
    }

    public static synchronized String line() {
        return "处决点封禁表=记录" + RECORDS.size() + "/目标" + targetCount() + "/待扫" + pendingSweepCount()
                + "/登记" + ARMS + "/合并" + MERGES + "/命中" + MATCH_HITS + "/过期" + PRUNED
                + "/淘汰" + EVICTED + "/扫尾" + SWEEP_DONE + "/清" + CLEARED;
    }

    /** 原版/框架类名判定（纯字符串；盟友命名空间由运行时包装另判）。 */
    public static boolean isVanillaName(String cls) {
        if (cls == null) {
            return false;
        }
        String c = cls.trim();
        return c.startsWith("net.minecraft.") || c.startsWith("net.minecraftforge.")
                || c.startsWith("com.mojang.") || c.startsWith("java.") || c.startsWith("javax.");
    }

    private static boolean matchFields(java.util.Collection<String> classes, java.util.Collection<String> typeKeys, boolean ok, long until,
                                       double radius, String rdim, double rx, double ry, double rz,
                                       Set<UUID> ignored, String cls, String typeKey, String dim,
                                       double x, double y, double z, UUID uuid, long now) {
        if (now >= until) {
            return false;
        }
        if (dim == null || rdim == null || !dim.equals(rdim)) {
            return false;
        }
        if (uuid != null && ignored != null && !ignored.isEmpty() && ignored.contains(uuid)) {
            return false;
        }
        boolean family = false;
        if (cls != null && !cls.isEmpty() && classes != null && classes.contains(cls)) {
            family = true;
        }
        if (!family && typeKey != null && !typeKey.isEmpty() && typeKeys != null && typeKeys.contains(typeKey)) {
            family = true;
        }
        if (!family) {
            return false;
        }
        if (!ok && isVanillaName(cls)) {
            return false;
        }
        double dx = x - rx;
        double dy = y - ry;
        double dz = z - rz;
        return dx * dx + dy * dy + dz * dz <= radius * radius;
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }
}
