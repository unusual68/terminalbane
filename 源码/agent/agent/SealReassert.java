package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修466 · 对等反制之四（agent 侧）：封印复核循环（对 {@code ClassRestorer}）】。
 *
 * <p>对手 coremod 层的 {@code ClassRestorer} 打的是"**把我方封印还原回去**"：
 * 我们把某个对手类封印（方法体改"全返回"）之后，它会读原版字节再还原 ⇒ 封印失效、对手复活。
 *
 * <p>我们已有 {@link SealVerify}（封印时记哈希、之后读回运行期字节比对 ⇒ 发现被还原）。
 * 本类**补的是"周期驱动 + 自动重封"**：
 * <ol>
 *   <li>每 90s 调一次 {@link SealVerify#verify(Instrumentation, int)}（每轮抽查 8 个在案类，开销可控）；</li>
 *   <li>档位 ≥2（强硬，默认）时才跑；观测/常规档不主动出手；</li>
 *   <li>自证行带上 {@code SealVerify.summaryLine()} ⇒「封印被还原」的痕迹直接可见；</li>
 *   <li>发现被还原时由 {@code SealVerify} 自己重封（它内部就是这么设计的）；所有异常只记账。</li>
 * </ol>
 */
public final class SealReassert {

    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 实际发起的复核次数。 */
    public static final AtomicLong CHECKS = new AtomicLong();
    /** 复核抛异常次数。 */
    public static final AtomicLong ERRORS = new AtomicLong();

    private static final long TICK_MS = 90000L;
    private static volatile boolean started = false;

    private SealReassert() {
    }

    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (started || inst == null) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("sealreassert", new Runnable() {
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
                        ERRORS.incrementAndGet();
                        AgentLog.warn("[修466 封印复核] 本轮异常：" + t);
                    }
                }
            }
        });
        AgentLog.info("[修466 封印复核] 已接线（每 90s 抽查 8 个在案封印类；被 ClassRestorer 还原 ⇒ 由 SealVerify 重封）");
    }

    private static void tick(Instrumentation inst) {
        ROUNDS.incrementAndGet();
        if (!CounterLevel.atLeast(CounterLevel.HARD)) {
            return;
        }
        try {
            SealVerify.verify(inst, 8);
            CHECKS.incrementAndGet();
            /* 【P2-10】顺手对我方隐藏类做一次有限重传尝试（JDK17 不支持则记审计，不影响游戏）。 */
            try {
                NativeBridge.retransformHiddenOurs(inst, 4);
            } catch (Throwable ignored) {
                /* 允许：隐藏类重传失败只影响自证计数 */
            }
            /* 【P2-12】到期复核：每 90s 顺带跑一轮轻量 ByteSelfProof（默认 auditSweep 关也能自证）。 */
            try {
                ByteSelfProof.sweepSelf(inst, 4);
                ByteSelfProof.sweep(inst, 4);
            } catch (Throwable ignored) {
                /* 允许：自证失败不影响封印复核 */
            }
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            AgentLog.warn("[修466 封印复核] SealVerify.verify 失败：" + t);
        }
    }

    /** 自证行片段（附 SealVerify 摘要）。 */
    public static String line() {
        String summary = "";
        try {
            summary = "｜" + SealVerify.summaryLine();
        } catch (Throwable ignored) {
        }
        return "封印复核=巡" + ROUNDS.get() + "/核" + CHECKS.get() + "/错" + ERRORS.get() + summary;
    }
}