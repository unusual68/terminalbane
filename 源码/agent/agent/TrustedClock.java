package com.terminalbane.agent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修387 · W35 迁移 · agent 侧】时间源可信化（与 mod 侧 `com.terminalbane.core.TrustedClock` 同设计）。
 *
 * <p>agent 是**独立 JVM**（javaagent），所以它必须有自己的锚点：本类用
 * {@code System.nanoTime()} 的增量作单调源，锚定在首次调用时的墙钟，之后**永不后退**。
 *
 * <p>适用面：agent 侧的**节流/心跳/超时/重试窗口**（heartbeat、就绪等待 600s、
 * 卡住自检 90s、各种 intervalMs）。**不适用**于跨进程语义（读/写就绪标记文件、
 * 与 mod 共享的时间戳、日志时间戳）——那些必须继续用墙钟。
 */
public final class TrustedClock {

    private static final AtomicLong TAMPER = new AtomicLong();
    private static volatile String lastNote = "";
    private static volatile long lastWallMs;
    private static volatile long lastNanoMs;
    private static volatile long lastTamperMs;
    private static volatile boolean anchored;
    private static volatile long anchorWall;
    private static volatile long anchorNano;
    private static volatile long lastMono;

    private TrustedClock() {
    }

    private static void anchor() {
        if (!anchored) {
            synchronized (TrustedClock.class) {
                if (!anchored) {
                    anchorWall = System.currentTimeMillis();
                    anchorNano = System.nanoTime();
                    lastMono = anchorWall;
                    anchored = true;
                }
            }
        }
    }

    /** 单调可信毫秒（永不后退）。 */
    public static long monoMillis() {
        try {
            anchor();
            long v = anchorWall + (System.nanoTime() - anchorNano) / 1_000_000L;
            long prev = lastMono;
            if (v < prev) {
                v = prev;
            }
            lastMono = v;
            return v;
        } catch (Throwable t) {
            return System.currentTimeMillis();
        }
    }

    /** 每 30 秒调一次（可由统计线程顺带驱动）：墙钟单调性 + 双源交叉自检。 */
    public static void tick() {
        try {
            anchor();
            long wall = System.currentTimeMillis();
            long nanoMs = anchorWall + (System.nanoTime() - anchorNano) / 1_000_000L;
            long dw = wall - lastWallMs;
            long dn = nanoMs - lastNanoMs;
            if (lastWallMs != 0L) {
                // 【#3b · 2026-10-22】与 mod 侧同口径：比"墙钟增量 − nanoTime 增量"，不是裸的墙钟增量。
                //   实机每 60 秒一条「墙钟前跳 60031ms」是 tick 本身 60 秒一轮的正常流逝被误判。
                long skew = dw - dn;
                if (skew < -2000L) {
                    note("墙钟倒退 " + (-skew) + "ms（墙钟 " + dw + " vs nano " + dn + "）");
                } else if (skew > 60000L) {
                    note("墙钟前跳 " + skew + "ms（墙钟 " + dw + " vs nano " + dn + "）");
                } else if (Math.abs(skew) > 1000L) {
                    note("双源不一致 " + Math.abs(dw - dn) + "ms（nanoTime " + dn + " vs 墙钟 " + dw + "）");
                }
            }
            lastWallMs = wall;
            lastNanoMs = nanoMs;
        } catch (Throwable ignored) {
        }
    }

    private static void note(String what) {
        try {
            long now = monoMillis();
            if (now - lastTamperMs < 30_000L) {
                return;
            }
            lastTamperMs = now;
            long n = TAMPER.incrementAndGet();
            lastNote = what;
            AgentLog.throttled("clock387",
                    "[修387-W35 agent 时间源] " + what + "（第 " + n + " 次）⇒ 基于墙钟的节流/超时判据此刻不可信");
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（进 agent 统计）。 */
    public static String summaryLine() {
        try {
            long n = TAMPER.get();
            if (n == 0L) {
                return "时间源=正常";
            }
            // 【修422】降级：实测 3 次全是**设备后台/休眠导致墙钟跳变**（如 +60009ms），不是攻击
            //   ⇒ 措辞改「信息级」，避免每次看统计都被当成告警。
            return "时间源=有" + n + "次跳变（多为设备休眠/后台所致，信息级；最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "时间源=?";
        }
    }
}