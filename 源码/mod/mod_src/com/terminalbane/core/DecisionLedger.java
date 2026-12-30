package com.terminalbane.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1008】决策账本：把"某次处决为什么是这个结果"记成**结构化的一条**，而不是散在几千行日志里。
 *
 * <p>动机（对照"万物之源 归源斩"的五层链）：对手的链子是"每层成功也继续、失败就跳下一层"，
 * 只要最后没死，人能一层层回放；我们的 `BaneCore.execute` 是一条大流水线，
 * 事后只能靠 grep + 猜。这里给每个目标留 32 条环形记录：`{时刻, 环节, 结论, 备注}`，
 * 由 `/tbk why <uuid|#id>` 打印。
 *
 * <p>纪律：**只记不改**（写失败一律吞掉并计数），热路径上一个 map 查找 + 一条入队。
 *
 * <p>【修1027 · P2-2】加全表上限与 TTL：旧实现 `RING` 只增不删，范围斩/连锁/`/tbk all`
 * 每个目标建一个 32 槽 Deque ⇒ 长局堆增长且跨世界不清理。现在：
 * 最多 {@link #MAX_TARGETS} 个目标（超了先清过期、再不成就淘汰最久没写的），
 * 每条记录 {@link #TTL_MS} 后过期；`clear()` 给整局重置用。
 */
public final class DecisionLedger {

    private static final int PER_TARGET = 32;
    /** 【修1027】全表目标上限（超过后淘汰最久未写的目标）。 */
    private static final int MAX_TARGETS = 256;
    /** 【修1027】单目标账本 TTL（10 分钟；过期目标在写入/查询时清理）。 */
    private static final long TTL_MS = 600_000L;
    /** 【修1027】每写入 N 条做一次全表过期扫描（摊销成本，不在每刀都扫）。 */
    private static final int SWEEP_EVERY = 256;

    private static final class Entry {
        final Deque<String> q = new ArrayDeque<String>(PER_TARGET);
        volatile long lastMs;
    }

    private static final Map<UUID, Entry> RING = new ConcurrentHashMap<UUID, Entry>();
    private static final AtomicLong NOTES = new AtomicLong();
    private static final AtomicLong EVICTED = new AtomicLong();

    private DecisionLedger() {
    }

    /** 记一条。rung=环节（BEGIN/WRITE0/SLAY/ERASE_ONLY/PURGE/…），verdict=结论，note=细节。 */
    public static void note(UUID id, String rung, String verdict, String note) {
        try {
            if (id == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Entry e = RING.get(id);
            if (e == null) {
                sweep(now);
                if (RING.size() >= MAX_TARGETS) {
                    evictOldest();
                }
                e = new Entry();
                Entry old = RING.putIfAbsent(id, e);
                if (old != null) {
                    e = old;
                }
            }
            long n = NOTES.incrementAndGet();
            e.lastMs = now;
            synchronized (e.q) {
                if (e.q.size() >= PER_TARGET) {
                    e.q.pollFirst();
                }
                e.q.addLast(now + "｜" + rung + "｜" + verdict
                        + (note == null || note.isEmpty() ? "" : "｜" + note));
            }
            if (n % SWEEP_EVERY == 0L) {
                sweep(now);
            }
        } catch (Throwable t) {
            SilentWatch.note("DecisionLedger.note", t);
        }
    }

    /** 【修1027】清理过期目标（只做一次线性扫描；由写入摊销触发或查询前调用）。 */
    private static void sweep(long now) {
        try {
            if (RING.isEmpty()) {
                return;
            }
            Iterator<Map.Entry<UUID, Entry>> it = RING.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Entry> en = it.next();
                Entry e = en.getValue();
                if (e == null || now - e.lastMs > TTL_MS) {
                    it.remove();
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("DecisionLedger.sweep", t);
        }
    }

    /** 【修1027】淘汰最久没写的一个目标（MAX_TARGETS 兜底；n 小，线性扫描可接受）。 */
    private static void evictOldest() {
        try {
            UUID oldest = null;
            long oldestAt = Long.MAX_VALUE;
            for (Map.Entry<UUID, Entry> en : RING.entrySet()) {
                Entry e = en.getValue();
                long at = e == null ? Long.MIN_VALUE : e.lastMs;
                if (at < oldestAt) {
                    oldestAt = at;
                    oldest = en.getKey();
                }
            }
            if (oldest != null) {
                RING.remove(oldest);
                EVICTED.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("DecisionLedger.evictOldest", t);
        }
    }

    /** 打印一个目标的账本（最近 n 条）。 */
    public static String dump(UUID id, int n) {
        try {
            Entry e = RING.get(id);
            if (e == null || e.q.isEmpty()) {
                return "（无记录：这个 UUID 没有走过处决链，或已被清理）";
            }
            StringBuilder sb = new StringBuilder();
            int skip = Math.max(0, e.q.size() - Math.max(1, n));
            int i = 0;
            synchronized (e.q) {
                for (String s : e.q) {
                    if (i++ < skip) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(s);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("DecisionLedger.dump", t);
            return "（账本读取失败）";
        }
    }

    /** 【修1027 · P2-3】这个目标本局是否进过处决链（供 /tbk verify 判定"消失"是 PASS 还是 NOT_FOUND）。 */
    public static boolean has(UUID id) {
        try {
            if (id == null) {
                return false;
            }
            Entry e = RING.get(id);
            if (e == null) {
                return false;
            }
            if (TrustedClock.monoMillis() - e.lastMs > TTL_MS) {
                RING.remove(id);
                return false;
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("DecisionLedger.has", t);
            return false;
        }
    }

    /** 整局重置（server stopped / 换世界）。 */
    public static void clear() {
        try {
            RING.clear();
        } catch (Throwable t) {
            SilentWatch.note("DecisionLedger.clear", t);
        }
    }

    public static int size() {
        return RING.size();
    }

    public static String line() {
        return "决策账本=" + RING.size() + "个目标/上限" + MAX_TARGETS + "/淘汰" + EVICTED.get()
                + "/记录" + NOTES.get();
    }
}
