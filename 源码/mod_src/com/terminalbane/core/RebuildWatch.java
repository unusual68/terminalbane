package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;

/**
 * 【A2 · 2026-10-19】**重建速率自适应**：同一类型反复“被杀又回来” ⇒ 自动升级为类型清场。
 *
 * <p>背景：{@code docs/15} 的 B 类对手靠“重建速度 ≥ 清除速度”赢。现有对策是
 * {@code Suppressor} 的墓碑 + 隔离（单次），但一个类型 60 秒内被重建 3 次以上时，
 * 继续按“单个 UUID”处理就是追着屁股跑。
 *
 * <p>做法：墓碑命中（= 同 UUID 被杀后又在窗口内回来）时按**类名**计数；
 * 60 秒内 ≥3 次 ⇒ 调 {@code TypePurge.sweepType(类名, killFinishHoldMs)} 做类型级按住，
 * 并留台账；随后清零避免刷屏。只处理“非原版 / 非自家”类型（TypePurge 内部还会再闸一次）。
 */
public final class RebuildWatch {

    private static final long WINDOW_MS = 60_000L;
    private static final int THRESHOLD = 3;
    /** 类名 → [命中次数, 窗口起点]。 */
    private static final Map<String, long[]> HITS = new ConcurrentHashMap<>();
    public static final AtomicLong ESCALATED = new AtomicLong();

    private RebuildWatch() {
    }

    /** 墓碑命中时调用（同 UUID 被杀后又回来）。 */
    public static void onTombstoneHit(Entity e) {
        try {
            if (e == null) {
                return;
            }
            String name = e.getClass().getName();
            if (name.startsWith("com.terminalbane") || ClassOrigin.isSelfType(name)) {
                return;
            }
            if (TypePurge.isVanillaType(name)) {
                return; // 原版类型永不因“重建快”被按住（防村民/动物消失）
            }
            long now = TrustedClock.monoMillis();
            long[] v = HITS.computeIfAbsent(name, k -> new long[]{0L, now});
            if (now - v[1] > WINDOW_MS) {
                v[0] = 0L;
                v[1] = now;
            }
            v[0]++;
            if (v[0] >= THRESHOLD) {
                v[0] = 0L;
                v[1] = now;
                long hold = Math.max(60_000L, BaneConfig.killFinishHoldMs);
                TypePurge.sweepType(name, hold);
                // 【P3 · 2026-10-20】入档：重启/换世界后由 StoreSentinel 回灌，不再“重启即复活”
                try {
                    StoreSentinel.persistTypeRebuild(name, hold);
                } catch (Throwable ignored) {
                    /* 允许：入档失败只影响跨会话 */
                }
                ESCALATED.incrementAndGet();
                String msg = "[A2 重建自适应] " + name + " 在 60 秒内被重建 " + THRESHOLD
                        + " 次 ⇒ 升级为类型按住 " + (hold / 1000L) + " 秒";
                try {
                    ActionLedger.record("rebuildEscalate", msg);
                } catch (Throwable ignored) {
                    /* 允许：台账失败不影响升级 */
                }
                GuardEvents.reportThrottled("rebuildEscalate:" + name, msg);
            }
            if (HITS.size() > 128) {
                HITS.entrySet().removeIf(x -> now - x.getValue()[1] > WINDOW_MS);
            }
        } catch (Throwable t) {
            SilentWatch.note("RebuildWatch.onTombstoneHit", t);
        }
    }

    public static String line() {
        try {
            return "重建自适应=升级" + ESCALATED.get() + " 类（在案 " + HITS.size() + "）";
        } catch (Throwable t) {
            return "重建自适应=?";
        }
    }
}
