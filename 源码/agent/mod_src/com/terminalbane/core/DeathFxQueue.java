package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】死亡动画请求队列（服务端→客户端，跨线程安全）。
 * 改血进入死亡态时入队（同 JVM 内置服客户端 tick/渲染帧直接取）+ 联机通过 terminalbane:hp 包转发。
 * 只携带 entityId/UUID/来源，不持有实体引用；队列上限 64，防异常堆积。
 *
 * <p>【20261225 纯渲染】客户端在 tick 与渲染前都会消费本队列（{@code ClientDeathFx.drainQueue}），
 * 因此即使客户端 tick 停摆，只要还在渲染就能登记/播放。
 */
public final class DeathFxQueue {

    public static final class Req {
        public final int entityId;
        public final UUID uuid;
        /** 来源：serverDeathState / packet / queue / swordClient 等（只用于日志与自证）。 */
        public final String source;

        public Req(int entityId, UUID uuid) {
            this(entityId, uuid, "queue");
        }

        public Req(int entityId, UUID uuid, String source) {
            this.entityId = entityId;
            this.uuid = uuid;
            this.source = (source == null || source.isEmpty()) ? "queue" : source;
        }
    }

    private static final int MAX = 64;
    private static final ConcurrentLinkedQueue<Req> Q = new ConcurrentLinkedQueue<Req>();
    private static final AtomicLong ADDED = new AtomicLong();
    private static final AtomicLong POLLED = new AtomicLong();

    private DeathFxQueue() {
    }

    public static void enqueue(Entity e) {
        enqueue(e, "serverDeathState");
    }

    /** 带来源入队（异常留痕；e 为空静默跳过）。 */
    public static void enqueue(Entity e, String source) {
        try {
            if (e != null) {
                enqueueRaw(e.getId(), e.getUUID(), source);
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathFxQueue.enqueue", t);
        }
    }

    public static void enqueueRaw(int entityId, UUID uuid) {
        enqueueRaw(entityId, uuid, "queue");
    }

    public static void enqueueRaw(int entityId, UUID uuid, String source) {
        try {
            if (uuid == null || entityId == 0) {
                return;
            }
            while (Q.size() >= MAX) {
                Q.poll();
            }
            Q.offer(new Req(entityId, uuid, source));
            ADDED.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("DeathFxQueue.enqueueRaw", t);
        }
    }

    /** 队列里是否还有未消费请求（渲染热路径先用它判空，避免每次 poll）。 */
    public static boolean hasPending() {
        return !Q.isEmpty();
    }

    public static Req poll() {
        Req r = Q.poll();
        if (r != null) {
            POLLED.incrementAndGet();
        }
        return r;
    }

    public static void clear() {
        Q.clear();
    }

    public static String line() {
        return "死亡动画队列=入" + ADDED.get() + "/取" + POLLED.get() + "/在队" + Q.size();
    }
}
