package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修739】周期防线的「存活自证」总线（出处：2026-11-17 逆向外部模组 2.6 crk 的教训，账本 L-218/L-220）。
 *
 * <p><b>治什么</b>：本项目的防线大多是"每 N tick 扫一遍"，扫到了有计数、扫不到却和"没问题"长得一模一样。
 * 对手模组 2.6 的 5 层验证只被一个 {@code if} 消费——删掉即静默归零；同样的形态在我们这里就是
 * "某个巡检的 tick 调用被摘掉/被异常吞掉"，日志依旧干净。
 *
 * <p><b>判据（交叉核对，单靠自身计数一定会自欺）</b>：
 * <ol>
 *   <li>每个周期防线每轮 {@link #beat(String, long)} 一次（带期望周期）；</li>
 *   <li>{@link #tickHeartbeat()} 由**服务器 tick** 每 tick 打一拍（tick 源）；</li>
 *   <li>守护线程每 3 s 判定：<b>tick 源新鲜</b>（游戏在跑）而**某个防线超过 2 期没打拍** ⇒ 电报「巡检停摆」；</li>
 *   <li>tick 源本身不新鲜（单机暂停/加载/退世界）⇒ **不报**——这就是把"暂停"与"被摘"分开的那一刀。</li>
 * </ol>
 *
 * <p><b>多消费者</b>：停摆电报同时进 ①{@link GuardEvents}（事件页）②{@link #line()}（GuardPulse 心跳行）
 * ③{@code BanePagesExtra} 体检页——任一处被摘，另外两处仍能看见（本类不改任何防线的行为，只做观测）。
 *
 * <p><b>可测性</b>：不引用任何 Minecraft 类型；{@link #checkNow(long)} 接受外部时钟，单测无需线程。
 */
public final class ProbeHeartbeat {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** tick 源的名字（不参与"停摆"判定，只当"游戏在跑"的证据）。 */
    public static final String TICK = "tick";
    /** tick 源的期望周期（服务器 20 tps ⇒ 50 ms；给足 2 s 余量）。 */
    private static final long TICK_PERIOD_MS = 2000L;
    /** 停摆判定倍数：超过 period × 2 没打拍才算停。 */
    private static final long STALL_FACTOR = 2L;
    /** 最短判定窗口（防止 period 写得太小，把一次 GC 当成停摆）。 */
    private static final long MIN_STALL_MS = 4000L;
    /** 电报间隔（防刷屏）。 */
    private static final long REPORT_GAP_MS = 60_000L;
    /** tick 源新鲜度窗口：超过它说明游戏本身没在跑（暂停/加载/退世界）。 */
    private static final long TICK_FRESH_MS = 3000L;

    private static final Map<String, Probe> PROBES = new ConcurrentHashMap<String, Probe>();
    private static final Map<String, Long> LAST_REPORT = new ConcurrentHashMap<String, Long>();
    private static final AtomicLong STALLS = new AtomicLong();
    private static volatile boolean watchdogStarted;

    private ProbeHeartbeat() {
    }

    /** 一条防线的存活记录。 */
    static final class Probe {
        final AtomicLong beats = new AtomicLong();
        volatile long lastMs;
        volatile long periodMs;
    }

    /** 周期防线每轮调用一次：{@code name} 固定、{@code periodMs} 是期望的扫描周期。 */
    public static void beat(String name, long periodMs) {
        beatAt(name, periodMs, TrustedClock.monoMillis());
    }

    /** 打拍（外部时钟；线程与单测共用）。 */
    static void beatAt(String name, long periodMs, long nowMs) {
        if (name == null) {
            return;
        }
        try {
            long now = nowMs;
            Probe p = PROBES.get(name);
            if (p == null) {
                p = new Probe();
                p.periodMs = Math.max(50L, periodMs);
                PROBES.put(name, p);
            }
            p.lastMs = now;
            p.beats.incrementAndGet();
            startWatchdogOnce();
        } catch (Throwable ignored) {
            /* 允许：打拍失败不能连累被观测的防线 */
        }
    }

    /** 服务器 tick 每 tick 调用：这是"游戏在跑"的唯一证据源。 */
    public static void tickHeartbeat() {
        beat(TICK, TICK_PERIOD_MS);
    }

    /**
     * 判定一轮（外部时钟，线程与单测共用）。返回本轮新判定的停摆数。
     * <p>只报"tick 源新鲜、防线不新鲜"的组合：tick 源自己停了（暂停/加载）⇒ 一律不报。
     */
    public static int checkNow(long nowMs) {
        int stalled = 0;
        try {
            Probe tick = PROBES.get(TICK);
            if (tick == null || nowMs - tick.lastMs > TICK_FRESH_MS) {
                return 0;                       // 游戏没在跑：暂停/加载/退世界，不算停摆
            }
            for (Map.Entry<String, Probe> e : PROBES.entrySet()) {
                String name = e.getKey();
                if (TICK.equals(name)) {
                    continue;
                }
                Probe p = e.getValue();
                long limit = Math.max(MIN_STALL_MS, Math.max(50L, p.periodMs) * STALL_FACTOR);
                if (nowMs - p.lastMs <= limit) {
                    continue;
                }
                stalled++;
                STALLS.incrementAndGet();
                Long last = LAST_REPORT.get(name);
                if (last != null && nowMs - last < REPORT_GAP_MS) {
                    continue;
                }
                LAST_REPORT.put(name, nowMs);
                long gap = nowMs - p.lastMs;
                LOG.error("[TerminalBane] 巡检停摆：{} 已 {} ms 没打拍（期望周期 {} ms）", name, gap, p.periodMs);
                GuardEvents.report("巡检停摆：" + name + " 已 " + gap + " ms 未执行（tick 源仍在跑）");
            }
        } catch (Throwable ignored) {
            /* 允许：判定失败不能连累调用它的线程 */
        }
        return stalled;
    }

    private static void startWatchdogOnce() {
        if (watchdogStarted) {
            return;
        }
        synchronized (ProbeHeartbeat.class) {
            if (watchdogStarted) {
                return;
            }
            watchdogStarted = true;
            try {
                Thread t = new Thread(ProbeHeartbeat::watchdogLoop, "terminalbane-probe-heartbeat");
                t.setDaemon(true);
                t.start();
            } catch (Throwable ignored) {
                /* 允许：线程起不来只少一个停摆电报，不影响任何防线 */
            }
        }
    }

    private static void watchdogLoop() {
        while (true) {
            try {
                Thread.sleep(3000L);
            } catch (InterruptedException e) {
                return;
            }
            try {
                checkNow(TrustedClock.monoMillis());
            } catch (Throwable ignored) {
                /* 允许：单轮失败不影响下一轮 */
            }
        }
    }

    /** tick 源是否新鲜（= 游戏真的在跑）。其它"停摆"判定都应先问一句，避免把暂停报成停摆。 */
    public static boolean tickFresh(long nowMs) {
        Probe t = PROBES.get(TICK);
        return t != null && nowMs - t.lastMs <= TICK_FRESH_MS;
    }

    /** 自证行：tick 源状态 + 已登记防线数 + 停摆累计。 */
    public static String line() {
        Probe tick = PROBES.get(TICK);
        boolean alive = tick != null && TrustedClock.monoMillis() - tick.lastMs <= TICK_FRESH_MS;
        return "巡检心跳=tick" + (alive ? "活" : "停") + "/防线" + (PROBES.size() - (tick == null ? 0 : 1))
                + "/停摆" + STALLS.get();
    }

    /** 某条防线是否在期望窗口内（诊断/体检页用）。 */
    public static boolean alive(String name, long nowMs) {
        Probe p = PROBES.get(name);
        if (p == null) {
            return false;
        }
        long limit = Math.max(MIN_STALL_MS, Math.max(50L, p.periodMs) * STALL_FACTOR);
        return nowMs - p.lastMs <= limit;
    }

    /** 单测入口：清空登记与计数（生产不调用）。 */
    static void resetForTest() {
        PROBES.clear();
        LAST_REPORT.clear();
        STALLS.set(0);
        watchdogStarted = false;
    }
}
