package com.terminalbane.core;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1274 · 通用做法库 统一死亡裁决器 + 图腾封锁】免死优先级裁决。
 *
 * <p>问题（外部库 原文）：多个模组各自取消死亡事件 ⇒ "谁注册得晚谁说了算"，结果不确定。
 * 我方免死判断散落在 DefenseSeal / HolderWard / PlayerWardPolicy / 各 mixin，同样有内耗风险。
 *
 * <p>本类提供统一表态与裁决：
 * <ul>
 *   <li>{@link #declare}：某来源就"要不要让 uuid 活下来"表态（带优先级 + 理由）；</li>
 *   <li>{@link #shouldSurvive}：固定规则裁决——取最高优先级的表态；同优先级"保命"胜"处决"；
 *       无人表态返回 {@code null}（交给原有链，向后兼容）；</li>
 *   <li>{@link #blockTotem}：图腾封锁标记（通用做法库 no_totem），带 tick 过期。</li>
 * </ul>
 *
 * <p>不改动任何现有免死判断——只是新增一个可供逐步迁移的统一入口，避免一次性大改引入风险。
 * 开关 {@link BaneConfig#deathVerdict}。
 */
public final class DeathVerdict {

    public static final AtomicLong DECLARATIONS = new AtomicLong();
    public static final AtomicLong VERDICTS = new AtomicLong();
    public static final AtomicLong TOTEM_BLOCKS = new AtomicLong();

    /** 表态：true=要它活，false=要它死。 */
    private static final class Vote {
        final boolean survive;
        final int priority;
        Vote(boolean s, int p) {
            survive = s;
            priority = p;
        }
    }

    /** uuid -> 当前表态（每 tick 由各来源重新 declare，覆盖式）。 */
    private static final ConcurrentHashMap<UUID, Vote> VOTES = new ConcurrentHashMap<UUID, Vote>();
    /** 图腾封锁：uuid -> 过期时刻(ms)。 */
    private static final ConcurrentHashMap<UUID, Long> TOTEM_BLOCK = new ConcurrentHashMap<UUID, Long>();

    private DeathVerdict() {
    }

    /** 某来源表态。高优先级覆盖低优先级；同优先级时"保命"覆盖"处决"（保守免死）。 */
    public static void declare(UUID id, boolean survive, int priority) {
        if (!BaneConfig.deathVerdict || id == null) {
            return;
        }
        DECLARATIONS.incrementAndGet();
        Vote cur = VOTES.get(id);
        if (cur == null || priority > cur.priority
                || (priority == cur.priority && survive && !cur.survive)) {
            VOTES.put(id, new Vote(survive, priority));
        }
    }

    /** 裁决：最高优先级表态；无人表态返回 null（交给原链）。读完即清，避免跨 tick 残留。 */
    public static Boolean shouldSurvive(UUID id) {
        if (!BaneConfig.deathVerdict || id == null) {
            return null;
        }
        Vote v = VOTES.remove(id);
        if (v == null) {
            return null;
        }
        VERDICTS.incrementAndGet();
        return Boolean.valueOf(v.survive);
    }

    /** 图腾封锁：ticks 内该 uuid 不得用图腾复活。 */
    public static void blockTotem(UUID id, int ticks) {
        if (!BaneConfig.deathVerdict || id == null || ticks <= 0) {
            return;
        }
        long until = System.currentTimeMillis() + ticks * 50L; // 1 tick ≈ 50ms
        TOTEM_BLOCK.put(id, Long.valueOf(until));
        TOTEM_BLOCKS.incrementAndGet();
    }

    /** 图腾是否被封锁（过期自动清）。 */
    public static boolean isTotemBlocked(UUID id) {
        if (!BaneConfig.deathVerdict || id == null) {
            return false;
        }
        Long until = TOTEM_BLOCK.get(id);
        if (until == null) {
            return false;
        }
        if (System.currentTimeMillis() >= until.longValue()) {
            TOTEM_BLOCK.remove(id);
            return false;
        }
        return true;
    }

    /** 清理（实体离场时调用，防泄漏）。 */
    public static void forget(UUID id) {
        if (id == null) {
            return;
        }
        VOTES.remove(id);
        TOTEM_BLOCK.remove(id);
    }

    public static String line() {
        return "死亡裁决=表态" + DECLARATIONS.get() + "/裁" + VERDICTS.get()
                + "/图腾封" + TOTEM_BLOCKS.get();
    }
}
