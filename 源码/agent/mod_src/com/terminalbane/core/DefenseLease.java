package com.terminalbane.core;

import net.minecraft.world.entity.player.Player;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261226 · 防御租约】把“按住剑/处决期间开启的防御”从散落的布尔状态，收束成有期限、有资产清单的租约。
 *
 * <p>租约是**声明与协调层**，不直接改游戏状态：
 * <ul>
 *   <li>持剑者按住右键（剑/事件拦截器）→ {@link #hold(Player, String, double)} 创建/续期，TTL 1.5 秒；
 *       onUseTick/持有检查会持续续期；松手、切物品、死亡、退出世界即 {@link #end(Player)} 立即失效。</li>
 *   <li>资产位：{@link #PLAYER}（生存状态）、{@link #SWORD}（剑与槽位）、{@link #INVENTORY}、{@link #CLIENT}、{@link #WORLD}（tick/实体表/总线）。</li>
 *   <li>事件门/黑匣子/后续防御组件通过 {@link #active(Player)}、{@link #covers(Player, int)} 读取同一份租约，
 *       不再各自维护一套“按住中”的时间判断。</li>
 *   <li>租约过期自动失效；表按对象弱引用，有界清理，不阻挡 GC、不落盘。</li>
 * </ul>
 */
public final class DefenseLease {

    public static final int PLAYER = 1;
    public static final int SWORD = 1 << 1;
    public static final int INVENTORY = 1 << 2;
    public static final int CLIENT = 1 << 3;
    public static final int WORLD = 1 << 4;
    public static final int ALL = PLAYER | SWORD | INVENTORY | CLIENT | WORLD;

    /** 单次续期窗口：服务端 tick 正常 50ms，1.5 秒足以跨过偶发卡顿；长期暂停由 onUseTick 不在时自动过期。 */
    public static final long TTL_MS = 1_500L;
    private static final int MAX = 128;

    private static final class Lease {
        final WeakReference<Player> holder;
        final String source;
        final long startedAtMs;
        volatile long expiresAtMs;
        volatile double radius;
        volatile int assets;
        volatile String dim;

        Lease(Player p, String source, double radius, int assets, long now) {
            this.holder = new WeakReference<Player>(p);
            this.source = source == null ? "defense" : source;
            this.startedAtMs = now;
            this.expiresAtMs = now + TTL_MS;
            this.radius = radius;
            this.assets = assets;
            this.dim = dimOf(p);
        }
    }

    private static final Map<UUID, Lease> LEASES = new ConcurrentHashMap<UUID, Lease>();
    public static final AtomicLong BEGUN = new AtomicLong();
    public static final AtomicLong REFRESHED = new AtomicLong();
    public static final AtomicLong EXPIRED = new AtomicLong();
    public static final AtomicLong ENDED = new AtomicLong();
    private static volatile String last = "-";

    private DefenseLease() {
    }

    /** 创建或续期租约（只对服务端真实玩家；客户端调用直接忽略）。 */
    public static void hold(Player player, String source, double radius) {
        try {
            if (player == null || player.level() == null || player.level().isClientSide()) {
                return;
            }
            UUID id = player.getUUID();
            if (id == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Lease prev = LEASES.get(id);
            if (prev != null && prev.holder.get() == player && now < prev.expiresAtMs) {
                prev.expiresAtMs = now + TTL_MS;
                prev.radius = radius;
                prev.assets = ALL;
                prev.dim = dimOf(player);
                REFRESHED.incrementAndGet();
                return;
            }
            if (prev != null) {
                LEASES.remove(id, prev);
            }
            if (LEASES.size() >= MAX) {
                prune(now);
            }
            if (LEASES.size() >= MAX) {
                // 极端情况：只清最旧过期项；清不掉就不扩张（最多 128 个玩家）。
                Map.Entry<UUID, Lease> oldest = null;
                for (Map.Entry<UUID, Lease> en : LEASES.entrySet()) {
                    if (oldest == null || en.getValue().expiresAtMs < oldest.getValue().expiresAtMs) {
                        oldest = en;
                    }
                }
                if (oldest != null) {
                    LEASES.remove(oldest.getKey());
                }
            }
            Lease lease = new Lease(player, source, radius, ALL, now);
            LEASES.put(id, lease);
            BEGUN.incrementAndGet();
            last = id + ":" + lease.source + "@" + (int) radius + "格";
        } catch (Throwable t) {
            SilentWatch.note("DefenseLease.hold", t);
        }
    }

    /** 该玩家当前是否有未过期的防御租约（顺带清理过期项）。 */
    public static boolean active(Player player) {
        try {
            if (player == null) {
                return false;
            }
            Lease l = LEASES.get(player.getUUID());
            if (l == null) {
                return false;
            }
            if (TrustedClock.monoMillis() >= l.expiresAtMs) {
                if (LEASES.remove(player.getUUID(), l)) {
                    EXPIRED.incrementAndGet();
                }
                return false;
            }
            return l.holder.get() == player;
        } catch (Throwable t) {
            SilentWatch.note("DefenseLease.active", t);
            return false;
        }
    }

    /** 租约是否覆盖某类资产（资产位见 {@link #PLAYER}/{@link #SWORD}/...）。 */
    public static boolean covers(Player player, int asset) {
        try {
            if (player == null || asset == 0) {
                return false;
            }
            Lease l = LEASES.get(player.getUUID());
            if (l == null || l.holder.get() != player || TrustedClock.monoMillis() >= l.expiresAtMs) {
                return false;
            }
            return (l.assets & asset) == asset;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 租约声明的资产位（未激活返回 0）。 */
    public static int assets(Player player) {
        try {
            if (!active(player)) {
                return 0;
            }
            Lease l = LEASES.get(player.getUUID());
            return l == null ? 0 : l.assets;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 立即结束该玩家的租约（松手/切物品/死亡/退出世界）。 */
    public static void end(Player player) {
        try {
            if (player == null || player.getUUID() == null) {
                return;
            }
            Lease l = LEASES.remove(player.getUUID());
            if (l != null) {
                ENDED.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("DefenseLease.end", t);
        }
    }

    /** 清理过期项（可在周期维护里调用；hold/active 也会做局部清理）。 */
    public static void prune(long now) {
        try {
            for (Map.Entry<UUID, Lease> en : LEASES.entrySet()) {
                Lease l = en.getValue();
                if (l == null || now >= l.expiresAtMs || l.holder.get() == null) {
                    if (LEASES.remove(en.getKey(), l)) {
                        EXPIRED.incrementAndGet();
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("DefenseLease.prune", t);
        }
    }

    public static int activeCount() {
        try {
            prune(TrustedClock.monoMillis());
            return LEASES.size();
        } catch (Throwable t) {
            return 0;
        }
    }

    public static String line() {
        return "防御租约=开始" + BEGUN.get() + "/续" + REFRESHED.get()
                + "/结束" + ENDED.get() + "/过期" + EXPIRED.get()
                + "/在册" + activeCount() + "｜最后=" + last;
    }

    public static void clearAll() {
        try {
            LEASES.clear();
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    private static String dimOf(Player p) {
        try {
            return p.level() == null ? "?" : String.valueOf(p.level().dimension().location());
        } catch (Throwable t) {
            return "?";
        }
    }
}
