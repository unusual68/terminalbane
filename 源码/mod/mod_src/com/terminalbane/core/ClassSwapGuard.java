package com.terminalbane.core;

import java.util.Map;
import net.minecraft.server.level.ServerPlayer;

/**
 * 【修906 · 补3】**换类入口闸门**。
 *
 * <p>对手模组那套会把玩家实例换成 {@code DeathServerPlayer}（覆写 getHealth/isDeadOrDying/isRemoved
 * 且**不调 super**），再在**同一 tick** 里写死/移除。我们原来只有每 tick 的
 * {@code PlayerAnchor.restoreClassIfNeeded} 事后还原 —— 赶不上"换类+判死同 tick"。
 *
 * <p>做法：{@code EntityIdentityGuard.checkInstance} 一旦发现类/实例变化就记一个时间戳；
 * 死亡裁决入口（{@code PlayerLifecycleCoordinator.shouldBlockDeath}）看到"500ms 内换过类"
 * 就**直接拒绝这次死亡**（并把类还原、血回填），把同 tick 的突袭变成无效操作。
 */
public final class ClassSwapGuard {

    private static final Map<java.util.UUID, Long> SWAP_AT =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
    private static final java.util.concurrent.atomic.AtomicLong SWAPPED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong VOLUNTARY =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 换类后的"免疫死亡窗口"。 */
    private static final long WINDOW_MS = 1500L; // 【修959】500ms 覆盖不了“换类→延迟判死”，放宽到 1.5s

    private ClassSwapGuard() {
    }

    public static void noteVoluntarySwap(ServerPlayer sp, String detail) {
        try {
            if (sp == null) {
                return;
            }
            // 【修966】我方主动换类（降级换类 / 孪生替换）**不能**进免疫窗：
            //   原先只要实例/类变了就记窗口 ⇒ 我们自己换完类，接下来 1.5 秒内拒绝一切死亡裁决，
            //   还把血回填到满血 —— 实测现象就是"刚换完类怎么砍都不死"。
            SWAP_AT.remove(sp.getUUID());
            VOLUNTARY.incrementAndGet();
            GuardEvents.reportThrottled("classSwapVol:" + sp.getUUID(),
                    "[修966 主动换类] 我方对 " + sp.getName().getString() + " 换类 ⇒ 不进死亡免疫窗｜" + detail);
        } catch (Throwable t) {
            SilentWatch.note("ClassSwapGuard.noteVoluntarySwap", t);
        }
    }

    public static void noteSwap(ServerPlayer sp, String detail) {
        try {
            if (sp == null) {
                return;
            }
            SWAP_AT.put(sp.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
            SWAPPED.incrementAndGet();
            GuardEvents.reportThrottled("classSwap:" + sp.getUUID(),
                    "[修906 换类闸] 检测到实例/类变化 ⇒ 该玩家进入 " + WINDOW_MS + "ms 死亡免疫窗口｜" + detail);
        } catch (Throwable t) {
            SilentWatch.note("ClassSwapGuard.noteSwap", t);
        }
    }

    /** 该玩家是否处在"刚被换类"的免疫窗口内（命中即拒绝死亡）。 */
    public static boolean inSwapWindow(ServerPlayer sp) {
        try {
            if (sp == null) {
                return false;
            }
            Long at = SWAP_AT.get(sp.getUUID());
            if (at == null) {
                return false;
            }
            if (TrustedClock.monoMillis() - at.longValue() > WINDOW_MS) {
                SWAP_AT.remove(sp.getUUID());
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void noteBlocked(ServerPlayer sp) {
        try {
            BLOCKED.incrementAndGet();
            ActionLedger.cause("修906 换类闸", "拒绝死亡", sp.getName().getString());
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static String line() {
        return "换类闸=检测" + SWAPPED.get() + "/拒绝死亡" + BLOCKED.get()
                + (VOLUNTARY.get() > 0L ? "/我方主动" + VOLUNTARY.get() : "");
    }
}
