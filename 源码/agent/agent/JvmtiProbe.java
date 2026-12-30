package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修461 · 取长补短之一：JVMTI / CFLH 通道对等探针（学它的 {@code JvmtiLockDown} + {@code CflhBridge}）】。
 *
 * <p>对手实证（解析结论）：「外部模组」自带 {@code jvmti_lockdown} native 组件与
 * {@code CflhBridge}（ClassFileLoadHook 桥）——**能力级**的动作：锁 JVMTI 能力、占住 ClassFileLoadHook 通道。
 * 它不需要"打赢我们"，只要让我们的 {@code retransformClasses} 不再被调用即可。
 *
 * <p>我们的 Java 层对等（全是可举证的实测，不猜）：
 * <ol>
 *   <li><b>支持位基线</b>：{@code isRetransformClassesSupported()} /
 *       {@code isRedefineClassesSupported()} / {@code isNativeMethodPrefixSupported()} 首次记基线，
 *       之后 **true→false** ⇒ 台账“JVMTI 能力被禁”+ 计数；</li>
 *   <li><b>CFLH 通道占用探针</b>：给哨兵类 {@link Heartbeat} 做一次 retransform，看 {@code beats} 是否 +1；
 *       不增 ⇒ 台账“ClassFileLoadHook 通道无响应（疑被 native agent 独占 / JVMTI 被锁）”；</li>
 *   <li><b>仪器面哑火探针</b>：临时注册一个一次性 transformer + retransform 哨兵 + 立刻摘掉；
 *       若它**一次都没被调用** ⇒ 台账“{@code Instrumentation.addTransformer} 疑似被哑火/被拦”
 *       （这正是我们自己对付第三方的那一招，现在反过来防）。</li>
 * </ol>
 * 每 60s 一轮；全部 try/catch；失败只记账不改变行为。
 */
public final class JvmtiProbe {

    /** 支持位变假（能力被禁）次数。 */
    public static final AtomicLong CAP_LOST = new AtomicLong();
    /** CFLH 通道无响应次数。 */
    public static final AtomicLong CFLH_DEAD = new AtomicLong();
    /** 仪器面被哑火次数。 */
    public static final AtomicLong NEUTERED = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 【车45DJ · 修581】JVMTI 自保动作次数（异常检出后自动重挂+排末位）。 */
    public static final AtomicLong SELF_GUARD = new AtomicLong();
    private static volatile long LAST_SELF_GUARD_MS;

    /** 【修774】探针间隔（默认 60s）。被摘/通道异常时由 sidecar 调短，稳定后恢复。 */
    private static volatile long TICK_MS = 60000L;

    /** 自适应调整间隔（10s~180s）。 */
    public static void adapt(long ms) {
        if (ms >= 10000L && ms <= 180000L) {
            TICK_MS = ms;
        }
    }

    /** 当前间隔（诊断用）。 */
    public static long tickMs() {
        return TICK_MS;
    }
    private static volatile boolean started = false;

    private static volatile int baseRetransform = -1;
    private static volatile int baseRedefine = -1;
    private static volatile int baseNativePrefix = -1;
    private static volatile long lastMs = 0L;

    private JvmtiProbe() {
    }

    public static void start(final Instrumentation inst) {
        if (started || inst == null) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("jvmtiprobe", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        tick(inst);
                    } catch (Throwable t) {
                        AgentLog.warn("[修461 JVMTI探针] 本轮异常（可见化，修463 补）：" + t);
                    }
                }
            }
        });
        AgentLog.info("[修461 JVMTI探针] 已接线（支持位基线 + CFLH 通道探针 + 仪器面哑火探针，每 60s）");
        // 【修463 补可视】接线后**立刻**跑一轮（首轮必留证：支持位基线 + 通道状态）
        try {
            Thread t0 = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(3000L);
                        tick(inst);
                    } catch (Throwable ignored) {
                    }
                }
            }, "tb-jvmtiprobe-first");
            t0.setDaemon(true);
            t0.start();
        } catch (Throwable ignored) {
        }
    }

    private static void tick(Instrumentation inst) {
        long now = TrustedClock.monoMillis();
        if (now - lastMs < TICK_MS - 2000L) {
            return;
        }
        // 【修1097】通道判死后降频到 5 分钟一次：本探针本身就是一次 retransform，
        //   判死态下每分钟再烧一次只会拖慢主线程；保留低频只为"探测恢复"。
        if (!RtHealth.probeAllowed()) {
            return;
        }
        lastMs = now;
        ROUNDS.incrementAndGet();
        // 【修463 补可视】每轮都留一行（节流）：证明探针线程真的在跑
        AgentLog.throttled("jvmtiprobe-round", "[修461 JVMTI探针] 轮 " + ROUNDS.get()
                + "：支持位 retransform=" + bool(inst.isRetransformClassesSupported())
                + " redefine=" + bool(inst.isRedefineClassesSupported())
                + " nativePrefix=" + bool(inst.isNativeMethodPrefixSupported()));
        // ① 支持位
        int r = bool(inst.isRetransformClassesSupported());
        int d = bool(inst.isRedefineClassesSupported());
        int n = bool(inst.isNativeMethodPrefixSupported());
        if (baseRetransform < 0) {
            baseRetransform = r;
            baseRedefine = d;
            baseNativePrefix = n;
            AgentLog.info("[修461 JVMTI探针] 支持位基线：retransform=" + r + "｜redefine=" + d
                    + "｜nativePrefix=" + n);
        } else if (r < baseRetransform || d < baseRedefine || n < baseNativePrefix) {
            CAP_LOST.incrementAndGet();
            AgentLog.warn("[修461 JVMTI探针] 能力支持位发生 true→false（retransform " + baseRetransform + "→" + r
                    + "｜redefine " + baseRedefine + "→" + d + "｜nativePrefix " + baseNativePrefix + "→" + n
                    + "）⇒ 疑被 JVMTI 锁能力（累计 " + CAP_LOST.get() + "）");
            baseRetransform = r;
            baseRedefine = d;
            baseNativePrefix = n;
            selfGuard(inst);
        }
        // ② CFLH 通道
        try {
            long before = Heartbeat.beats;
            inst.retransformClasses(Heartbeat.class);
            Thread.sleep(80L);
            if (Heartbeat.beats - before <= 0L) {
                CFLH_DEAD.incrementAndGet();
                RtHealth.noteCflhDead();
                AgentLog.warn("[修461 JVMTI探针] ClassFileLoadHook 通道无响应（retransform 了哨兵但没有任何 transformer 被调用）"
                        + " ⇒ 疑被 native agent 独占 / CFLH 桥被接管（累计 " + CFLH_DEAD.get() + "）");
                selfGuard(inst);
            } else {
                // 【修1097】CFLH 有回调 = 运行期改写通道活着：清连续空转（不判死）。
                RtHealth.noteOk();
            }
        } catch (Throwable t) {
            CFLH_DEAD.incrementAndGet();
            RtHealth.noteCflhDead();
            AgentLog.warn("[修461 JVMTI探针] retransform 调用失败（能力被锁的最强证据）：" + t
                    + "；累计 " + CFLH_DEAD.get());
            selfGuard(inst);
        }
        // ③ 仪器面哑火探针
        final AtomicLong hit = new AtomicLong();
        ClassFileTransformer probe = new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                    ProtectionDomain protectionDomain, byte[] classfileBuffer) {
                try {
                    if ("com/terminalbane/agent/Heartbeat".equals(className)) {
                        hit.incrementAndGet();
                    }
                } catch (Throwable ignored) {
                }
                return null;
            }
        };
        boolean added = false;
        try {
            inst.addTransformer(probe, true);
            added = true;
            inst.retransformClasses(Heartbeat.class);
            Thread.sleep(60L);
            if (hit.get() <= 0L) {
                NEUTERED.incrementAndGet();
                AgentLog.warn("[修461 JVMTI探针] 仪器面哑火：addTransformer 返回正常、但探针 transformer **一次都没被调用**"
                        + " ⇒ 疑 Instrumentation.addTransformer 调用点被改哑（累计 " + NEUTERED.get() + "）");
                selfGuard(inst);
            }
        } catch (Throwable t) {
            NEUTERED.incrementAndGet();
            AgentLog.warn("[修461 JVMTI探针] 仪器面探针注册/重转换异常（疑被拦）：" + t
                    + "；累计 " + NEUTERED.get());
            selfGuard(inst);
        } finally {
            if (added) {
                try {
                    inst.removeTransformer(probe);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 【车45DJ · 修581】JVMTI 自保动作：异常检出 ⇒ 自动重挂我方 transformer 并排到末位（30s 冷却）。 */
    private static void selfGuard(Instrumentation inst) {
        try {
            AgentConfig cfg = TBAgent.liveCfg();
            if (cfg != null && !cfg.jvmtiSelfGuard) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - LAST_SELF_GUARD_MS < 30000L) {
                return;
            }
            LAST_SELF_GUARD_MS = now;
            // 【车45DT · 修588】自愈通道升级：开着 selfAttach ⇒ 先尝试自 attach 再挂（打通"再挂通道"；
            //   SelfAttach 内部吞异常/不可用只记日志 ⇒ 以 ensureLast 兜底、不以返回值判成功）
            boolean attachTry = false;
            if (cfg != null && cfg.selfAttach) {
                try {
                    SelfAttach.install(cfg);
                    attachTry = true;
                } catch (Throwable ignored) {
                }
            }
            boolean ok = false;
            try {
                TransformerEvictor.ensureLast(inst, TBAgent.proxyTransformer());
                ok = true;
            } catch (Throwable ignored) {
            }
            SELF_GUARD.incrementAndGet();
            // 【车45DK · 修582】喂嫌疑聚合板（P1）
            Suspects.note("JVMTI", "检出 JVMTI/仪器面异常（已自保重挂 ok=" + ok + "）", "");
            // 【修1096】ok=true 只代表 ensureLast 没抛异常，不代表"真的排到末位/真的在册"。
            //   12-03 局这行连着打「已重挂并排到末位（ok=true）」四次，而哨兵一次都没被回调。
            AgentLog.warn("[车45DT JVMTI自保·通道] 检出 JVMTI/仪器面异常 ⇒ 自attach尝试=" + attachTry
                    + "｜重挂动作=" + (ok ? "已执行" : "抛异常")
                    + "｜名录回执=" + TransformerEvictor.lastOrderNote
                    + "（累计 " + SELF_GUARD.get() + "）");
        } catch (Throwable ignored) {
        }
    }

    private static int bool(boolean b) {
        return b ? 1 : 0;
    }

    /** 自证行片段。 */
    public static String line() {
        return "JVMTI=禁" + CAP_LOST.get() + "/通道死" + CFLH_DEAD.get() + "/哑" + NEUTERED.get()
                + "/巡" + ROUNDS.get() + "/保" + SELF_GUARD.get();
    }
}