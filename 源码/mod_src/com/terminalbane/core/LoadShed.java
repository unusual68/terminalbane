package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修468 · 资源战之一：内存降载闸（mod 侧）】。
 *
 * <p>实证（2026-09-27 18:01）：堆 **98%**（上限 2048MB）→ 进程随后被系统杀。
 * 本闸把"扛不住就死"改成"扛不住就降载"：
 * <ul>
 *   <li>{@code used/max ≥ 0.90} ⇒ 进入降载态；{@code < 0.80} 持续 ≥60s ⇒ 退出；</li>
 *   <li>降载态下 mod 侧**跳过高开销巡检**（服务表扫 jar、mixin 清点、方法哨兵、静态字段哨兵、区块哨兵），
 *       并把"总清哨兵"的实体遍历周期从 3s 放大到 15s；</li>
 *   <li>核心链（服务端 tick 心跳、链矩阵、静默杀）**不受影响**（它们本身就是保命链）。</li>
 * </ul>
 */
public final class LoadShed {

    private static final double HIGH = 0.90D;
    private static final double LOW = 0.80D;
    private static final long MIN_SHED_MS = 60000L;
    private static final long CHECK_MS = 15000L;
    private static final long MULT = 4L;

    /** 进入降载态次数。 */
    public static final AtomicLong SHEDS = new AtomicLong();
    /** 因降载被跳过的巡检次数。 */
    public static final AtomicLong SKIPPED = new AtomicLong();
    /** 自检轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static volatile boolean shed = false;
    private static volatile long shedStart = 0L;
    private static volatile long lastCheck = 0L;
    private static volatile int lastPct = -1;
    /** 【2026-10-21】tick 卡顿触发的短时降载截止时刻。 */
    private static volatile long tickShedUntil = 0L;
    private static final AtomicLong TICK_SHEDS = new AtomicLong();

    private LoadShed() {
    }

    /** 当前堆使用百分比（0-100；拿不到 -1）。 */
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

    /** 是否降载态（15s 自检）。 */
    public static boolean active() {
        try {
            // 【车45DK · 修582】总开关：关掉 ⇒ 永不降载（已在降载态则立即退出）
            if (!BaneConfig.loadShedEnabled) {
                if (shed) {
                    shed = false;
                }
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now < tickShedUntil) {
                return true;
            }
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
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [修468 内存降载] 堆已用 {}%（≥90%）⇒ **进入降载**：跳过高开销巡检（服务表/mixin/方法/字段/区块），"
                                + "实体遍历 3s→15s；核心链不受影响（累计 {} 次）",
                        pct, SHEDS.get());
            } else if (shed && ratio < LOW && now - shedStart > MIN_SHED_MS) {
                shed = false;
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                        "[TerminalBane] [修468 内存降载] 堆回落到 {}%（<80%）⇒ 退出降载，恢复正常巡检", pct);
            }
        } catch (Throwable ignored) {
        }
        return shed;
    }

    /**
     * 【2026-10-21】tick 卡顿 >1s ⇒ 进入 15s 短时降载。
     * <p>这是硬预算的一部分：卡顿期间不开新的高开销巡检/重活，先让服务端追上。
     */
    public static void noteTickLag(long gapMs) {
        try {
            if (!BaneConfig.loadShedEnabled || gapMs < 1000L) {
                return;
            }
            tickShedUntil = TrustedClock.monoMillis() + 15000L;
            TICK_SHEDS.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.count("LoadShed.noteTickLag", t);
        }
    }

    /** 记一次"因降载跳过"。 */
    public static void noteSkip() {
        SKIPPED.incrementAndGet();
    }

    /** 周期放大。 */
    public static long period(long base) {
        try {
            return active() ? base * MULT : base;
        } catch (Throwable t) {
            return base;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "内存降载=" + (shed ? "降载中" : "常态") + "/堆" + lastPct + "%/进" + SHEDS.get()
                + "/卡顿降载" + TICK_SHEDS.get() + "/跳" + SKIPPED.get();
    }
}