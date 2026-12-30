package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【20261225】服务端“真实血量”短时镜像（本地内存桥 + 联机包）。
 *
 * <p>血条原先读客户端实体的 {@code getHealth()}：对 某实体模组 这类把血量藏在函数血/静态表、
 * 或把 setHealth 覆空的目标，客户端同步值可能长期是满血；即使服务端已经写成 0，血条也显示旧值。
 * 本类在服务端每次改血写入后，把“我们认定为真的当前血/上限”按 UUID 放进有界短时表（4 秒），
 * 客户端血条优先读它；过期后自动回到客户端实体值。
 *
 * <p>两种送达方式共用同一张表：
 * <ul>
 *   <li>单人内置服：{@link #put} 直接写静态表（同 JVM）；</li>
 *   <li>独立服务器：{@code HealthHintNet} 用 {@code terminalbane:hp} 包发给出手的玩家，
 *       客户端收到后调用 {@link #putByUuid}。</li>
 * </ul>
 * 不改变任何实体状态、不参与权限判断。
 */
public final class HealthHints {

    private static final int MAX = 64;
    private static final long TTL_MS = 4000L;

    public static final class Entry {
        public final float hp;
        public final float max;
        public final boolean locked;
        final long until;

        Entry(float hp, float max, boolean locked, long until) {
            this.hp = hp;
            this.max = max;
            this.locked = locked;
            this.until = until;
        }
    }

    private static final Map<UUID, Entry> MAP = new ConcurrentHashMap<UUID, Entry>();

    private HealthHints() {
    }

    /** 本地直接记一次服务端认定血量（Entity 便捷入口）。 */
    public static void put(Entity e, float hp, float max, boolean locked) {
        try {
            if (e != null && e.getUUID() != null) {
                putByUuid(e.getUUID(), hp, max, locked);
            }
        } catch (Throwable t) {
            SilentWatch.note("HealthHints.put", t);
        }
    }

    /** 按 UUID 记一条（本地镜像与 S2C 包共用）。 */
    public static void putByUuid(UUID id, float hp, float max, boolean locked) {
        try {
            if (id == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (MAP.size() >= MAX) {
                Iterator<Map.Entry<UUID, Entry>> it = MAP.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<UUID, Entry> en = it.next();
                    if (en.getValue() == null || en.getValue().until <= now) {
                        it.remove();
                    }
                }
                if (MAP.size() >= MAX) {
                    MAP.clear();
                }
            }
            float h = Float.isFinite(hp) ? Math.max(0.0F, hp) : 0.0F;
            float m = Float.isFinite(max) && max > 0.0F ? max : 0.0F;
            // 【20261225】死亡态（血 0 + 锁定）保留 30 秒，避免 4 秒后镜象过期、客户端血条又回落到
            //   某个仍在本地的旧副本血量（表现为“超级史蒂夫没了但血量又变满”）。
            long ttl = (locked && h <= 0.0F) ? 30000L : TTL_MS;
            MAP.put(id, new Entry(h, m, locked, now + ttl));
        } catch (Throwable t) {
            SilentWatch.note("HealthHints.putByUuid", t);
        }
    }

    /** 取当前未过期的服务端认定血量；没有则 null。 */
    public static Entry get(Entity e) {
        try {
            if (e == null || e.getUUID() == null) {
                return null;
            }
            Entry en = MAP.get(e.getUUID());
            if (en == null) {
                return null;
            }
            if (en.until <= TrustedClock.monoMillis()) {
                MAP.remove(e.getUUID(), en);
                return null;
            }
            return en;
        } catch (Throwable t) {
            return null;
        }
    }

    public static String line() {
        return "服务端血量镜像=" + MAP.size() + "/" + MAX + "（TTL " + TTL_MS + "ms）";
    }
}
