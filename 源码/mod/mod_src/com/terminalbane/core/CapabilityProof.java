package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修817】能力自证：证明"开了有没有用"，而不只是"我调用了几次"。
 *
 * <p>问题：`ListenerReaper` 报"轮次 100"、`ObjectPurge` 报"移除 5 个"——这只是**我做了**，
 * 不等于**对手失效了**。真跑 100 轮一次没命中，计数看起来也在工作。
 *
 * <p>做法：每个能力分两个计数（`calls` 扫了几轮 / `hits` 命中几次），
 * 外加"最近一次命中前后的观测"。`ratioOf` 给命中率：`calls > 0 && hits == 0` ⇒ **空转**，一眼看出。
 */
public final class CapabilityProof {

    /** 单个能力的证据。 */
    public static final class Proof {
        public final AtomicLong calls = new AtomicLong();
        public final AtomicLong hits = new AtomicLong();
        public volatile String before = "-";
        public volatile String after = "-";
    }

    private static final Map<String, Proof> MAP = new ConcurrentHashMap<String, Proof>();

    private CapabilityProof() {
    }

    public static Proof of(String name) {
        Proof p = MAP.get(name);
        if (p == null) {
            p = new Proof();
            Proof prev = MAP.putIfAbsent(name, p);
            if (prev != null) {
                p = prev;
            }
        }
        return p;
    }

    /** 记一次"轮"（无论有没有命中）。 */
    public static void call(String name) {
        try {
            of(name).calls.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("CapabilityProof.call", t);
        }
    }

    /** 记一次命中，并带上"前/后"观测。 */
    public static void hit(String name, String before, String after) {
        try {
            Proof p = of(name);
            p.hits.incrementAndGet();
            p.before = before == null ? "-" : before;
            p.after = after == null ? "-" : after;
        } catch (Throwable t) {
            SilentWatch.note("CapabilityProof.hit", t);
        }
    }

    /** `3/100（有效）` / `0/100（空转）` / `-`（没跑过）。 */
    public static String ratioOf(String name) {
        try {
            Proof p = of(name);
            long c = p.calls.get();
            long h = p.hits.get();
            if (c == 0) {
                return "-";
            }
            return h + "/" + c + "（" + (h == 0 ? "空转" : "有效") + "）";
        } catch (Throwable t) {
            return "?";
        }
    }

    public static String line() {
        StringBuilder sb = new StringBuilder();
        append(sb, "listener");
        append(sb, "plugin");
        append(sb, "object");
        return sb.length() == 0 ? "-" : sb.toString();
    }

    private static void append(StringBuilder sb, String name) {
        Proof p = of(name);
        if (p.calls.get() == 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(" ｜ ");
        }
        sb.append(name).append(' ').append(ratioOf(name));
        if (!"-".equals(p.before)) {
            sb.append("（").append(p.before).append("→").append(p.after).append("）");
        }
    }
}
