package com.terminalbane.core;

import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import org.slf4j.Logger;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「守护」后台（第27轮修1）：游戏规则守护 + 危险物品扫描。
 * <p>
 * 从 {@link EntityPurge#onServerTick} 里每 tick 调用（内部自行节流）：
 * <ul>
 *   <li><b>游戏规则守护</b>：进世界时给关键 gamerule 拍快照；每 3 秒对比，被对手改掉就写回；</li>
 *   <li><b>危险物品扫描</b>：每 2 秒扫玩家背包——类名含"对手前缀"的物品（如"死亡物品"）直接清除。</li>
 * </ul>
 */
public final class GuardTicker {

    private static final Logger LOG = LogUtils.getLogger();

    /** 守护的关键规则（官方名）。 */
    private static final GameRules.Key<?>[] GUARDED_RULES = {
            GameRules.RULE_KEEPINVENTORY,
            GameRules.RULE_DAYLIGHT,
            GameRules.RULE_WEATHER_CYCLE,
            GameRules.RULE_RANDOMTICKING,
            GameRules.RULE_MOBGRIEFING,
            GameRules.RULE_NATURAL_REGENERATION,
            GameRules.RULE_FALL_DAMAGE,
            GameRules.RULE_FIRE_DAMAGE,
    };

    private static final Map<GameRules.Key<?>, String> SNAPSHOT = new LinkedHashMap<>();
    /** 【CR85e】属性对账周期（原 5 秒 ⇒ 1 秒：对手每 tick 写 2048 时，5 秒一次永远输）。 */
    private static final long ATTR_CHECK_MS = 1000L;
    private static boolean snapshotted = false;
    private static long lastRuleCheck = 0L;
    private static long lastItemScan = 0L;
    private static long lastAttrCheck = 0L;
    /** 【车45ET · 修610】自家类型存量清洗是否已做（每局一次）。 */
    private static boolean selfTypeCleaned610 = false;

    /** 【修803】上次幽灵巡检时刻。 */
    private static volatile long lastGhostScanMs;
    /** 【修807】上次清理轮次。 */
    private static volatile long lastReapMs;
    /** 【修810】上次对象级执法时刻。 */
    private static volatile long lastObjectPurgeMs;
    private static volatile long lastRespawnSweepMs;   // 【修1059/修1060】复活粉碎+对手点名落盘
    /** 【修816】上次读 agent 状态文件时刻。 */
    private static volatile long lastAgentNoticeMs;
    /** 【修820】当前是否处于超预算降频态。 */
    private static volatile boolean budgetThrottled;
    /** 【修976b/修966b】上次"收尾体检"时刻（重入队列过期项 + 裸靶身份表）。 */
    private static volatile long lastHouseKeepMs;
    /** 【修1140/1141】金身双影子自检 + 函数体完整性证明的上次时刻（3 秒一轮，避 peak）。 */
    private static volatile long lastIntegrityProofMs;

    private GuardTicker() {
    }

    /** 【修458 双驱动】最近一次 tick 时刻（agent 侧看门狗读它判断“事件链是否被剥”）。 */
    public static volatile long lastTickMs = 0L;
    /** 【修1101】上次停摆采样时的服务端 tickCount（-1=未知）；用来区分"真停摆"与"本段被轮转跳过"。 */
    private static volatile int lastSampleTick = -1;
    /** 【修458 双驱动】最近一次的 server（供 agent 侧兜底驱动用）。 */
    private static volatile MinecraftServer tbLastServer;
    /** 【修458 双驱动】被 agent 兜底驱动的次数（走 server.execute ⇒ 仍在服务端线程上）。 */
    public static final java.util.concurrent.atomic.AtomicLong AGENT_DRIVEN =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 主动暂停不是事件链故障。由看门狗实时读取配置，不能靠 tick 更新暂停位：
     * EntityPurge 在 safe/lab 下本来就不会调用本类。
     */
    public static boolean isPausedByMode() {
        // 【20261227 热修】agent 侧修458 看门狗每 20s 反射调用本方法；单机暂停/加载期也应当算「主动暂停」，
        //   否则暂停 40s 后会被当成 tick 心跳停摆并强行兜底驱动（本局 04:36:40 累计停摆 8 次即此误报）。
        return DefenseSeal.safeMode() || DefenseSeal.labMode()
                || ClientPause.paused() || ClientPause.loading();
    }

    /**
     * 【修458 双驱动】由 agent 侧看门狗反射调用的兜底入口：
     * 不依赖 Forge 事件，把 tick **调度到服务端线程**上执行一次。
     */
    public static void tickFromAgent() {
        try {
            ModeSession.reconcile();
            if (isPausedByMode()) {
                return;
            }
            final MinecraftServer s = tbLastServer;
            if (s == null) {
                return;
            }
            s.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        // 排队后可能切换模式；执行时重新裁决，暂停的任务不记作已驱动。
                        if (isPausedByMode()) {
                            return;
                        }
                        AGENT_DRIVEN.incrementAndGet();
                        tick(s);
                    } catch (Throwable ignored) {
                        SilentWatch.count("guardTicker#114", ignored);
                    }
                }
            });
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#118", ignored);
        }
    }

    /** 桥的 drain 查找一次、缓存；没有桥（裁剪夹具）时静默跳过。 */
    private static volatile java.lang.reflect.Method BRIDGE_DRAIN;
    private static volatile boolean BRIDGE_LOOKED;

    private static void drainBridge(Object server) {
        try {
            if (!BRIDGE_LOOKED) {
                BRIDGE_LOOKED = true;
                try {
                    Class<?> c = Class.forName("com.terminalbane.core.BaneBridge");
                    BRIDGE_DRAIN = c.getMethod("drain", Object.class);
                } catch (Throwable ignored) {
                    SilentWatch.count("guardTicker#133", ignored);
                    /* 允许：裁剪夹具/未打包桥时没有这个类 */
                }
            }
            if (BRIDGE_DRAIN != null) {
                BRIDGE_DRAIN.invoke(null, server);
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.bridgeDrain", t);
        }
    }

    // 常规驱动与兜底驱动都在服务端线程执行。只数实际进入调度的次数，外层可能跳帧。
    private static long gtTick;
    private static final long SOFT_BUDGET_NS = 4_000_000L;
    public static final java.util.concurrent.atomic.AtomicLong TAIL_BUDGET_SKIPS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 尾段软预算：只记录本次尾段内真正到期、但来不及运行的任务。 */
    private static boolean gtBudgetOk(long tailDeadlineNs) {
        if (System.nanoTime() - tailDeadlineNs < 0L) {
            return true;
        }
        TAIL_BUDGET_SKIPS.incrementAndGet();
        return false;
    }

    public static void tick(MinecraftServer server) {
        // 【20261225】重复动作闸：只更新服务端线程/时间戳（O(1)），采样由独立守护线程在 tick 过慢/日志洪泛时执行。
        try {
            RepeatActionBrake.onServerTick(server);
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#repeatBrake", ignored);
        }
        // 【20261225】日志降噪：每 5 秒确认一次 Log4j2 过滤器还在（配置重载/换根配置后自动重挂）。
        try {
            LogNoiseGuard.ensure();
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#logNoise", ignored);
        }
        // 【2026-12-16】死亡物品强杀后的强制死亡维持（不依赖物品 inventoryTick）：续自伤会话 + 钉真血槽 0
        try {
            long _gtDts = Prof.begin(); try { DeathTickSweep.serverTick(server); } finally { Prof.end("GT:DeathTickSweep", _gtDts); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#forcedDead", ignored);
        }
        // 【修1083】看门狗喂食：BaneBytecodeGuard.heartbeat 全工程原本 0 调用 ⇒ serverTicks 恒 0，
        //   看门狗在世界就绪后累计 serverStallMs ⇒ 每 ~62 秒必报一次「tick 已停住」（12-02 局实锤）。
        //   GuardTicker 由 EntityPurge 主 tick 驱动，是最稳的服务端每 tick 喂食点（不依赖可被拔的挂钩）。
        try {
            BaneBytecodeGuard.heartbeat(true);
        } catch (Throwable ignored) {
            /* 允许：心跳失败只影响看门狗精度 */
        }
        // 【修1090】字段回溯基线：必须在任何战斗之前拍（旧版首刀才拍，会把对手回滚后的空状态
        //   当基线）。幂等，已拍过就什么都不做。
        try {
            long _gtFb = Prof.begin(); try { com.terminalbane.core.FieldBacktrack.prime(); } finally { Prof.end("GT:FieldBacktrack", _gtFb); }
        } catch (Throwable ignored) {
            /* 允许：回溯不可用不影响主 tick */
        }
        // 【修1032】战斗诊断广播需要 server 引用（只在主线程发送；绑定本身 O(1)）
        try {
            CombatDiag.bindServer(server);
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#168", ignored);
            /* 允许：诊断绑定失败不影响 tick */
        }
        ModeSession.reconcile();
        // 所有驱动共用的执行闸，必须在心跳及任何写入前；不依赖调用方记得检查。
        if (isPausedByMode()) {
            return;
        }
        // 【修1123】维度切换宽限：跨维度后的头 8 秒，本调度器整体让路。
        //   12-07 19:04 局实锤：进下界时单 tick 31837ms，恢复瞬间栈顶就是这里（lambda$onServerTick$18）。
        //   心跳/字段基线已在上面喂过/拍过，这里让路不影响"人能不能动"。
        if (DimensionGrace.active()) {
            return;
        }
        final long round = ++gtTick;
        // 头部的三项巡检按不同相位调度，绝不沿用上一轮尾段的截止时间。
        final long headDeadlineNs = System.nanoTime() + SOFT_BUDGET_NS;
        // 【20261227 · 缺口补齐】处决点即时扫尾 / 移除包节拍重播 / 随身禁生场跟随（空表 O(1) 早退）。
        try {
            long _gtKs = Prof.begin(); try { KillSiteSeal.tick(server); } finally { Prof.end("GT:KillSiteSeal", _gtKs); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#killSiteSeal", ignored);
        }
        try {
            long _gtRr = Prof.begin(); try { RemovalReplay.tick(server); } finally { Prof.end("GT:RemovalReplay", _gtRr); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#removalReplay", ignored);
        }
        try {
            long _gtSf2 = Prof.begin(); try { SpawnField.tickServer(server); } finally { Prof.end("GT:SpawnField", _gtSf2); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#spawnField", ignored);
        }
        // 【修1145 · v60】持我方剑可飞行：服务端每 tick 授权/回收，onUpdateAbilities 同步客户端。
        //   放在模式/维度让路之后：暂停或刚跨维度时不改玩家能力（避免与宽限语义冲突）。
        try {
            long _gtSf = Prof.begin(); try { com.terminalbane.core.SwordFlight.tick(server); } finally { Prof.end("GT:SwordFlight", _gtSf); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#swordFlight", ignored);
        }
        // 【修1086】处决分级队列：预算打满时排进来的目标在这里按威胁度出队
        //   （重档 1/ tick · 轻档 8/ tick；内部自带异常吞掉，不影响主 tick）。
        if (BaneConfig.executionQueue) {
            try {
                long _gtEq = Prof.begin(); try { ExecutionQueue.tick(); } finally { Prof.end("GT:ExecQueue", _gtEq); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#queue", ignored);
                /* 允许 */
            }
        }
        // 【修1134 · v56】击杀收尾状态机：独立计时器推进 N tick 后统一 KILLED 清理，
        //   治"一次性收尾后诈尸/回填"（参考通用 DeathTakeover 状态机纪律）。
        if (BaneConfig.killStateMachine) {
            try {
                long _gtKsm = Prof.begin(); try { com.terminalbane.core.KillStateMachine.tick(server); } finally { Prof.end("GT:KillSM", _gtKsm); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#killSM", ignored);
                /* 允许 */
            }
        }
        // 【20261218 · P0-4】PROTECTED 周期幂等修复：每 200 tick 刷新受守护实体/玩家的状态位。
        if (round % 200 == 0 && System.nanoTime() - headDeadlineNs < 0L) {
            try {
                long _gtPs = Prof.begin(); try { ProtectionService.maintenance(server); } finally { Prof.end("GT:Protect", _gtPs); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#protect", ignored);
                /* 允许 */
            }
        }
        // 【20261218 · P0-3】ERASED 周期复查防回挂：每 100 tick 扫一遍实体表。
        if (round % 100 == 50 && System.nanoTime() - headDeadlineNs < 0L) {
            try {
                long _gtEs = Prof.begin(); try { ErasedState.sweep(server); } finally { Prof.end("GT:EraseSweep", _gtEs); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#eraseSweep", ignored);
                /* 允许 */
            }
        }
        // 【20261227】自有注册项快速复查：每 20 tick 核对/回写我方全部物品/实体类型的注册映射（O(自有条目数)，轻量）。
        //   与 RegistryGuard 的 10 秒告警解耦：发现异常时立刻回写，查询间隙由注册表 fallback 兜底。
        if (round % 20 == 6) {
            try {
                long _gtRs = Prof.begin(); try { RegistrySelfHeal.verifyAndRepair(); } finally { Prof.end("GT:RegSelfHeal", _gtRs); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#regSelfHeal", ignored);
                /* 允许 */
            }
        }
        // 【20261222 · P0-2】表漂移守卫：每 20 tick 用直接句柄复核身份锚点，发现残影再摘。
        if (round % 20 == 5 && System.nanoTime() - headDeadlineNs < 0L) {
            try {
                long _gtTd = Prof.begin(); try { TableDriftGuard.tick(server); } finally { Prof.end("GT:TableDrift", _gtTd); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#tableDrift", ignored);
                /* 允许 */
            }
        }
        // 【修1088】实体压力层：点名对手属性压制 + AI 解除（内部 16 tick 节流）。
        // 【修1091】同族四个面（modifier/效果/NBT/Cap 侦察）也挂在同一个循环里，省一次全实体遍历。
        if (BaneConfig.attributeSuppress || BaneConfig.aiDisarm
                || BaneConfig.attributePurge || BaneConfig.effectStrip
                || BaneConfig.nbtStateScrub || BaneConfig.capabilityRecon) {
            try {
                long _gtEp = Prof.begin(); try { EntityPressure.tick(); } finally { Prof.end("GT:EntityPressure", _gtEp); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#pressure", ignored);
                /* 允许 */
            }
        }
        // 【修1274】血量层持续施压窗口（ 外部生命实现 sustained-pressure：按回填速率把读数走到目标）
        if (BaneConfig.sustainedPressure) {
            try {
                long _gtSp = Prof.begin(); try { SustainedPressure.tick(); } finally { Prof.end("GT:SustainedPressure", _gtSp); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#sustained", ignored);
                /* 允许 */
            }
        }
        // 【tbred-20261123 · B3】固定 10s 收窗：只记录事件竞位，不取消、不重投、不自动处置。
        if (BaneConfig.eventArbiter) {
            try {
                for (EventArbitration.Window window : EventArbitration.poll()) {
                    if (window != null && window.starved()) {
                        String detail = window.detail()
                                + "｜判据=EventArbitration#judge｜影响=" + window.surface.label
                                + " 默认优先级处理器（只提示，不下刀）";
                        ActionLedger.record("事件对账", detail);
                        GuardEvents.reportThrottled("eventArbiter:" + window.surface.name(),
                                "【V10 事件对账】" + detail);
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("GuardTicker.eventArbiter", t);
            }
        }
        // 【修458 双驱动】记心跳（agent 侧看门狗据此判断事件链是否停摆）+ 缓存 server
        // 【APK 控制台 · 2026-11-23】桥命令队列：每 tick 最多 4 条，主线程执行。
        //   用反射而不是符号引用：本类会被"裁剪夹具"单独编译（测试只带少量桩），
        //   直接写 BaneBridge.drain 会让那些夹具编译失败（实测 2026-11-23 安全兜底回归）。
        long _gtBridge = Prof.begin();
        try {
            drainBridge(server);
        } finally {
            Prof.end("GT:BridgeDrain", _gtBridge);
        }
        // 【修1020】对手"每刀字段回滚"检测 + 自愈重放（canary 非 final，检测 200ms 一轮）
        long _gtState = Prof.begin();
        try {
            com.terminalbane.core.StateIntegrity.tick(server);
        } catch (Throwable ignored) {
            SilentWatch.note("GuardTicker.stateIntegrity", ignored);
        } finally {
            Prof.end("GT:StateIntegrity", _gtState);
        }
        // 【修1140/1141】金身双影子一致性自检 + 函数体完整性证明（3 秒一轮，避 peak）
        long _gtInt = Prof.begin();
        try {
            long nowIp = TrustedClock.monoMillis();
            if (nowIp - lastIntegrityProofMs >= 3000L) {
                lastIntegrityProofMs = nowIp;
                // 函数体完整性证明：判据行为被改写即告警
                com.terminalbane.core.BodyProofCanary.beat();
                // 金身双影子：对每个在线持剑/金身玩家 arm + 一致性核对（不一致改回 armed 基线）
                if (BaneConfig.goldenTwinGuard) {
                    for (net.minecraft.server.level.ServerPlayer ip : server.getPlayerList().getPlayers()) {
                        try {
                            if (ip == null) continue;
                            java.util.UUID ipId = ip.getUUID();
                            com.terminalbane.core.GoldenTwinState.arm(ipId);
                            com.terminalbane.core.GoldenTwinState.verifyOrRepair(ipId);
                        } catch (Throwable ignored) { /* 单玩家失败不影响其它 */ }
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.note("GuardTicker.integrityProof", ignored);
        } finally {
            Prof.end("GT:IntegrityProof", _gtInt);
        }
        // 【修1037】不死实体收容（篡改型生物/篡改型Boss/第三方终端）：总线止损 + 停 tick + 对象身份逐层删键 + 世界核验
        long _gtImm = Prof.begin();
        try {
            ImmortalCustody.tickServer(server);
        } catch (Throwable ignored) {
            SilentWatch.note("GuardTicker.immortalCustody", ignored);
        } finally {
            Prof.end("GT:ImmortalCustody", _gtImm);
        }
        // 【修1039】通用 Boss 血条补清（每 5 秒；处决/收容名单 60 秒内防第三方重加）
        long _gtBoss = Prof.begin();
        try {
            BossBarPurge.tickServer(server);
        } catch (Throwable ignored) {
            SilentWatch.note("GuardTicker.bossBarPurge", ignored);
        } finally {
            Prof.end("GT:BossBarPurge", _gtBoss);
        }
        // 【修1028 · P3】盲区打点：头段（类巡检/补桩）单独计时，gen1014 自认"分项未覆盖头/尾、
        //   ≈2.27s 盲区无法归因"。只加 Prof，不改行为。
        long _gtHead = Prof.begin();
        try {
            ClassPatrol.tick(server);
        } catch (Throwable ignored) {
            SilentWatch.note("GuardTicker.classPatrol", ignored);
        }
        Prof.end("GT:头段", _gtHead);   // 【修1028】头段计时结束
        // 【修820】预算结算：每秒一次；超预算就把最肥巡检降频（不关闭）
        long _gtTb = Prof.begin();
        try {
            if (com.terminalbane.core.TickBudget.settle() && com.terminalbane.core.TickBudget.over()) {
                budgetThrottled = true;
            } else if (!com.terminalbane.core.TickBudget.over()) {
                budgetThrottled = false;
            }
        } catch (Throwable t2) {
            SilentWatch.note("GuardTicker.budget", t2);
        } finally {
            Prof.end("GT:TickBudget", _gtTb);
        }
        // 【修809】tick 停摆归因：算与上一次 tick 的间隔，超阈值抓现场
        try {
            long nowT = com.terminalbane.core.TrustedClock.monoMillis();
            if (lastTickMs > 0) {
                // 【修1101】带三样证据再判：
                //   ① tickCount 增量（服务端到底有没有推进）；
                //   ② 采样时刻是否暂停/加载；
                //   ③ 这段间隔里有没有出现过暂停点（恢复后 paused() 已是 false，必须回查）。
                int tc = -1;
                try {
                    tc = server.getTickCount();
                } catch (Throwable ignored) {
                    /* 允许：取不到就用旧口径 */
                }
                boolean pausedNow = com.terminalbane.core.ClientPause.paused()
                        || com.terminalbane.core.ClientPause.loading();
                if (pausedNow
                        || com.terminalbane.core.ClientPause.lastPauseHitMs() > lastTickMs) {
                    // 空档里含暂停/加载 ⇒ 服务端不 tick 是预期行为，直接续期
                    lastTickMs = nowT;
                    lastSampleTick = tc;
                } else {
                    int delta = lastSampleTick < 0 || tc < 0 ? -1 : (tc - lastSampleTick);
                    lastSampleTick = tc;
                    com.terminalbane.core.TickAttributor.sample(nowT - lastTickMs, delta, false);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.tickAttributor", t);
        }
        // 【修816】读 agent 状态文件：告警/disarm 变化 → 台账 → 事件流
        long _gtNotice = Prof.begin();
        try {
            long nowA = TrustedClock.monoMillis();   // 【修1066】墙钟→单调钟
            if (nowA - lastAgentNoticeMs >= 5000L) {
                lastAgentNoticeMs = nowA;
                com.terminalbane.core.AgentNoticeReader.scan();
                // 【修1101 · 审查 P0-1】顺带读"漂移交接"名单（同一 5 秒节流、同一个文件目录）
                com.terminalbane.core.AgentDriftHandoff.scan();
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.agentNotice", t);
        } finally {
            Prof.end("GT:AgentNotice", _gtNotice);
        }
        // 【修812】只提交或收取已完成结果；文件读取移出服务端 tick，保留 30s/180s 自适应周期。
        try {
            NativeWatcher.tick(TrustedClock.monoMillis(), budgetThrottled);
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.nativeScan", t);
        }
        // 【修810】对象级执法：仅开启时每 2 秒扫一次玩家周围
        try {
            if (com.terminalbane.core.ObjectPurge.enabled || com.terminalbane.core.BaneConfig.objectPurgeEnabled) {
                long nowO = TrustedClock.monoMillis();   // 【修1066】墙钟→单调钟
                if (nowO - lastObjectPurgeMs >= 2000L) {
                    lastObjectPurgeMs = nowO;
                    long o0 = System.nanoTime();
                    java.util.List<net.minecraft.server.level.ServerPlayer> ps =
                            server.getPlayerList().getPlayers();
                    if (ps != null && !ps.isEmpty()) {
                        // 【修1061】①开关同时认配置键（objectPurgeEnabled）②扫玩家所在维度（旧实现固定
                        //   server.overworld()——玩家在下界时方块实体执法永远扫不到）。
                        // 【修1066】旧实现只服务 ps.get(0)：多人服上除 1 号玩家外的方块实体执法全部失效
                        //   （语义错误）。现在遍历所有在线玩家各扫一轮（各自 2 秒节流不变；
                        //   ObjectPurge.purge 内部有单轮上限兜着，不会随人数放大开销）。
                        long _gtObj = Prof.begin();
                        try {
                            for (int i = 0; i < ps.size(); i++) {
                                net.minecraft.server.level.ServerPlayer p = ps.get(i);
                                if (p != null) {
                                    com.terminalbane.core.ObjectPurge.purge(p.serverLevel(), p);
                                }
                            }
                        } finally {
                            Prof.end("GT:对象清场", _gtObj);
                        }
                    }
                    GuardProfiler.record("objectPurge", System.nanoTime() - o0);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.objectPurge", t);
        }
        // 【修1059/修1060】复活粉碎 + 对手点名落盘：2 秒墙钟周期（与对象清场同风格，异常各自吞）
        long _gtRes = Prof.begin();
        try {
            long nowX = TrustedClock.monoMillis();   // 【修1066】墙钟→单调钟
            if (nowX - lastRespawnSweepMs >= 2000L) {
                lastRespawnSweepMs = nowX;
                com.terminalbane.core.RespawnCrusher.tick(server);
                com.terminalbane.core.OpponentLedger.flush();
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.respawnSweep", t);
        } finally {
            Prof.end("GT:RespawnCrusher", _gtRes);
        }
        // 【修807】对手监听器清理：只在显式开启时工作，每 40 tick 一轮
        try {
            if (com.terminalbane.core.ListenerReaper.enabled) {
                long nowR = TrustedClock.monoMillis();   // 【修1066】墙钟→单调钟
                if (nowR - lastReapMs >= 2000L) {
                    lastReapMs = nowR;
                    long r0 = System.nanoTime();
                    long _gtLr = Prof.begin(); try { com.terminalbane.core.ListenerReaper.reap(); } finally { Prof.end("GT:监听器清理", _gtLr); }
                    GuardProfiler.record("listenerReap", System.nanoTime() - r0);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.reap", t);
        }
        // 【修803】幽灵实体巡检：每 5 秒一轮（半幽灵 / 死而不消），只统计+记账，不动手。
        try {
            long now = TrustedClock.monoMillis();   // 【修1066】墙钟→单调钟
            if (now - lastGhostScanMs >= (budgetThrottled ? 15000L : 5000L)) {
                lastGhostScanMs = now;
                long g0 = System.nanoTime();
                net.minecraft.server.level.ServerLevel overworld = server.overworld();
                if (overworld != null) {
                    long _gtHid = Prof.begin(); try { HiddenEntityScanner.scan(overworld); } finally { Prof.end("GT:隐藏实体", _gtHid); }
                }
                GuardProfiler.record("ghostScan", System.nanoTime() - g0);
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.ghostScan", t);
        }
        // 【修976b/修966b】每 30 秒收尾体检：重入队列过期项（防 Entity 强引用常驻）＋ 裸靶身份表（防只增不减）。
        //   空队列/空表是 O(1) 早退，不进热路径预算。
        long _gtHk = Prof.begin();
        try {
            long nowHk = com.terminalbane.core.TrustedClock.monoMillis();
            if (nowHk - lastHouseKeepMs >= 30000L) {
                lastHouseKeepMs = nowHk;
                try {
                    com.terminalbane.core.BaneCore.reentryTick();
                } catch (Throwable ignored) {
                    SilentWatch.count("guardTicker#374", ignored);
                    /* 允许 */
                }
                try {
                    int pruned = com.terminalbane.core.OwnedFakePlayer.pruneRemoved();
                    if (pruned > 0) {
                        GuardEvents.reportThrottled("ownFake966b:prune",
                                "[修966 身份表] 周期剔除已移除的裸靶实例 " + pruned + " 个");
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("guardTicker#383", ignored);
                    /* 允许 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardTicker.housekeep", t);
        } finally {
            Prof.end("GT:HouseKeep", _gtHk);
        }
        try {
            lastTickMs = com.terminalbane.core.TrustedClock.monoMillis();
            tbLastServer = server;
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#393", ignored);
        }
        // 【D5 · 2026-10-20】事件链停摆兜底：agent 双驱动进来时，服务端事件 tick 心跳已老 ⇒ 关键维持
        long _gtBusEm = Prof.begin();
        try {
            if (BusGuard.serverTickAgeMs() > 2000L) {
                BaneGuard.driveEmergency(server);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#400", ignored);
            /* 允许：兜底维持失败不能连累 tick */
        } finally {
            Prof.end("GT:BusEmergency", _gtBusEm);
        }
        // 【CR85s】改血的 2 tick 后复核（诊断：区分“当场写下去”与“下一 tick 被回夹”）
        try {
            long _gtHoa = Prof.begin();
            try { HealthOnlyAttack.afterTick(server); } finally { Prof.end("GT:HealthOnlyAfter", _gtHoa); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#406", ignored);
            /* 允许：诊断失败不能连累 tick */
        }
        // 【20261226】处决事务：1/5/20 tick 复核 + 最终战斗黑匣子（只处理在册事务，空队列零开销）
        try {
            long _gtEt = Prof.begin();
            try { ExecutionTxn.tick(server); } finally { Prof.end("GT:ExecTxn", _gtEt); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#406a", ignored);
            /* 允许：事务复核失败不能连累 tick */
        }
        // 【CR85s2】改血：服务端 tick 末把钉住的靶子血写 0（此时实体自己的 tick 已跑完，
        //   下一 tick 的 baseTick 才会看到 0 ⇒ deathTime 连续 +1 ⇒ 20 tick 被原版移除）
        // 【20261223-5】加 Prof 计时：上一局"第19段 2977ms / tick 5435ms"里它是头号嫌疑，
        //   下局 [修654 分项耗时] 的 GT:HealthPin 会直接给出它的毫秒数。
        try {
            long _gtHp = Prof.begin();
            try { HealthOnlyAttack.pinTick(server); } finally { Prof.end("GT:HealthPin", _gtHp); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#413", ignored);
            /* 允许：钉血失败不能连累 tick */
        }
        // 【D4 · 2026-10-20】防御有效性自检（内部 60 秒节流；异常会当场补注册 + 兜底维持）
        try {
            // 自检会续剑契/补注册，不是纯观测；总闸关闭不能把 protectedNow=false 当故障修复。
            if (DefenseSeal.defenseEnabled()) {
                long _gtDsc = Prof.begin(); try { DefenseSelfCheck.tick(server); } finally { Prof.end("GT:DefenseSelfCheck", _gtDsc); }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#422", ignored);
            /* 允许：自检失败不能连累 tick */
        }
        // 【车45EM ·修602】QoS二期：本拍巡检簇总耗时开测（保命核心集不降）
        long tbQoST0 = com.terminalbane.core.Qos.beginInternal(); // 【perf653】内部热路径：不再每 tick 抓栈验来源
        // 【车45EY ·修615】卡顿归因台账：每 tick 记间隔（>500ms 记卡顿；≥1s 抓现场 → FCL/terminalbane-lag-ledger.txt）
        try {
            long _gtLl = Prof.begin(); try { com.terminalbane.core.LagLedger.tick(server); } finally { Prof.end("GT:LagLedger", _gtLl); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#430", ignored);
        }
        // 【CR86a】一局一行：把 28 个自证类的数字压成一条可对比记录（内部 60s 节流 + 只在服务端）。
        //   为什么放这里：GuardTicker.tick 是唯一"必定每 tick 都在服务端跑"的地方。
        try {
            long _gtSd = Prof.begin(); try { com.terminalbane.core.SessionDigest.tick(); } finally { Prof.end("GT:SessionDigest", _gtSd); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#436", ignored);
            /* 允许：摘要写盘失败不能连累 tick（SessionDigest 内部已记账 + 只报一次） */
        }
        // 【车45FB ·修619】配置覆盖自检（首帧一次）：字段在、配置文件没键 ⇒ 告警（防“点了保存没保存”再静默复发）
        try {
            BaneConfig.coverageCheckOnce();
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#442", ignored);
        }
        // 【修1028 · P3】尾段打点开始：从"档位地板/服务表/Mixin面/哨兵"到 tick 收尾（gen1014 盲区另半段）。
        long _gtTail = Prof.begin();
        final long tailDeadlineNs = System.nanoTime() + SOFT_BUDGET_NS;
        final boolean evenRound = (round & 1L) == 0;
        long tailSkip0 = TAIL_BUDGET_SKIPS.get();
        // 【修459 总档位】首次进世界时应用“档位地板”（只拉高关键防线；观测/常规档不强制）
        try {
            long _gtCl = Prof.begin();
            try {
                com.terminalbane.core.CounterLevel.applyOnce();
                // 【接手轮 · 复核 P2】改档即时生效（原来改档要重启，而界面却按新档自证）
                com.terminalbane.core.CounterLevel.applyOnChange();
            } finally {
                Prof.end("GT:CounterLevel", _gtCl);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#453", ignored);
            /* 允许：档位应用失败不能连累 tick */
        }
        // 【修460 刀A】服务表自证：磁盘 mod 数 vs 运行期加载数（差集=jar 在但没被加载 ⇒ 疑被 exclude）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            long _gtSl = Prof.begin();
            try {
                // 【车45EY ·修615】错峰：服务表 5s 周期、相位 2.5s（与 Mixin面/方法哨兵/快照对账 错开 ⇒ 削同拍尖峰）
                if (com.terminalbane.core.LagLedger.due(5000L, 2500L)) {
                    com.terminalbane.core.ServiceLedger.tick();
                }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#466", ignored);
            } finally {
                Prof.end("GT:ServiceLedger", _gtSl);   // 【20261227 · Prof】尾段未知热点标注
            }
            com.terminalbane.core.Qos.note("服务表", tbQ);
        }
        // 【修460 刀B】Mixin 面自证：声明数 vs 实际加载数（配置被剥=静默失效）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            long _gtMp = Prof.begin();
            try {
                // 【车45EY ·修615】错峰：7s 周期、相位 0
                if (com.terminalbane.core.LagLedger.due(7000L, 0L)) {
                    com.terminalbane.core.MixinPresence.tick();
                }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#480", ignored);
            } finally {
                Prof.end("GT:MixinPresence", _gtMp);   // 【20261227 · Prof】尾段未知热点标注
            }
            com.terminalbane.core.Qos.note("Mixin面", tbQ);
        }
        // 【20261226 · 学 某外部实现 的 Mixin 配置面自保】mod 侧兜底 + 观测：
        //   MixinSelfGuard 每 20 tick 自行节流；自己用公开 Mixins.getConfigs() 核验/重插己方 Config，
        //   并在 agent（terminalbane.mixinGuard.agent=active）生效时只核验、不重插 processor 列表，
        //   避免与 agent 的 MixinConfigGuard 线程竞态。费用很低（20 tick 一次 Set 扫描），不随 LoadShed 跳过，
        //   否则降载期恰好是配置最容易被摘的窗口。
        try {
            long _gtMsg = Prof.begin();
            try {
                com.terminalbane.core.MixinSelfGuard.tick();
            } finally {
                Prof.end("GT:MixinSelfGuard", _gtMsg);   // 【20261227 · Prof】20:37:24 2125ms 停摆同拍有它首次状态日志，先给这里命名
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#MixinSelfGuard", ignored);
        }
        // 【修461 刀B】总清哨兵：实体总数骤降（疑 killAll 类手法）
        try {
            long _gtWs = Prof.begin(); try { com.terminalbane.core.WipeSentinel.tick(server); } finally { Prof.end("GT:WipeSentinel", _gtWs); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#487", ignored);
        }
        // 【修461 刀B】区块身份哨兵：同坐标区块对象被替换（疑 ChunkReset）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                long _gtCi = Prof.begin(); try { com.terminalbane.core.ChunkIdentityGuard.tick(server); } finally { Prof.end("GT:ChunkIdentity", _gtCi); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#496", ignored);
            }
            com.terminalbane.core.Qos.note("区块身份", tbQ);
        }
        // 【修465】方法哨兵：返回值/副作用探针（抓 allreturn / wrapall 症状）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                // 【车45EY ·修615】错峰：60s 周期、相位 13s（原来与 Mixin面/服务表 同拍叠加）
                if (com.terminalbane.core.LagLedger.due(60_000L, 13_000L)) {
                    long _gtMs = Prof.begin(); try { com.terminalbane.core.MethodSentinel.tick(); } finally { Prof.end("GT:MethodSentinel", _gtMs); }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#510", ignored);
            }
            com.terminalbane.core.Qos.note("方法哨兵", tbQ);
        }
        // 【修466】静态字段哨兵（对 StaticFieldRollback）
        if (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.quiet()) { // 【修468/车45EM】降载或隐忍期跳过该高开销巡检
            com.terminalbane.core.LoadShed.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                long _gtSfs = Prof.begin(); try { com.terminalbane.core.StaticFieldSentinel.tick(); } finally { Prof.end("GT:StaticField", _gtSfs); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#521", ignored);
            }
            com.terminalbane.core.Qos.note("静态字段", tbQ);
        }
        // 【修466】链心跳矩阵（对 ForgeBusTakeover：点名哪条链停了 + 触发 BusGuard 救援）
        if (evenRound && gtBudgetOk(tailDeadlineNs)) {
            try {
                long _gtCm = Prof.begin(); try { com.terminalbane.core.ChainMatrix.tick(); } finally { Prof.end("GT:ChainMatrix", _gtCm); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#529", ignored);
            }
        }
        // 【修466】静默杀哨兵（对 AttackHandler：死亡但无伤害来源 ⇒ 点名）
        if (!evenRound && gtBudgetOk(tailDeadlineNs)) {
            try {
                long _gtSdw = Prof.begin(); try { com.terminalbane.core.SilentDeathWatch.tick(server); } finally { Prof.end("GT:SilentDeathWatch", _gtSdw); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#536", ignored);
            }
        }
        // 【修663】假玩家神躯：与档位无关的血量兜底（对手直写 DATA_HEALTH_ID 会绕开 setHealth）
        long tbFakeWard = System.nanoTime();
        try {
            long _gtFhw = Prof.begin(); try { com.terminalbane.core.FakeHolderWard.tick(server); } finally { Prof.end("GT:FakeHolderWard", _gtFhw); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#543", ignored);
            /* 允许：假玩家神躯兜底失败不能拖停整个守卫 tick（下一 tick 会再来一次） */
        }
        // 修665：玩家列表为锚 ⇒ 实体表/血槽被反射直写掏掉时，用**同一实例**补回（不新建、不换 UUID）
        if (FakeHolderSpawner.hasAnchorTargets() && gtBudgetOk(tailDeadlineNs)) {
            try {
                long _gtFha = Prof.begin(); try { FakeHolderAnchor.anchor(server); } finally { Prof.end("GT:FakeHolderAnchor", _gtFha); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#552", ignored);
            }
        }
        com.terminalbane.core.Qos.note("假玩家神躯", tbFakeWard);
        // 真人锚定：每两轮一次。先查预算再取请求，常规轮也要消费，避免同一请求连跑两次。
        long tbPlayerWard = System.nanoTime();
        if ((evenRound || PlayerAnchor.forcePending()) && gtBudgetOk(tailDeadlineNs)
                && (PlayerAnchor.consumeForce(200L) || evenRound)) {
            try {
                long _gtPa = Prof.begin(); try { com.terminalbane.core.PlayerAnchor.tick(server); } finally { Prof.end("GT:PlayerAnchor", _gtPa); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#564", ignored);
                /* 允许：真人护体失败不能拖停整个守卫 tick（下一 tick 会再来一次） */
            }
        }
        com.terminalbane.core.Qos.note("真人护体", tbPlayerWard);

        // 【修429】同上（服务端侧观察位）
        try {
            long _gtAsw = Prof.begin(); try { AgentSilenceWatch.tick(); } finally { Prof.end("GT:AgentSilence", _gtAsw); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#573", ignored);
        }
        // 【车45DO · 修585】反制链 AntiRecur：嫌疑板同源复发 ≥3（30min 窗）⇒ 写「建议点名」（只建议不下刀）
        try {
            long _gtAr = Prof.begin(); try { AntiRecur.tick(); } finally { Prof.end("GT:AntiRecur", _gtAr); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#578", ignored);
        }
        // 【车45DQ · 修587】P5 自证行快照对账（每 300s 采一份；与上一份 diff）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            long _gtScs = Prof.begin();
            try {
                // 【车45EY ·修615】错峰：300s 周期、相位 47s
                if (com.terminalbane.core.LagLedger.due(300_000L, 47_000L)) {
                    SelfCheckSnap.tick();
                }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#590", ignored);
            } finally {
                Prof.end("GT:SelfCheckSnap", _gtScs);   // 【20261227 · Prof】尾段未知热点标注
            }
            com.terminalbane.core.Qos.note("快照对账", tbQ);
        }
        // 【车45DW · 修590】跨局对账（写/读 store-last 快照；启动一次历史在案 + drill 比对）
        try {
            long _gtCs = Prof.begin(); try { CrossSession.tick(); } finally { Prof.end("GT:CrossSession", _gtCs); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#597", ignored);
        }
        // 【车45ES ·修609】傀儡哨兵：登记 + 被清场/移除后自动重建（内部 1s 自节流；保护性，不降载）
        long tbWarden = System.nanoTime();
        if (round % 3 == 0 && gtBudgetOk(tailDeadlineNs)) {
            try {
                long _gtWk = Prof.begin(); try { WardenKeeper.tick(server); } finally { Prof.end("GT:WardenKeeper", _gtWk); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#604", ignored);
            }
        }
        // 【perf653】把「傀儡链」（TrackHeal/Pickup/DropDedupe/MemoryReconcile/DeathItemSweep + 本体扫描）
        //   纳入 QoS TOP5。原来这条链完全不在 Qos.note 里，日志里的「巡检TOP5 全 0」不能证明它便宜。
        com.terminalbane.core.Qos.note("傀儡链", tbWarden);
        // 【车45ET ·修610】自家类型存量清洗（每局一次）：把历史误入「类型清场」名单的 com.terminalbane.* 摘掉
        //   （含跨局档案回灌的条目）⇒ 傀儡/自研闪电不会再被自家类型清场咬住。
        try {
            if (!selfTypeCleaned610) {
                selfTypeCleaned610 = true;
                long _gtTc = Prof.begin();
                try {
                    TypePurge.clearSelfTypes();
                    // 【修1283】同时清掉原版/框架类型（旧档案里的 ItemEntity 会让掉落物从开局就捡不起来）
                    try {
                        int bn = TypePurge.clearBenignTypes();
                        bn += StoreSentinel.dropBenignTypes();
                        if (bn > 0) {
                            GuardEvents.report("[修1283 类型纠偏] 已从类型清场/隔离档案里清掉 " + bn
                                    + " 条原版类型（掉落物/经验球不再被拒收）");
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("guardTicker#benignTypes", ignored);
                    }
                } finally {
                    Prof.end("GT:TypeCleanOnce", _gtTc);   // 【20261227 · Prof】每局一次的类型档案清理
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#617", ignored);
        }
        // 【修448-E】停摆归因=第三方扫栈时，我方巡检主动让路（AgentSilenceWatch 仍照常跑）
        if (com.terminalbane.core.Relief.active()) {
            com.terminalbane.core.Relief.noteSkip();
            com.terminalbane.core.Qos.endInternal(tbQoST0); // 【车45EM】让路也要结算本拍耗时
            Prof.end("GT:尾段", _gtTail);
            return;
        }
        // 【修448-B2】跨线程 RNG 取证（20 秒采样非主线程栈）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            long _gtRha = Prof.begin();
            try {
                com.terminalbane.core.RngHandAudit.tick();
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#632", ignored);
            } finally {
                Prof.end("GT:RngHandAudit", _gtRha);   // 【20261227 · Prof】20s 一次的线程栈采样热点
            }
            com.terminalbane.core.Qos.note("RNG取证", tbQ);
        }
        // 【修457 配置/存在守卫】配置防改：terminalbane.properties 被改 ⇒ 留证 + 回写
        try {
            long _gtCg = Prof.begin(); try { com.terminalbane.core.ConfigGuard.tick(); } finally { Prof.end("GT:ConfigGuard", _gtCg); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#639", ignored);
        }
        // 【修451】上报“玩家在用的第三方物品命名空间”（5s 节流）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                long _gtHw = Prof.begin(); try { com.terminalbane.core.HeldWeaponReport.tick(server); } finally { Prof.end("GT:HeldWeapon", _gtHw); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#648", ignored);
            }
            com.terminalbane.core.Qos.note("物品上报", tbQ);
        }
        // 【修450】剑的附魔保全（500ms 一轮；被抹即按 NBT 快照回写）
        try {
            long _gtSn = Prof.begin(); try { com.terminalbane.core.SwordNbtGuard.tick(server); } finally { Prof.end("GT:SwordNbt", _gtSn); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#655", ignored);
        }
        // 【P2 · 2026-10-19】防御心跳停摆检查（每 100 tick = 5 秒一次；只告警，不改行为）
        try {
            // 【perf653】5s 心跳检查从 tick 0 挪到 tick 80（≈4s），与其它 5s 任务错峰。
            if (server.getTickCount() % 100 == 80) {
                long _gtDh = Prof.begin();
                try {
                    DefenseHeartbeat.check(server);
                } finally {
                    Prof.end("GT:DefenseHeartbeat", _gtDh);   // 【20261227 · Prof】尾段未知热点标注
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#663", ignored);
            /* 允许：心跳检查失败不能连累 tick 主链（内部自带 SilentWatch） */
        }
        // 【P2 · 2026-10-19】剑配置漂移自证（每局一次）
        try {
            long _gtScd = Prof.begin();
            try {
                SwordConfigDrift.checkOnce();
            } finally {
                Prof.end("GT:SwordConfigDrift", _gtScd);   // 【20261227 · Prof】每局一次
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#669", ignored);
            /* 允许：配置漂移自证失败不影响主链 */
        }
        // 【修448-F】NaN 朝向修正（60 秒一轮）
        try {
            long _gtNf = Prof.begin(); try { com.terminalbane.core.NanFix.tick(server); } finally { Prof.end("GT:NanFix", _gtNf); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#675", ignored);
        }
        // 【修431 · 取长补短】伤害记账补刀（每 tick 最多 8 条）
        long tbHurt = System.nanoTime();
        try {
            long _gtHl = Prof.begin(); try { HurtLedger.tick(server); } finally { Prof.end("GT:HurtLedger", _gtHl); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#681", ignored);
        }
        com.terminalbane.core.Qos.note("伤害记账", tbHurt);
        // 【修432 · 取长补短】血量同步层兜底：每 5 tick 复核"已判死"目标的血并重钉；每 10 tick 守护剑携带者
        long tbPin = System.nanoTime();
        try {
            long _gtShp = Prof.begin(); try { SyncHealthPin.tick(server); } finally { Prof.end("GT:SyncHealthPin", _gtShp); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#688", ignored);
        }
        com.terminalbane.core.Qos.note("血钉", tbPin);
        // 【修434 · 取长补短】"封锁面"自证：Unsafe / IMPL_LOOKUP / defineClass 三面是否还能用（30 秒节流）
        if (com.terminalbane.core.Qos.quiet()) {
            com.terminalbane.core.Qos.noteSkip();
        } else {
            long tbQ = System.nanoTime();
            try {
                long _gtSsp = Prof.begin(); try { SurfaceSelfProof.tick(); } finally { Prof.end("GT:SurfaceSelfProof", _gtSsp); }
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#698", ignored);
            }
            com.terminalbane.core.Qos.note("封锁面自证", tbQ);
        }
        // 【修435】经验球自动清扫（每 20 tick，半径 = attackRange；开关 = BaneConfig.clearOrbs）
        try {
            long _gtOs = Prof.begin(); try { OrbSweep.tick(server); } finally { Prof.end("GT:OrbSweep", _gtOs); }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#705", ignored);
        }
        try {
            // 通用守护：规则守护 / 属性守护（第31轮修9：物品扫描等「按对手名单」的功能已删除）
            if (true) {   // 恒真：块作用域（仅用于分组，不是分支）
                if (BaneConfig.gameruleGuard) {
                    long tbRule = System.nanoTime();
                    long _gtRules = Prof.begin(); try { guardRules(server); } finally { Prof.end("GT:规则对账", _gtRules); }
                    com.terminalbane.core.Qos.note("规则守护", tbRule);
                }
                if (BaneConfig.attrGuard) {
                    long tbAttr = System.nanoTime();
                    long _gtAttr = Prof.begin(); try { guardAttributes(server); } finally { Prof.end("GT:属性巡检", _gtAttr); }
                    com.terminalbane.core.Qos.note("属性守护", tbAttr);
                }
            }
            if (com.terminalbane.core.Qos.quiet()) {
                com.terminalbane.core.Qos.noteSkip();
            } else {
                long _gtIp = Prof.begin(); try { IdlePatrol.tick(server); } finally { Prof.end("GT:IdlePatrol", _gtIp); } // 【第32轮修217】空转期巡查（低强度，内部 5 秒节流）
            }
            long _gtRs = Prof.begin(); try { ResourceSentinel.tick(server); } finally { Prof.end("GT:ResourceSentinel", _gtRs); } // 【第32轮修218】资源哨兵（tick 超时 → 自动降级重手段）
            if (com.terminalbane.core.Qos.quiet()) {
                com.terminalbane.core.Qos.noteSkip();
            } else {
                long _gtRa = Prof.begin(); try { RenderAudit.tick(); } finally { Prof.end("GT:RenderAudit", _gtRa); } // 【第32轮修242 a6】第三方渲染回调审计（内部 60 秒节流）
            }
        } catch (Throwable t) {
            // 【修294 · 分级留痕】服务端 tick 主链是关键路径：异常不再静默
            PathTrace.fail("GuardTicker.tick", t);
        }
        com.terminalbane.core.Qos.endInternal(tbQoST0); // 【车45EM】巡检簇总耗时结算
        try {
            // 【修1043】尾段软预算自证：跳过次数变化 ⇒ 一行 `GT:预算跳过`
            long skipDelta = TAIL_BUDGET_SKIPS.get() - tailSkip0;
            if (skipDelta > 0) {
                GuardProfiler.record("tailBudgetSkip", skipDelta);
                com.terminalbane.core.GuardEvents.reportThrottled("gtTailBudget1043",
                        "GT:预算跳过 " + skipDelta + " 段/本 tick（累计 " + TAIL_BUDGET_SKIPS.get()
                                + "；尾段 4ms 软预算，低优先级段延后）");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#746", ignored);
            /* 允许：自证失败不影响 tick */
        }
        Prof.end("GT:尾段", _gtTail);   // 【修1028】尾段计时结束
    }

    // ------------------------------------------------------------------ 游戏规则守护
    /**
     * 第31轮修32：让「规则守护」**重新拍快照**。
     * <p>
     * 我们自己（【MC生存 / MC世界 / MC杂项】页的开关）改了 gamerule 之后必须调用它，
     * 否则规则守护会拿旧快照把我们的修改**改回去**。
     */
    public static void refreshSnapshot(MinecraftServer server) {
        try {
            GameRules rules = server.overworld().getGameRules();
            SNAPSHOT.clear();
            for (GameRules.Key<?> key : GUARDED_RULES) {
                SNAPSHOT.put(key, rules.getRule(key).serialize());
            }
            snapshotted = true;
            // 【修367-W33】规则基线合理性：「玩家=无敌」组合被当基线 ⇒ 投毒告警
            try {
                String fd = "";
                String fire = "";
                String regen = "";
                for (java.util.Map.Entry<GameRules.Key<?>, String> e : SNAPSHOT.entrySet()) {
                    String rid = e.getKey().getId();
                    if ("fallDamage".equals(rid)) {
                        fd = e.getValue();
                    } else if ("fireDamage".equals(rid)) {
                        fire = e.getValue();
                    } else if ("naturalRegeneration".equals(rid)) {
                        regen = e.getValue();
                    }
                }
                BaselineAudit.checkRulesBase(fd, fire, regen);
            } catch (Throwable ignored) {
                SilentWatch.count("guardTicker#783", ignored);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("guardTicker#785", ignored);
        }
    }

    private static void guardRules(MinecraftServer server) {
        long now = TrustedClock.monoMillis();
        if (now - lastRuleCheck < 3000L) {
            return;
        }
        lastRuleCheck = now;
        GameRules rules = server.overworld().getGameRules();
if (!snapshotted) {
                for (GameRules.Key<?> key : GUARDED_RULES) {
                    SNAPSHOT.put(key, rules.getRule(key).serialize());
                }
                snapshotted = true;
                // 【修367-W33】规则基线合理性：「玩家=无敌」组合被当基线 ⇒ 投毒告警
                try {
                    String fd = "";
                    String fire = "";
                    String regen = "";
                    for (java.util.Map.Entry<GameRules.Key<?>, String> e : SNAPSHOT.entrySet()) {
                        String rid = e.getKey().getId();
                        if ("fallDamage".equals(rid)) {
                            fd = e.getValue();
                        } else if ("fireDamage".equals(rid)) {
                            fire = e.getValue();
                        } else if ("naturalRegeneration".equals(rid)) {
                            regen = e.getValue();
                        }
                    }
                    BaselineAudit.checkRulesBase(fd, fire, regen);
                } catch (Throwable ignored) {
                    SilentWatch.count("guardTicker#817", ignored);
                }
                return;
            }
        for (GameRules.Key<?> key : GUARDED_RULES) {
            String expect = SNAPSHOT.get(key);
            if (expect == null) {
                continue;
            }
            GameRules.Value<?> current = rules.getRule(key);
            if (expect.equals(current.serialize())) {
                continue;
            }
            // 写回（Value.deserialize 是 protected，改用具体类型的 public set）
            if (current instanceof GameRules.BooleanValue booleanValue) {
                booleanValue.set(Boolean.parseBoolean(expect), server);
            } else if (current instanceof GameRules.IntegerValue integerValue) {
                try {
                    integerValue.set(Integer.parseInt(expect), server);
                } catch (Throwable ignored) {
                    SilentWatch.count("guardTicker#836", ignored);
                }
            }
            LOG.warn("[TerminalBane] 游戏规则守护：{} 被改动，已写回 → {}", key, expect);
                GuardEvents.report("规则守护：" + key + " 被改，已写回");
        }
    }

    // ------------------------------------------------------------------ 危险物品扫描

    /** 第31轮修9：危险物品扫描（按对手名单）已删除 —— 去针对化。 */

    // ------------------------------------------------------------------ 属性守护（第27轮修2）

    /**
     * 【CR85e · roadmap 4.3】属性守护：基线不再"第一次看到就采信"，改由引擎的玩家默认属性表给出
     * （{@link VanillaAttributes}），并把对账周期从 **5 秒缩到 1 秒** —— 对手每 tick 写 2048/1024 时，
     * 5 秒一次的对账永远输，1 秒一次才有机会在它两次写之间把地基按回去。
     */
    private static void guardAttributes(MinecraftServer server) {
        if (!BaneConfig.attrGuard) {
            return; // 【CR85e】attrGuard 从死键变成真闸：关掉=不检测也不写回
        }
        long now = TrustedClock.monoMillis();
        // 【修899 · 车D】预算超限时属性巡检降频（不是关闭）：1s → 3s
        long interval899 = budgetThrottled ? 3000L : ATTR_CHECK_MS;
        if (now - lastAttrCheck < interval899) {
            return;
        }
        lastAttrCheck = now;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            try {
                checkAttributesFor(player);
            } catch (Throwable t) {
                SilentWatch.count("GuardTicker.guardAttributes", t);
            }
        }
    }

    /**
     * 对**一个玩家**做一轮属性对账（无节流；给 {@link #guardAttributes} 与 GameTest 共用）。
     *
     * @return 本轮写回的属性个数（0 = 地基没被动过）
     */
    public static int checkAttributesFor(Player player) {
        int fixes = 0;
        if (player == null) {
            return 0;
        }
        if (checkAttr(player, Attributes.MOVEMENT_SPEED)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ATTACK_DAMAGE)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.MAX_HEALTH)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ATTACK_SPEED)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ARMOR)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.ARMOR_TOUGHNESS)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.KNOCKBACK_RESISTANCE)) {
            fixes++;
        }
        if (checkAttr(player, Attributes.LUCK)) {
            fixes++;
        }
        // 第31轮修3：攻距（Forge 属性）也守护
        try {
            if (checkAttr(player, net.minecraftforge.common.ForgeMod.ENTITY_REACH.get())) {
                fixes++;
            }
        } catch (Throwable t) {
            SilentWatch.count("GuardTicker.reach", t);
        }
        return fixes;
    }

    /** @return true = 这次对账写回了（基线被改过） */
    private static boolean checkAttr(Player player, Attribute attribute) {
        try {
            AttributeInstance inst = player.getAttribute(attribute);
            if (inst == null) {
                return false;
            }
            double actual = inst.getBaseValue();
            double baseline = VanillaAttributes.playerBaseline(attribute);
            if (!VanillaAttributes.differs(actual, baseline)) {
                return false;
            }
            inst.setBaseValue(baseline);
            if (attribute == Attributes.MAX_HEALTH && player.getHealth() > player.getMaxHealth()) {
                player.setHealth(player.getMaxHealth());
            }
            GuardEvents.report("属性守护：" + attribute.getDescriptionId()
                    + " 被改动，已写回（" + VanillaAttributes.describe(attribute, actual) + "）");
            return true;
        } catch (Throwable t) {
            SilentWatch.count("GuardTicker.checkAttr", t);
            return false;
        }
    }
}