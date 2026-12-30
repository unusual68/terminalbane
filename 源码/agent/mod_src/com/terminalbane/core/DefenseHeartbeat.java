package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 【P2 · 2026-10-19】**防御心跳**：把“防御链到底还在不在跑”变成一条可观测的事实。
 *
 * <p><b>要治的病</b>：防御是“事件取消 + 每 tick 纠偏”的体系。一旦事件总线被拔线、tick 链被异常吞掉、
 * 或某个 {@code catch (Throwable ignored)} 把整段静默掉，玩家会**悄悄失去保护**，而且日志里什么都没有
 * （历史上“掉出世界死、救援 0 行”就是这么发生的）。原来的自检行只能证“启动时挂上了”，证不了“现在还在跑”。
 *
 * <p><b>做法</b>（只观测，不改行为）：
 * <ul>
 *   <li>{@link #beatTick()}：{@code BaneGuard.onPlayerTick} 每 tick 打点；</li>
 *   <li>{@link #beatDamage(String)}：真正取消了一次伤害（攻击/受击两条事件）就打点；</li>
 *   <li>{@link #beatDeath()}：真正拦下了一次死亡就打点；</li>
 *   <li>{@link #check(MinecraftServer)}：由 {@code GuardTicker} 每 100 tick 调一次 ——
 *       只要**有人带剑**而 tick 心跳超过 3 秒没更新 ⇒ 说明防御维持链已停摆 ⇒ 告警（60 秒节流）。</li>
 * </ul>
 * <p>对照模式（{@code labMode}）下防御本来就被有意关闭 ⇒ 不告警。
 */
public final class DefenseHeartbeat {

    private static volatile long lastTickMs = 0L;
    private static volatile long lastDamageMs = 0L;
    private static volatile long lastDeathMs = 0L;
    private static volatile long lastAlarmMs = 0L;
    /** 【P1 · 2026-10-20】应急维持（driveEmergency）最近一次时刻：总线被拔时它才是“还活着”的证据。 */
    private static volatile long lastEmergencyMs = 0L;
    private static volatile String lastDamageWhy = "";

    public static final AtomicLong TICK_BEATS = new AtomicLong();
    public static final AtomicLong DAMAGE_BEATS = new AtomicLong();
    public static final AtomicLong DEATH_BEATS = new AtomicLong();
    public static final AtomicLong EMERGENCY_BEATS = new AtomicLong();
    public static final AtomicLong ALARMS = new AtomicLong();

    private DefenseHeartbeat() {
    }

    public static void beatTick() {
        lastTickMs = TrustedClock.monoMillis();
        TICK_BEATS.incrementAndGet();
    }

    public static void beatDamage(String why) {
        lastDamageMs = TrustedClock.monoMillis();
        lastDamageWhy = why == null ? "" : why;
        DAMAGE_BEATS.incrementAndGet();
    }

    public static void beatDeath() {
        lastDeathMs = TrustedClock.monoMillis();
        DEATH_BEATS.incrementAndGet();
    }

    /** 【P1 · 2026-10-20】应急维持打点（agent 双驱动的兜底路径）。 */
    public static void beatEmergency() {
        lastEmergencyMs = TrustedClock.monoMillis();
        EMERGENCY_BEATS.incrementAndGet();
    }

    /** 距上次应急维持的毫秒数（从未跑过 = MAX_VALUE）。 */
    public static long emergencyAgeMs() {
        long t = lastEmergencyMs;
        if (t == 0L) {
            return Long.MAX_VALUE;
        }
        return Math.max(0L, TrustedClock.monoMillis() - t);
    }

    /**
     * 停摆检查（由 GuardTicker 节流调用）。
     *
     * @return true = 本次真的告警了
     */
    public static boolean check(MinecraftServer server) {
        try {
            // 【修1078】防御心跳分段开关：关=不做心跳体检与应急驱动（免死闸本身仍由事件链驱动）。
            // 【修1080】关掉时一次性节流提示：心跳是「事件链停摆」的唯一观测通道，关掉后排障期
            //   出事将无告警（只剩 DefenseSelfCheck 60s 弱兜底，且 damageMode=2 时自检整体跳过）。
            if (!BaneConfig.defHeartbeat) {
                com.terminalbane.core.GuardEvents.reportThrottled("hbOffNotice",
                        "【修1080】防御心跳观测已关：事件链若被拔线将无告警（应急驱动不受影响，仍由 GuardTicker/自检兜底）");
                return false;
            }
            if (server == null || DefenseSeal.labMode()) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (lastTickMs == 0L) {
                return false; // 还没进过世界：不判
            }
            boolean anyoneHolds = false;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                try {
                    if (BaneGuard.holding(p)) {
                        anyoneHolds = true;
                        break;
                    }
                } catch (Throwable ignored) {
                /* 允许：观测/清理失败不影响主流程 */
                }
            }
            if (!anyoneHolds) {
                return false; // 没人带剑 ⇒ 防御链本来就不需要跑
            }
            long silent = now - lastTickMs;
            if (silent <= 3000L) {
                return false;
            }
            // 【P1 · 2026-10-20】应急维持正在跑 ⇒ 不是“防御死了”，只是“事件路径被拔 + 兜底接管”
            if (now - lastEmergencyMs <= 3000L) {
                return false;
            }
            if (now - lastAlarmMs < 60_000L) {
                return false; // 60 秒节流，防刷屏
            }
            lastAlarmMs = now;
            ALARMS.incrementAndGet();
            String msg = "[防御心跳] 有人带剑，但防御维持链已停摆 " + (silent / 1000L)
                    + " 秒（最后一次打点=" + lastTickMs + "）⇒ 事件总线/tick 链可能被拔线，立即检查";
            try {
                ActionLedger.record("defenseHeartbeat", msg);
            } catch (Throwable ignored) {
            /* 允许：观测/清理失败不影响主流程 */
            }
            try {
                GuardEvents.report(msg);
            } catch (Throwable ignored) {
            /* 允许：观测/清理失败不影响主流程 */
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("DefenseHeartbeat.check", t);
            return false;
        }
    }

    /** 【D4 · 2026-10-20】距上次 tick 心跳的毫秒数（从未跑过 = MAX_VALUE）。 */
    public static long tickAgeMs() {
        long t = lastTickMs;
        if (t == 0L) {
            return Long.MAX_VALUE;
        }
        return Math.max(0L, TrustedClock.monoMillis() - t);
    }

    /** 【D4】距上次真正取消伤害的毫秒数（从未发生 = MAX_VALUE）。 */
    public static long damageAgeMs() {
        long t = lastDamageMs;
        if (t == 0L) {
            return Long.MAX_VALUE;
        }
        return Math.max(0L, TrustedClock.monoMillis() - t);
    }

    /** 自证行片段（给 A2 自检行/界面用）。 */
    public static String line() {
        try {
            long now = TrustedClock.monoMillis();
            String tickAge = lastTickMs == 0L ? "未启动" : ((now - lastTickMs) + "ms前");
            return "防御心跳=维持" + TICK_BEATS.get() + "/免伤" + DAMAGE_BEATS.get()
                    + "/免死" + DEATH_BEATS.get() + "/应急" + EMERGENCY_BEATS.get()
                    + "（最近" + tickAge
                    + (lastDamageWhy.isEmpty() ? "" : "，免伤源=" + lastDamageWhy)
                    + "，告警" + ALARMS.get() + "）";
        } catch (Throwable t) {
            return "防御心跳=?";
        }
    }
}
