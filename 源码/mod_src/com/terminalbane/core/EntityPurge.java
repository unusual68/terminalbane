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

    /** 【第32轮修104】剑·信息归寂（学「超现实幻想」的 STARLIGHT_RE）：用剑挖的方块 → 掉落直接入包。 */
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

    // ------------------------------------------------------------------ 第32轮修102：剑 · 跳跃无敌帧（学「永爱之刃2.2」的 Untouchable）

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

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        try {
            if (event.phase != TickEvent.Phase.END) {
                return;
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
            // 【接手轮 · 2026-10-17】反境界看门狗：世界里只要有他们的实体 ⇒ 拆支柱（不依赖攻击路径）
            try {
                if (event.getServer() != null) {
                    for (ServerLevel lv : event.getServer().getAllLevels()) {
                        BoundaryPurge.watchdog(lv);
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【CR88a · A6】多路对账驱动（只读；内部 1 秒节流，没有登记目标时立即返回）
            try {
                FieldReconcile.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【CR88d · A10】引用身份校验（只读；内部 20 tick 节流）
            try {
                IdentityAudit.tick(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修334-W2】tick 停摆哨兵打点：这一行就是「剑还醒着」的证据；停摆 >5 秒哨兵会抓栈点名
            try {
                TickSentry.beat();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修352-W17】存档层探针：level.dat 被「1 秒内反复改写」⇒ 告警（正常自动保存是分钟级）
            try {
                SaveProbe.onServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修359-W25】区块 / 读世界守护：区块源被掉包、玩家所在区块读不到 ⇒ 告警 ＋ 强制加载兜底
            try {
                WorldReadGuard.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修360-W26】光照哨兵：露天却天空光 < 4（物理不可能）⇒ 疑光照被抹 ⇒ 告警 ＋ 重算
            try {
                LightSentry.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修364-W30】世界生成守护：种子被改 / 生成器被掉包（一生不变）⇒ 告警
            try {
                WorldGenGuard.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修368-W34】玩家实例身份守护：同 UUID 实例被换 / 两 API 互校不一致 ⇒ 告警
            try {
                PlayerIdentityGuard.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 不死必杀·追杀名单
            try {
                BaneCore.tickPursuit();
                Suppressor.tick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【修327】在案类型「持续清场」兜底扫（每 2 秒；**不依赖任何调用点** ⇒
            // 对手直接重建实体表/段/tick 表也照样被清掉；与「拒收生成」前后夹击）
            try {
                long now327 = TrustedClock.monoMillis();
                if (!BaneConfig.safeMode && !BaneConfig.labMode && now327 - lastInCaseSweep327 > 2000L) {
                    lastInCaseSweep327 = now327;
                    sweepInCaseTypes(event.getServer());
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 世界法则接管（时间 / 天气 / 刷怪 / 死亡保护 / 区块 / 掉落物）
            try {
                WorldLaws.tick(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【第32轮修101】剑技：自我本源维护 + 因果断绝（学「永爱之刃2.2」）
            try {
                SwordTech.tickServer(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 第31轮修14：虚空出生平台（修坐标溢出 + 加载后兜底补齐；不受"代码对抗总开关"影响）
            try {
                VoidPlatformGuard.tick(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 【2026-10-20】世界健康 canary：登录后检查区块/实体表/连接；异常写安全模式标记（下次启动生效）。
            try {
                WorldHealthCanary.tick(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 第31轮修19：「移动体检」诊断（每 20 tick 一行，定位"动不了"）
            try {
                tickMoveDiag(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // 第31轮修21：启动自检（第 250 tick 打一次：mixin 挂载 + 反射就位）
            try {
                SelfCheck.tickServer(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onServerTick", ignored);
            }
            // ===== 代码对抗（通用）=====
            // 【2026-10-20】安全/研究档：整块代码对抗（字节守卫/总线/回溯/清场）全部让路。
            if (!BaneConfig.safeMode && !BaneConfig.labMode) {
                try {
                    BaneBytecodeGuard.tick(true);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#onServerTick", ignored);
                }
                try {
                    BusGuard.tick();
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#onServerTick", ignored);
                }
                MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                if (server != null) {
                    try {
                        TickGuard.tickServer(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    try {
                        GuardTicker.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    // 第31轮修11：字段回溯 / 实体列表守护 / 类指针守护 / 坐标守护
                    try {
                        FieldRollback.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    try {
                        EntityListGuard.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    try {
                        KlassGuard.tickServer(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    try {
                        PositionGuard.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    // 第31轮修12（B 组 6/7）：槽位级背包回溯 + 佩剑守护
                    try {
                        SlotRollback.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    try {
                        SwordGuard.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    // 第31轮修12（C 组 10/11/12）：清场（非原版实体 / 非原版方块 / 持剑领域）
                    try {
                        PurgeKit.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                    // 【第32轮修239】延迟手术补做：tick 遍历中入队的容器手术在这里（遍历外）统一执行，防 CME。
                    try {
                        StoragePurger.flushDeferred();
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#onServerTick", ignored);
                    }
                }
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
     * <p>为什么要它：对手重建实体链时**不走调用点**（实测 pig2mod 的 `MyHelper` 直接
     * {@code level.entityManager.visibleEntities = new EntityLookup()}、重建 section/tick 表、
     * 直写 {@code f_146795_}）⇒ 我们挂在调用点上的闸门/桥**看不见**（日志实证：`桥拦截 0 次`）。
     * 这里换成**不依赖任何调用点**的做法：每 2 秒扫一次**所有维度的实体集合**，
     * 命中在案类型（{@link TypePurge#typeBanned}）⇒ 走既有强力清理管线
     * （{@code BaneCore.execute} 处决 ＋ {@code StoragePurger.purge} 从表/段摘 ＋ {@code DeepCleanup.onRemoved} 深度清理）。
     * <p>对手重建一次，2 秒内又被清掉 ⇒ 形成**压倒性持续清场**；与「拒收生成」形成前后夹击。
     */
    public static int sweepInCaseTypes(MinecraftServer server) {
        EntryProbe.enter("EntityPurge.sweepInCaseTypes");
        int killed = 0;
        try {
            if (server == null) {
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
            for (ServerLevel level : server.getAllLevels()) {
                java.util.List<Entity> targets = new ArrayList<Entity>();
                try {
                    for (Entity entity : StoragePurger.copyAll(level.getEntities().getAll())) {
                        try {
                            if (entity != null && entity.getClass() != null
                                    // 【修343-W12】玩家**永不**作为清场目标（即便被塞进类型名单 ⇒ 防自家武器反打）
                                    && !(entity instanceof net.minecraft.world.entity.player.Player)
                                    && TypePurge.typeBanned(entity.getClass().getName())) {
                                targets.add(entity);
                            }
                        } catch (Throwable ignored) {
                            SilentWatch.count("EntityPurge#sweepInCaseTypes", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#sweepInCaseTypes", ignored);
                }
                for (Entity entity : targets) {
                    try {
                        // 【修332-F】All-return 备刀（默认关）：先「换 Twin 类 ＋ 方法体封印」再走常规清场。
                        //  用途：常规清场清不掉（对手在移除链里自我复活）时手动开的最后一刀。
                        if (BaneConfig.allReturnSwap) {
                            try {
                                AllReturn.silence(entity);
                            } catch (Throwable t) {
                                SilentWatch.note("allReturnSwap.silence", t); // 【修331-H】留痕
                            }
                        }
                        BaneCore.execute(entity, null);
                        StoragePurger.purge(level, entity);
                        DeepCleanup.onRemoved(entity);
                        killed++;
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#sweepInCaseTypes", ignored);
                    }
                }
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