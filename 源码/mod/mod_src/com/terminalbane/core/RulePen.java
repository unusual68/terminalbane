package com.terminalbane.core;

import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;

/**
 * 【修867】**世界规则笔**：临时改 gamerule，到期自动还原。
 *
 * <p>改的三条（都对"现场"有直接影响、且还原后无残留）：
 * <ul>
 *   <li>{@code doMobSpawning} → false（不再刷怪）</li>
 *   <li>{@code mobGriefing} → false（怪不破坏方块）</li>
 *   <li>{@code doDaylightCycle} → false（时间不再走）</li>
 * </ul>
 *
 * <p>到期由 {@code EntityPurge.onServerTick} 驱动还原（与禁物的延时引爆同一条通道）。
 */
public final class RulePen {

    private static final class Saved {
        final Level level;
        final boolean spawn;
        final boolean grief;
        final boolean daylight;
        final long at;

        Saved(Level level, boolean spawn, boolean grief, boolean daylight, long at) {
            this.level = level;
            this.spawn = spawn;
            this.grief = grief;
            this.daylight = daylight;
            this.at = at;
        }
    }

    private static final java.util.List<Saved> PENDING =
            new java.util.concurrent.CopyOnWriteArrayList<Saved>();

    private RulePen() {
    }

    public static String apply(Level level, long ms) {
        if (level == null) {
            return "维度为空";
        }
        try {
            GameRules rules = level.getGameRules();
            boolean spawn = rules.getBoolean(GameRules.RULE_DOMOBSPAWNING);
            boolean grief = rules.getBoolean(GameRules.RULE_MOBGRIEFING);
            boolean daylight = rules.getBoolean(GameRules.RULE_DAYLIGHT);
            // 【修869】第二个参数是 MinecraftServer：传 null 在部分实现里会 NPE，统一取 level 的 server
            net.minecraft.server.MinecraftServer srv = level.getServer();
            rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, srv);
            rules.getRule(GameRules.RULE_MOBGRIEFING).set(false, srv);
            rules.getRule(GameRules.RULE_DAYLIGHT).set(false, srv);
            PENDING.add(new Saved(level, spawn, grief, daylight, System.currentTimeMillis() + Math.max(500L, ms)));
            ActionLedger.record("修867 世界规则笔",
                    "已关 刷怪/破坏/昼夜，原值=" + spawn + "/" + grief + "/" + daylight + "，到期还原");
            return "已关「刷怪/破坏/昼夜」§7（原值 " + spawn + "/" + grief + "/" + daylight + "｜到期还原）";
        } catch (Throwable t) {
            SilentWatch.note("RulePen.apply", t);
            return "写入失败：" + t;
        }
    }

    /** 由 tick 驱动：到期还原。 */
    public static void tickRestore() {
        if (PENDING.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        java.util.Iterator<Saved> it = PENDING.iterator();
        while (it.hasNext()) {
            Saved s = it.next();
            if (now < s.at) {
                continue;
            }
            it.remove();
            try {
                GameRules r = s.level.getGameRules();
                net.minecraft.server.MinecraftServer srv = s.level.getServer();
                r.getRule(GameRules.RULE_DOMOBSPAWNING).set(s.spawn, srv);
                r.getRule(GameRules.RULE_MOBGRIEFING).set(s.grief, srv);
                r.getRule(GameRules.RULE_DAYLIGHT).set(s.daylight, srv);
                GuardEvents.reportThrottled("rulePenRestore", "[修867 世界规则笔] 已还原三条规则");
            } catch (Throwable t) {
                SilentWatch.note("RulePen.tickRestore", t);
            }
        }
    }
}
