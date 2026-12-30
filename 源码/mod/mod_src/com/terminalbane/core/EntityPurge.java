package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * 清扫 + 代码对抗 / 法则 / 追杀的 tick 调度中枢（第31轮修9 · **去针对化** 之后）。
 * <p>
 * 这里**只剩通用逻辑**：
 * <ul>
 *   <li>类型追猎（复活压制）——按「类型 + 位置 + 时间」判定，不看是谁；</li>
 *   <li>不死必杀追杀驱动、世界法则驱动；</li>
 *   <li>代码对抗块：字节码防御（看门狗 / 线程 / 类加载器 / 技术审计）、总线写回、tick 表守护、
 *       规则 / 属性守护；</li>
 *   <li>一念删档：**敌对生物（Enemy）+ 全维度掉落物**（通用）。</li>
 * </ul>
 */
public final class EntityPurge {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 【修327】服务端「在案类型持续清场」兜底扫的上次时间（2 秒节流）。 */
    private static long lastInCaseSweep327 = 0L;

    private EntityPurge() {
    }

    /** 类型追猎（通用复活压制）：命中 → 该实体不进世界。 */
    /** 【654f】指令式攻击面：/tbk …（只做解析与回执，内核在 MassKill）。 */
    @SubscribeEvent
    public static void onRegisterCommands(net.minecraftforge.event.RegisterCommandsEvent event) {
        com.terminalbane.core.AttackCommands.register(event);
    }

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        try {
            // 【2026-10-21 · 评审 P0-1】安全/研究档：不取消实体加入（类型追猎/护剑都让路）。
            if (ModeGate.skip("EntityPurge.join")) {
                return;
            }
            if (BaneCore.typeHuntMatch(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onEntityJoinLevel", ignored);
        }
        // 【修1218】非原版实体一进世界，后台预索引它所在 jar：
        //   实机 某状态模组 首次处决卡 3.4s，其中约 2s 是服务端线程同步加载 166 个 某状态模组 类。
        //   在实体出现时就移到后台线程，玩家拔剑时索引已就绪（类加载不再阻塞 tick）。
        try {
            if (!event.isCanceled() && !event.getLevel().isClientSide()) {
                com.terminalbane.core.ledger.ModuleIndex.prewarmAsync(event.getEntity());
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#prewarmModuleIndex", ignored);
        }
        // 【第32轮修101】剑·自我本源：掉出去的「元设定权柄」——加入世界即免疫（防爆/防火/防仙人掌销毁）
        try {
            if (event.getEntity() instanceof net.minecraft.world.entity.item.ItemEntity item
                    && !event.getLevel().isClientSide()
                    && SwordTech.isSwordDrop(item)) {
                SwordTech.protectOnJoin(item);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onEntityJoinLevel", ignored);
        }
    }

    /** 【修626-CS23】方块保护的判定缓存（1 秒窗口；抓栈从"每方块一次"降到"每秒最多一次"）。 */
    private static volatile long lastBlockGuardMs;
    private static volatile boolean lastBlockGuardThird;

    /** 方块保护（通用）：第三方（无玩家实体参与）的方块破坏 → 取消。 */
    @SubscribeEvent
    public static void onBlockBreak(net.minecraftforge.event.level.BlockEvent.BreakEvent event) {
        try {
            // 【2026-10-21 · 评审 P0-1】安全/研究档：不取消第三方方块破坏。
            if (ModeGate.skip("EntityPurge.blockGuard")) {
                return;
            }
            if (!BaneConfig.blockGuard) {
                return;
            }
            // 【接手轮 · 复核 P2-14】原写法 `getPlayer() instanceof Player` —— getPlayer() 的**声明类型就是
            //   Player**（Forge），非 null 时恒真 ⇒ 看着像"恒真死判据"。真正有意义的是 **null 判**：
            //   null = 没有玩家上下文的破坏（第三方 mod 直接 destroyBlock）⇒ 才往下走做第三方判定。
            //   写成显式 null 判，语义不变但不再是"恒真味"的代码。
            if (event.getPlayer() != null) {
                return; // 玩家自己（或带玩家的破坏）不拦
            }
            // 【修626-CS23 · 2026-10-13】**判定结果缓存 1 秒**：本方法此前**每拆一个方块抓一次完整调用栈**
            //   （帧热点采样实证 2026-10-13 00:53 局：`BaneModRegistry#snapshotStack` 占客户端 ~20%、
            //   服务端 ~36%，是全榜第一）。对手 mod 拆地形时这是**成片**触发 ⇒ 抓栈开销线性上涨。
            //   语义：同一秒内的破坏视为同一批（同一施动者）⇒ 沿用同一判定；跨秒重新抓栈判定。
            long nowBg = TrustedClock.monoMillis();
            boolean third;
            if (nowBg - lastBlockGuardMs < 1000L) {
                third = lastBlockGuardThird;
            } else {
                third = BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack());
                lastBlockGuardThird = third;
                lastBlockGuardMs = nowBg;
            }
            if (third) {
                event.setCanceled(true);
                GuardEvents.reportThrottled("blockguard", "方块保护：已拦截第三方自动破坏");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onBlockBreak", ignored);
        }
    }

    /** 【第32轮修104】剑·信息归寂（通用做法的 STARLIGHT_RE）：用剑挖的方块 → 掉落直接入包。 */
    @SubscribeEvent
    public static void onBlockBreakDig(net.minecraftforge.event.level.BlockEvent.BreakEvent event) {
        try {
            if (ModeGate.skip("EntityPurge.dig")) {
                return;
            }
            if (!BaneConfig.swordDigPickup) {
                return;
            }
            if (!(event.getPlayer() instanceof net.minecraft.server.level.ServerPlayer sp)) {
                return;
            }
            if (sp.level().isClientSide()) {
                return;
            }
            if (!(sp.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem)) {
                return;
            }
            SwordTech.rememberDig(sp, event.getPos());
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onBlockBreakDig", ignored);
        }
    }

    // ------------------------------------------------------------------ 第32轮修102：剑 · 跳跃无敌帧（通用做法的 Untouchable）

    /** 跳跃无敌帧：玩家 UUID → 到期时间（ms）。 */
/** 跳跃守护账本（【修413】套容器保护壳：对手 clear() 即失去瞬移拦截）。 */
    private static final java.util.Map<java.util.UUID, Long> JUMP_GUARD =
            ContainerShield.map(new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>(),
                    "EntityPurge.JUMP_GUARD");

    /** 【第32轮修102】持剑跳跃 → 10 tick（500ms）内免伤。 */
    @SubscribeEvent
    public static void onLivingJumpForGuard(LivingEvent.LivingJumpEvent event) {
        try {
            if (ModeGate.skip("EntityPurge.jump")) {
                return;
            }
            if (!BaneConfig.swordJumpGuard) {
                return;
            }
            if (!(event.getEntity() instanceof net.minecraft.world.entity.player.Player p) || p.level().isClientSide()) {
                return;
            }
            if (!(p.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem)) {
                return;
            }
            JUMP_GUARD.put(p.getUUID(), TrustedClock.monoMillis() + 500L);
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onLivingJumpForGuard", ignored);
        }
    }

    /** 【第32轮修102】跳跃无敌帧：受击（Attack 入口）→ 取消。 */
    @SubscribeEvent
    public static void onJumpGuardAttack(LivingAttackEvent event) {
        try {
            if (ModeGate.skip("EntityPurge.jumpAttack")) {
                return;
            }
            if (jumpGuardActive(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onJumpGuardAttack", ignored);
        }
    }

    /** 【第32轮修102】跳跃无敌帧：伤害（Hurt 入口）→ 取消。 */
    @SubscribeEvent
    public static void onJumpGuardHurt(LivingHurtEvent event) {
        if (ModeGate.skip("EntityPurge.jumpHurt")) {
            return;
        }
        if (Boolean.TRUE.booleanValue()) { return; } // 【修277】跳跃无敌帧已删（用户点名下线；恒真包装保可达性）
        try {
            if (jumpGuardActive(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onJumpGuardHurt", ignored);
        }
    }

    private static boolean jumpGuardActive(net.minecraft.world.entity.Entity e) {
        try {
            if (!BaneConfig.swordJumpGuard || JUMP_GUARD.isEmpty()) {
                return false;
            }
            if (!(e instanceof net.minecraft.world.entity.player.Player p)) {
                return false;
            }
            Long exp = JUMP_GUARD.get(p.getUUID());
            return exp != null && TrustedClock.monoMillis() < exp;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 服务端 tick

    /** 【修869】tick 计数（用于低频周期任务）。 */
    private static int server0TickCounter;

    /** 【修896】上一 tick 总耗时 + 慢 tick 退让计数 + 慢日志节流。 */
    private static final java.util.concurrent.atomic.AtomicLong LAST_TICK_MS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SLOW_SKIPS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong LAST_SLOW_LOG =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修1043】END 分段预算：{@link TickSegments} 保证断点续做（安全关键段不在其中）。
     *  【修1095】8ms → 5ms：12-03 局实测 EntityPurge 2698~8817ms/分钟（约 3~9ms/次调用，
     *  而 onServerTick 每 tick 被调用两次 ⇒ 每 tick 12~18ms），设备（SM4450 级）光这一项就吃掉
     *  1/4 的 tick 预算。分段预算本就是"装不下就下一 tick 续做"，降到 5ms 只是把慢段摊到更多 tick，
     *  所有段都是周期任务（内部还有自己的节流），延迟 1~2 tick 无感。 */
    private static final int EP_BUDGET_MS = 5;
    private static final int EP_SEG_COUNT = 30;
    private static volatile long LAST_BUDGET_LOG;

    /** 跑一段"可延后"的重活：预算装得下才跑，装不下就留给下一 tick（不从头）。 */
    private static void epRun(int seg, String label, Runnable r) {
        if (TickSegments.gate(seg, EP_SEG_COUNT) != TickSegments.RUN) {
            return;
        }
        long __segStartNs = Prof.begin();
        try {
            r.run();
        } catch (Throwable t) {
            SilentWatch.count("EntityPurge#" + label, t);
        } finally {
            // 未获准执行的段不累计次数，也不把熔断日志耗时记给本段。
            Prof.end(label, __segStartNs);
            // 【修1216】段内熔断：gate 只看段间，这里补段内实际耗时
            TickSegments.noteSegmentCost(seg, EP_SEG_COUNT, __segStartNs);
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        // 【修1101 · 审查 P1-1】每 tick 冻结预算清零（START 阶段）：FreezeDeny 超过 2048 次/ tick
        //   只记账不冻结，防止判据错误把整个世界停死。
        try {
            if (event.phase != TickEvent.Phase.END) {
                FreezeDeny.beginTick();
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityPurge#freezeTick1101", t);
        }
        // 【修1110】服务端玩家漏 tick 补跑：与客户端同一判据（tickCount 不涨 ⇒ 实体 tick 段被第三方跳过）。
        //   必须放在 TickSegments 预算之前：它是"人能不能动"的关键路径，不能被 8ms 预算截断。
        try {
            if (event.phase == TickEvent.Phase.END) {
                com.terminalbane.core.PlayerTickKeepaliveServer.tick(event.getServer());
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityPurge#tickKeepalive1110", t);
        }
        if (event.phase == TickEvent.Phase.END) {
            // 计数覆盖最长周期 400；不让引爆/还原异常把所有周期任务卡在同一拍。
            server0TickCounter = (server0TickCounter + 1) % 400;
            try {
                com.terminalbane.item.ForbiddenItem.tickBombs(event.getServer());
                RulePen.tickRestore();
            } catch (Throwable ignored) {
                /* 允许：引爆失败不影响主 tick */
            }
            if (server0TickCounter % 200 == 0) {
                try {
                    FakeHolderSpawner.purgeBareGone();
                } catch (Throwable t) {
                    SilentWatch.count("EntityPurge#purgeBareGone", t);
                }
            }
        }
        // 【修1007】追杀·tick 首点：与 END 的尾点组成"每 tick 两次"（等效 ~25ms）。
        //   不跨线程写（30ms 级跨线程直写是 UB，不抄）；首尾各一次已经能盖住对手的写回窗口。
        try {
            if (event.phase != TickEvent.Phase.END) {
                long _pu0 = Prof.begin();
                try { BaneCore.tickPursuit(); } finally { Prof.end("EP:PursuitStart", _pu0); }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onServerTick", ignored);
        }
        try {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            // 【修896】★tick 预算自证 + 慢 tick 自适应退让★
            //   17:25 那局 `[修809] tick 停摆 2054ms`、16:39 那局 2532ms，栈顶都是本方法
            //   （~30 个子系统串在一个 tick 里）。这里用最便宜的方式治：
            //   ① 记本 tick 总耗时（超 40ms 打一行，能直接看出慢在哪个量级）；
            //   ② 上一 tick 超 250ms ⇒ 本 tick **跳掉审计/看门狗组**（它们本身就是周期任务，
            //      内部还有 20/200 tick 节流），让服务端线程先喘一口气；慢 tick 结束后自动恢复。
            // 【修1043】分段预算 + 断点续做；安全关键段（心跳/总线/追击/死亡守卫）不在此列。
            TickSegments.begin(EP_BUDGET_MS);
            final long __tick0 = Prof.begin();
            // 护栏也会消耗这 5ms，纳入总计并单独记账。
            try {
                TickListNullGuard.tick(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#tickNullGuard", ignored);
            } finally {
                Prof.end("EP:TickListNullGuard", __tick0);
            }
            // 【修1095】慢 tick 阈值 250 → 100ms：原版 tick 上限 50ms，一旦上一 tick 超过 100ms
            //   （= 已经掉到 10 tps 以下）就先让出审计/看门狗组，别在"已经卡住"的时候再叠活。
            //   250ms 的旧阈值意味着要卡到 4 tps 才退让，那时玩家已经感到明显停顿。
            // 【修1123】维度切换宽限一并算作"慢"：12-07 19:04 进下界时单 tick 31837ms，
            //   栈=EntityPurge→GuardTicker ⇒ 审计组在维度切换那几个 tick 上继续压活是错的。
            final boolean grace = DimensionGrace.active();
            final boolean slowLast = LAST_TICK_MS.get() > 100L || grace;
            if (slowLast) {
                SLOW_SKIPS.incrementAndGet();
            }
            // 【修1127】把慢 tick 状态喂给 QoS：慢 tick 后 2 秒内，GuardTicker 的非核心
            //   自证/审计巡检（那些已用 Qos.quiet() 门控的）自动让路，给服务端线程喘气。
            //   保命核心不走 quiet()，照常运行；退让窗口自动过期，不会卡死。
            try {
                Qos.noteSlowTick(slowLast);
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#qosSlow1127", ignored);
            }
            // 【修739】tick 源：这是"游戏在跑"的唯一证据（ProbeHeartbeat 用它把"暂停"与"被摘"分开）
            try {
                if (event.getServer() != null) {
                    ProbeHeartbeat.tickHeartbeat();
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【第32轮修109】心跳（监听器看门狗用；服务器不在线时归零，防"退出世界"误报）
            try {
                if (event.getServer() == null) {
                    BusGuard.heartbeatEnd(true);
                } else {
                    BusGuard.heartbeat(true);
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【CR88a · A6】多路对账驱动（只读；内部 1 秒节流，没有登记目标时立即返回）
            epRun(0, "EP:FieldReconcile", () -> { FieldReconcile.tickServer(event.getServer()); });
            // 【修749】事件时间线：只读采样，4 tick 节流；没有登记目标时立即返回。
            epRun(1, "EP:Timeline", () -> { TimelineRecorder.tick(event.getServer()); });
            // 【修696d】归零兽自愈走这条已证实在跑的 tick 链（不依赖实体类自己的静态事件挂载）。
            epRun(2, "EP:Beast", () -> { com.terminalbane.entity.AnnihilationBeast.ensureAll(); });
            // 【修697】把“护体/魂绑”玩家 UUID 发布给 agent 的 killPlayer 入口闸。
            //   放这里而不是 GuardTicker：GuardTicker 在 safeMode/labMode 会早退，而这份名单
            //   在安全模式下也必须保持有效（安全模式停的是我方动作，不是对手的 killPlayer）。
            try {
                if (event.getServer() != null && (event.getServer().getTickCount() % 20) == 0) {
                    ProtectedTargets.syncPlayers(event.getServer());
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick.protectedPlayers", ignored);
            }
            // 【CR88d · A10】引用身份校验（只读；内部 20 tick 节流）
            epRun(3, "EP:IdentityAudit", () -> { if (!slowLast) IdentityAudit.tick(event.getServer()); });
            // 【修334-W2】tick 停摆哨兵打点：这一行就是「剑还醒着」的证据；停摆 >5 秒哨兵会抓栈点名
            try {
                TickSentry.beat();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修352-W17】存档层探针：level.dat 被「1 秒内反复改写」⇒ 告警（正常自动保存是分钟级）
            epRun(4, "EP:SaveProbe", () -> { if (!slowLast) SaveProbe.onServer(event.getServer()); });
            // 【修359-W25】区块 / 读世界守护：区块源被掉包、玩家所在区块读不到 ⇒ 告警 ＋ 强制加载兜底
            epRun(5, "EP:WorldRead", () -> { if (!slowLast) WorldReadGuard.tickServer(event.getServer()); });
            // 【修360-W26】光照哨兵：露天却天空光 < 4（物理不可能）⇒ 疑光照被抹 ⇒ 告警 ＋ 重算
            epRun(6, "EP:Light", () -> { if (!slowLast) LightSentry.tickServer(event.getServer()); });
            // 【修364-W30】世界生成守护：种子被改 / 生成器被掉包（一生不变）⇒ 告警
            epRun(7, "EP:WorldGen", () -> { if (!slowLast) WorldGenGuard.tickServer(event.getServer()); });
            // 【修368-W34】玩家实例身份守护：同 UUID 实例被换 / 两 API 互校不一致 ⇒ 告警
            epRun(8, "EP:PlayerIdentity", () -> { if (!slowLast) PlayerIdentityGuard.tickServer(event.getServer()); });
            // 【修1010 D3】加载面指纹（60s 一次，只读）
            epRun(9, "EP:LaunchFingerprint", () -> { if (!slowLast) LaunchFingerprint.tickServer(event.getServer()); });
            // 不死必杀·追杀名单
            try {
                long _pu1 = Prof.begin();
                try { BaneCore.tickPursuit(); } finally { Prof.end("EP:PursuitEnd", _pu1); }
                Suppressor.tick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修327】在案类型「持续清场」兜底扫（每 2 秒；**不依赖任何调用点** ⇒
            // 对手直接重建实体表/段/tick 表也照样被清掉；与「拒收生成」前后夹击）
            // 【修1123】维度宽限内跳过：换维度时全维度实体表正在重建，扫它只会更慢。
            epRun(10, "EP:InCaseSweep", () -> {
                if (!grace) {
                    sweepInCaseTypes(event.getServer());
                }
            });
            // 世界法则接管（时间 / 天气 / 刷怪 / 死亡保护 / 区块 / 掉落物）
            epRun(11, "EP:WorldLaws", () -> { WorldLaws.tick(ServerLifecycleHooks.getCurrentServer()); });
            // 【第32轮修101】剑技：自我本源维护 + 因果断绝（通用做法）
            epRun(12, "EP:SwordTech", () -> { SwordTech.tickServer(ServerLifecycleHooks.getCurrentServer()); });
            // 第31轮修14：虚空出生平台（修坐标溢出 + 加载后兜底补齐；不受"代码对抗总开关"影响）
            epRun(13, "EP:VoidPlatform", () -> { VoidPlatformGuard.tick(ServerLifecycleHooks.getCurrentServer()); });
            // 【2026-10-20】世界健康 canary：登录后检查区块/实体表/连接；异常写安全模式标记（下次启动生效）。
            epRun(14, "EP:WorldHealth", () -> { WorldHealthCanary.tick(ServerLifecycleHooks.getCurrentServer()); });
            // 第31轮修19：「移动体检」诊断（每 20 tick 一行，定位"动不了"）
            try {
                tickMoveDiag(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 第31轮修21：启动自检（第 250 tick 打一次：mixin 挂载 + 反射就位）
            epRun(15, "EP:SelfCheckSync", () -> {
                SelfCheck.tickServer(ServerLifecycleHooks.getCurrentServer());
                // 【20261222 · 建议 7.5】ERASED/灭绝类型 S2C 周期快照（5 秒节流，无状态时不发包）
                com.terminalbane.net.BaneSyncNet.tick(ServerLifecycleHooks.getCurrentServer());
            });
            // ===== 代码对抗（通用）=====
            // 【2026-10-20】安全/研究档：整块代码对抗（字节守卫/总线/回溯/清场）全部让路。
            if (!ModeGate.noIntervention()) {
                epRun(16, "BaneBytecodeGuard", () -> { BaneBytecodeGuard.tick(true); });
                long _tBusGuard = Prof.begin();
                // 【修1216】总线守卫是可延后的代码对抗重活：上 tick 已经慢/换维度宽限 ⇒ 本 tick 让路
                if (!slowLast) {
                    try {
                        BusGuard.tick();
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                }
                Prof.end("BusGuard", _tBusGuard);
                MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                if (server != null) {
                    epRun(17, "TickGuard", () -> { TickGuard.tickServer(server); });
                    epRun(18, "GuardTicker", () -> { GuardTicker.tick(server); });
                    // 第31轮修11：字段回溯 / 实体列表守护 / 类指针守护 / 坐标守护
                    epRun(19, "FieldRollback", () -> { FieldRollback.tick(server); });
                    epRun(20, "EntityListGuard", () -> { EntityListGuard.tick(server); });
                    epRun(21, "KlassGuard", () -> { KlassGuard.tickServer(server); });
                    epRun(22, "EntityIdentityGuard", () -> { EntityIdentityGuard.tick(BaneConfig.klassGuard, BaneConfig.klassGuardRestore); });
                    epRun(23, "PositionGuard", () -> { PositionGuard.tick(server); });
                    // 第31轮修12（B 组 6/7）：槽位级背包回溯 + 佩剑守护
                    epRun(24, "SlotRollback", () -> { SlotRollback.tick(server); });
                    epRun(25, "SwordGuard", () -> { SwordGuard.tick(server); });
                    // 第31轮修12（C 组 10/11/12）：清场（非原版实体 / 非原版方块 / 持剑领域）
                    epRun(26, "PurgeKit", () -> { PurgeKit.tick(server); });
                    // 【第32轮修239】延迟手术补做：tick 遍历中入队的容器手术在这里（遍历外）统一执行，防 CME。
                    epRun(27, "StoragePurgerFlush", () -> { StoragePurger.flushDeferred(); });
                }
            }
            // 【修654】每 60 秒把分项耗时打一行，下一局就能直接看出 50ms 花在哪。
            try {
                if (Prof.dueAndReset()) {
                    LOG.info(Prof.line());
                    // 【修899 · 车A/B】60 秒汇总：击杀回访 / 命中来源 / 改血计划 / 污染优先 / 难杀表
                    try {
                        LOG.info("[修899 车A/B 自证] " + KillRecheck.line()
                                + "｜" + RemovalLadder.line()
                                + "｜" + KeepAliveSever.line()
                                + "｜" + HitLedger.line()
                                + "｜" + DamagePlan.line()
                                + "｜" + PollutionIndex.line()
                                + "｜" + AttackRetry.hardLine()
                                + "｜" + ThreatLedger.line()
                                + "｜" + DefenseBoost.line()
                                + "｜" + DirectKillProbe.line()
                                + "｜" + HealthTakeover.line()
                                + "｜" + WardState.line()
                                + "｜" + HardBan.line()
                                + "｜" + ForeignMobAdapter.line()
                                + "｜" + ResistProfile.line()
                                + "｜" + HardBan.spotLine()
                                + "｜" + DeathGuard.line()
                                + "｜" + ClassSwapGuard.line()
                                + "｜" + ConfigDriftGuard.line()
                                + "｜" + ForcedZero.line()
                                + "｜" + UuidStormGuard.line()
                                + "｜" + AllReturnAutoTargets.line()
                                + "｜" + ClassDowngrade.line()
                                + "｜" + ClassTwinSwap.line()
                                + "｜" + AgentSealRequest.line()
                                + "｜" + HeapHunter.line()
                                + "｜" + DarkWrite.line()
                                + "｜" + SelfIdentityGuard.line()
                                + "｜" + PlayerFieldWatch.line()
                                + "｜" + MarkWordWatch.line()
                                + "｜" + HeapAudit.line()
                                + "｜" + SwapRollback.line());
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick.carABS", ignored);
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修1220】实体表字段自检：每 400 tick（20 秒）一次只读核对关键字段是否还在/类型是否变
            try {
                if (server0TickCounter == 0) {
                    EntityTableFields.check();
                }
            } catch (Throwable t) {
                SilentWatch.note("EntityPurge.entityTableFields", t);
            }
            // 【修906】配置守卫：每 100 tick 比对一次根开关
            try {
                if ((server0TickCounter % 100) == 0) {
                    ConfigDriftGuard.check();
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick.cfgDrift", ignored);
            }
            // 【修932】我方身份自检：每 10 秒校验一次（我方实体被换类也能发现并换回）
            epRun(28, "EP:SelfIdentity", () -> { SelfIdentityGuard.tick(); });
            // 【修939】取当前服务端（时停持有者校验用）
            net.minecraft.server.MinecraftServer netforgeServer939 = null;
            try {
                netforgeServer939 = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【修936】换类回滚保险（每 20 tick）
            try {
                if ((server0TickCounter % 10) == 0) {
                    // 【修945】时停宽限期续命（切武器后仍冻）
                    try {
                        TimeStall.retain(net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer());
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick.stallRetain", ignored);
                    }
                }
                if ((server0TickCounter % 20) == 0) {
                    SwapRollback.tick();
                    // 【修939】时停持有者校验（死亡/下线即解除，防"人死了全场冻着"）
                    try {
                        TimeStall.validateOwner(netforgeServer939);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick.stallOwner", ignored);
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick.swapRollback", ignored);
            }
            // 【修913】强制归零：每 tick 压一次（内部空表即返回）
            try {
                ForcedZero.tick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick.forcedZero", ignored);
            }
            // 【修902】永久封杀摘除（每 40 tick 一次；名单空时零开销）
            epRun(29, "EP:HardBan", () -> { HardBan.enforce(event.getServer()); });
            // 【修899 · 车A/A3】击杀 30 秒回访：内部自己有队列，空队列时是一次 size 判断
            try {
                KillRecheck.tick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick.killRecheck", ignored);
            }
            // 【修1043】预算截断自证：>30ms 或发生截断 ⇒ 一行 `预算截断=第N段/下tick续做`
            // 【修1103】降噪：本局 193 条里绝大多数 tick 只有 4~14ms——"预算截断"是分段机制的
            //   **正常态**（本 tick 5ms 预算用完，段留到下 tick 续做），不是异常。旧判据
            //   `trunc || ms>30` + 5 秒节流 ⇒ 每 5 秒必刷一条。现改为：
            //   tick 真慢（>100ms）⇒ 保持 5 秒节流即时告警；只是截断不慢 ⇒ 降为 60 秒一条例行自证。
            try {
                boolean trunc = TickSegments.truncated();
                long msNow = (System.nanoTime() - __tick0) / 1_000_000L;
                boolean slow1103 = msNow > 100L;
                long gate1103 = slow1103 ? 5000L : 60_000L;
                if ((trunc || msNow > 30L) && System.currentTimeMillis() - LAST_BUDGET_LOG > gate1103) {
                    LAST_BUDGET_LOG = System.currentTimeMillis();
                    if (slow1103) {
                        LOG.warn("[修809 tick 预算] 本 tick=" + msNow + "ms｜" + TickSegments.line()
                                + "｜分段执行=" + TickSegments.runs() + "次");
                        GuardEvents.reportThrottled("tickBudget1043", "【修1043】" + TickSegments.line()
                                + "｜本 tick=" + msNow + "ms");
                    } else {
                        LOG.info("[修809 tick 预算·例行] 本 tick=" + msNow + "ms｜" + TickSegments.line()
                                + "｜分段执行=" + TickSegments.runs() + "次（60 秒一条例行自证）");
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#budgetReport", ignored);
            }
            Prof.end("EntityPurge", __tick0);
            // 【修896】本 tick 总耗时记账（放最后：前面任何一步 return 都不会漏）
            // 【修1103】降噪：40ms 就打一条（5 秒节流）本局刷了 80 条（tick=49/76ms 也打）。
            //   慢退让阈值（修1095）是 100ms，日志线定 **150ms**：>150ms 保持 5 秒节流即时告警；
            //   40~150ms 只做记账，60 秒一条例行汇总。
            try {
                long ms = (System.nanoTime() - __tick0) / 1_000_000L;
                LAST_TICK_MS.set(ms);
                if (ms > 40L) {
                    long now8 = TrustedClock.monoMillis();
                    boolean realSlow1103 = ms > 150L;
                    long gate1103 = realSlow1103 ? 5000L : 60_000L;
                    if (now8 - LAST_SLOW_LOG.get() > gate1103) {
                        LAST_SLOW_LOG.set(now8);
                        if (realSlow1103) {
                            LOG.warn("[修896 tick 预算] 本 tick=" + ms + "ms｜慢 tick 退让累计="
                                    + SLOW_SKIPS.get() + " 次｜（>250ms 的下一 tick 会跳审计组）");
                        } else {
                            LOG.info("[修896 tick 预算·例行] 本 tick=" + ms + "ms｜慢 tick 退让累计="
                                    + SLOW_SKIPS.get() + " 次（60 秒一条例行）");
                        }
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick.budget", ignored);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onServerTick", ignored);
        }
    }
    // ------------------------------------------------------------------ 清扫（通用）

    /**
     * 一念删档：**敌对生物（Enemy）+ 全维度掉落物**。
     *
     * @return {@code [敌对生物数, 掉落物数]}
     */
    /** 客户端 MoveDiag 反射句柄；专用服拿不到（返回 null），不会把 client 类拉进 EntityPurge 的签名/验证。 */
    private static java.lang.reflect.Method MOVE_DIAG;

    private static void tickMoveDiag(MinecraftServer server) {
        try {
            // 【CR72】专用服别反射 client 类：MoveDiag 会带出 Minecraft/LocalPlayer。
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                    != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return;
            }
            java.lang.reflect.Method m = MOVE_DIAG;
            if (m == null) {
                Class<?> c = Class.forName("com.terminalbane.client.MoveDiag", false,
                        EntityPurge.class.getClassLoader());
                m = c.getMethod("tickServer", MinecraftServer.class);
                MOVE_DIAG = m;
            }
            m.invoke(null, server);
        } catch (Throwable ignored) {
            /* 允许：专用服没有 client 类；或 MoveDiag 签名变化时跳过 */
        }
    }

    public static int[] scavengeAll(MinecraftServer server) {
        // 【CR88c 评审修复】这是会清怪/清掉落物的写操作：安全模式/研究档必须让路。
        if (ModeGate.skip("EntityPurge.scavengeAll")) {
            return new int[]{0, 0};
        }
        int mobs = 0;
        int items = 0;
        try {
            for (ServerLevel level : server.getAllLevels()) {
                mobs += sweepMonsters(level);
                items += clearItems(level);
            }
            GuardEvents.report("一念删档：敌对生物 " + mobs + " · 掉落物 " + items);
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#scavengeAll", ignored);
        }
        return new int[]{mobs, items};
    }

    /**
     * 【修327】全维度「**在案类型**」持续清场（兜底扫）。
     * <p>为什么要它：对手重建实体链时**不走调用点**（实测 外部模组mod 的 `MyHelper` 直接
     * {@code level.entityManager.visibleEntities = new EntityLookup()}、重建 section/tick 表、
     * 直写 {@code f_146795_}）⇒ 我们挂在调用点上的闸门/桥**看不见**（日志实证：`桥拦截 0 次`）。
     * 这里换成**不依赖任何调用点**的做法：每 2 秒扫一次**所有维度的实体集合**，
     * 命中在案类型（{@link TypePurge#typeBanned}）⇒ 走既有强力清理管线
     * （{@code BaneCore.execute} 处决 ＋ {@code StoragePurger.purge} 从表/段摘 ＋ {@code DeepCleanup.onRemoved} 深度清理）。
     * <p>对手重建一次，2 秒内又被清掉 ⇒ 形成**压倒性持续清场**；与「拒收生成」形成前后夹击。
     */
    /** 【修1122】类型清场轮次间隔（ms）。注释从第 32 轮起一直写「每 2 秒」，代码里其实**每 tick 都跑**。 */
    private static final long SWEEP_TYPES_INTERVAL_MS = 2000L;
    /** 【修1122】上次真正扫的时刻。 */
    private static volatile long LAST_SWEEP_TYPES_AT;

    /**
     * 【修1122】同一类型连续扫不掉 ⇒ 降频表：类名 → {连续失败轮数, 降频到期 ms}。
     * <p>对手判死覆写（本局实锤 = {@code sen.manaita_plus_legacy_core.util.CallBackHelper#isAlive/isDeadOrDying}）
     * 会在我们每次 execute 时被调用；清不掉时每 tick 重试 = 每秒 20 次进对手代码，单 tick 卡到 19.7 秒。
     */
    private static final java.util.Map<String, long[]> SWEEP_FAIL =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();

    /** 【修1122】慢类型熔断表：类名 → 到期 ms（期间不再作为清场目标）。 */
    private static final java.util.Map<String, Long> SWEEP_SLOW =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();

    public static int sweepInCaseTypes(MinecraftServer server) {
        EntryProbe.enter("EntityPurge.sweepInCaseTypes");
        int killed = 0;
        try {
            if (server == null) {
                return 0;
            }
            // 【修1081-H2】模式闸下沉：本入口原无 ModeGate 检查，安全模式/研究档下仍每 2 秒
            //   对在案类型走 execute+purge+DeepCleanup（违反"只记录不动手"语义）。与其他清场入口同口径。
            if (ModeGate.skip("EntityPurge.sweepInCaseTypes")) {
                return 0;
            }
            // 【修343-W12】调用者来源判定：清场是攻击性 API，只允许我方自己调
            //   —— 防第三方 mod 直接调它"借刀清场"（以前它是 public static、在游戏类加载器里可见）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.EntityPurge")) {
                CallerGuard.report("EntityPurge.sweepInCaseTypes", "");
                return 0;
            }
            java.util.Set<String> inCase = TypePurge.inCaseTypes();
            if (inCase == null || inCase.isEmpty()) {
                return 0; // 没有在案类型 ⇒ 什么也不做（零开销路径）
            }
            // 【修1122】★轮次节流（本局「打悦灵/进下界卡十几秒」的直接成因之一）★
            //   原来有在案类型时**每 tick 都跑一轮**（注释写"每 2 秒"但代码里没有闸）：
            //   20 tick/s × 最多 8 个目标 × (execute + purge + DeepCleanup) ⇒ 每秒 160 次进
            //   对手的判死覆写（CallBackHelper.isAlive），而那个覆写本身就是慢调用。
            //   现在 2 秒一轮，单轮目标数不变；"刚连坐要立刻清"的场景由 sweepType 自己同步处理。
            long nowSweep = TrustedClock.monoMillis();
            if (nowSweep - LAST_SWEEP_TYPES_AT < SWEEP_TYPES_INTERVAL_MS) {
                return 0;
            }
            LAST_SWEEP_TYPES_AT = nowSweep;
            // 【修1122】降频中的类型本轮直接跳过（连续 3 轮清不掉 ⇒ 30 秒不重试）
            java.util.Set<String> allowed = new java.util.HashSet<String>();
            for (String c : inCase) {
                long[] f = SWEEP_FAIL.get(c);
                if (f != null && f[1] > nowSweep) {
                    continue;
                }
                Long slow = SWEEP_SLOW.get(c);
                if (slow != null) {
                    if (slow.longValue() > nowSweep) {
                        continue;   // 慢类型熔断中：碰一次就十几秒，直接不碰
                    }
                    SWEEP_SLOW.remove(c);
                }
                allowed.add(c);
            }
            if (allowed.isEmpty()) {
                return 0;
            }
            // 【修1122】本轮按类型的"试/成"统计，用于判定"清不掉"
            java.util.Map<String, int[]> stat = new java.util.HashMap<String, int[]>();
            for (ServerLevel level : server.getAllLevels()) {
                java.util.List<Entity> targets = new ArrayList<Entity>();
                try {
                    for (Entity entity : StoragePurger.copyAll(level.getEntities().getAll())) {
                        try {
                            if (entity != null && entity.getClass() != null
                                    // 【修343-W12】玩家**永不**作为清场目标（即便被塞进类型名单 ⇒ 防自家武器反打）
                                    && !(entity instanceof net.minecraft.world.entity.player.Player)
                                    && allowed.contains(entity.getClass().getName())) {
                                targets.add(entity);
                            }
                        } catch (Throwable ignored) {
                            SilentWatch.count("EntityPurge#sweepInCaseTypes", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#sweepInCaseTypes", ignored);
                }
                // 【修1085】★单次清算上限★：12-03 局实锤——EntityPurge 单次峰值 2227ms，
                //   一个 tick 里跑完整处决链×N（BaneCore.execute→StoragePurger→DeepCleanup）
                //   ⇒ `Can't keep up! Running 2260ms or 45 ticks behind` 直接对上。
                //   类型清场持续 5 分钟且每 2 秒一轮 ⇒ 每轮只处理前 8 个，剩下的下一轮必被扫到；
                //   多轮下来同样"全灭"，但不会把单 tick 打爆。
                long sweepBudget = TimeBudget.deadline(20);
                int processed = 0;
                for (Entity entity : targets) {
                    if (processed >= 8 || TimeBudget.expired(sweepBudget)) {
                        break;
                    }
                    processed++;
                    String tn = null;
                    int[] st = null;
                    try {
                        tn = entity.getClass().getName();
                        st = stat.get(tn);
                        if (st == null) {
                            st = new int[]{0, 0};
                            stat.put(tn, st);
                        }
                        st[0]++;
                        long tExec0 = System.nanoTime();
                        // 【修332-F】All-return 备刀（默认关）：先「换 Twin 类 ＋ 方法体封印」再走常规清场。
                        //  用途：常规清场清不掉（对手在移除链里自我复活）时手动开的最后一刀。
                        if (BaneConfig.allReturnSwap) {
                            try {
                                AllReturn.silence(entity);
                            } catch (Throwable t) {
                                SilentWatch.note("allReturnSwap.silence", t); // 【修331-H】留痕
                            }
                        }
                        KillContext.nextTrigger("purge"); // 【修1131】标注出手来源
                        // 【修1290】★已在抹除名单 ⇒ 不再跑全链★
                        //   实机（12-17 02:48 局）：目标进了 ERASED 后，类型清场仍然每 2 秒把
                        //   BaneCore.execute 整套跑一遍 —— 而统一攻击裁决第一行就 `ErasedState.isErased ⇒ DENY`，
                        //   等于每 2 秒白烧 100~200ms（日志里 EntityPurge 峰值 199ms 就是它）。
                        //   这里改成"轻量收尾"：段存储 + 停 tick + 表清理，够把幽灵送走。
                        if (ErasedState.isErased(entity)) {
                            try {
                                StoragePurger.purgeSectionsOnly(level, entity);
                            } catch (Throwable t) {
                                SilentWatch.note("EntityPurge.sweepErasedSection", t);
                            }
                            try {
                                ObjectIdentityPurge.stopTickFast(level, entity, 5);
                            } catch (Throwable t) {
                                SilentWatch.note("EntityPurge.sweepErasedTick", t);
                            }
                            StoragePurger.purge(level, entity);
                            continue;
                        }
                        BaneCore.execute(entity, null);
                        StoragePurger.purge(level, entity);
                        DeepCleanup.onRemoved(entity);
                        killed++;
                        // 【修1122】★慢类型熔断★
                        //   本局（12-07 19:06）`CallBackHelper#isDeadOrDying` 在服务端线程卡住 ⇒
                        //   tick 停摆 19.7 秒、客户端 48 秒不 tick。对手把 isAlive/isDeadOrDying
                        //   覆写成慢调用，我们再怎么节流，只要"碰一次"就是十几秒。
                        //   判据：单次处决链 > 500ms ⇒ 该类型 60 秒内不再当清场目标（只记账）。
                        long costMs = (System.nanoTime() - tExec0) / 1_000_000L;
                        if (costMs > 500L) {
                            SWEEP_SLOW.put(tn, nowSweep + 60_000L);
                            GuardEvents.reportThrottled("sweepSlow:" + tn,
                                    "【修1122 慢类型熔断】" + tn + " 单次处决链 " + costMs
                                            + "ms（对手判死覆写是慢调用）⇒ 60 秒内不再清它");
                        }
                        // 【修1122】真的没了才算"清掉"：留给对手复活/覆写的目标会计入失败
                        try {
                            if (entity.isRemoved()) {
                                st[1]++;
                            }
                        } catch (Throwable ignored) {
                            /* 允许：读不到移除态按失败计（宁可降频也不每 tick 重试） */
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#sweepInCaseTypes", ignored);
                    }
                }
            }
            // 【修1122】连续 3 轮清不掉的类型 ⇒ 降频 30 秒（对手判死覆写是慢调用，不能每 tick 重试）
            try {
                for (java.util.Map.Entry<String, int[]> e2 : stat.entrySet()) {
                    int[] s2 = e2.getValue();
                    if (s2[1] > 0) {
                        SWEEP_FAIL.remove(e2.getKey());
                        continue;
                    }
                    long[] f = SWEEP_FAIL.get(e2.getKey());
                    if (f == null) {
                        f = new long[]{0L, 0L};
                        SWEEP_FAIL.put(e2.getKey(), f);
                    }
                    f[0]++;
                    if (f[0] >= 3L && f[1] <= nowSweep) {
                        f[1] = nowSweep + 30_000L;
                        GuardEvents.reportThrottled("sweepCool:" + e2.getKey(),
                                "【修1122 清场降频】" + e2.getKey() + " 连续 " + f[0]
                                        + " 轮清不掉 ⇒ 30 秒内不再重试"
                                        + "（对手判死覆写是慢调用，每 tick 重试会把主线程拖停）");
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#sweepFail1122", ignored);
            }
            if (killed > 0) {
                GuardEvents.reportThrottled("inCaseSweep327",
                        "【修327 在案类型清场】已强制清理 " + killed + " 个（对手重建多少次，2 秒内就清多少次）");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#sweepInCaseTypes", ignored);
        }
        return killed;
    }

    /** 清掉某维度里全部**敌对生物**（{@code Enemy} 接口；通用，不看 mod）。 */
    public static int sweepMonsters(ServerLevel level) {
        int killed = 0;
        try {
            List<Entity> targets = new ArrayList<>();
            for (Entity entity : StoragePurger.copyAll(level.getEntities().getAll())) { // 【修242 b5】快照化
                if (entity instanceof net.minecraft.world.entity.monster.Enemy) {
                    targets.add(entity);
                }
            }
            for (Entity entity : targets) {
                try {
                    KillContext.nextTrigger("purge"); // 【修1131】标注出手来源
                    BaneCore.execute(entity, null);
                    StoragePurger.purge(level, entity);
                    DeepCleanup.onRemoved(entity); // 【第32轮修97】清扫敌对生物时也做深度清理
                    killed++;
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#sweepMonsters", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#sweepMonsters", ignored);
        }
        return killed;
    }

    /** 清除某维度里的**全部掉落物**（{@code ItemEntity}）。 */
    public static int clearItems(ServerLevel level) {
        int n = 0;
        try {
            List<Entity> items = new ArrayList<>();
            for (Entity entity : StoragePurger.copyAll(level.getEntities().getAll())) { // 【修242 b5】快照化
                if (entity instanceof net.minecraft.world.entity.item.ItemEntity) {
                    items.add(entity);
                }
            }
            for (Entity entity : items) {
                try {
                    // 【修1081-M9】跳过我方剑掉落物：discard 不受 invulnerable 保护，
                    //   "一念删档"会把带标记的假人剑/权柄剑一并清掉。
                    if (entity instanceof net.minecraft.world.entity.item.ItemEntity ie
                            && com.terminalbane.core.SwordTech.isSwordDrop(ie)) {
                        continue;
                    }
                    entity.discard();
                    StoragePurger.purge(level, entity);
                    n++;
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#clearItems", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#clearItems", ignored);
        }
        return n;
    }
}
