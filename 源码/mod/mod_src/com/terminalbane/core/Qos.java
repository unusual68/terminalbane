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

    /** 本拍耗时开测（System.nanoTime）。public 入口，外部可调但 end 会做来源校验。 */
    public static long begin() {
        return System.nanoTime();
    }

    /**
     * 【perf653】内部热路径开测：与 {@link #begin()} 同为 nanoTime，但配套的
     * {@link #endInternal(long)} 不再每 tick 走 {@link CallerGuard} 的整栈采集。
     * <p>包级私有 = 调用者只能是 {@code com.terminalbane.core} 本域；外部 mod 无法从
     * 自己的包直接调用（除非已能往我方包里塞类，那已越过所有防线）。公开 API
     * {@link #begin()}/{@link #end(long)} 的来源校验原样保留，安全语义不变。
     */
    static long beginInternal() {
        return System.nanoTime();
    }

    /** 本拍耗时结算（超阈判定 + TOP5 台账）。public 入口保留【修603】来源校验。 */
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

    /**
     * 【perf653】内部热路径结算：GuardTicker 每 tick 调用，**不做**来源校验。
     * <p>为什么可以省：调用点是包内编译期固定的 {@code GuardTicker.tick}，不是反射/事件入口；
     * 外部伪造走的是 public {@link #end(long)}，那条路径仍会抓栈拒绝。
     * <p>改前成本：每 tick 一次 StackWalker 全栈采集 + 全部帧对象分配（本机 30 帧实测
     * ~10µs/次，20 tick/s ⇒ 约 0.2ms/s，且每次约 2–3KB 短命对象）；改后只有一次 nanoTime 相减。
     */
    static void endInternal(long t0) {
        try {
            frame((System.nanoTime() - t0) / 1_000_000.0D);
        } catch (Throwable ignored) {
            /* 允许：计时快路径失败只丢一次采样，绝不反过来影响 tick 主链 */
        }
    }

    /** 单项耗时采样（name=巡检名）。 */
    public static void note(String name, long t0) {
        try {
            double ms = (System.nanoTime() - t0) / 1_000_000.0D;
            long[] a = ACC.get(name);
            if (a == null) {
                a = new long[3];
                long[] prev = ACC.putIfAbsent(name, a);
                if (prev != null) {
                    a = prev;
                }
            }
            synchronized (a) {
                long sample = (long) ms;
                a[0] += sample;
                a[1]++;
                if (sample > a[2]) {
                    a[2] = sample;
                }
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
                    sb.append(list.get(i).getKey()).append('=').append(v[0] / Math.max(1L, v[1]))
                            .append("ms(合计").append(v[0]).append("/峰").append(v[2]).append(')');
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

    /**
     * 【修1127 · 2026-12-09】慢 tick 自我退让窗口：由 EntityPurge 的 slowLast（上一 tick >100ms
     * 或维度宽限）驱动。12-09 局实证——我方自检尾段（ServiceLedger/MixinPresence/方法哨兵/
     * RNG取证/快照对账…）在"我自己已经卡"时仍照跑，GuardTicker 峰 333ms、每分钟超预算 12 次、
     * 服务端 40 tick 落后。这些非核心巡检本来就用 {@link #quiet()} 门控、跳过一轮无感；
     * 旧的 quiet() 只在"降载/隐忍"时为真，恰恰在"我方自己卡"时不让路。
     * <p>退让窗口 = 一次慢 tick 后 2 秒（40 tick），用单调钟时间戳实现 ⇒ 自动过期，不会卡死在退让态。
     * 保命核心（真人护体/神躯/傀儡/规则/属性守护/心跳/血条闸）不走 quiet()，照常运行。
     */
    private static volatile long slowYieldUntilMs;
    private static final long SLOW_YIELD_MS = 2000L;

    /** EntityPurge 每 tick 调用：slow=true 时把非核心巡检让路窗口续期 2 秒。 */
    public static void noteSlowTick(boolean slow) {
        if (slow) {
            slowYieldUntilMs = System.nanoTime() / 1_000_000L + SLOW_YIELD_MS;
        }
    }

    /** 降载或隐忍期（“安静档”）：非核心巡检一律让路。 */
    public static boolean quiet() {
        try {
            return active() || StealthMode.active()
                    || System.nanoTime() / 1_000_000L < slowYieldUntilMs;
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
