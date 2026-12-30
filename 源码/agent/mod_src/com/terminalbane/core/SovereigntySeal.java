package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 【修751】主权封印/规则否决：短时否决第三方写血/移除/死亡。 */
public final class SovereigntySeal {
    private static final com.terminalbane.core.CanonicalMap<Long> SEALS = new com.terminalbane.core.CanonicalMap<Long>();
    public static final AtomicLong SEALED = new AtomicLong();
    public static final AtomicLong VETOED = new AtomicLong();

    private SovereigntySeal() {}

    public static void protect(Entity e, long ms) {
        if (e == null || !DefenseSeal.sovereigntySealEnabled()) return;
        long until = System.currentTimeMillis() + Math.max(1000L, ms);
        SEALS.put(e.getUUID(), until);
        if (SEALS.size() > 256) SEALS.clear();
        SEALED.incrementAndGet();
    }

    public static boolean protects(Entity e) {
        if (e == null || !DefenseSeal.sovereigntySealEnabled()) return false;
        Long until = SEALS.get(e.getUUID());
        if (until == null) return false;
        if (until < System.currentTimeMillis()) {
            SEALS.remove(e.getUUID());
            return false;
        }
        VETOED.incrementAndGet();
        return true;
    }

    public static int count() {
        long now = System.currentTimeMillis();
        SEALS.entrySet().removeIf(en -> en.getValue() == null || en.getValue() < now);
        return SEALS.size();
    }

    public static String line() {
        return "主权=" + count() + "/否决" + VETOED.get();
    }
}
