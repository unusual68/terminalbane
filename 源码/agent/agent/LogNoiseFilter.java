package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** 【修513 · 车45I】对手日志降噪层：把对手的**循环刷屏行**「匹配即丢打印、只累加计数」。
 *
 *  <p><b>为什么需要它</b>：第45F 那局外部模组的 `gate transform 异常(放行原字节)` 一度刷到 **14285 行**
 *  （`NoClassDefFoundError: …/gate/SelfProof`），`[外部防护日志]` 也是一路刷；这些行
 *  ① 把 FCL 的 stdout 日志顶爆（单局 15986 行、12MB+），② 拖慢 I/O，③ 把真正的判据行淹掉。
 *
 *  <p><b>手法</b>：在 agent premain 极早期（log4j 初始化之前）把 `System.out/err` 换成过滤流：
 *  按 `\n` 切行 → 命中 {@link #DROP} 任一片段的行**不写出**、只给该片段计数；其余行原样透传；
 *  每 {@link #SUMMARY_MS} 毫秒（默认 30s）由 {@link AgentLog} 出一条汇总行，并在 JVM 退出时补一条终版。
 *
 *  <p><b>安全边界</b>：① 只丢「对手刷屏片段」，绝不丢异常/崩溃判据行（`An error occurred building event handler`、
 *  `Could not find parent`、`crash report` 等一律保留）；② 我方日志照旧；③ 全部包在 try/catch 里，
 *  任何一步失败都退回原流，绝不影响游戏启动。
 *
 *  <p><b>开关</b>：`-Dtb.noiseFilter=0` 关闭；`-Dtb.noiseSummaryMs=30000` 调汇总周期。
 */
public final class LogNoiseFilter {

    /** 是否启用（默认开）。 */
    public static final boolean ENABLED = !"0".equals(System.getProperty("tb.noiseFilter", "1"));

    /** 汇总周期。 */
    private static final long SUMMARY_MS = Long.getLong("tb.noiseSummaryMs", 30000L).longValue();

    /** 命中即丢的片段（宁少勿错：只列“每局成千上万次”的对手刷屏行）。 */
    private static final String[] DROP = new String[]{
    };

    private static final Map<String, AtomicInteger> COUNTS = new LinkedHashMap<String, AtomicInteger>();
    private static final AtomicInteger TOTAL = new AtomicInteger();
    private static volatile boolean started = false;
    private static volatile long lastSummary = TrustedClock.monoMillis();

    private LogNoiseFilter() {
    }

    /** 接线（幂等；premain 极早期调用）。 */
    public static void start() {
        if (started || !ENABLED) {
            return;
        }
        started = true;
        try {
            System.setOut(new PrintStream(new FilterOut(System.out), true, "UTF-8"));
        } catch (Throwable ignored) {
        }
        try {
            System.setErr(new PrintStream(new FilterOut(System.err), true, "UTF-8"));
        } catch (Throwable ignored) {
        }
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                public void run() {
                    summary(true);
                }
            }, "tb-noise-final"));
        } catch (Throwable ignored) {
        }
        AgentLog.info("[修513 降噪] 已接线：对手刷屏行匹配即丢打印、只计数（每 "
                + (SUMMARY_MS / 1000L) + "s 出汇总；-Dtb.noiseFilter=0 可关）");
    }

    /** 命中即丢并计数。 */
    private static boolean shouldDrop(String line) {
        for (int i = 0; i < DROP.length; i++) {
            if (line.indexOf(DROP[i]) >= 0) {
                AtomicInteger c = COUNTS.get(DROP[i]);
                if (c == null) {
                    synchronized (COUNTS) {
                        c = COUNTS.get(DROP[i]);
                        if (c == null) {
                            c = new AtomicInteger();
                            COUNTS.put(DROP[i], c);
                        }
                    }
                }
                c.incrementAndGet();
                TOTAL.incrementAndGet();
                return true;
            }
        }
        return false;
    }

    /** 周期/终版汇总（由过滤流空闲时与 shutdown hook 触发）。 */
    private static void summary(boolean force) {
        long now = TrustedClock.monoMillis();
        if (!force && now - lastSummary < SUMMARY_MS) {
            return;
        }
        lastSummary = now;
        int t = TOTAL.get();
        if (t == 0) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        synchronized (COUNTS) {
            for (Map.Entry<String, AtomicInteger> e : COUNTS.entrySet()) {
                if (sb.length() > 0) {
                    sb.append("｜");
                }
                sb.append(e.getKey()).append('=').append(e.getValue().get());
            }
        }
        try {
            AgentLog.info("[修513 降噪] 已吞对手刷屏 " + t + " 行：" + sb);
        } catch (Throwable ignored) {
        }
    }

    /** 过滤输出流：按行判定；丢行只计数，其余原样写出。 */
    private static final class FilterOut extends OutputStream {

        private final OutputStream orig;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream(512);

        FilterOut(OutputStream orig) {
            this.orig = orig;
        }

        @Override
        public void write(int b) throws java.io.IOException {
            buf.write(b);
            if (b == '\n') {
                flushLine();
            } else if (buf.size() > 8192) {
                // 超长行（无换行）直接透传，防内存膨胀
                buf.writeTo(orig);
                buf.reset();
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws java.io.IOException {
            if (len <= 0) return;
            if (off < 0 || off > b.length - len) {
                // 非法区间保留原先的部分写入与抛错位置。
                for (int i = 0; i < len; i++) write(b[off + i] & 0xFF);
                return;
            }
            int end = off + len;
            while (off < end) {
                // 每段只进一次 ByteArrayOutputStream 的同步写。第 8193 字节
                // 恰好是换行时仍按普通行处理（含 flush），否则走超长行透传。
                int stop = off + Math.min(end - off, Math.max(1, 8193 - buf.size()));
                int pos = off;
                while (pos < stop && b[pos] != '\n') pos++;
                boolean newline = pos < stop;
                if (newline) pos++;
                buf.write(b, off, pos - off);
                off = pos;
                if (newline) {
                    flushLine();
                } else if (buf.size() > 8192) {
                    buf.writeTo(orig);
                    buf.reset();
                }
            }
        }

        @Override
        public void flush() throws java.io.IOException {
            if (buf.size() > 0) {
                flushLine();
            }
            orig.flush();
        }

        private void flushLine() throws java.io.IOException {
            byte[] raw = buf.toByteArray();
            buf.reset();
            if (DROP.length != 0) {
                String line;
                try {
                    line = new String(raw, "UTF-8");
                } catch (Throwable t) {
                    line = "";
                }
                if (shouldDrop(line)) {
                    summary(false);
                    return;
                }
            }
            orig.write(raw);
            orig.flush();
        }
    }
}