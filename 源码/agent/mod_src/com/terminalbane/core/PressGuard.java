package com.terminalbane.core;

/**
 * 【修626-CS25 · 2026-10-13】**内存压力自保**。
 *
 * <p><b>事故链（实证）</b>：2026-10-13 09:18 FCL 进程在"建世界 46%"处**无 Java 崩溃地猝死**，
 * 系统日志紧跟一串
 * {@code am_kill … MiuiMemoryService(recent-provider)}（MIUI 内存回收扫荡），
 * 且设备总内存只有 **5.4 GB** 而 JVM 是 {@code -Xms2560m -Xmx2560m}（启动即占 2.5 GB）。
 *
 * <p><b>本类做什么</b>：当**堆占用 ≥ 阈值**（默认 80%）时，进入"自保档"一段时间（默认 60 秒）：
 * 我方**纯观测类**工作（帧热点采样、线程技术扫描、线程池巡检）自动让路，
 * 把 CPU 与**分配**还给游戏本身——它们都是"可暂停而不影响任何攻防判定"的。
 *
 * <p>不暂停的东西：所有拦截/保护判定（它们不产生持续分配），以及低帧抓栈（取证价值高于其成本）。
 */
public final class PressGuard {

    /** 堆占用阈值（%）：≥ 它即进入自保档。 */
    private static final long HEAP_PCT = 70L;   // 【修626-CS28】80 → 70：实测一局峰值 77% 却没触发（阈值过高）

    /** 自保档持续时长。 */
    private static final long HOLD_MS = 60_000L;

    private static volatile long untilMs = 0L;
    private static volatile long lastLogMs = 0L;

    private PressGuard() {
    }

    /** 由台账（每 5 秒一次）调用：堆高则进入/续期自保档。 */
    public static void observe(long heapPercent) {
        try {
            if (heapPercent < 0 || heapPercent < HEAP_PCT) {
                return;
            }
            long now = TrustedClock.monoMillis();
            boolean wasActive = now < untilMs;
            untilMs = now + HOLD_MS;
            if (!wasActive && now - lastLogMs > 30_000L) {
                lastLogMs = now;
                try {
                    ActionLedger.record("pressGuard",
                            "内存自保档：堆 " + heapPercent + "% ≥ " + HEAP_PCT + "% ⇒ 暂停我方纯观测 60 秒"
                                    + "（帧热点采样/线程技术扫描/线程池巡检；拦截判定不受影响）");
                } catch (Throwable ignored) {
                    /* 允许：台账写不了也不影响自保本身 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许：自保判定异常时按"不暂停"处理（绝不因观测逻辑影响游戏） */
        }
    }

    /** 是否处于自保档（纯观测类工作应据此让路）。 */
    public static boolean active() {
        return TrustedClock.monoMillis() < untilMs;
    }

    /** 供自证/台账显示。 */
    public static String summary() {
        return active() ? "自保档=开（堆高）" : "自保档=关";
    }
}
