package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR85 · 取长补短】**全交互入口的去重闸**（学 HMB 的“任何交互都是处决入口”，但只取它的覆盖度，不取它的重复执行）。
 *
 * <p>HMB 的 {@code HMBItem} 在左键、hurtEnemy、interactLivingEntity、use、onUseTick、finishUsingItem、
 * onEntitySwing 七个入口都调一次 {@code ObjectDestroy.doInteract}。覆盖很全，但同一个目标经常在一 tick 内
 * 被多条路径各杀一遍：日志重复、掉落/事件重复、性能浪费。
 *
 * <p>本类只做一件事：同一玩家对同一目标，在 {@link #WINDOW_MS} 内只放行一次。
 * 语义是“这一刀已经处理过了”，调用方应直接返回“已处理”，不要再走原版伤害或第二条处决链。
 *
 * <p>纪律：判定异常时**放行**（宁可多打一刀，不要因为去重把正常的处决吞掉）；表有界，换局/多人不涨。
 */
public final class SwordEntry {

    /** 同一玩家→同一目标的去重窗口（毫秒）。一 tick 是 50ms，取 50 刚好覆盖同 tick 的多入口。 */
    private static final long WINDOW_MS = 50L;
    private static final int MAX_KEYS = 512;

    private static final Map<String, Long> LAST = new ConcurrentHashMap<String, Long>();
    public static final AtomicLong CLAIMED = new AtomicLong();
    public static final AtomicLong DEDUP = new AtomicLong();

    private SwordEntry() {
    }

    /**
     * 这一刀要不要真的执行？
     *
     * @return true = 第一次，放行；false = 同 tick 已处理过，调用方直接返回“已处理”
     */
    public static boolean claim(Player player, Entity target, String source) {
        if (player == null || target == null) {
            return true;
        }
        try {
            String key = player.getUUID().toString() + "|" + target.getUUID().toString();
            long now = TrustedClock.monoMillis();
            Long prev = LAST.get(key);
            if (prev != null && now - prev.longValue() < WINDOW_MS) {
                DEDUP.incrementAndGet();
                return false;
            }
            if (LAST.size() > MAX_KEYS) {
                LAST.clear(); // 有界：换局/多人也不涨
            }
            LAST.put(key, Long.valueOf(now));
            CLAIMED.incrementAndGet();
            return true;
        } catch (Throwable t) {
            // 失败即放行：去重是优化，不是防线；绝不能因为去重把处决吞掉。
            SilentWatch.note("SwordEntry.claim", t);
            return true;
        }
    }

    public static void clearAll() {
        try {
            LAST.clear();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    public static String line() {
        return "入口去重=" + CLAIMED.get() + "/吞" + DEDUP.get();
    }
}
