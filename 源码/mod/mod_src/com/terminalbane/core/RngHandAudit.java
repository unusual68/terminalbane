package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修448-B2 · 跨线程 RNG 取证】。
 *
 * <p><b>为什么</b>：本机日志里出现过
 * {@code Failed to handle packet ServerboundInteractPacket … ReportedException: Accessing LegacyRandomSource from multiple threads}
 * —— 有 mod 在 **Server thread** 上用共享 `RandomSource`，同时**另一只线程**也在用同一个实例
 * ⇒ {@code ThreadingDetector} 报错 ⇒ **那次左键攻击包被服务端丢弃**（实战表现为"打不动"）。
 *
 * <p><b>做法（结构性、不点名任何 mod）</b>：低频（20 秒）用 {@link Thread#getAllStackTraces()} 采样**非主线程**的栈，
 * 只要某只非主线程的栈上同时出现「{@code random}/{@code RandomSource} 字样」与「第三方包名（非 minecraft/net.minecraftforge/java）」，
 * 就记一条台账（限频、最多 40 条），供事后与 `ThreadingDetector` 报错对账。
 *
 * <p>纪律：只读栈、绝不触碰任何 RNG、绝不 Class.forName；采样本身在我们自己的节流闸门内。
 */
public final class RngHandAudit {

    /** 命中次数（可疑的非主线程 RNG 使用者）。 */
    public static final AtomicLong SUSPECTS = new AtomicLong();
    /** 采样轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static volatile long lastMs = 0L;
    private static final long INTERVAL_MS = 20_000L;
    private static final int MAX_LOGGED = 40;
    private static final Map<String, Long> SEEN = new ConcurrentHashMap<>();

    private RngHandAudit() {
    }

    /** 由 GuardTicker 每 tick 调用（内部自带 20 秒节流）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            Thread main = Thread.currentThread();
            java.util.Map<Thread, StackTraceElement[]> all;
            try {
                all = ThreadStackSampler.capture(96, 24);
            } catch (Throwable t) {
                return;
            }
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread th = e.getKey();
                if (th == main || th == null) {
                    continue;
                }
                String tn = String.valueOf(th.getName());
                if (tn.startsWith("terminalbane") || tn.startsWith("wp-")) {
                    continue; // 我们自己（【修448-B1】已保证本侧不用共享 RNG）
                }
                StackTraceElement[] st = e.getValue();
                if (st == null || st.length == 0) {
                    continue;
                }
                boolean rng = false;
                String third = null;
                int limit = Math.min(st.length, 24);
                for (int i = 0; i < limit; i++) {
                    StackTraceElement s = st[i];
                    if (s == null) {
                        continue;
                    }
                    String cn = String.valueOf(s.getClassName());
                    String mn = String.valueOf(s.getMethodName());
                    if (!rng && (cn.contains("RandomSource") || mn.contains("random") || mn.contains("Random"))) {
                        rng = true;
                    }
                    if (third == null && isThirdParty(cn)) {
                        third = cn;
                    }
                }
                if (!rng || third == null) {
                    continue;
                }
                SUSPECTS.incrementAndGet();
                String key = tn + "|" + third;
                Long prev = SEEN.get(key);
                if (prev == null && SEEN.size() < MAX_LOGGED) {
                    SEEN.put(key, now);
                    GuardEvents.reportThrottled("rng448:" + key,
                            "[修448-B2 跨线程RNG取证] 非主线程 " + tn + " 栈上出现 RNG：" + third
                                    + "（与共享 RandomSource 并发使用会触发 ThreadingDetector ⇒ 攻击包可能被吞）");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 第三方包名判据（结构性：非 minecraft/forge/jdk/我方）。 */
    private static boolean isThirdParty(String cn) {
        if (cn == null || cn.isEmpty()) {
            return false;
        }
        return !(cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                || cn.startsWith("sun.") || cn.startsWith("net.minecraft")
                || cn.startsWith("net.minecraftforge") || cn.startsWith("com.mojang")
                || cn.startsWith("org.spongepowered") || cn.startsWith("cpw.mods")
                || cn.startsWith("com.terminalbane") || cn.startsWith("it.unimi")
                || cn.startsWith("org.apache") || cn.startsWith("org.slf4j") || cn.startsWith("io.netty"));
    }

    /** 自证行片段。 */
    public static String line() {
        return "跨线程RNG疑=" + SUSPECTS.get() + "/采" + ROUNDS.get();
    }
}