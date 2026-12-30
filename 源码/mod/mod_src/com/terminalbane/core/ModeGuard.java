package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修353-W20 · 难度 / 游戏模式守卫】（红队第七轮 W20）
 *
 * <p>推演结论：`gameRules` 那 8 条已经有 {@code GuardTicker} 快照守护（keepInventory／daylight／…），
 * 但 **`gameType`（游戏模式）与 `difficulty`（难度）不在 GameRules 里** —— 全工程**零校验**。
 * 对手只要把玩家改成 **`SPECTATOR`／`ADVENTURE`** ⇒ **剑直接失效**（旁观者无法攻击、冒险模式不能破方块），
 * 而且玩家只会觉得"剑突然不能用了"。
 *
 * <p>刀法（客观判据，不点名任何 mod）：每秒校验服务端玩家的
 * {@code gameMode.getGameModeForPlayer()} 是否仍等于**首次见到的基线**；不等 ⇒
 * 告警（{@code [修353-W20 游戏模式守卫]}）并按 {@code BaneConfig.modeGuardFix}（默认开）**还原为基线**。
 *
 * <p>诚实边界：只盯"模式"这个开关，不动难度（难度是正常玩法可调的，改动只报不还原）。
 */
public final class ModeGuard {

    private static final AtomicLong FIXES = new AtomicLong();
    /** 【修1219】节流与告警基线按玩家分开：原来 lastTick 全局 ⇒ 多玩家每秒只检查一个人。 */
    private static final java.util.Map<java.util.UUID, Long> LAST_TICK =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
    private static final java.util.Map<java.util.UUID, String> LAST_ALERT =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, String>();
    private static volatile String lastNote = "";
    private static final java.util.Map<java.util.UUID, String> BASE =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, String>();

    private ModeGuard() {
    }

    /** 每秒一次（由 BaneGuard 的玩家 tick 驱动）。 */
    public static void tick(net.minecraft.server.level.ServerPlayer sp) {
        try {
            if (sp == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            java.util.UUID id = sp.getUUID();
            Long prev = LAST_TICK.get(id);
            if (prev != null && now - prev.longValue() < 1000L) {
                return;
            }
            LAST_TICK.put(id, Long.valueOf(now));
            if (LAST_TICK.size() > 256) {
                LAST_TICK.clear();   // 防止长期换号/假玩家导致无界增长
            }
            net.minecraft.world.level.GameType cur = null;
            try {
                cur = sp.gameMode.getGameModeForPlayer();
            } catch (Throwable t) {
                SilentWatch.note("ModeGuard.read", t);
                return;
            }
            if (cur == null) {
                return;
            }
            String name = cur.name();
            String base = BASE.get(id);
            if (base == null) {
                BASE.put(id, name);
                // 【修367-W33】基线合理性：旁观模式当基线 ⇒ 剑将永远无法攻击（可能被抢采样投毒）
                BaselineAudit.checkModeBase(name);
                return;
            }
            if (!name.equals(base)) {
                FIXES.incrementAndGet();
                lastNote = name + " → 还原 " + base;
                if (BaneConfig.modeGuardFix) {
                    try {
                        sp.setGameMode(net.minecraft.world.level.GameType.valueOf(base));
                    } catch (Throwable t) {
                        SilentWatch.note("ModeGuard.fix", t);
                    }
                }
                // 【修1219】只在"被改成的新模式"跳变时报一次：同一模式持续被写不再每 10 秒刷屏
                if (!name.equals(LAST_ALERT.get(id))) {
                    LAST_ALERT.put(id, name);
                    GuardEvents.reportThrottled("modeguard:" + id,
                            "[修353-W20 游戏模式守卫] 你的游戏模式被改为 " + name
                                    + (BaneConfig.modeGuardFix ? "（剑会直接失效）⇒ 已还原为 " + base
                                    : "（只告警：modeGuardFix=false）"));
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ModeGuard.tick", t);
        }
    }

    /** 还原/告警累计次数。 */
    public static long fixes() {
        return FIXES.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = FIXES.get();
            if (n == 0L) {
                return "模式守卫=0";
            }
            return "模式被改=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "模式守卫=?";
        }
    }
}