package com.terminalbane.core;

import java.io.File;
import java.io.FileWriter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR86a · 2026-10-24】**一局一行 vs 上一局**（把散在 28 个"自证类"里的数字压成一条可对比的记录）。
 *
 * <p><b>要治的病</b>：本工程有 28 个 `*Ledger / *Trace / *Audit / *Watch / *Pulse` 类，
 * 每个都自带 `line()`，但它们各自为政、**没有一个回答"这一局比上一局好还是坏"**。
 * 结果就是本轮评审遇到的那件事：`lag-ledger.txt` 最后一条停在 10-09，半个月没人看，
 * 而它当时记的 `tick 均 50ms / 峰 262~544ms` 早就该被处理了 —— **没人盯着看的数字等于没有**。
 *
 * <p><b>做法</b>：每 60 秒（且只在服务端）往 `FCL/terminalbane-digest.txt` **追加一行**：
 * <pre>
 *   [1729800000000] 局=3 秒=600 静默=12 热点=EntityPurge 否决=2 补课余=0 卡顿=1 峰=88ms 帧=41 堆=62%
 * </pre>
 * 一行 = 一次快照；**同一局的最后一行**就是这局的结论。工具侧
 * `tools/verify-claims.py` 与 `tools/session-digest.py` 直接读这个文件做 Δ 与断言。
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>只在**服务端 tick**里写（客户端只读，不落盘 ⇒ 不会出现"两份数字打架"）；</li>
 *   <li>文件超过 2000 行整块轮转（保留后 1000 行），防止长期挂机撑爆；</li>
 *   <li>全部 try/catch + 关掉时静默（{@code BaneConfig.sessionDigest}，默认 true）；</li>
 *   <li>写盘失败**只记一次**（磁盘满/无权限时不要每 60 秒刷一行日志）。</li>
 * </ul>
 */
public final class SessionDigest {

    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-digest.txt";
    private static final long INTERVAL_MS = 60000L;
    private static final int MAX_LINES = 2000;
    private static final int KEEP_LINES = 1000;

    /** 快照计数（自证）。 */
    public static final AtomicLong SNAPSHOTS = new AtomicLong();
    /** 写盘失败次数（>0 说明磁盘/权限有问题，自检行里看得见）。 */
    public static final AtomicLong WRITE_FAILS = new AtomicLong();
    /** 当前是第几局（进程内累加：进入世界 +1）。 */
    public static final AtomicLong WORLD_EPOCH = new AtomicLong();
    /** 本局起始 mono 时刻。 */
    private static volatile long sessionStartMs = 0L;
    private static volatile long lastWriteMs = 0L;
    private static volatile boolean failLogged = false;

    private SessionDigest() {
    }

    /** 进入世界时调用（把"这一局"重置）。 */
    public static void beginWorld() {
        try {
            sessionStartMs = TrustedClock.monoMillis();
            lastWriteMs = 0L;
            WORLD_EPOCH.incrementAndGet();
        } catch (Throwable ignored) {
            SilentWatch.note("SessionDigest.begin", ignored);
        }
    }

    /** 服务端 tick 调用（内部 60s 节流）。 */
    public static void tick() {
        try {
            if (!BaneConfig.sessionDigest) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastWriteMs < INTERVAL_MS) {
                return;
            }
            lastWriteMs = now;
            write(now);
        } catch (Throwable ignored) {
            SilentWatch.note("SessionDigest.tick", ignored);
        }
    }

    private static void write(long now) {
        StringBuilder sb = new StringBuilder(160);
        long secs = sessionStartMs > 0L ? Math.max(0L, (now - sessionStartMs) / 1000L) : 0L;
        sb.append('[').append(now).append(']');
        sb.append(" 局=").append(WORLD_EPOCH.get());
        sb.append(" 秒=").append(secs);
        sb.append(" 静默=").append(SilentWatch.count());
        String hot = SilentWatch.topTag();
        sb.append(" 热点=").append(hot == null || hot.isEmpty() ? "-" : hot);
        sb.append(" 否决=").append(SurfaceSelfProof.FLIPS.get());
        sb.append(" 卡顿=").append(LagLedger.spikeCount());
        sb.append(" 峰=").append(LagLedger.peakMs()).append("ms");
        // 【CR87b】均/样本：只加字段、不改旧字段顺序；tools/session-digest.py 对未知字段是忽略的。
        sb.append(" 均=").append(LagLedger.avgMs()).append("ms");
        sb.append(" 样本=").append(LagLedger.sampleCount());
        String top5 = SilentWatch.topTags(5);
        if (top5 != null && !top5.isEmpty()) {
            sb.append(" 静默top5=").append(top5);
        }
        sb.append(" 裁=").append(HealthTakeover.line());
        sb.append(" 链=").append(ChainMatrix.line());
        append(sb);
    }

    private static void append(StringBuilder sb) {
        try {
            File f = new File(PATH);
            boolean fresh = !f.isFile();
            FileWriter w = new FileWriter(f, true);
            try {
                w.write(sb.toString());
                w.write('\n');
            } finally {
                try {
                    w.close();
                } catch (Throwable ignored) {
                    SilentWatch.note("SessionDigest.close", ignored);
                }
            }
            SNAPSHOTS.incrementAndGet();
            if (fresh) {
                GuardEvents.report("会话摘要已开始落盘：" + PATH + "（一局一行，工具侧读它做 Δ）");
            } else {
                rotateIfNeeded();
            }
        } catch (Throwable t) {
            WRITE_FAILS.incrementAndGet();
            if (!failLogged) {
                failLogged = true;
                SilentWatch.note("SessionDigest.write", t);
                GuardEvents.reportThrottled("sessionDigestFail",
                        "会话摘要写盘失败（只报一次，之后只计数）：" + t);
            }
        }
    }

    /** 超过 {@link #MAX_LINES} 行 ⇒ 保留后 {@link #KEEP_LINES} 行。 */
    private static void rotateIfNeeded() {
        try {
            File f = new File(PATH);
            if (!f.isFile() || f.length() < 200L * MAX_LINES) {
                return;   // 粗判：行数不够就别读整个文件（成本优先）
            }
            java.util.List<String> all = java.nio.file.Files.readAllLines(f.toPath());
            if (all.size() <= MAX_LINES) {
                return;
            }
            java.util.List<String> keep = all.subList(all.size() - KEEP_LINES, all.size());
            java.nio.file.Files.write(f.toPath(), keep);
        } catch (Throwable ignored) {
            SilentWatch.note("SessionDigest.rotate", ignored);
        }
    }

    /** 自证行。 */
    public static String line() {
        return "会话摘要=快照" + SNAPSHOTS.get() + "/失败" + WRITE_FAILS.get() + "/局" + WORLD_EPOCH.get();
    }
}
