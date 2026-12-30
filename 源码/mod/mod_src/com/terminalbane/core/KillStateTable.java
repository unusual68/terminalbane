package com.terminalbane.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * 【20261218 · 加强计划 P0-1】统一实体状态表：PROTECTED / ERASED 互斥。
 *
 * <p>键 = {@link Identity#canonical(UUID)}（离线/在线两种 UUID 归并），值里带实体 id、维度键、
 * 生效截止时间与标记原因。所有“守/杀”判定共用一个真源，避免 {@code ErasedState} 一份表、
 * {@code DefensePolicy.GUARDED} 又一份表导致“名单说抹了、现场还活着”。</p>
 *
 * <p>规则：<br>
 * - NONE：无状态，按实体类型与保护分类决定;<br>
 * - PROTECTED：受守护，任何击杀入口必须先看这里，命中即 IGNORE;<br>
 * - ERASED：允许走清除链（ERASE），验证器要求“客户端和服务端都无实体”。<br>
 * 后写入者覆盖同 UUID 的旧状态（PROTECTED 与 ERASED 互斥，最近一次判定生效）。</p>
 *
 * <p>TTL：ERASED 5 分钟，PROTECTED 10 分钟；容量上限 2048，超限先 prune 再逐出最旧项。
 * 维度卸载时清掉该维度的条目（{@link #clearDimension(String)}）。</p>
 */
public final class KillStateTable {

    public enum State {
        NONE,
        PROTECTED,
        ERASED
    }

    private static final long ERASED_TTL_MS = 5L * 60L * 1000L;
    private static final long PROTECTED_TTL_MS = 10L * 60L * 1000L;
    private static final int MAX = 2048;

    private static final class Entry {
        final int entityId;
        final String dim;
        final State state;
        final long untilMs;
        final String why;

        Entry(int entityId, String dim, State state, long untilMs, String why) {
            this.entityId = entityId;
            this.dim = dim;
            this.state = state;
            this.untilMs = untilMs;
            this.why = why == null ? "" : why;
        }
    }

    private static final Map<UUID, Entry> TABLE = new ConcurrentHashMap<UUID, Entry>();
    /**
     * 【20261222 · 建议 7.5】服务端快照镜像（只存内存，不落盘）：专用服/局域网客户端本地没有
     * 服务端的 ERASED 真源，由 {@code BaneSyncNet} 的 S2C 快照写入；stateOf 优先认它。
     */
    private static final Map<UUID, RemoteEntry> REMOTE = new ConcurrentHashMap<UUID, RemoteEntry>();
    private static final AtomicLong REMOTE_SNAPSHOTS = new AtomicLong();
    private static final AtomicLong MARKED_ERASED = new AtomicLong();
    private static final AtomicLong MARKED_PROTECTED = new AtomicLong();
    private static final Object IO_LOCK = new Object();
    private static volatile boolean loaded = false;

    private static final class RemoteEntry {
        final int entityId;
        final String dim;
        final long untilMs;
        final String why;

        RemoteEntry(int entityId, String dim, long untilMs, String why) {
            this.entityId = entityId;
            this.dim = dim == null ? "" : dim;
            this.untilMs = untilMs;
            this.why = why == null ? "" : why;
        }
    }

    /** 同步用纯数据行（不携带 Entity 引用，专用服/客户端通用）。 */
    public static final class SyncRow {
        public final UUID uuid;
        public final int entityId;
        public final String dim;
        public final long remainingMs;
        public final String why;

        public SyncRow(UUID uuid, int entityId, String dim, long remainingMs, String why) {
            this.uuid = uuid;
            this.entityId = entityId;
            this.dim = dim == null ? "" : dim;
            this.remainingMs = remainingMs;
            this.why = why == null ? "" : why;
        }
    }

    private static String file() {
        try {
            return System.getProperty("user.dir", ".") + "/config/terminalbane-killstate.txt";
        } catch (Throwable t) {
            return "./config/terminalbane-killstate.txt";
        }
    }

    /** 启动后首次访问时恢复未过期的 ERASED 条目（跨重启保持处决状态）。 */
    private static void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (IO_LOCK) {
            if (loaded) {
                return;
            }
            loaded = true;
            try {
                File f = new File(file());
                if (!f.isFile()) {
                    return;
                }
                long nowEpoch = System.currentTimeMillis();
                long nowMono = TrustedClock.monoMillis();
                for (String ln : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    if (ln == null || ln.isEmpty()) {
                        continue;
                    }
                    String[] parts = ln.split("\t", 6);
                    if (parts.length < 5 || !"ERASED".equals(parts[0].trim())) {
                        continue;
                    }
                    try {
                        UUID id = UUID.fromString(parts[1].trim());
                        int eid = Integer.parseInt(parts[3].trim());
                        long exp = Long.parseLong(parts[4].trim());
                        long rem = exp - nowEpoch;
                        if (rem <= 0) {
                            continue;
                        }
                        String why = parts.length > 5 ? parts[5] : "erase";
                        TABLE.put(Identity.canonical(id),
                                new Entry(eid, parts[2], State.ERASED, nowMono + rem, why));
                    } catch (Throwable ignored) {
                        /* 坏行跳过 */
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("KillStateTable.load", t);
            }
        }
    }

    /** 只落盘 ERASED 条目（含绝对到期时间）；写失败不影响内存状态。 */
    private static void save() {
        synchronized (IO_LOCK) {
            try {
                File f = new File(file());
                File parent = f.getParentFile();
                if (parent != null && !parent.isDirectory()) {
                    parent.mkdirs();
                }
                long nowEpoch = System.currentTimeMillis();
                long nowMono = TrustedClock.monoMillis();
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<UUID, Entry> en : TABLE.entrySet()) {
                    Entry rec = en.getValue();
                    if (rec == null || rec.state != State.ERASED || rec.untilMs <= nowMono) {
                        continue;
                    }
                    long exp = nowEpoch + (rec.untilMs - nowMono);
                    String why = rec.why == null ? "-" : rec.why.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
                    sb.append("ERASED\t").append(en.getKey()).append('\t').append(rec.dim)
                            .append('\t').append(rec.entityId).append('\t').append(exp)
                            .append('\t').append(why).append('\n');
                }
                if (sb.length() == 0) {
                    if (f.exists() && !f.delete()) {
                        /* 允许：删不掉也只在下次加载时忽略空表 */
                    }
                    return;
                }
                Files.write(f.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                SilentWatch.note("KillStateTable.save", t);
            }
        }
    }

    private KillStateTable() {
    }

    private static int safeId(Entity entity) {
        try {
            return entity.getId();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.safeId", t);
            return -1;
        }
    }

    private static String dimOf(Entity entity) {
        try {
            Level level = entity.level();
            if (level == null) {
                return "";
            }
            return level.dimension().location().toString();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.dimOf", t);
            return "";
        }
    }

    /** 进程内维度键（{@code dimension().location().toString()} 或 strip 后的维度名）。 */
    private static String dimKey(String dimension) {
        if (dimension == null) {
            return "";
        }
        String d = dimension.trim();
        if (d.length() > 1 && d.charAt(0) == '[' && d.charAt(d.length() - 1) == ']') {
            d = d.substring(1, d.length() - 1).trim();
        }
        return d;
    }

    private static UUID keyOf(Entity entity) {
        try {
            return Identity.canonical(entity.getUUID());
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.keyOf", t);
            return null;
        }
    }

    /** 标记为已抹除（ERASE 模式，覆盖同 UUID 的 PROTECTED 状态）。 */
    public static void markErased(Entity entity) {
        try {
            ensureLoaded();
            if (entity == null) {
                return;
            }
            UUID id = keyOf(entity);
            if (id == null) {
                return;
            }
            long until = TrustedClock.monoMillis() + ERASED_TTL_MS;
            TABLE.put(id, new Entry(safeId(entity), dimOf(entity), State.ERASED, until, "erase"));
            MARKED_ERASED.incrementAndGet();
            trim();
            save();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.markErased", t);
        }
    }

    /** 标记为受守护（PROTECTED 模式，覆盖同 UUID 的 ERASED 状态）。 */
    public static void markProtected(Entity entity, String why) {
        try {
            ensureLoaded();
            if (entity == null) {
                return;
            }
            UUID id = keyOf(entity);
            if (id == null) {
                return;
            }
            long until = TrustedClock.monoMillis() + PROTECTED_TTL_MS;
            TABLE.put(id, new Entry(safeId(entity), dimOf(entity), State.PROTECTED, until, why));
            MARKED_PROTECTED.incrementAndGet();
            trim();
            save();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.markProtected", t);
        }
    }

    public static State stateOf(Entity entity) {
        if (entity == null) {
            return State.NONE;
        }
        try {
            return stateOf(entity.getUUID());
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.stateOf", t);
            return State.NONE;
        }
    }

    public static State stateOf(UUID id) {
        try {
            ensureLoaded();
            if (id == null) {
                return State.NONE;
            }
            UUID k = Identity.canonical(id);
            long now = TrustedClock.monoMillis();
            // 【20261222 · 建议 7.5】远端快照优先：服务端权威的 ERASED 同步到客户端后本地立即生效，
            //   不依赖客户端是否启用了什么；过期自动摘除。
            RemoteEntry remote = REMOTE.get(k);
            if (remote != null) {
                if (now <= remote.untilMs) {
                    return State.ERASED;
                }
                REMOTE.remove(k, remote);
            }
            Entry rec = TABLE.get(k);
            if (rec == null) {
                return State.NONE;
            }
            if (now > rec.untilMs) {
                TABLE.remove(k, rec);
                return State.NONE;
            }
            return rec.state;
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.stateOf", t);
            return State.NONE;
        }
    }

    /** 热路径快速判空（首次调用会恢复持久化的 ERASED 条目；之后只读内存表）。 */
    public static boolean quickEmpty() {
        ensureLoaded();
        return TABLE.isEmpty() && REMOTE.isEmpty();
    }

    /** 【20261222 · 建议 7.5】服务端生成可同步的 ERASED 快照（只含本地真源 TABLE，不回流远端镜像）。 */
    public static java.util.List<SyncRow> snapshotErasedForSync() {
        java.util.List<SyncRow> out = new java.util.ArrayList<SyncRow>();
        try {
            ensureLoaded();
            long now = TrustedClock.monoMillis();
            for (Map.Entry<UUID, Entry> en : TABLE.entrySet()) {
                Entry rec = en.getValue();
                if (rec == null || rec.state != State.ERASED || rec.untilMs <= now) {
                    continue;
                }
                long rem = Math.max(1L, rec.untilMs - now);
                out.add(new SyncRow(en.getKey(), rec.entityId, rec.dim, rem, rec.why));
                if (out.size() >= MAX) {
                    break;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.snapshotErasedForSync", t);
        }
        return out;
    }

    /** 【20261222 · 建议 7.5】客户端应用服务端全量快照（替换旧镜像，不落盘）。 */
    public static void applyRemoteErased(java.util.Collection<SyncRow> rows) {
        try {
            Map<UUID, RemoteEntry> next = new ConcurrentHashMap<UUID, RemoteEntry>();
            long now = TrustedClock.monoMillis();
            if (rows != null) {
                for (SyncRow r : rows) {
                    if (r == null || r.uuid == null || r.remainingMs <= 0L) {
                        continue;
                    }
                    UUID k = Identity.canonical(r.uuid);
                    next.put(k, new RemoteEntry(r.entityId, r.dim, now + r.remainingMs, r.why));
                    if (next.size() >= MAX) {
                        break;
                    }
                }
            }
            REMOTE.clear();
            REMOTE.putAll(next);
            REMOTE_SNAPSHOTS.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.applyRemoteErased", t);
        }
    }

    public static void clearRemote() {
        try {
            REMOTE.clear();
        } catch (Throwable ignored) {
        }
    }

    public static int remoteCount() {
        return REMOTE.size();
    }

    public static boolean isErased(Entity entity) {
        return stateOf(entity) == State.ERASED;
    }

    public static boolean isErased(UUID id) {
        return stateOf(id) == State.ERASED;
    }

    public static boolean isProtected(Entity entity) {
        return stateOf(entity) == State.PROTECTED;
    }

    public static boolean isProtected(UUID id) {
        return stateOf(id) == State.PROTECTED;
    }

    /** 条目所在维度（无条目返回 null）。 */
    public static String dimOf(UUID id) {
        try {
            ensureLoaded();
            if (id == null) {
                return null;
            }
            Entry rec = TABLE.get(Identity.canonical(id));
            return rec == null ? null : rec.dim;
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.dimOf", t);
            return null;
        }
    }

    /** 移除单个 UUID 的状态。 */
    public static void forget(UUID id) {
        try {
            ensureLoaded();
            if (id == null) {
                return;
            }
            TABLE.remove(Identity.canonical(id));
            REMOTE.remove(Identity.canonical(id));
            save();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.forget", t);
        }
    }

    /** 维度卸载：清掉该维度全部条目。 */
    public static void clearDimension(String dimension) {
        try {
            ensureLoaded();
            String want = dimKey(dimension);
            if (want.isEmpty()) {
                return;
            }
            TABLE.entrySet().removeIf(en -> {
                Entry rec = en.getValue();
                return rec == null || dimKey(rec.dim).equals(want);
            });
            save();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.clearDimension", t);
        }
    }

    public static void clearAll() {
        try {
            ensureLoaded();
            TABLE.clear();
            REMOTE.clear();
            save();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.clearAll", t);
        }
    }

    /** 清理过期条目；返回剩余条目数。 */
    public static int prune() {
        try {
            ensureLoaded();
            long now = TrustedClock.monoMillis();
            TABLE.entrySet().removeIf(en -> {
                Entry rec = en.getValue();
                return rec == null || now > rec.untilMs;
            });
            REMOTE.entrySet().removeIf(en -> {
                RemoteEntry rec = en.getValue();
                return rec == null || now > rec.untilMs;
            });
            return TABLE.size() + REMOTE.size();
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.prune", t);
            return TABLE.size();
        }
    }

    private static void trim() {
        try {
            prune();
            int n = TABLE.size();
            if (n <= MAX) {
                return;
            }
            java.util.Iterator<UUID> it = TABLE.keySet().iterator();
            while (it.hasNext() && TABLE.size() > MAX) {
                it.next();
                it.remove();
            }
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.trim", t);
        }
    }

    public static int erasedCount() {
        prune();
        int n = 0;
        try {
            for (Entry rec : TABLE.values()) {
                if (rec != null && rec.state == State.ERASED) {
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.erasedCount", t);
        }
        return n + REMOTE.size();
    }

    public static int protectedCount() {
        prune();
        int n = 0;
        try {
            for (Entry rec : TABLE.values()) {
                if (rec != null && rec.state == State.PROTECTED) {
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillStateTable.protectedCount", t);
        }
        return n;
    }

    public static int size() {
        return prune();
    }

    /** 自证行：分隔符用 ASCII 避免引号/编码扫描误报。 */
    public static String line() {
        return "状态表=抹" + erasedCount() + "/守" + protectedCount()
                + "|累计抹" + MARKED_ERASED.get() + "/累计守" + MARKED_PROTECTED.get()
                + "|远端镜像" + REMOTE.size() + "/快照" + REMOTE_SNAPSHOTS.get();
    }
}
