package com.terminalbane.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修814】事件流（增量拉取，补"mod → APK 无推送"的缺口）。
 *
 * <p>问题：桥的 16 个端点全是**被动应答**，APK 只能每 3 秒拉一次全量 `state`；
 * 事件发生在轮询间隙且已恢复的话，APK 永远看不到。
 *
 * <p>做法：一个**环形缓冲**（最多 {@link #CAP} 条）+ 自增序号。
 * APK 带 `since=<上次序号>` 来问，只返回增量；序号不连续说明被冲掉过（返回 `lost` 数）。
 *
 * <p>埋点方式很关键：不逐个改调用点，而是让 {@link ActionLedger#record} 镜像一份进来——
 * 台账本来就是"所有值得记的事"的统一入口，镜像它等于**零遗漏**覆盖所有既有点位。
 */
public final class EventStream {

    /** 环形缓冲容量。 */
    public static final int CAP = 240;

    /** 单条事件。 */
    public static final class Event {
        public final long seq;
        public final long ts;
        public final String tag;
        public final String detail;

        Event(long seq, long ts, String tag, String detail) {
            this.seq = seq;
            this.ts = ts;
            this.tag = tag;
            this.detail = detail;
        }
    }

    private static final Deque<Event> BUF = new ArrayDeque<Event>(CAP);
    private static final AtomicLong SEQ = new AtomicLong();

    private EventStream() {
    }

    /** 记一条（由 ActionLedger 镜像调用）。 */
    public static void push(String tag, String detail) {
        try {
            long seq = SEQ.incrementAndGet();
            Event e = new Event(seq, System.currentTimeMillis(), tag, detail);
            synchronized (BUF) {
                if (BUF.size() >= CAP) {
                    BUF.pollFirst();
                }
                BUF.addLast(e);
            }
        } catch (Throwable t) {
            SilentWatch.note("EventStream.push", t);
        }
    }

    /** 当前序号（APK 首次拉取时用它做起点）。 */
    public static long seq() {
        return SEQ.get();
    }

    /**
     * 取增量 JSON。
     *
     * @param since 上次拿到的序号；0 = 从头（只给缓冲里现存的）
     */
    public static String sinceJson(long since) {
        StringBuilder sb = new StringBuilder();
        long lost = 0;
        long newest = SEQ.get();
        synchronized (BUF) {
            long firstSeq = BUF.isEmpty() ? newest : BUF.peekFirst().seq;
            if (since > 0 && since + 1 < firstSeq) {
                lost = firstSeq - since - 1;   // 中间被环形缓冲冲掉了
            }
            sb.append("{\"ok\":true,\"seq\":").append(newest).append(",\"lost\":").append(lost)
                    .append(",\"items\":[");
            boolean first = true;
            for (Event e : BUF) {
                if (e.seq <= since) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append("{\"seq\":").append(e.seq)
                        .append(",\"ts\":").append(e.ts)
                        .append(",\"tag\":\"").append(BaneBridgeCore.jsonEscape(e.tag)).append('"')
                        .append(",\"detail\":\"").append(BaneBridgeCore.jsonEscape(
                                e.detail == null ? "" : (e.detail.length() > 200
                                        ? e.detail.substring(0, 200) : e.detail))).append('"')
                        .append('}');
            }
            sb.append("]}");
        }
        return sb.toString();
    }

    /** 按 tag 聚合（top N），给 session 摘要用。 */
    public static String countByTagJson(int topN) {
        StringBuilder sb = new StringBuilder("[");
        try {
            java.util.Map<String, Integer> counts = new java.util.HashMap<String, Integer>();
            synchronized (BUF) {
                for (Event e : BUF) {
                    String k = e.tag == null ? "-" : e.tag;
                    Integer c = counts.get(k);
                    counts.put(k, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
                }
            }
            java.util.List<java.util.Map.Entry<String, Integer>> list =
                    new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(counts.entrySet());
            list.sort(new java.util.Comparator<java.util.Map.Entry<String, Integer>>() {
                @Override
                public int compare(java.util.Map.Entry<String, Integer> a,
                                   java.util.Map.Entry<String, Integer> b) {
                    return b.getValue().compareTo(a.getValue());
                }
            });
            int n = 0;
            for (java.util.Map.Entry<String, Integer> e : list) {
                if (n >= topN) {
                    break;
                }
                if (n > 0) {
                    sb.append(',');
                }
                sb.append("{\"tag\":\"").append(BaneBridgeCore.jsonEscape(e.getKey()))
                        .append("\",\"n\":").append(e.getValue()).append('}');
                n++;
            }
        } catch (Throwable t) {
            SilentWatch.note("EventStream.countByTag", t);
        }
        sb.append(']');
        return sb.toString();
    }

    /** 一行状态。 */
    public static String line() {
        synchronized (BUF) {
            return "事件流 " + BUF.size() + "/" + CAP + " ｜ 序号 " + SEQ.get();
        }
    }
}
