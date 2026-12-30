package com.terminalbane.agent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修468 · 资源战之一：内存降载闸（agent 侧）】。
 *
 * <p>实战实证（2026-09-27 18:01）：对手 coremod 层全开 + 我们高频对抗（`自我基线` 264 次、一次**全量还原
 * retransform 112 个类**、反注入还原）⇒ **堆 98%（上限 2048MB）** ⇒ 进程随后被系统杀掉。
 *
 * <p>本闸把"扛不住就死"改成"扛不住就**降载**"（结构判据，只看 JVM 自己的数字）：
 * <ul>
 *   <li>{@code used/max ≥ 0.90} ⇒ 进入**降载态**（{@link #active()} 为 true）；</li>
 *   <li>{@code used/max < 0.80} 且已持续 ≥60s ⇒ 退出降载态；</li>
 *   <li>降载态下：{@link #period(long)} 把各周期链的节流**放大 {@link #MULT} 倍**（默认 4×），
 *       让"非必要巡检"先让路，把 CPU/内存留给核心（心跳、StormGate、自救）。</li>
 * </ul>
 * 只读 JVM 数字；每 15s 自检一次（任何调用者都可安全调 {@link #active()}）。
 */
public final class LoadShed {

    /** 进入降载阈值。 */
    private static final double HIGH = 0.90D;
    /** 退出降载阈值。 */
    private static final double LOW = 0.80D;
    /** 降载态最短暂停（毫秒）。 */
    private static final long MIN_SHED_MS = 60000L;
    /** 自检间隔。 */
    private static final long CHECK_MS = 15000L;
    /** 周期放大倍数。 */
    private static final long MULT = 4L;

    /** 进入降载态次数。 */
    public static final AtomicLong SHEDS = new AtomicLong();
    /** 自检轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static volatile boolean shed = false;
    private static volatile long shedStart = 0L;
    private static volatile long lastCheck = 0L;
    private static volatile int lastPct = -1;

    private LoadShed() {
    }

    /** 当前堆使用百分比（0-100；拿不到返回 -1）。 */
    public static int heapPct() {
        try {
            Runtime r = Runtime.getRuntime();
            long max = r.maxMemory();
            long used = r.totalMemory() - r.freeMemory();
            if (max <= 0L) {
                return -1;
            }
            return (int) (used * 100L / max);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 是否处于降载态（内部按 15s 自检）。 */
    public static boolean active() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < CHECK_MS) {
                return shed;
            }
            lastCheck = now;
            ROUNDS.incrementAndGet();
            int pct = heapPct();
            lastPct = pct;
            if (pct < 0) {
                return shed;
            }
            double ratio = pct / 100.0D;
            if (!shed && ratio >= HIGH) {
                shed = true;
                shedStart = now;
                SHEDS.incrementAndGet();
                AgentLog.warn("[修468 内存降载] 堆已用 " + pct + "%（≥90%）⇒ **进入降载**："
                        + "非必要巡检周期放大 " + MULT + "×，把资源让给核心链（累计 " + SHEDS.get() + " 次）");
            } else if (shed && ratio < LOW && now - shedStart > MIN_SHED_MS) {
                shed = false;
                AgentLog.info("[修468 内存降载] 堆回落到 " + pct + "%（<80%）⇒ 退出降载，恢复正常周期");
            }
        } catch (Throwable ignored) {
        }
        return shed;
    }

    /** 周期放大：降载态返回 base×MULT，否则 base。 */
    public static long period(long base) {
        try {
            return active() ? base * MULT : base;
        } catch (Throwable t) {
            return base;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "内存降载=" + (shed ? "降载中" : "常态") + "/堆" + lastPct + "%/进" + SHEDS.get() + "/巡" + ROUNDS.get();
    }
}