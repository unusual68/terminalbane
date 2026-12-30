package com.terminalbane.core;

/**
 * 【修899 · 车B/A1】**命中来源账本**。
 *
 * <p>为什么：右键/左键一共有五条命中路（近扫 / 远扫 / 兜底全扫 / 视线扇形 / 服务端瞄准），
 * 出了"打不死"只能从聊天栏猜是哪条路没中。这里给每条路一个计数器 + 最近一次命中的目标，
 * 每 60 秒打一行，配合 {@link KillRecheck} 就能回答"这一刀走哪条路、成没成功"。
 */
public final class HitLedger {

    public enum Path {
        NEAR("近扫"),
        FAR("远扫"),
        FULL_SCAN("兜底全扫"),
        SWEEP("视线扇形"),
        AIM("服务端瞄准"),
        LEFT_CLICK("左键");

        public final String label;

        Path(String label) {
            this.label = label;
        }
    }

    private static final java.util.concurrent.atomic.AtomicLong[] HITS =
            new java.util.concurrent.atomic.AtomicLong[Path.values().length];
    private static final java.util.concurrent.atomic.AtomicLong[] MISS =
            new java.util.concurrent.atomic.AtomicLong[Path.values().length];
    private static volatile String last = "-";

    static {
        for (int i = 0; i < HITS.length; i++) {
            HITS[i] = new java.util.concurrent.atomic.AtomicLong();
            MISS[i] = new java.util.concurrent.atomic.AtomicLong();
        }
    }

    private HitLedger() {
    }

    /** 记一次命中（n = 本轮该路打掉几个）。 */
    public static void hit(Path path, int n) {
        try {
            if (path == null) {
                return;
            }
            if (n > 0) {
                HITS[path.ordinal()].addAndGet(n);
                last = path.label + "×" + n;
            } else {
                MISS[path.ordinal()].incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("HitLedger.hit", t);
        }
    }

    /** 记一次"这条路口径没命中"（用于统计空跑率）。 */
    public static void miss(Path path) {
        hit(path, 0);
    }

    /** 一行自证（进 60 秒汇总）。 */
    public static String line() {
        StringBuilder sb = new StringBuilder("命中来源");
        for (Path p : Path.values()) {
            sb.append('｜').append(p.label).append('=')
                    .append(HITS[p.ordinal()].get()).append('/').append(MISS[p.ordinal()].get());
        }
        sb.append("｜末次=").append(last);
        return sb.toString();
    }
}
