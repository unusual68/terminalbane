package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【P1-6】有序变换管线 + 分项计时（借鉴通用做法 的 ORDER_RECOVERY / DEFAULT / FINALIZER
 * 与“逐个 transformer 计时”）。
 *
 * <p>为什么需要：此前只有一个总耗时（修654/修1292），慢类只能知道“这个类总共 80ms”，
 * 分不清慢在拦截前护栏、裁决、改写还是校验。这里把一次 {@code BaneTransformer.transform}
 * 切成有优先级的阶段（ORDER_RECOVERY=-1000 → 决策 → ORDER_DEFAULT=0 改写 → ORDER_FINALIZER=+1000 校验），
 * 用 ThreadLocal 逐段累积；总耗时或某段 ≥50ms 时落一条分项日志，并做乱序检查。
 *
 * <p>纪律：纯观测、绝不影响转换结果；任何异常都吞掉。每线程一个 long[]，类变换结束后 remove。
 */
final class TransformOrder {

    /** 恢复/护栏阶段（最先）。 */
    static final int ORDER_RECOVERY = -1000;
    /** 常规改写阶段。 */
    static final int ORDER_DEFAULT = 0;
    /** 校验/收尾阶段（最后）。 */
    static final int ORDER_FINALIZER = 1000;

    /** 阶段编号（必须按编号递增 mark；乱序会被计数并在 stats 暴露）。 */
    static final int P_PRE = 0;
    static final int P_POLICY = 1;
    static final int P_EDIT = 2;
    static final int P_VERIFY = 3;
    private static final int P_COUNT = 4;
    private static final String[] NAMES = {"拦截前", "裁决", "改写", "校验"};
    private static final long SLOW_MS = 50L;

    private static final ThreadLocal<long[]> TL = new ThreadLocal<long[]>();
    private static final ThreadLocal<Integer> LAST = new ThreadLocal<Integer>();

    private static final AtomicLong CALLS = new AtomicLong();
    private static final AtomicLong SLOW = new AtomicLong();
    private static final AtomicLong OUT_OF_ORDER = new AtomicLong();
    private static final ConcurrentHashMap<String, Long> MAX_STAGE_MS =
            new ConcurrentHashMap<String, Long>();
    private static volatile String LAST_SLOW = "";

    private TransformOrder() {
    }

    static void begin() {
        try {
            long[] a = new long[P_COUNT + 2];
            long now = System.nanoTime();
            a[P_COUNT] = now;       // 起始时间
            a[P_COUNT + 1] = now;   // 上一次 mark 时间
            TL.set(a);
            LAST.set(Integer.valueOf(-1));
        } catch (Throwable ignored) {
            /* 允许：诊断失败不影响转换 */
        }
    }

    /** mark 一个已完成阶段：把距上次 mark 的时间记入 phase，并检查阶段顺序。 */
    static void mark(int phase) {
        try {
            if (phase < 0 || phase >= P_COUNT) {
                return;
            }
            long[] a = TL.get();
            if (a == null) {
                return;
            }
            long now = System.nanoTime();
            long prev = a[P_COUNT + 1];
            a[P_COUNT + 1] = now;
            if (now > prev) {
                a[phase] += now - prev;
            }
            Integer last = LAST.get();
            if (last != null && phase < last.intValue()) {
                OUT_OF_ORDER.incrementAndGet();
            }
            LAST.set(Integer.valueOf(phase));
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 变换结束：统计数据（不记录未 mark 的剩余时间，总耗时由调用方传入）。 */
    static void finish(String slashName, long totalMs) {
        long[] a = TL.get();
        TL.remove();
        LAST.remove();
        if (a == null) {
            return;
        }
        try {
            CALLS.incrementAndGet();
            long maxStage = 0L;
            StringBuilder detail = new StringBuilder();
            for (int i = 0; i < P_COUNT; i++) {
                long ms = a[i] / 1_000_000L;
                if (ms > maxStage) {
                    maxStage = ms;
                }
                noteMax(NAMES[i], ms);
                if (detail.length() > 0) {
                    detail.append('｜');
                }
                detail.append(NAMES[i]).append('=').append(ms).append("ms");
            }
            if (totalMs >= SLOW_MS || maxStage >= SLOW_MS) {
                SLOW.incrementAndGet();
                String name = slashName == null ? "?" : slashName.replace('/', '.');
                int dot = name.lastIndexOf('.');
                String shortName = dot > 0 ? name.substring(dot + 1) : name;
                LAST_SLOW = shortName + "(" + totalMs + "ms)";
                AgentLog.throttled("transformOrder:" + name,
                        "[P1-6 变换分项] " + name + " 总=" + totalMs + "ms｜" + detail);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    private static void noteMax(String stage, long ms) {
        try {
            Long prev = MAX_STAGE_MS.get(stage);
            if (prev == null || ms > prev.longValue()) {
                MAX_STAGE_MS.put(stage, Long.valueOf(ms));
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** stats 落盘行。 */
    static String line() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("调用=").append(CALLS.get())
                    .append("｜慢50ms=").append(SLOW.get())
                    .append("｜乱序=").append(OUT_OF_ORDER.get());
            List<Map.Entry<String, Long>> list =
                    new ArrayList<Map.Entry<String, Long>>(MAX_STAGE_MS.entrySet());
            if (!list.isEmpty()) {
                sb.append("｜阶段最大=");
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(list.get(i).getKey()).append('=')
                            .append(list.get(i).getValue().longValue()).append("ms");
                }
            }
            if (LAST_SLOW.length() > 0) {
                sb.append("｜最近慢=").append(LAST_SLOW);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }
}
