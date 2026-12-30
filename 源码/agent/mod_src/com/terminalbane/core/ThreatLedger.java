package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.entity.Entity;

/**
 * 【修899 · 车C/C1】**威胁名单**（防御的观测 → 攻击的输入）。
 *
 * <p>原来攻防两条线互不通信：护体挡了谁的伤害、谁在改我们字段，只进日志；
 * 攻击侧的候选排序只看距离和"是不是第三方"。本类把"谁打过我们"变成一个**可查询的优先级**：
 * 范围斩/服务端瞄准会优先处理名单里的实体（同距离下先打它）。
 *
 * <p>数据来源：`LivingWardMixin#wardHurt`（护体挡下的一次伤害，{@code source.getEntity()}）。
 */
public final class ThreatLedger {

    private static final class Entry {
        final String name;
        final String cls;
        volatile String reason;
        volatile long lastMs;
        final java.util.concurrent.atomic.AtomicLong hits =
                new java.util.concurrent.atomic.AtomicLong();

        Entry(String name, String cls, String reason, long lastMs) {
            this.name = name;
            this.cls = cls;
            this.reason = reason;
            this.lastMs = lastMs;
        }
    }

    private static final com.terminalbane.core.CanonicalMap<Entry> TOP = new com.terminalbane.core.CanonicalMap<Entry>();
    private static final java.util.concurrent.atomic.AtomicLong NOTED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final int MAX = 128;

    private ThreatLedger() {
    }

    /** 记一次"它打过我们"。reason 例如 "wardHurt"。 */
    public static void note(Entity src, String reason) {
        try {
            if (src == null) {
                return;
            }
            if (ClassOrigin.isSelfClass(src.getClass()) || FakeHolderSpawner.isOurs(src)) {
                return;   // 自己人打的（误伤调试）不记
            }
            long now = TrustedClock.monoMillis();
            Entry e = TOP.get(src.getUUID());
            if (e == null) {
                if (TOP.size() >= MAX) {
                    // 满了就清掉最久没动的
                    java.util.UUID oldest = null;
                    long t = Long.MAX_VALUE;
                    for (Map.Entry<java.util.UUID, Entry> en : TOP.entrySet()) {
                        if (en.getValue().lastMs < t) {
                            t = en.getValue().lastMs;
                            oldest = en.getKey();
                        }
                    }
                    if (oldest != null) {
                        TOP.remove(oldest);
                    }
                }
                e = new Entry(src.getName().getString(), src.getClass().getName(), reason, now);
                TOP.put(src.getUUID(), e);
                NOTED.incrementAndGet();
                try {
                    ActionLedger.cause("修899 威胁名单", reason,
                            src.getName().getString() + "（" + src.getClass().getSimpleName() + "）");
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            e.reason = reason;
            e.lastMs = now;
            e.hits.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("ThreatLedger.note", t);
        }
    }

    /** 这个实体是否在威胁名单里（范围斩排序用；成本 = 一次 map 查）。 */
    public static boolean isThreat(Entity e) {
        try {
            return e != null && TOP.containsKey(e.getUUID());
        } catch (Throwable t) {
            return false;
        }
    }

    public static String line() {
        return "威胁名单=" + TOP.size() + "/记录" + NOTED.get();
    }
}
