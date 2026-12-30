package com.terminalbane.core;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 拦截事件环（第27轮修2）：mod 侧最近事件（供控制台【事件】页显示）。
 * <p>
 * 各拦截点（命令/规则/物品/掉落物/防踢/背包/一念删档/属性守护…）调用 {@link #report}；
 * 高频点用 {@link #reportThrottled} 节流。
 */
public final class GuardEvents {

    // [626-CQ] Shared thread-safe formatter (was: new SimpleDateFormat per event).
    private static final java.time.format.DateTimeFormatter TS_FMT =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");

    /** 【修263 顺带】留证落盘：事件环同步写游戏日志（此前只进 64 条环形缓冲 ⇒ 日志零痕迹=假阴性盲区，
     * 修263 现场实锤——「剑槽/骤变留证」全在环里、latest_game.log 查不到，差点误判探针零命中）。 */
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");

    private static final int MAX = 64;
    private static final ConcurrentLinkedDeque<String> EVENTS = new ConcurrentLinkedDeque<>();
    private static final Map<String, Long> THROTTLE = new ConcurrentHashMap<>();

    private GuardEvents() {
    }

    /** 【修975】写盘预算：内存环不限，**sdcard 日志每 200ms 最多 40 条**（超出只计数）。 */
    private static final int LOG_BUDGET = 40;
    private static final long LOG_WINDOW_MS = 200L;
    private static final long[] WINDOW = new long[]{0L, 0L};   // [0]=窗口起点 [1]=已写条数
    private static final java.util.concurrent.atomic.AtomicLong DROPPED =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 【修975】一次留证。
     *
     * <p>为什么加预算：内存环（64 条）是给界面读的，**不能限**；但 sdcard 写盘是全工程 546 个调用点的
     * 共同出口，实测一局 2~4 千行、崩溃前堆 88% 时 IO 抖动肉眼可见。
     * 现在只对"写盘"限流：超预算的条目**仍在内存环里**（界面/现场按钮看得到），
     * 下一个窗口开头补一条"省略 N 条" —— 不丢事实，只削峰。
     */
    public static void report(String msg) {
        try {
            String time = TS_FMT.format(java.time.LocalDateTime.now());
            String line = "[" + time + "] " + msg;
            EVENTS.addFirst(line);
            while (EVENTS.size() > MAX) {
                EVENTS.pollLast();
            }
            synchronized (WINDOW) {
                long now = TrustedClock.monoMillis();
                if (now - WINDOW[0] > LOG_WINDOW_MS) {
                    long dropped = DROPPED.getAndSet(0L);
                    WINDOW[0] = now;
                    WINDOW[1] = 0L;
                    if (dropped > 0L) {
                        LOG.info("[TerminalBane] （上一个 200ms 窗口省略 " + dropped + " 条留证，仅存在于内存环）");
                    }
                }
                if (WINDOW[1] >= LOG_BUDGET) {
                    DROPPED.incrementAndGet();
                    return;
                }
                WINDOW[1]++;
            }
            // 【修263 顺带】留证落盘（双写：环 + 游戏日志——堵「查日志查不到留证」的假阴性盲区）
            LOG.info(msg);
        } catch (Throwable t) {
            // 【修1063】留证失败本身不能零痕迹：此前空 catch 连"事件环失效了"都无从查起。
            SilentWatch.count("GuardEvents.report", t);
        }
    }

    /** 【修966】节流窗口内被抑制的条数（key → 次数）：没有它，"拒了 300 次"和"拒了 1 次"在日志里长得一样。 */
    private static final Map<String, java.util.concurrent.atomic.AtomicLong> SUPPRESSED =
            new ConcurrentHashMap<>();

    /** 节流上报：同一 key 10 秒内只记一条，**下一条带上被抑制的条数**。 */
    public static void reportThrottled(String key, String msg) {
        try {
            long now = TrustedClock.monoMillis();
            Long last = THROTTLE.get(key);
            if (last != null && now - last < 10_000L) {
                // 【20261225 内存审计】SUPPRESSED 键里可能有 per-UUID key；不设上限会随目标数增长。
                //   超 2048 时先删已不在节流表的陈旧键，再不行整表清（只丢计数，不丢日志语义）。
                if (SUPPRESSED.size() > 2048 && !SUPPRESSED.containsKey(key)) {
                    SUPPRESSED.keySet().removeIf(k -> !THROTTLE.containsKey(k));
                    if (SUPPRESSED.size() > 2048) {
                        SUPPRESSED.clear();
                    }
                }
                SUPPRESSED.computeIfAbsent(key,
                        k -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet();
                return;
            }
            THROTTLE.put(key, now);
            // 【修1063】>512 时不再整表清空（那会瞬间放行一波报告洪峰，与削峰目标相反）；
            //   改为精确淘汰：只删"时间戳已超 60s"的陈旧条目——它们的 10 秒节流窗早已过期，
            //   删除无碍；活跃 key 全部保留。
            if (THROTTLE.size() > 512) {
                int before = THROTTLE.size();
                for (Map.Entry<String, Long> e : THROTTLE.entrySet()) {
                    Long ts = e.getValue();
                    if (ts == null || now - ts > 60_000L) {
                        THROTTLE.remove(e.getKey());
                    }
                }
                if (THROTTLE.size() > 512) {
                    // 兜底：60s 窗口内仍超 512（极端洪峰）⇒ 才按时间戳近似淘汰一半最旧的
                    THROTTLE.entrySet().stream()
                            .sorted(java.util.Comparator.comparingLong(e -> e.getValue()))
                            .limit(THROTTLE.size() - 512)
                            .map(Map.Entry::getKey)
                            .collect(java.util.stream.Collectors.toList())
                            .forEach(THROTTLE::remove);
                    SilentWatch.count("GuardEvents.throttlePruneHard");
                }
            }
            java.util.concurrent.atomic.AtomicLong sup = SUPPRESSED.remove(key);
            long n = sup == null ? 0L : sup.get();
            report(n > 0L ? msg + "｜（上一个 10s 窗口内同 key 另被抑制 " + n + " 条）" : msg);
        } catch (Throwable ignored) {
        }
    }

    public static List<String> recent(int n) {
        List<String> list = new ArrayList<>();
        int i = 0;
        for (String s : EVENTS) {
            if (i++ >= n) {
                break;
            }
            list.add(s);
        }
        return list;
    }

    public static void clear() {
        EVENTS.clear();
    }
}