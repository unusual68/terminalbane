package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EM · 修602】<b>资源战 QoS 二期</b>——按“巡检簇总耗时”自动降非核心巡检。
 *
 * <p>①<b>保命核心集（显式清单）</b>：同步槽（SyncSlots）／血条闸（BossBarGate）／收包闸（ServerPacketGate）／
 * 直包闸（ClientDirectGate）／心跳（GuardTicker.lastTickMs）／神躯（HolderWard）——降载与让路期<b>照跑</b>
 * （对应本类不门控：心跳、链矩阵、静默杀哨兵、同步钉、伤害记账、反制链、跨局、配置防改、剑NBT、NaN、规则/属性守护）。
 *
 * <p>② <b>耗时度量＋自动降载</b>：{@link #begin()}/{@link #end(long)} 包住 GuardTicker 巡检簇（总耗时）；
 * {@link #note(String, long)} 逐项 nanoTime；每 60s 台账 TOP5；总耗时连续 3 拍 &gt;80ms ⇒ 降非核心
 * （{@link #active()}），回落 &lt;30ms 持续 60s ⇒ 恢复；自证 {@code QoS=降N/回M}。
 *
 * <p>③ <b>对手侧优先降</b>：告警期渲染哑火周期 1s→250ms（见 {@code InCaseRendererMute}）。
 *
 * <p>逃生闸：{@code qosAuto}（本类）＋{@code loadShedEnabled}（内存降载闸）。
 */
public final class Qos {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 保命核心集（文档化显式清单；永不 skip）。 */
    public static final String[] CORE = {
            "同步槽", "血条闸", "收包闸", "直包闸", "心跳", "神躯"};

    public static final AtomicLong SHEDS = new AtomicLong();
    public static final AtomicLong RECOVS = new AtomicLong();
    public static final AtomicLong SKIPPED = new AtomicLong();

    private static volatile boolean shed;
    private static volatile int badStreak;
    private static volatile long goodSince;
    private static volatile long lastTopMs;
    private static volatile double lastTotalMs;

    private static final ConcurrentHashMap<String, long[]> ACC = new ConcurrentHashMap<String, long[]>();

    private Qos() {
    }

    /** 本拍耗时开测（System.nanoTime）。 */
    public static long begin() {
        return System.nanoTime();
    }

    /** 本拍耗时结算（超阈判定 + TOP5 台账）。 */
    public static void end(long t0) {
        try {
            // 【修603】调用者验证：只认本域（拦“外部伪造耗时把 QoS 逼进降载态”）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.Qos")) {
                return;
            }
            double ms = (System.nanoTime() - t0) / 1_000_000.0D;
            frame(ms);
        } catch (Throwable ignored) {
        }
    }

    /** 单项耗时采样（name=巡检名）。 */
    public static void note(String name, long t0) {
        try {
            double ms = (System.nanoTime() - t0) / 1_000_000.0D;
            long[] a = ACC.get(name);
            if (a == null) {
                a = new long[2];
                long[] prev = ACC.putIfAbsent(name, a);
                if (prev != null) {
                    a = prev;
                }
            }
            synchronized (a) {
                a[0] += (long) ms;
                a[1]++;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void frame(double ms) {
        try {
            lastTotalMs = ms;
            long now = TrustedClock.monoMillis();
            if (ms > 80.0D) {
                badStreak++;
            } else {
                badStreak = 0;
            }
            if (!shed && badStreak >= 3) {
                shed = true;
                goodSince = 0L;
                SHEDS.incrementAndGet();
                LOG.warn("[TerminalBane] [车45EM QoS] 巡检簇总耗时连续 3 拍 >80ms（最近 {}ms）⇒ 降非核心巡检；"
                        + "保命核心集照跑；对手侧渲染哑火周期 1s→250ms（累计 {} 次）", (long) ms, SHEDS.get());
            } else if (shed) {
                if (ms < 30.0D) {
                    if (goodSince == 0L) {
                        goodSince = now;
                    } else if (now - goodSince > 60000L) {
                        shed = false;
                        goodSince = 0L;
                        RECOVS.incrementAndGet();
                        LOG.info("[TerminalBane] [车45EM QoS] 总耗时回落 <30ms 持续 60s ⇒ 退出降载，恢复全量巡检");
                    }
                } else {
                    goodSince = 0L;
                }
            }
            // TOP5（每 60s 一条）
            if (now - lastTopMs > 60000L && !ACC.isEmpty()) {
                lastTopMs = now;
                java.util.List<java.util.Map.Entry<String, long[]>> list =
                        new java.util.ArrayList<java.util.Map.Entry<String, long[]>>(ACC.entrySet());
                list.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < list.size() && i < 5; i++) {
                    if (i > 0) {
                        sb.append('｜');
                    }
                    long[] v = list.get(i).getValue();
                    sb.append(list.get(i).getKey()).append('=').append(v[0] / Math.max(1L, v[1])).append("ms(峰").append(v[0]).append(')');
                }
                ACC.clear();
                LOG.info("[TerminalBane] [车45EM QoS]耗时TOP5（60s）: {}", sb);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 是否处于自动降载。逃生闸：qosAuto / loadShedEnabled。 */
    public static boolean active() {
        try {
            if (!BaneConfig.qosAuto || !BaneConfig.loadShedEnabled) {
                if (shed) {
                    shed = false;
                }
                return false;
            }
            return shed;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 降载或隐忍期（“安静档”）：非核心巡检一律让路。 */
    public static boolean quiet() {
        try {
            return active() || StealthMode.active();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 记一次“因降载/隐忍跳过”。 */
    public static void noteSkip() {
        SKIPPED.incrementAndGet();
    }

    /** 自证行片段。 */
    public static String line() {
        return "QoS=降" + SHEDS.get() + "/回" + RECOVS.get() + "/跳" + SKIPPED.get()
                + "(" + (shed ? "降中" : "常") + "顶" + (long) lastTotalMs + "ms)";
    }
}
