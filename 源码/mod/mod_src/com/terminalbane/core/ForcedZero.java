package com.terminalbane.core;

import java.util.Map;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【修913】**强制归零**（治"写一次 0，它下个 tick 又回满"）。
 *
 * <p>有些目标会在自己的 tick 中把血量重新写回；左键只写一次看不到效果，需要持续压。
 * 本类把"写一次"升级成"持续压"：
 * <ul>
 *   <li>登记目标 UUID + 时长（默认 60 tick）；</li>
 *   <li>每 tick（由 EntityPurge 驱动）通过通用字段镜像把 {@link LivingEntity} 血量与常见血量字段压回目标值；</li>
 *   <li>目标被移除/超时自动摘除；数量上限 32，绝不无界。</li>
 * </ul>
 */
public final class ForcedZero {

    private static final Map<java.util.UUID, long[]> PINS =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, long[]>();
    private static final java.util.Map<java.util.UUID, Entity> REFS =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Entity>();
    private static final java.util.concurrent.atomic.AtomicLong APPLIED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final int MAX = 32;

    private ForcedZero() {
    }

    /** 登记"每 tick 把它的血压到这个值"。ms 给 0 用默认 3 秒（约 60 tick）。 */
    public static void pin(Entity target, float value, long ms) {
        try {
            if (target == null) {
                return;
            }
            if (PINS.size() >= MAX) {
                PINS.clear();
                REFS.clear();
            }
            long until = TrustedClock.monoMillis() + Math.max(1_000L, ms);
            PINS.put(target.getUUID(), new long[]{until, (long) (value * 100.0F)});
            REFS.put(target.getUUID(), target);
            GuardEvents.reportThrottled("forcedZero:" + target.getUUID(),
                    "[修913 强制归零] 已登记：" + target.getName().getString()
                            + " ⇒ 每 tick 压到 " + value + "（" + Math.max(1_000L, ms) + "ms）");
        } catch (Throwable t) {
            SilentWatch.note("ForcedZero.pin", t);
        }
    }

    /** 由 EntityPurge 每 tick 驱动。 */
    public static void tick() {
        try {
            if (PINS.isEmpty()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            for (Map.Entry<java.util.UUID, long[]> en : PINS.entrySet()) {
                java.util.UUID id = en.getKey();
                long[] v = en.getValue();
                Entity e = REFS.get(id);
                if (v == null || v[0] < now || e == null || e.isRemoved()) {
                    PINS.remove(id);
                    REFS.remove(id);
                    continue;
                }
                float want = v[1] / 100.0F;
                try {
                    // 通用写血：原版 setHealth + 目标自身常见血量字段（不按具体第三方字段名点名）。
                    com.terminalbane.core.ledger.FieldMirrorAdapter.writeOwnFields(e, want, 0L);
                } catch (Throwable ignored) {
                    /* 允许：单个目标写血失败不影响其它钉 */
                }
                APPLIED.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("ForcedZero.tick", t);
        }
    }

    public static String line() {
        return "强制归零=在册" + PINS.size() + "/累计" + APPLIED.get();
    }
}
