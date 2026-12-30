package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 【修750】维度锚钉：把目标 UUID 钉在当前维度，限时取消 EntityTravelToDimensionEvent。 */
public final class DimensionSpike {
    private static final Map<UUID, Long> ANCHORS = new ConcurrentHashMap<UUID, Long>();

    private DimensionSpike() {}

    public static void anchor(Entity e, long ms) {
        if (e != null) {
            ANCHORS.put(e.getUUID(), System.currentTimeMillis() + Math.max(1000L, ms));
        }
    }

    public static boolean anchored(Entity e) {
        if (e == null) return false;
        Long until = ANCHORS.get(e.getUUID());
        if (until == null) return false;
        if (until < System.currentTimeMillis()) {
            ANCHORS.remove(e.getUUID());
            return false;
        }
        return true;
    }

    public static int count() {
        long now = System.currentTimeMillis();
        ANCHORS.entrySet().removeIf(en -> en.getValue() == null || en.getValue() < now);
        return ANCHORS.size();
    }

    public static String line() {
        return "维度锚=" + count();
    }
}
