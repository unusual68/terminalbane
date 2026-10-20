package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-Y · E3】**守护线程收敛计数**（对手守护线程被掐会重建 ⇒ 别再无脑重掐）。
 *
 * <p><b>要治的病</b>：对手的 {@code GuardianThreadManager} 在被我们打断/掐掉后会**再建一个**
 * （实机日志：同一批线程名反复出现）。我们此前每轮扫描都动手 ⇒ 变成"你掐我建"的白费功，
 * 而且每次打断都要遍历堆栈（贵）。
 *
 * <p><b>做法**（按名字收敛）**：同名的第三方线程**10 秒内已动过 2 次** ⇒ 进入**退避**：
 * 不再动手，只记账（说明对手在跟我们拉锯）。退避窗口过后自动恢复动手（防止对手"一劳永逸"）。
 *
 * <p>开关 {@code threadChurnBackoff}（默认开）；自证 {@code line()}；台账 tag {@code threadChurn}。
 */
public final class ThreadChurn {

    /** 动手次数 / 退避次数（自证）。 */
    public static final AtomicLong ACTED = new AtomicLong();
    public static final AtomicLong BACKOFF = new AtomicLong();
    private static final Map<String, long[]> BY_NAME = new ConcurrentHashMap<String, long[]>();
    private static final long WINDOW_MS = 10000L;
    private static final int MAX_ACTS = 2;
    private static final int MAX_NAMES = 256;
    private static volatile String lastNote = "无";

    private ThreadChurn() {
    }

    private static String key(String name) {
        if (name == null) {
            return "?";
        }
        String s = name.trim();
        return s.length() > 48 ? s.substring(0, 48) : s;
    }

    /** 该不该对"这个名字的线程"再动手（同名 10 秒内已动手 ≥2 次 ⇒ 退避，返回 false）。 */
    public static boolean allow(String name) {
        try {
            if (!BaneConfig.threadChurnBackoff) {
                return true;
            }
            // 【修626-AT · 2】★例外★：**被判为对手的线程名**不退避。
            //   治"固定用一个线程名就能换来我们永远放过"——同名线程被我们掐够 HARD_ACTS 次
            //   （说明它在反复重建），或名字命中点名命名空间/显式名单 ⇒ 该掐继续掐。
            if (isHardTarget(name)) {
                return true;
            }
            long now = TrustedClock.monoMillis();
            String k = key(name);
            long[] v = BY_NAME.get(k);
            if (v == null) {
                return true;
            }
            synchronized (v) {
                if (now - v[1] > WINDOW_MS) {
                    v[0] = 0L;
                    v[1] = 0L;
                    return true;
                }
                if (v[0] >= MAX_ACTS) {
                    BACKOFF.incrementAndGet();
                    lastNote = k + "（已动手 " + v[0] + " 次 ⇒ 退避）";
                    ActionLedger.record("threadChurn", "退避：" + k
                            + " 在 " + (WINDOW_MS / 1000) + " 秒内已被动手 " + v[0] + " 次"
                            + " ⇒ 对手在重建，我们改为只记账（不再无脑重掐）");
                    return false;
                }
                return true;
            }
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 记一次"动手"。 */
    public static void acted(String name) {
        try {
            if (BY_NAME.size() > MAX_NAMES) {
                BY_NAME.clear();
            }
            String k = key(name);
            long[] v = BY_NAME.get(k);
            if (v == null || v.length < 5) {
                long[] nv = new long[5];
                if (v != null) {
                    nv[0] = v[0];
                    nv[1] = v[1];
                }
                v = nv;
                BY_NAME.put(k, v);
            }
            synchronized (v) {
                v[0]++;
                v[1] = TrustedClock.monoMillis();
                v[4]++;   // 【修626-AT · 2】累计"动手总次数"（用来判定它是不是在反复重建）
            }
            ACTED.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要。 */
    public static String line() {
        return "线程收敛=动手" + ACTED.get() + "/退避" + BACKOFF.get() + "（最近：" + lastNote + "）";
    }

    /** 【修626-AT · 2】"必须继续掐"的线程名：累计动手次数已达阈值，或命中点名/显式名单。 */
    private static boolean isHardTarget(String name) {
        try {
            String k = key(name);
            long[] v = BY_NAME.get(k);
            if (v != null && v.length > 4 && v[4] >= Math.max(2, BaneConfig.threadChurnHardActs)) {
                return true;   // 反复重建 ⇒ 不再退避
            }
            String csv = BaneConfig.threadChurnNoBackoffTokens;
            if (csv != null && csv.length() > 0) {
                String hay = k.toLowerCase(java.util.Locale.ROOT);
                for (String t : csv.split("[,;\\s]+")) {
                    if (t != null && t.trim().length() >= 3 && hay.contains(t.trim().toLowerCase(java.util.Locale.ROOT))) {
                        return true;
                    }
                }
            }
            String drill = BaneConfig.agentDrillHint;
            if (drill != null && drill.length() > 0) {
                String hay = k.toLowerCase(java.util.Locale.ROOT);
                for (String t : drill.split("[,;\\s]+")) {
                    String tt = t == null ? "" : t.trim().toLowerCase(java.util.Locale.ROOT);
                    if (tt.length() >= 4) {
                        int dot = tt.lastIndexOf('.');
                        String tail = dot >= 0 && dot + 1 < tt.length() ? tt.substring(dot + 1) : tt;
                        if (tail.length() >= 4 && hay.contains(tail)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
