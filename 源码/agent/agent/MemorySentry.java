package com.terminalbane.agent;

/**
 * 【修1108 · 内存哨兵】给「无栈突死」装上定量证据。
 *
 * <p>背景（12-04 21:58 局）：启动 34s 突死（FCL 报 exit=1、无 Java 栈、stderr 空），死前最后动作是
 * 修484 心跳「主落盘失败＋第二落点也失败」。复盘定案：{@code writeOnce} 的 {@code getBytes()}
 * 在堆上分配，堆 OOM 时两落点必然**同时**失败 ⇒ JVM 随后按 {@code -XX:+ExitOnOutOfMemoryError}
 * 静默 _exit(1)。诱因是四个新 mod（某状态模组/混沌凋灵/爱莉希雅/外部模组 全在注入原版类）叠加的
 * 启动期内存峰值——上一局没有这些 mod 就跑完了 14000 类。
 *
 * <p>三件事：
 * <ul>
 * <li>心跳行带 {@code mem=heap=used/max(pct),meta=N M}（LastGasp HB 每 5s 一行 ⇒
 *     死前最后一条心跳就是内存证据）；</li>
 * <li>堆占用 ≥80% 时主动 WARN + 往 hb 落一行（60s 节流，不刷屏）；</li>
 * <li>记录本局峰值与最近采样，供临终遗言（sweepPrevious）把「突死」细化为
 *     「高度疑似堆 OOM」/「内存不紧张 ⇒ 更可能 native/LMK」；并供 BootStallDump 的
 *     全栈快照做内存防线（≥80% 跳过取证，防止取证自己诱发 OOM）。</li>
 * </ul>
 */
public final class MemorySentry {

    /** 最近一次采样的堆占用百分比（volatile：HB 线程/sentry 线程/取证线程三方读）。 */
    private static volatile int lastPct = -1;
    /** 本局堆占用峰值百分比（-1=尚未采样）。 */
    private static volatile int peakPct = -1;
    /** 本局峰值摘要行（临终遗言引用）。 */
    private static volatile String peakLine = "-";
    private static volatile long lastWarnMs;

    private MemorySentry() {
    }

    /**
     * 一行摘要：{@code heap=1234M/2048M(60%),meta=180M}；异常时返回 {@code mem=?}。
     * 每次调用都会刷新 {@link #lastPct} 与峰值记录。
     */
    public static String snapshot() {
        try {
            java.lang.management.MemoryMXBean mx =
                    java.lang.management.ManagementFactory.getMemoryMXBean();
            java.lang.management.MemoryUsage h = mx.getHeapMemoryUsage();
            long used = h.getUsed() >> 20;
            long max = h.getMax() >> 20;
            // 【修1120】★单位错★：旧版 `h.getUsed() * 100 / max` 是「**字节** ÷ **MB**」——
            //   getUsed() 没右移，max 已经右移过 20 位，等于把百分比放大了 2^20 倍。
            //   12-12 局实证 `heap=294M/2024M(15263963%)`：294e6*100/2024 ≈ 1.45e7，正好对上。
            //   后果不止显示难看：① 每次心跳都写一个假数；
            //   ② 全线程栈快照与帧热点都以 `currentPct() >= 80` 为前提 ⇒ **永远为真 ⇒ 永远跳过取证**，
            //      这就是"13 秒卡顿从来没有栈"和"帧热点 轮=0｜采样=0"的真正原因；
            //   ③ 临终遗言据此把正常的一局判成"高度疑似堆 OOM"（当时实际只有 48%）。
            //   现在两侧都用 MB，且用 long 运算避免 used 很大时 int 溢出。
            int pct = max > 0L ? (int) Math.min(100L, used * 100L / max) : -1;
            lastPct = pct;
            if (pct > peakPct) {
                peakPct = pct;
                peakLine = "heap=" + used + "M/" + max + "M(" + pct + "%)";
            }
            long meta = metaspaceUsed();
            return "heap=" + used + "M/" + max + "M(" + pct + "%)"
                    + (meta > 0 ? ",meta=" + meta + "M" : "");
        } catch (Throwable t) {
            return "mem=?";
        }
    }

    /** 最近一次采样的堆占用百分比（-1=未采样）。 */
    public static int currentPct() {
        return lastPct;
    }

    /** 本局堆占用峰值百分比（-1=未采样）。 */
    public static int peakPct() {
        return peakPct;
    }

    /** 本局峰值摘要行（临终遗言引用）。 */
    public static String peakLine() {
        return peakLine;
    }

    /** Metaspace 已用 MB（拿不到返回 -1）。 */
    private static long metaspaceUsed() {
        try {
            for (java.lang.management.MemoryPoolMXBean p
                    : java.lang.management.ManagementFactory.getMemoryPoolMXBeans()) {
                if (p.getName() != null && p.getName().contains("Metaspace")) {
                    java.lang.management.MemoryUsage u = p.getUsage();
                    return u == null ? -1L : (u.getUsed() >> 20);
                }
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    /** premain 早期接线：daemon 线程每 10s 采样；≥80% 报警（60s 节流）并落 hb 一行。 */
    public static void start() {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(10000L);
                        } catch (InterruptedException ie) {
                            return;
                        }
                        String s = snapshot();
                        int pct = lastPct;
                        if (pct >= 80) {
                            long now = TrustedClock.monoMillis();
                            if (now - lastWarnMs >= 60000L) {
                                lastWarnMs = now;
                                AgentLog.warn("[修1108 内存哨兵] 堆占用 " + s
                                        + " ≥80% ⇒ OOM 风险（ExitOnOutOfMemoryError 会无栈退出，落盘会双双失败）");
                                try {
                                    LastGasp.note("MEM " + s + " pct=" + pct + "（≥80%）");
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            }, "tb-memsentry");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修1108 内存哨兵] 已接线：10s 采样堆/Metaspace，≥80% 报警；心跳行带 mem=");
        } catch (Throwable ignored) {
        }
    }
}
