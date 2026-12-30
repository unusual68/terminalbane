package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修801】守护耗时统计（学自对手 `TickSourceLocator` 的思路：**先定位再优化**）。
 *
 * <p>背景：修735 那次对手把服务端 tick 拖停 122 秒，我们只有 {@link TickSentry} 能说"停了"，
 * 说不出"是谁停的"。而本工程每 tick 跑着一堆守护（桥轮询、指标采样、存在性巡检…），
 * 谁最贵全靠猜。
 *
 * <p>做法：**只统计、不改变任何执行逻辑**。每个热点用
 * {@code long t0 = System.nanoTime(); ... GuardProfiler.record("名字", System.nanoTime() - t0);}
 * 包一层，`/tb/metrics` 暴露 top N（次数/平均/最大）。
 *
 * <p>成本：一次 {@code nanoTime} + 一次 map get ≈ 几十纳秒；用 ConcurrentHashMap 避免锁。
 */
public final class GuardProfiler {

    /** 单个守护的累计数据。 */
    public static final class Stat {
        public volatile long count;
        public volatile long totalNs;
        public volatile long maxNs;
    }

    private static final Map<String, Stat> MAP = new ConcurrentHashMap<String, Stat>();
    /** 记账开关：关掉后 record 直接返回（诊断期才需要）。 */
    public static volatile boolean enabled = true;

    private GuardProfiler() {
    }

    /** 记一次耗时（纳秒）。 */
    public static void record(String name, long ns) {
        if (!enabled || ns < 0) {
            return;
        }
        Stat s = MAP.get(name);
        if (s == null) {
            s = new Stat();
            Stat prev = MAP.putIfAbsent(name, s);
            if (prev != null) {
                s = prev;
            }
        }
        s.count++;
        s.totalNs += ns;
        // 【修820】同时进全局预算窗口（一处埋点覆盖所有守护）
        try {
            TickBudget.add(ns);
        } catch (Throwable ignored) {
            /* 允许：预算统计失败不影响耗时记录 */
        }
        if (ns > s.maxNs) {
            s.maxNs = ns;
        }
    }

    /** 清空（换局时调；不影响累计版本）。 */
    public static void reset() {
        MAP.clear();
    }

    /** top N 的 JSON（按总耗时降序），字段与 APK 侧对齐。 */
    public static String topJson(int n) {
        StringBuilder sb = new StringBuilder("[");
        java.util.List<Map.Entry<String, Stat>> list =
                new java.util.ArrayList<Map.Entry<String, Stat>>(MAP.entrySet());
        list.sort(new java.util.Comparator<Map.Entry<String, Stat>>() {
            @Override
            public int compare(Map.Entry<String, Stat> a, Map.Entry<String, Stat> b) {
                return Long.compare(b.getValue().totalNs, a.getValue().totalNs);
            }
        });
        int shown = 0;
        for (Map.Entry<String, Stat> e : list) {
            if (shown >= n) {
                break;
            }
            Stat s = e.getValue();
            long avg = s.count > 0 ? s.totalNs / s.count : 0L;
            if (shown > 0) {
                sb.append(',');
            }
            sb.append("{\"name\":\"").append(BaneBridgeCore.jsonEscape(e.getKey()))
                    .append("\",\"count\":").append(s.count)
                    .append(",\"avgUs\":").append(avg / 1000L)
                    .append(",\"maxUs\":").append(s.maxNs / 1000L)
                    .append(",\"totalMs\":").append(s.totalNs / 1_000_000L)
                    .append('}');
            shown++;
        }
        sb.append(']');
        return sb.toString();
    }

    /** 一句话摘要（日志/台账用）。 */
    public static String summary() {
        String json = topJson(3);
        return json.length() > 2 ? json : "[]";
    }
}
