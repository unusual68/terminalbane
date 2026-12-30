package com.terminalbane.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * 【20261227 · C-E】移除包节拍重播的<b>纯调度表</b>（不依赖 MC，可离线自测）。
 *
 * <p>动机：处决/清理后只广播一次移除包，一旦被吞包或客户端晚到就会留下幽灵实体；
 * 本表按<b>服务端 tick 计数</b>（不用墙钟）为每个目标安排 9 个重播节拍
 * {@code 1,2,3,5,8,13,21,34,55}（相对登记 tick 的绝对偏移），每次到期把该目标的
 * 全部实体 id（主实体 + 多部位）按 128 个一片重播。服务端线程判断、发包、状态复核与
 * 统计由 {@link RemovalReplay} 负责。</p>
 *
 * <p>纪律：</p>
 * <ul>
 *   <li>tick 为 {@code long} 服务端计数；tick 回退（换世界/重载）由 {@link #observeTick(long)} 清空；</li>
 *   <li>同 UUID 再次登记只合并 id、保留原进度，不重置节拍；完成/过期的旧记录会被新登记替换；</li>
 *   <li>队列超上限先清完成/过期项，仍满则淘汰登记最早的目标；</li>
 *   <li>每 tick 包预算由 {@code due(..., packetsPerTick, ...)} 控制：单个目标一次到期需要
 *       {@code ceil(ids.length / 128)} 个包，预算不足就留到下 tick；单个目标一次到期就超过
 *       整 tick 预算时，允许它独自占用本 tick 避免永远轮不到；</li>
 *   <li>所有公开入口 try/catch，异常交给 {@link SilentWatch} 留痕，失败返回空/默认值，不把异常抛给调用方。</li>
 * </ul>
 */
public final class RemovalReplayTable {

    /** 重播节拍（相对登记 tick 的绝对偏移）。调用方不得修改数组内容。 */
    public static final long[] DELAYS = {1L, 2L, 3L, 5L, 8L, 13L, 21L, 34L, 55L};
    /** 单个移除包最多携带的实体 id 数。 */
    public static final int CHUNK_SIZE = 128;
    /** 尚未观察到任何服务端 tick 的哨兵值。 */
    public static final long NO_TICK = Long.MIN_VALUE;

    private static final Object LOCK = new Object();
    private static final int[][] EMPTY_CHUNKS = new int[0][];
    /** 插入序 + 可迭代，串行保护；按 UUID 去重。 */
    private static final LinkedHashMap<UUID, Target> TARGETS = new LinkedHashMap<UUID, Target>();
    private static final AtomicLong SEQ = new AtomicLong();
    /** 最近一次观察到的服务端 tick；由 LOCK 保护。 */
    private static long lastTick = NO_TICK;

    // ── 统计（自证行 / 离线自测用） ──
    private static final AtomicLong SCHEDULED = new AtomicLong();
    private static final AtomicLong MERGED = new AtomicLong();
    private static final AtomicLong EVICTED = new AtomicLong();
    private static final AtomicLong WAVES = new AtomicLong();
    private static final AtomicLong FINISHED = new AtomicLong();
    private static final AtomicLong EXPIRED = new AtomicLong();
    private static final AtomicLong STATE_SKIPS = new AtomicLong();
    private static final AtomicLong STATE_ERRORS = new AtomicLong();
    private static final AtomicLong DEFERRED = new AtomicLong();
    private static final AtomicLong ROLLBACK_CLEARS = new AtomicLong();

    private RemovalReplayTable() {
    }

    /** 一个待重播目标。字段只读暴露，进度只由本表维护。 */
    public static final class Target {
        private final UUID uuid;
        private final long registeredTick;
        private final long seq;
        private int[] ids;
        private int delayIndex;
        private boolean done;
        private boolean expired;

        private Target(UUID uuid, int[] ids, long registeredTick, long seq) {
            this.uuid = uuid;
            this.ids = ids;
            this.registeredTick = registeredTick;
            this.seq = seq;
        }

        /** 目标 UUID。 */
        public UUID uuid() {
            return uuid;
        }

        /** 去重后的实体 id（返回副本，避免外部改动表内状态）。 */
        public int[] ids() {
            return ids == null ? new int[0] : ids.clone();
        }

        /** 登记时的服务端 tick。 */
        public long registeredTick() {
            return registeredTick;
        }

        /** 下一次要触发的节拍下标（0..8）；完成后等于 {@code DELAYS.length}。 */
        public int delayIndex() {
            return delayIndex;
        }

        /** 已自然完成（9 个节拍全部触发）。 */
        public boolean done() {
            return done;
        }

        /** 已过期/提前结束。 */
        public boolean expired() {
            return expired;
        }

        /** 是否仍可参与调度。 */
        public boolean active() {
            return !done && !expired && delayIndex < DELAYS.length;
        }

        /** 下一次到期的服务端 tick；不再活跃时返回 {@link Long#MAX_VALUE}。 */
        public long nextDueTick() {
            if (!active()) {
                return Long.MAX_VALUE;
            }
            return registeredTick + DELAYS[delayIndex];
        }

        /** 本次到期需要发送的包数（每包最多 {@link #CHUNK_SIZE} 个 id）。 */
        public int packetCount() {
            int n = ids == null ? 0 : ids.length;
            if (n <= 0) {
                return 0;
            }
            return (n + CHUNK_SIZE - 1) / CHUNK_SIZE;
        }

        @Override
        public String toString() {
            return "Target{" + uuid + ",ids=" + (ids == null ? 0 : ids.length)
                    + ",d=" + delayIndex + ",done=" + done + ",exp=" + expired + "}";
        }
    }

    /**
     * 登记/续登记一个目标。
     *
     * <p>同 UUID 仍活跃 ⇒ 合并 id（去重、保持先来后到）、保留 {@code registeredTick}/{@code delayIndex}；
     * 同 UUID 已完成/过期 ⇒ 丢弃旧记录，以新节拍重新开始。队列满时先清理完成/过期项，再淘汰
     * 登记最早（{@code registeredTick} 最小、同 tick 以登记序号先后）的活跃目标。</p>
     *
     * @return 目标记录；参数非法或异常时返回 null
     */
    public static Target schedule(UUID uuid, int[] ids, long serverTick, int maxTargets) {
        try {
            if (uuid == null || ids == null || ids.length == 0) {
                return null;
            }
            int[] clean = dedupe(ids);
            if (clean.length == 0) {
                return null;
            }
            int cap = maxTargets <= 0 ? 1 : maxTargets;
            // 先做 tick 回退检测：调用方若在新世界用更小的 tick 直接登记，旧队列不能带过去。
            observeTick(serverTick);
            synchronized (LOCK) {
                Target cur = TARGETS.get(uuid);
                if (cur != null && cur.active()) {
                    int[] merged = union(cur.ids, clean);
                    cur.ids = merged;
                    MERGED.incrementAndGet();
                    return cur;
                }
                if (cur != null) {
                    TARGETS.remove(uuid);
                }
                pruneLocked();
                while (TARGETS.size() >= cap) {
                    UUID oldest = null;
                    long oldestTick = Long.MAX_VALUE;
                    long oldestSeq = Long.MAX_VALUE;
                    for (java.util.Map.Entry<UUID, Target> en : TARGETS.entrySet()) {
                        Target t = en.getValue();
                        if (t == null) {
                            oldest = en.getKey();
                            break;
                        }
                        if (t.registeredTick < oldestTick
                                || (t.registeredTick == oldestTick && t.seq < oldestSeq)) {
                            oldest = en.getKey();
                            oldestTick = t.registeredTick;
                            oldestSeq = t.seq;
                        }
                    }
                    if (oldest == null) {
                        break;
                    }
                    TARGETS.remove(oldest);
                    EVICTED.incrementAndGet();
                }
                Target t = new Target(uuid, clean, serverTick, SEQ.incrementAndGet());
                TARGETS.put(uuid, t);
                SCHEDULED.incrementAndGet();
                return t;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.schedule", t);
            return null;
        }
    }

    /** 返回到期目标（不限包预算、不做状态判定）。 */
    public static List<Target> due(long serverTick) {
        return selectDue(serverTick, Long.MAX_VALUE, null);
    }

    /**
     * 返回到期目标，并按 {@code packetsPerTick} 的包预算挑选：
     * 按“下一次到期 tick 升序、同 tick 按登记序号”的顺序累加每个目标的
     * {@code ceil(ids.length / 128)} 包；装不下的目标留到下 tick。
     * {@code packetsPerTick <= 0} 按 1 处理。
     */
    public static List<Target> due(long serverTick, int packetsPerTick) {
        return selectDue(serverTick, packetsPerTick <= 0 ? 1L : (long) packetsPerTick, null);
    }

    /**
     * 返回到期目标，并在选中前先做状态复核（回调返回 false 的目标直接丢弃、不占预算）。
     * 回调抛异常按“不再追踪”处理（fail-safe：不重播），并计入 {@link #stateErrors()}。
     *
     * @param stillTracked 目标是否仍处于可重播状态（运行时传 ERASED/幽灵名单判定）
     */
    public static List<Target> due(long serverTick, int packetsPerTick, Predicate<UUID> stillTracked) {
        return selectDue(serverTick, packetsPerTick <= 0 ? 1L : (long) packetsPerTick, stillTracked);
    }

    private static List<Target> selectDue(long serverTick, long budget, Predicate<UUID> stillTracked) {
        List<Target> out = new ArrayList<Target>();
        try {
            if (observeTick(serverTick)) {
                // tick 回退 ⇒ 旧队列已被清空，本 tick 没有可重播目标
                return out;
            }
            synchronized (LOCK) {
                pruneLocked();
                List<Target> candidates = new ArrayList<Target>();
                for (Target t : TARGETS.values()) {
                    if (t != null && t.active() && t.nextDueTick() <= serverTick) {
                        candidates.add(t);
                    }
                }
                candidates.sort((a, b) -> {
                    int c = Long.compare(a.nextDueTick(), b.nextDueTick());
                    return c != 0 ? c : Long.compare(a.seq, b.seq);
                });
                long used = 0L;
                for (Target t : candidates) {
                    if (stillTracked != null) {
                        boolean keep;
                        try {
                            keep = stillTracked.test(t.uuid);
                        } catch (Throwable ex) {
                            STATE_ERRORS.incrementAndGet();
                            SilentWatch.note("RemovalReplayTable.stillTracked", ex);
                            keep = false;
                        }
                        if (!keep) {
                            // 不满足 ERASED/幽灵名单 ⇒ 丢弃该目标（后续节拍也不再重播）
                            t.done = true;
                            STATE_SKIPS.incrementAndGet();
                            continue;
                        }
                    }
                    long cost = t.packetCount();
                    if (cost <= 0L) {
                        continue;
                    }
                    if (used + cost <= budget) {
                        out.add(t);
                        used += cost;
                    } else if (used == 0L) {
                        // 防饿死：单个目标一次到期就需要超过整 tick 预算，仍放行它独自发送
                        out.add(t);
                        used += cost;
                    } else {
                        // 预算不足：保留原进度，下 tick 再来
                        DEFERRED.incrementAndGet();
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.due", t);
        }
        return out;
    }

    /**
     * 标记当前节拍已处理完（已发包或主动跳过）：推进到下一个节拍；走完最后一个节拍则标记完成。
     *
     * @return true = 还有后续节拍；false = 已完成或目标不存在
     */
    public static boolean markDelayDone(UUID uuid) {
        try {
            if (uuid == null) {
                return false;
            }
            synchronized (LOCK) {
                Target t = TARGETS.get(uuid);
                if (t == null || !t.active()) {
                    return false;
                }
                WAVES.incrementAndGet();
                t.delayIndex++;
                if (t.delayIndex >= DELAYS.length) {
                    t.done = true;
                    FINISHED.incrementAndGet();
                    return false;
                }
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.markDelayDone", t);
            return false;
        }
    }

    /** 提前结束/丢弃一个目标（不再重播后续节拍）；由 {@link #prune()} 清理记录。 */
    public static boolean targetFinished(UUID uuid) {
        try {
            if (uuid == null) {
                return false;
            }
            synchronized (LOCK) {
                Target t = TARGETS.get(uuid);
                if (t == null || !t.active()) {
                    return false;
                }
                t.done = true;
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.targetFinished", t);
            return false;
        }
    }

    /** 标记过期（不再重播后续节拍）；由 {@link #prune()} 清理记录。 */
    public static boolean markExpired(UUID uuid) {
        try {
            if (uuid == null) {
                return false;
            }
            synchronized (LOCK) {
                Target t = TARGETS.get(uuid);
                if (t == null || !t.active()) {
                    return false;
                }
                t.expired = true;
                EXPIRED.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.markExpired", t);
            return false;
        }
    }

    /**
     * 观察服务端 tick；若比上次观察到的更小（新世界/重载/停服后重来），清空队列并返回 true。
     * 相等或递增返回 false。
     */
    public static boolean observeTick(long serverTick) {
        try {
            synchronized (LOCK) {
                boolean rollback = lastTick != NO_TICK && serverTick < lastTick;
                if (rollback) {
                    TARGETS.clear();
                    ROLLBACK_CLEARS.incrementAndGet();
                }
                lastTick = serverTick;
                return rollback;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.observeTick", t);
            return false;
        }
    }

    /** 清理已完成/已过期的记录；返回清理条数。 */
    public static int prune() {
        try {
            synchronized (LOCK) {
                return pruneLocked();
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.prune", t);
            return 0;
        }
    }

    private static int pruneLocked() {
        int before = TARGETS.size();
        if (before == 0) {
            return 0;
        }
        TARGETS.entrySet().removeIf(en -> {
            Target t = en.getValue();
            return t == null || t.done || t.expired;
        });
        return before - TARGETS.size();
    }

    /** 清空队列并复位 tick 观察基线（不重置累计统计）。返回清掉的记录数。 */
    public static int clear() {
        try {
            synchronized (LOCK) {
                int n = TARGETS.size();
                TARGETS.clear();
                lastTick = NO_TICK;
                return n;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.clear", t);
            return 0;
        }
    }

    /** 清空队列、tick 基线、登记序号与全部累计统计。 */
    public static void reset() {
        try {
            synchronized (LOCK) {
                TARGETS.clear();
                lastTick = NO_TICK;
                SEQ.set(0L);
                SCHEDULED.set(0L);
                MERGED.set(0L);
                EVICTED.set(0L);
                WAVES.set(0L);
                FINISHED.set(0L);
                EXPIRED.set(0L);
                STATE_SKIPS.set(0L);
                STATE_ERRORS.set(0L);
                DEFERRED.set(0L);
                ROLLBACK_CLEARS.set(0L);
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.reset", t);
        }
    }

    /**
     * 把 id 数组按固定大小切片（纯静态，无状态）。
     * {@code ids} 为空/null 返回空数组；{@code chunkSize <= 0} 按 {@link #CHUNK_SIZE} 处理。
     */
    public static int[][] chunk(int[] ids, int chunkSize) {
        try {
            if (ids == null || ids.length == 0) {
                return EMPTY_CHUNKS;
            }
            int size = chunkSize <= 0 ? CHUNK_SIZE : chunkSize;
            int n = (ids.length + size - 1) / size;
            int[][] out = new int[n][];
            for (int i = 0; i < n; i++) {
                int from = i * size;
                int to = Math.min(ids.length, from + size);
                out[i] = java.util.Arrays.copyOfRange(ids, from, to);
            }
            return out;
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.chunk", t);
            return EMPTY_CHUNKS;
        }
    }

    /** 按 {@link #CHUNK_SIZE}（128）切片。 */
    public static int[][] chunk(int[] ids) {
        return chunk(ids, CHUNK_SIZE);
    }

    private static int[] dedupe(int[] ids) {
        LinkedHashSet<Integer> set = new LinkedHashSet<Integer>();
        for (int id : ids) {
            set.add(Integer.valueOf(id));
        }
        int[] out = new int[set.size()];
        int i = 0;
        for (Integer v : set) {
            out[i++] = v.intValue();
        }
        return out;
    }

    private static int[] union(int[] a, int[] b) {
        LinkedHashSet<Integer> set = new LinkedHashSet<Integer>();
        if (a != null) {
            for (int id : a) {
                set.add(Integer.valueOf(id));
            }
        }
        if (b != null) {
            for (int id : b) {
                set.add(Integer.valueOf(id));
            }
        }
        int[] out = new int[set.size()];
        int i = 0;
        for (Integer v : set) {
            out[i++] = v.intValue();
        }
        return out;
    }

    // ── 只读统计 ──
    /** 当前仍活跃（未完成/未过期）的目标数。 */
    public static int size() {
        try {
            synchronized (LOCK) {
                int n = 0;
                for (Target t : TARGETS.values()) {
                    if (t != null && t.active()) {
                        n++;
                    }
                }
                return n;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.size", t);
            return 0;
        }
    }

    /** 表内记录总数（含等待 prune 的已完成/过期记录）。 */
    public static int stored() {
        try {
            synchronized (LOCK) {
                return TARGETS.size();
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.stored", t);
            return 0;
        }
    }

    /** 最近一次观察到的服务端 tick（未观察过返回 {@link #NO_TICK}）。 */
    public static long lastTick() {
        try {
            synchronized (LOCK) {
                return lastTick;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.lastTick", t);
            return NO_TICK;
        }
    }

    public static long scheduledTotal() {
        return SCHEDULED.get();
    }

    public static long mergedTotal() {
        return MERGED.get();
    }

    public static long evictedTotal() {
        return EVICTED.get();
    }

    public static long wavesTotal() {
        return WAVES.get();
    }

    public static long finishedTotal() {
        return FINISHED.get();
    }

    public static long expiredTotal() {
        return EXPIRED.get();
    }

    /** 状态复核回调判“不再追踪”而丢弃的目标数。 */
    public static long stateSkips() {
        return STATE_SKIPS.get();
    }

    /** 状态复核回调抛异常的次数（按 fail-safe 丢弃）。 */
    public static long stateErrors() {
        return STATE_ERRORS.get();
    }

    /** 到期但因每 tick 包预算不足被保留到下一 tick 的“目标·节拍”次数。 */
    public static long deferredTotal() {
        return DEFERRED.get();
    }

    /** tick 回退触发的清空次数。 */
    public static long rollbackClears() {
        return ROLLBACK_CLEARS.get();
    }

    /** 自证行片段：目标/登记/合并/节拍/完成/淘汰/过期/状态丢弃/预算保留/回退清。 */
    public static String line() {
        try {
            return "重播表=" + size() + "/" + stored()
                    + "|登记" + SCHEDULED.get()
                    + "/合并" + MERGED.get()
                    + "/节拍" + WAVES.get()
                    + "/完成" + FINISHED.get()
                    + "/淘汰" + EVICTED.get()
                    + "/过期" + EXPIRED.get()
                    + "/状态丢" + STATE_SKIPS.get()
                    + "/预算留" + DEFERRED.get()
                    + "/回退清" + ROLLBACK_CLEARS.get();
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplayTable.line", t);
            return "重播表=?";
        }
    }
}
