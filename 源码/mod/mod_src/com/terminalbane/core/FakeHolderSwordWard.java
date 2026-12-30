package com.terminalbane.core;

import java.util.UUID;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 【修827】"背包里有剑也算金身"——**只对我方假玩家生效**。
 *
 * <p>用途：做一个"出场没有任何防御"的假玩家，把剑放进他的背包来测防御。
 * 真人的金身仍按"手上持剑"判定（改真人判据会整体抬高平衡，不是这次要的）。
 *
 * <p>扫描范围：整个 `Inventory`（快捷栏 + 主背包 + 副手 + 护甲槽），
 * 命中任意一格是我方剑（`BaneGuard.swordItem()`）即算数。
 *
 * <p><b>【修1026 · M4】不再"此刻背包里必须有剑"</b>（2026-11-29 审查 M4）：
 * 旧判据把"裸靶带剑免死"挂在一个可被第三方随时清空/替换的容器上——对手起手就是
 * 夺剑/把背包换成 DeathInventory（修324/修685 注释、经验账本 L-111 实锤）⇒ 先清包再砍即破防；
 * 且读背包异常时旧实现直接返回 false（fail-open 到"未武装"）。
 * 现在：<b>此刻有剑 OR 最近一次确认有剑在宽限期内 OR 读取异常时沿用上一次已知结论</b>，
 * 三者任一成立即"已武装"，与 {@code WardPolicy} 的"最近持剑宽限"同一语义。
 */
public final class FakeHolderSwordWard {

    /** 【修1026】背包扫描缓存 TTL（同一 tick 内多处判据共用一次 41 格扫描）。 */
    private static final long SCAN_TTL_MS = 200L;
    /** 【修1026】"读判据异常"时沿用上次结论的时限。 */
    private static final long UNKNOWN_GRACE_MS = 5000L;
    /** 【修1026】UUID → [InventoryPulse 版本, 上次扫描时刻, 结果(0/1)]。 */
    private static final CanonicalMap<long[]> CACHE = new CanonicalMap<long[]>();
    /** 【修1026】UUID → 最近一次"确认背包里有剑"的时刻（单调钟）。 */
    private static final CanonicalMap<Long> LAST_TRUE = new CanonicalMap<Long>();
    /** 【修1026】UUID → 最近一次已知结论（扫描失败时兜底用）与时刻。 */
    private static final CanonicalMap<Boolean> LAST_KNOWN = new CanonicalMap<Boolean>();
    private static final CanonicalMap<Long> LAST_KNOWN_AT = new CanonicalMap<Long>();

    private FakeHolderSwordWard() {
    }

    /** 该玩家是否"背包里带着我方剑"（带 200ms 缓存；异常时沿用 5s 内的上次结论，不再 fail-open）。 */
    public static boolean hasSword(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = null;
        try {
            id = player.getUUID();
            long now = TrustedClock.monoMillis();
            long ver = InventoryPulse.version(player);
            long[] c = CACHE.get(id);
            if (c != null && c.length > 2 && c[0] == ver && now - c[1] <= SCAN_TTL_MS) {
                boolean hit = c[2] != 0L;
                remember(id, hit, now);
                return hit;
            }
            boolean hit = rawScan(player);
            CACHE.put(id, new long[]{ver, now, hit ? 1L : 0L});
            remember(id, hit, now);
            return hit;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSwordWard.hasSword", t);
            return lastKnown(player, id);
        }
    }

    /** 实际 41 格扫描（不在缓存/异常兜底路径里直接暴露）。 */
    private static boolean rawScan(Player player) {
        Item want = BaneGuard.swordItem();
        if (want == null) {
            return false;
        }
        net.minecraft.world.entity.player.Inventory inv = player.getInventory();
        if (inv == null) {
            return false;
        }
        int size = inv.getContainerSize();
        for (int i = 0; i < size; i++) {
            ItemStack st = inv.getItem(i);
            if (st != null && !st.isEmpty() && st.getItem() == want) {
                return true;
            }
        }
        return false;
    }

    /** 【修1026】记录一次已知结论；命中时同时刷新 LAST_TRUE（武装宽限的数据源）。 */
    private static void remember(UUID id, boolean hit, long now) {
        try {
            if (id == null) {
                return;
            }
            LAST_KNOWN.put(id, Boolean.valueOf(hit));
            LAST_KNOWN_AT.put(id, Long.valueOf(now));
            if (hit) {
                LAST_TRUE.put(id, Long.valueOf(now));
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSwordWard.remember", t);
        }
    }

    /** 【修1026】读取异常：沿用上一次已知结论（5 秒内；超时返回 false——没有数据不能假装武装）。 */
    private static boolean lastKnown(Player player, UUID id) {
        try {
            UUID key = id == null ? (player == null ? null : player.getUUID()) : id;
            Long at = LAST_KNOWN_AT.get(key);
            Boolean known = LAST_KNOWN.get(key);
            if (known == null || at == null) {
                return false;
            }
            return TrustedClock.monoMillis() - at.longValue() <= UNKNOWN_GRACE_MS && known.booleanValue();
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSwordWard.lastKnown", t);
            return false;
        }
    }

    /**
     * 【修1026 · M4】裸靶免死判据用的"已武装"：此刻有剑 OR 最近持剑在 {@code graceMs} 内。
     *
     * <p>{@code graceMs} 与 {@code DefenseSeal.wardHoldGraceMs()} 同源（默认 5 秒）：
     * 对手"清包/换 DeathInventory 后立刻砍"发生在同一/紧邻 tick ⇒ 仍判武装；用户主动拿走剑并等过
     * 宽限期后，空手裸靶恢复"可杀"语义（反面对照仍成立）。
     */
    public static boolean armedForBare(Player player, long graceMs) {
        if (player == null) {
            return false;
        }
        try {
            long now = TrustedClock.monoMillis();
            boolean has = hasSword(player);
            if (has) {
                return true;
            }
            Long last = LAST_TRUE.get(player.getUUID());
            long grace = Math.max(1000L, graceMs);
            return last != null && now - last.longValue() <= grace;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSwordWard.armedForBare", t);
            return lastKnown(player, null);
        }
    }

    /** 一次性登录/生成时也可以登记"见过剑"（可选调用点；不改变任何判据的默认值）。 */
    public static void noteSwordSeen(Player player) {
        if (player == null) {
            return;
        }
        try {
            remember(player.getUUID(), true, TrustedClock.monoMillis());
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSwordWard.noteSwordSeen", t);
        }
    }

    /** 一句话诊断（给台账/命令回执）。 */
    public static String line(Player player) {
        if (player == null) {
            return "无玩家";
        }
        long grace = 5000L;
        try {
            grace = DefenseSeal.wardHoldGraceMs();
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSwordWard.lineGrace", t);
        }
        return "背包带剑=" + hasSword(player) + "｜已武装=" + armedForBare(player, grace)
                + "｜手上持剑=" + BaneGuard.holding(player);
    }
}
