package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【第32轮修217】**空转期巡查**（L5 反侦察层的补法·下：治"隐忍型"对手）。
 * <p>
 * 攻方手法：先探测（见 agent 侧 {@code ProbeAudit}），一旦确认我们在，就**转入隐身** ——
 * 不复活、不生成、不表现，只留一个空转 task。而我们的判据（隔离 / 墓碑 / 类型连坐）**全靠"行为"**：
 * 它不冒头，我们就无从判定，名单也一直挂着不落地。
 * <p>
 * 本类的做法：**不依赖它冒头**。只要隔离名单里还有在案目标，就每 {@code PASS_MS} 做一次**低强度巡查**
 * （只遍历实体表、只做名字/类型比对，不做任何改写）：
 * <ul>
 *   <li>仍见它冒头 → 记一条（说明它在反复试探）；</li>
 *   <li>连续静默 N 轮 → 记一条"已静默 ≈X 秒"。**这条日志本身就是情报**：它在潜伏，而不是我们漏了。</li>
 * </ul>
 * 全程只读，无副作用；闸门照旧咬住。
 */
public final class IdlePatrol {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-IdlePatrol");

    /** 巡查间隔（低强度：5 秒一趟）。 */
    private static final long PASS_MS = 5000L;
    /** 累计静默多少轮报一次（12 轮 ≈ 60 秒）。 */
    private static final int QUIET_REPORT_ROUNDS = 12;
    /** 两次播报的最小间隔。 */
    private static final long LOG_MIN_MS = 30_000L;

    private static long lastPass = 0L;
    private static long lastLog = 0L;
    private static int quietRounds = 0;
    private static int lastWatch = 0;

    private IdlePatrol() {
    }

    /** 由 {@link GuardTicker#tick} 每 tick 调用（内部自行节流到 5 秒一趟）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.idlePatrol || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // 【perf653】相位错峰：5s 周期固定偏移 2s，避免与其它 5s 全扫同拍。
            if (lastPass != 0L && !LagLedger.due(PASS_MS, 2000L)) {
                return;
            }
            if (now - lastPass < PASS_MS - 1000L) {
                return; // 同一 200ms 窗口只跑一次
            }
            lastPass = now;
            int watch = Suppressor.quarantineCount();
            lastWatch = watch;
            if (watch <= 0) {
                quietRounds = 0;
                return;
            }
            int seen = 0;
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    for (Entity e : StoragePurger.copyAll(level.getEntities().getAll())) { // 【修242 b5】快照化
                        if (e != null && Suppressor.trackedByGate(e)) {
                            seen++;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (seen > 0) {
                quietRounds = 0;
                if (now - lastLog > LOG_MIN_MS) {
                    lastLog = now;
                    LOG.info("[TerminalBane] 【空转期巡查】在案 {} 个 · 本轮仍见 {} 个（它在反复冒头，闸门持续咬住）",
                            watch, seen);
                }
            } else {
                quietRounds++;
                if (quietRounds % QUIET_REPORT_ROUNDS == 0 && now - lastLog > LOG_MIN_MS) {
                    lastLog = now;
                    LOG.info("[TerminalBane] 【空转期巡查】在案 {} 个 · 已静默 {} 轮（≈{} 秒）未见冒头"
                                    + "——若它在潜伏，闸门仍然咬住（这条本身就是情报：不是我们漏了）",
                            watch, quietRounds, (quietRounds * PASS_MS) / 1000L);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 体检 / 统计一行。 */
    public static String summaryLine() {
        try {
            return "在案=" + lastWatch + "｜静默轮=" + quietRounds;
        } catch (Throwable ignored) {
            return "不可用";
        }
    }
}