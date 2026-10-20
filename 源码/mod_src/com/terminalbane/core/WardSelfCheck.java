package com.terminalbane.core;

import net.minecraft.server.level.ServerPlayer;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EJ · 修600】防御端①：**护体自证 + 阶梯自愈**。
 *
 * <p>每 5 秒看一次“护体挂钩的金丝雀”——mixin handler 的 APPLIED 命中数：
 * <ul>
 *   <li>{@code LivingEntityTickGateMixin#…freezeLivingTick}（每个 LivingEntity 每 tick 必跑）；</li>
 *   <li>{@code LivingSemanticsMixin#…semanticHealth}（高频读血）。</li>
 * </ul>
 * 若连续 3 轮（≈15 秒）零增长（挂钩被拔 / 被静默），则阶梯自愈：
 * <ol>
 *   <li><b>L1 兜底</b>：置 fallback 标记（金身 tick 链本来就是兜底，照走）；</li>
 *   <li><b>L2 重挂</b>：经 {@link com.terminalbane.client.AgentBridge#retrofitClasses} 请求 agent
 *       <b>按需 retransform</b> {@code Entity/LivingEntity}（mixin 会随重转换重新挂上）；</li>
 *   <li><b>L3 留证</b>：台账 + 提示（若仍无改善建议重启）。</li>
 * </ol>
 * 开关：{@code true}。
 */
public final class WardSelfCheck {

    private static final List<String> CANARY = Arrays.asList(
            "LivingEntityTickGateMixin#terminalbane$freezeLivingTick",
            "LivingSemanticsMixin#terminalbane$semanticHealth");

    private static final long[] LAST = new long[CANARY.size()];
    private static volatile int frozenRounds;
    private static volatile boolean fallback;
    private static volatile long lastMs;
    private static volatile long lastRepairMs;

    public static final AtomicLong SAMPLES = new AtomicLong();
    public static final AtomicLong FROZEN = new AtomicLong();
    public static final AtomicLong REPAIRS = new AtomicLong();

    private WardSelfCheck() {
    }

    /** 每 tick 调用（内部 5 秒节流）。 */
    public static void tick(ServerPlayer p) {
        try {
            if (p == null || !HolderWard.active(p)) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 5000L) {
                return;
            }
            lastMs = now;
            SAMPLES.incrementAndGet();
            boolean advanced = false;
            for (int i = 0; i < CANARY.size(); i++) {
                long c = AppliedMark.count(CANARY.get(i));
                if (c > LAST[i]) {
                    advanced = true;
                }
                LAST[i] = c;
            }
            if (advanced) {
                frozenRounds = 0;
                fallback = false;
                return;
            }
            if (++frozenRounds >= 3) {
                frozenRounds = 0;
                FROZEN.incrementAndGet();
                fallback = true;
                GuardEvents.reportThrottled("wardself600",
                        "【护体自证】护体挂钩连续 ≈15 秒零命中 ⇒ 疑被拔/静默：已转兜底并请求重挂"
                                + "（若仍无改善建议重启）");
                if (now - lastRepairMs > 60000L) {
                    lastRepairMs = now;
                    int n = com.terminalbane.client.AgentBridge.retrofitClasses(Arrays.asList(
                            "net/minecraft/world/entity/Entity",
                            "net/minecraft/world/entity/LivingEntity"));
                    if (n >= 0) {
                        REPAIRS.incrementAndGet();
                    }
                    try {
                        com.terminalbane.client.AgentBridge.touchReload();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 兜底状态（true = 自证冻结，护体走 tick 兜底）。 */
    public static boolean fallback() {
        return fallback;
    }

    /** 自证行片段。 */
    public static String line() {
        return "护体自证=采" + SAMPLES.get() + "/冻" + FROZEN.get() + "/挂" + REPAIRS.get()
                + (fallback ? "(兜底)" : "");
    }
}
