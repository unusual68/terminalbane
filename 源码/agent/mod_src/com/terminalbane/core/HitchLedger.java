package com.terminalbane.core;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【修626-CS29 · 2026-10-13】**卡顿溯源台账**：回答"帧率为什么还是低"。
 *
 * <p><b>为什么需要</b>：实测（10:43 那局）帧率不是持续低，而是**周期性砸到 1–6 帧**：
 * {@code 2 → 25 → 21 → 38 → 2 → 32 → 21 → 3 …}（每 5–10 秒一次）。
 * 而画质已经几乎全关（renderDistance=2 / 无云 / 无 AO / 无 mipmap），所以瓶颈**不是场景复杂度，
 * 而是每帧固定开销 + 周期性尖峰**。要治尖峰，必须先知道"尖峰那一刻谁在跑"。
 *
 * <p><b>做法</b>：
 * <ul>
 *   <li>{@link #begin(String)} / {@link #end(String)}：我方周期性任务进出时打点（环形 32 条）；</li>
 *   <li>用 {@link RenderFrameEvent} 量**每一帧的真实时长**（nanoTime）；</li>
 *   <li>单帧 ≥ {@link #HITCH_MS} 就写一行：时长、堆占用、**与之时间重叠的我方活动**、以及帧热点采样器的 TOP3。</li>
 * </ul>
 * 代价：每帧两次 nanoTime（纳秒级），卡顿才写文件 ⇒ 对帧率无可测影响。
 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID, value = Dist.CLIENT)
public final class HitchLedger {

    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-hitches.txt";
    private static final long HITCH_MS = 300L;
    private static final int RING = 32;

    private static final String[] ACT = new String[RING];
    private static final long[] ACT_S = new long[RING];
    private static final long[] ACT_E = new long[RING];
    private static final java.util.concurrent.atomic.AtomicInteger IDX =
            new java.util.concurrent.atomic.AtomicInteger();

    private static volatile long frameStartNs;
    private static volatile long lastLogMs;
    public static final java.util.concurrent.atomic.AtomicLong HITCHES =
            new java.util.concurrent.atomic.AtomicLong();

    private HitchLedger() {
    }

    // ------------------------------------------------------------------ 活动打点

    /** 标记"我方某个周期性任务开始"。 */
    public static void begin(String name) {
        try {
            int i = Math.floorMod(IDX.getAndIncrement(), RING);
            ACT[i] = name;
            ACT_S[i] = TrustedClock.monoMillis();
            ACT_E[i] = 0L;
        } catch (Throwable ignored) {
            /* 允许：打点失败不影响任务本身 */
        }
    }

    /** 标记该任务结束（找最近一个同名未结束的）。 */
    public static void end(String name) {
        try {
            int n = IDX.get();
            for (int k = 1; k <= RING; k++) {
                int i = Math.floorMod(n - k, RING);
                if (name.equals(ACT[i]) && ACT_E[i] == 0L) {
                    ACT_E[i] = TrustedClock.monoMillis();
                    return;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：打点失败不影响任务本身 */
        }
    }

    // ------------------------------------------------------------------ 帧计时

    @SubscribeEvent
    public static void onLevelStage(RenderLevelStageEvent event) {
        // 【修626-CS29】1.20.1 已无 RenderFrameEvent ⇒ 用「每帧一次」的 AFTER_LEVEL 阶段量**帧间隔**：
        //   同一阶段在相邻两帧各触发一次 ⇒ 两次间隔 = 真实帧时长。
        try {
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
                return;
            }
            long now = System.nanoTime();
            long prev = frameStartNs;
            frameStartNs = now;
            if (prev == 0L) {
                return;
            }
            long durMs = (now - prev) / 1_000_000L;
            // 【20261226】25–300ms 的短尖峰：交给触发式 burst 采样（平时只做一次比较，零常驻开销）
            try {
                ShortHitchProbe.onFrame(durMs);
            } catch (Throwable ignored) {
                /* 允许：取证不能影响帧 */
            }
            if (durMs < HITCH_MS) {
                return;
            }
            record(durMs);
        } catch (Throwable ignored) {
            /* 允许：计量失败绝不能影响渲染 */
        }
    }

    private static void record(long durMs) {
        HITCHES.incrementAndGet();
        long now = TrustedClock.monoMillis();
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(now).append("] 帧=").append(durMs).append("ms ｜ 堆=");
        try {
            sb.append(heapPct()).append('%');
        } catch (Throwable ignored) {
            sb.append('?');
        }
        sb.append(" ｜ 重叠的我方活动：");
        int found = 0;
        for (int k = 1; k <= RING; k++) {
            int i = Math.floorMod(IDX.get() - k, RING);
            String name = ACT[i];
            if (name == null) {
                continue;
            }
            long a = ACT_S[i];
            long b = ACT_E[i] == 0L ? now : ACT_E[i];
            if (b >= now - durMs && a <= now) {          // 与该帧时间窗重叠
                sb.append(name).append('(').append(Math.max(0L, b - a)).append("ms) ");
                if (++found >= 5) {
                    break;
                }
            }
        }
        if (found == 0) {
            // 【日志审查修复 · 2026-12-01】零样本不等于"不是我方"。
            //   实机 15:04:56 那一行同时出现：堆=85%｜采样=0 次｜轮=0｜"尖峰不是我方周期任务造成"
            //   —— 堆 ≥70% 时 PressGuard 让路，采样器每轮 continue ⇒ 本轮根本没归因，
            //   却给出了"排除我方"的结论。这种"假清白"会让排查方向直接跑偏。
            if (FrameHotspot.samples() <= 0L) {
                sb.append("（无重叠记录；但帧热点采样=").append(FrameHotspot.samples())
                        .append(" 轮=").append(FrameHotspot.rounds())
                        .append(" 降速=").append(FrameHotspot.skipped())
                        .append(" ｜").append(PressGuard.summary())
                        .append(" ⇒ 归因未生效，**不能据此排除我方**）");
            } else {
                sb.append("（无：尖峰不是我方周期任务造成）");
            }
        }
        sb.append("\n     帧热点TOP3：").append(FrameHotspot.top(3).replace('\n', ' ')).append('\n');
        String line = sb.toString();
        appendFile(line);
        if (now - lastLogMs > 10_000L) {
            lastLogMs = now;
            try {
                com.terminalbane.TerminalBaneMod.LOGGER.info("[修626-CS29 卡顿溯源] {}", line.replace('\n', ' '));
            } catch (Throwable ignored) {
                /* 允许：日志失败不影响渲染 */
            }
        }
    }

    private static long heapPct() {
        Runtime r = Runtime.getRuntime();
        long max = r.maxMemory();
        return max <= 0L ? -1L : (r.totalMemory() - r.freeMemory()) * 100L / max;
    }

    /** 追加写（有界：超过 400 行才重写一次，避免每次都读全文件）。 */
    private static void appendFile(String line) {
        // 【修626-CS32】写盘交给后台线程：本方法运行在**渲染线程**上，绝不能再做文件 I/O。
        try {
            com.terminalbane.core.AsyncFileWriter.append(PATH, line);
        } catch (Throwable ignored) {
            /* 允许：入队失败就放弃这一行 */
        }
    }

    /** 供自证/台账显示。 */
    public static String summary() {
        return "卡顿(≥" + HITCH_MS + "ms)累计=" + HITCHES.get();
    }
}
