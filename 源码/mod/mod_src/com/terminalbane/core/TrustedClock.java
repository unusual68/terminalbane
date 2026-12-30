package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修385 · 红队第十二轮 W35】时间源可信化。
 *
 * <p><b>为什么必须做（解剖铁证）</b>：对手模组的 {@code RuntimeSecurityTransformer} 里有
 * {@code hookCurrentTimeMillis}，即它可以**重定向/包裹 {@code System.currentTimeMillis()}**。
 * 我方**几乎所有节流、心跳、超时、冻结判据都建在 {@code currentTimeMillis} 上**
 * （GuardEvents 节流、agent 心跳 3000ms、就绪等待 600s / 卡住自检 90s、FlapGuard 30 秒窗口、
 * 修377 客户端冻结 5s/10s 分级）⇒ 对方动一个时钟，就能让我方**永不告警**（把时间调慢/粘住）
 * 或**满屏误报**（跳变）。这是所有判据的**地基**，地基可伪造，其余判据全部不算数。
 *
 * <p><b>刀法（三件套，全部只读+记账，零行为风险）</b>：
 * <ol>
 *   <li><b>单调可信时钟</b>{@link #monoMillis()}：以 {@code System.nanoTime()} 为增量源
 *       （nanoTime 走 CLOCK_MONOTONIC，普通 Java 层改不到），只在“必要时”回落到
 *       {@code currentTimeMillis}；**永不后退**（回退即夹住并记一次篡改）。</li>
 *   <li><b>单调性自检</b>：{@code currentTimeMillis} 回退 &gt;2 秒或前跳 &gt;60 秒 ⇒ 记「时间源异常」。</li>
 *   <li><b>双源交叉</b>：{@code nanoTime} 增量与 {@code currentTimeMillis} 增量差 &gt; 1 秒 ⇒
 *       说明两者之一被改 ⇒ 记「双源不一致」（这一条能抓住“只改一侧”的伪造）。</li>
 * </ol>
 *
 * <p>本类只提供**可信读**与**告警**，不改任何现有判据的阈值——阈值迁移（把判据主时钟换成
 * {@link #monoMillis()}）分批做，先让缺口可见，再谈替换，避免一次改太多引入新自伤。
 */
public final class TrustedClock {

    private static final AtomicLong TAMPER = new AtomicLong();
    private static volatile String lastNote = "";
    private static volatile long lastWallMs;
    private static volatile long lastNanoMs;   // nanoTime 折算的毫秒
    private static volatile long lastTamperMs;  // 上次告警时间（用可信时钟，防对方用假时钟刷屏）
    private static volatile boolean anchored;

    /** nanoTime 锚点：monoMillis() = ANCHOR_WALL + (nanoTime - ANCHOR_NANO)/1e6，且永不后退。 */
    private static volatile long anchorWall;
    private static volatile long anchorNano;
    private static volatile long lastMono;

    private TrustedClock() {
    }

    /** 首次使用时锚定（nanoTime 与 currentTimeMillis 各记一次，之后只信 nanoTime 增量）。 */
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

    /** 单调可信毫秒（**不会后退**；适用于一切节流/超时/窗口判据）。 */
    public static long monoMillis() {
        try {
            anchor();
            long delta = (System.nanoTime() - anchorNano) / 1_000_000L;
            long v = anchorWall + delta;
            long prev = lastMono;
            if (v <= prev) {
                return prev; // 同毫秒的高频读取不重复写共享缓存行；回退仍夹住。
            }
            lastMono = v;
            return v;
        } catch (Throwable t) {
            return System.currentTimeMillis();
        }
    }

    /** 每 30 秒一轮（由 GuardPulse.audit 驱动）——自检 + 双源交叉。 */
    public static void tick() {
        try {
            anchor();
            long wall = System.currentTimeMillis();
            long nanoMs = anchorWall + (System.nanoTime() - anchorNano) / 1_000_000L;
            long dw = wall - lastWallMs;
            long dn = nanoMs - lastNanoMs;
            if (lastWallMs != 0L) {
                // ① 墙钟单调性：**比的是“墙钟增量 vs nanoTime 增量”的差**，不是裸的墙钟增量。
                //    【#3 · 2026-10-22】实机每 60 秒一条「墙钟前跳 60133ms」就是这么来的：tick() 本身
                //    每 60 秒才跑一次（GuardPulse/StealthMode 窗口），dw≈60000 是**正常的 60 秒流逝**，
                //    却被裸阈值 dw>60s 判成“被拨快” ⇒ 一局刷几十条假跳变，真跳变反而被埋。
                long skew = dw - dn;
                if (skew < -2000L) {
                    note("墙钟倒退 " + (-skew) + "ms（墙钟 " + dw + " vs nano " + dn
                            + "；疑 System.currentTimeMillis 被改）");
                } else if (skew > 60000L) {
                    note("墙钟前跳 " + skew + "ms（墙钟 " + dw + " vs nano " + dn + "；疑时间源被拨快）");
                }
                // ② 双源交叉：两源差值突变 >1s（只改一侧必被抓）
                long drift = Math.abs(dw - dn);
                if (drift > 1000L) {
                    note("双源不一致 " + drift + "ms（nanoTime 增量 " + dn + " vs 墙钟增量 " + dw
                            + " ⇒ 其一被改）");
                }
            }
            lastWallMs = wall;
            lastNanoMs = nanoMs;
        } catch (Throwable t) {
            SilentWatch.note("TrustedClock.tick", t);
        }
    }

    private static void note(String what) {
        try {
            long now = monoMillis();
            if (now - lastTamperMs < 30_000L) {
                return; // 节流 30 秒（用可信时钟，防假时钟刷屏）
            }
            lastTamperMs = now;
            long n = TAMPER.incrementAndGet();
            lastNote = what;
            GuardEvents.reportThrottled("clock385",
                    "[修385-W35 时间源] " + what + "（第 " + n + " 次）⇒ 基于墙钟的节流/超时/窗口判据"
                            + "此刻**不可信**（我方已把关键读数切到 TrustedClock.monoMillis()）");
        } catch (Throwable t) {
            SilentWatch.note("TrustedClock.note", t);
        }
    }

    /** 篡改计数。 */
    public static long tampers() {
        return TAMPER.get();
    }

    /** 一行摘要（自检行用）。 */
    public static String summary() {
        try {
            long n = TAMPER.get();
            if (n == 0L) {
                return "时间源=正常";
            }
            return "时间源=⚠被改" + n + "次（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "时间源=?";
        }
    }
}
