package com.terminalbane.core;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.lang.ref.WeakReference;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 服务端剑入口：同一玩家、同一世界 tick、同一目标实例只结算一次。
 * 弱键按对象身份比较，不依赖实体的 UUID/equals，也不把旧世界挂在静态表上。
 * 伤害链内部的回退照常执行；下一 tick 即可重新出手。
 */
public final class SwordEntry {
    private static final int MAX_PLAYERS = 256;
    // 每人独立，覆盖扇形上限 1024 + 单体补选 + 广播，超限只淘汰旧项。
    private static final int MAX_TARGETS = 2048;
    private static final long SWEEP_COOLDOWN_MS = 150L;
    private static final Cache<Player, Window> PLAYERS = CacheBuilder.newBuilder()
            .weakKeys().concurrencyLevel(1).maximumSize(MAX_PLAYERS).build();
    public static final AtomicLong CLAIMED = new AtomicLong();
    public static final AtomicLong DEDUP = new AtomicLong();

    private SwordEntry() {
    }

    private static final class Window {
        private final Cache<Entity, Boolean> targets = CacheBuilder.newBuilder()
                .weakKeys().concurrencyLevel(1).maximumSize(MAX_TARGETS).build();
        private WeakReference<Level> level;
        private long tick;
        private volatile long lastSweep = Long.MIN_VALUE;

        synchronized boolean reserve(Level world, long now, Entity target) {
            boolean changedWorld = level == null || level.get() != world;
            if (changedWorld || tick != now) {
                targets.invalidateAll();
                if (changedWorld) {
                    level = new WeakReference<>(world);
                }
                tick = now;
            }
            return targets.asMap().putIfAbsent(target, Boolean.TRUE) == null;
        }

        synchronized boolean claimed(Level world, long now, Entity target) {
            return level != null && level.get() == world && tick == now && targets.getIfPresent(target) != null;
        }

        synchronized int purge(IdentityHashMap<Entity, Boolean> alive) {
            int removed = 0;
            for (Entity target : targets.asMap().keySet()) {
                if (!alive.containsKey(target) && targets.asMap().remove(target) != null) {
                    removed++;
                }
            }
            return removed;
        }
    }

    private static Window window(Player player) {
        return PLAYERS.asMap().computeIfAbsent(player, ignored -> new Window());
    }

    /** 横扫截取名额前只读查询，不创建窗口、不认领；真正出手仍须调用 claim。 */
    static boolean alreadyClaimed(Player player, Entity target) {
        Window state = PLAYERS.getIfPresent(player);
        if (state == null) return false;
        try {
            Level world = player.level();
            return world != null && state.claimed(world, world.getGameTime(), target);
        } catch (Throwable t) {
            // 时钟异常时交给 reserve 的单调时间兜底，不能仅凭预选丢掉目标。
            SilentWatch.note("SwordEntry.preview", t);
            return false;
        }
    }

    /** 只认领；特殊收容和不可攻击实体在这里去重，不提前登记血量观察。 */
    public static boolean reserve(Player player, Entity target) {
        if (player == null || target == null) {
            return true;
        }
        try {
            Level world = null;
            long tick;
            try {
                world = player.level();
                tick = world == null ? TrustedClock.monoMillis() / 50L : world.getGameTime();
            } catch (Throwable t) {
                SilentWatch.note("SwordEntry.claim.time", t);
                tick = TrustedClock.monoMillis() / 50L;
            }
            if (!window(player).reserve(world, tick, target)) {
                DEDUP.incrementAndGet();
                return false;
            }
            CLAIMED.incrementAndGet();
        } catch (Throwable t) {
            // 去重是优化：读取异常时不要吞掉一次正常攻击。
            SilentWatch.note("SwordEntry.reserve", t);
        }
        return true;
    }

    /** 普通命中只在首次认领时登记一次观察；回调在锁外运行，重入也能看到已认领。 */
    public static boolean claim(Player player, Entity target, String source) {
        if (!reserve(player, target)) {
            return false;
        }
        if (player != null && target != null) {
            SwordHealthGate.watch(player, target, source);
        }
        return true;
    }

    /** 只在服务端挥剑路径使用；空挥不消耗冷却。 */
    static boolean sweepReady(Player player, long now) {
        Window state = PLAYERS.getIfPresent(player);
        long last = state == null ? Long.MIN_VALUE : state.lastSweep;
        return last == Long.MIN_VALUE || now < last || now - last >= SWEEP_COOLDOWN_MS;
    }

    static void noteSweep(Player player, long now) {
        window(player).lastSweep = now;
    }

    /** 保留原接口。按存活实例而非 UUID 清理，同 UUID 重生体不替旧对象续期。 */
    public static int purgeGone(Map<UUID, ? extends Entity> alive) {
        int removed = 0;
        try {
            IdentityHashMap<Entity, Boolean> live = new IdentityHashMap<>();
            if (alive != null) {
                for (Entity entity : alive.values()) {
                    live.put(entity, Boolean.TRUE);
                }
            }
            for (Window state : PLAYERS.asMap().values()) {
                removed += state.purge(live);
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordEntry.purgeGone", t);
        }
        return removed;
    }

    public static void clearAll() {
        PLAYERS.invalidateAll();
    }

    public static String line() {
        return "入口去重=" + CLAIMED.get() + "/吞" + DEDUP.get();
    }
}
