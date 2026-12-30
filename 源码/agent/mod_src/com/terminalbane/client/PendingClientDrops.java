package com.terminalbane.client;

import com.terminalbane.core.BoundedSyncQueue;
import com.terminalbane.core.ClientGhostDrop;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Bounded client-side follow-up removal queue with identity-scoped ACKs. */
public final class PendingClientDrops {
    public static final int CAPACITY = 128;
    private static final int MAX_ATTEMPTS = 8;
    private static final long TTL_MS = 30_000L;
    private static final int PER_TICK = 16;
    private static final BoundedSyncQueue<Key, Boolean> QUEUE =
            new BoundedSyncQueue<>(CAPACITY, MAX_ATTEMPTS, TTL_MS);

    private PendingClientDrops() { }

    /**
     * 【修1101】在队 UUID 去重集。
     *
     * <p>队伍键含 {@code entityId}，而对手每次重建实体都是**新 id、同 UUID**
     * （12-03 22:19 局：EpicGodEntity 每秒 6~26 次插入）⇒ 128 个格位被同一批 6 个 UUID 占满，
     * 日志刷「待摘队列已满，拒绝新条目（128）」，每 10 秒抑制 6000+ 条。
     * 同 UUID 已在队 ⇒ 直接视为已受理（该 UUID 反正要被摘掉），不再占用新格位。
     */
    private static final java.util.Set<UUID> QUEUED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static boolean offer(Entity entity) {
        if (entity == null || entity.level() == null || entity.getUUID() == null) return false;
        UUID id = entity.getUUID();
        try {
            if (!QUEUED.add(id)) {
                return true;   // 【修1101】同 UUID 已在队，合并
            }
            Key key = new Key(entity.level().dimension().location().toString(), id, entity.getId());
            boolean accepted = QUEUE.offer(key, Boolean.TRUE, TrustedClock.monoMillis());
            if (!accepted) {
                QUEUED.remove(id);
                GuardEvents.reportThrottled("clientDropQueueFull", "客户端待摘队列已满，拒绝新条目（" + CAPACITY + "）");
            }
            return accepted;
        } catch (Throwable ignored) {
            QUEUED.remove(id);
            return false;
        }
    }

    public static void drain() {
        if (QUEUE.size(TrustedClock.monoMillis()) == 0) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) return;
        ClientLevel level = minecraft.level;
        String dimension = level.dimension().location().toString();
        long now = TrustedClock.monoMillis();
        List<BoundedSyncQueue.Lease<Key, Boolean>> work =
                QUEUE.claim(PER_TICK, now, key -> key.dimension.equals(dimension));
        for (BoundedSyncQueue.Lease<Key, Boolean> lease : work) {
            BoundedSyncQueue.Outcome outcome = process(level, lease.key());
            QUEUE.settle(lease, outcome, TrustedClock.monoMillis());
            // 【修1101】终态才释放 UUID 占用；RETRY 继续留着，避免同一目标被反复入队
            if (outcome != BoundedSyncQueue.Outcome.RETRY) {
                QUEUED.remove(lease.key().uuid);
            }
        }
    }

    private static BoundedSyncQueue.Outcome process(ClientLevel level, Key key) {
        if (level == null || !key.dimension.equals(level.dimension().location().toString())) {
            return BoundedSyncQueue.Outcome.RETRY;
        }
        Entity target = level.getEntity(key.entityId);
        if (target == null || !key.uuid.equals(target.getUUID())) {
            target = findRenderingEntity(level, key);
        }
        if (target == null) return absent(level, key)
                ? BoundedSyncQueue.Outcome.ACK : BoundedSyncQueue.Outcome.RETRY;
        if (!key.uuid.equals(target.getUUID()) || target.getId() != key.entityId
                || !key.dimension.equals(target.level().dimension().location().toString())) {
            return BoundedSyncQueue.Outcome.DROP;
        }
        ClientGhostDrop.drop(level, target);
        return absent(level, target) ? BoundedSyncQueue.Outcome.ACK : BoundedSyncQueue.Outcome.RETRY;
    }

    private static Entity findRenderingEntity(ClientLevel level, Key key) {
        for (Entity entity : level.entitiesForRendering()) {
            if (entity != null && entity.getId() == key.entityId && key.uuid.equals(entity.getUUID())
                    && key.dimension.equals(entity.level().dimension().location().toString())) {
                return entity;
            }
        }
        return null;
    }

    private static boolean absent(ClientLevel level, Key key) {
        try {
            Entity mapped = level.getEntity(key.entityId);
            if (mapped != null && key.uuid.equals(mapped.getUUID())) return false;
            for (Entity entity : level.entitiesForRendering()) {
                if (entity != null && entity.getId() == key.entityId && key.uuid.equals(entity.getUUID())) return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean absent(ClientLevel level, Entity target) {
        if (target == null) return false;
        return absent(level, new Key(level.dimension().location().toString(), target.getUUID(), target.getId()));
    }

    public static int size() { return QUEUE.size(TrustedClock.monoMillis()); }
    public static long acknowledged() { return QUEUE.acknowledged(); }
    public static long expired() { return QUEUE.expired(); }
    public static long rejected() { return QUEUE.rejected(); }
    public static long failed() { return QUEUE.failed(); }

    private static final class Key {
        final String dimension;
        final UUID uuid;
        final int entityId;

        Key(String dimension, UUID uuid, int entityId) {
            this.dimension = dimension;
            this.uuid = uuid;
            this.entityId = entityId;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Key key)) return false;
            return entityId == key.entityId && dimension.equals(key.dimension) && uuid.equals(key.uuid);
        }

        @Override public int hashCode() {
            return 31 * (31 * dimension.hashCode() + uuid.hashCode()) + entityId;
        }
    }
}
