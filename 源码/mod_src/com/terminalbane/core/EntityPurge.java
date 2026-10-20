package com.terminalbane.core;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.loading.FMLEnvironment;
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

    private EntityPurge() {
    }

    /** 类型追猎（通用复活压制）：命中 → 该实体不进世界。 */
    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        try {
            if (BaneCore.typeHuntMatch(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
        // 【第32轮修101】剑·自我本源：掉出去的「元设定权柄」——加入世界即免疫（防爆/防火/防仙人掌销毁）
        try {
            if (event.getEntity() instanceof net.minecraft.world.entity.item.ItemEntity item
                    && !event.getLevel().isClientSide()
                    && SwordTech.isSwordDrop(item)) {
                SwordTech.protectOnJoin(item);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }

    /** 【修626-CS23】方块保护的判定缓存（1 秒窗口；抓栈从"每方块一次"降到"每秒最多一次"）。 */
    private static volatile long lastBlockGuardMs;
    private static volatile boolean lastBlockGuardThird;

    /** 方块保护（通用）：第三方（无玩家实体参与）的方块破坏 → 取消。 */
    @SubscribeEvent
    public static void onBlockBreak(net.minecraftforge.event.level.BlockEvent.BreakEvent event) {
        try {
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
            SilentWatch.count("EntityPurge");
        }
    }

    /** 【第32轮修104】剑·信息归寂（学「超现实幻想」的 STARLIGHT_RE）：用剑挖的方块 → 掉落直接入包。 */
    @SubscribeEvent
    public static void onBlockBreakDig(net.minecraftforge.event.level.BlockEvent.BreakEvent event) {
        try {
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
            SilentWatch.count("EntityPurge");
        }
    }

    // ------------------------------------------------------------------ 第32轮修105：幽灵渲染隐藏（学「超现实幻想」的 RenderHideHandler）

    /** 【第32轮修105】客户端：被处决过的名字若还在渲染 → 取消它的实体渲染。 */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onGhostRenderHide(net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?> event) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            if (ghostRenderHide(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }

    /** 【第32轮修105】客户端：幽灵名牌 → 取消。
     *  <p><b>【修512 · 车45H】本监听不再用 {@code @SubscribeEvent} 自动订阅</b>，改为在
     *  {@link com.terminalbane.client.ClientInit} 里手写 {@code MinecraftForge.EVENT_BUS.addListener(...)} 注册。
     *  <p>原因（第45G 定因）：Forge 的注解订阅扫描会在“构建事件处理器”时加载事件类，而回响的常驻线程
     *  {@code artemis-agent-defense} 会临时偷换上下文类加载器（TCCL）并反复重定义我方这个监听类，
     *  使那次构建跑到 {@code BuiltinClassLoader} 上 → 找不到父类 {@code EntityEvent} →
     *  {@code An error occurred building event handler} → 我方 mod 被判 broken mod state → 崩。
     *  去掉注解后，对方“按 {@code @SubscribeEvent} 发现并顶替我方监听”的路子也一并断掉。 */
    public static void onGhostNameTagHide(net.minecraftforge.client.event.RenderNameTagEvent event) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            if (event.getEntity() != null && ghostRenderHide(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }

    /** 【第32轮修108】幽灵名快照（渲染路径每帧要用 → 1 秒刷新一次；空名单时零开销）。 */
    private static volatile java.util.List<String> GHOST_NAME_CACHE = java.util.Collections.emptyList();
    private static volatile long GHOST_CACHE_AT = 0L;

    private static java.util.List<String> ghostNameCache() {
        long now = TrustedClock.monoMillis();
        if (now - GHOST_CACHE_AT > 1000L) {
            GHOST_CACHE_AT = now;
            try {
                GHOST_NAME_CACHE = Suppressor.ghostNames();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
        }
        return GHOST_NAME_CACHE;
    }

    /** 名字是否命中「被处决过的幽灵名」（长度 ≥4 才比对，防误伤）。 */
    private static boolean ghostRenderHide(net.minecraft.world.entity.Entity e) {
        try {
            if (!BaneConfig.ghostRenderHide || e == null) {
                return false;
            }
            java.util.List<String> names = ghostNameCache();
            if (names.isEmpty()) {
                return false;
            }
            String name = e.getName().getString();
            for (String n : names) {
                if (n != null && n.length() >= 4 && name.contains(n)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            return false;
        }
        return false;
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
            SilentWatch.count("EntityPurge");
        }
    }

    /** 【第32轮修102】跳跃无敌帧：受击（Attack 入口）→ 取消。 */
    @SubscribeEvent
    public static void onJumpGuardAttack(LivingAttackEvent event) {
        try {
            if (jumpGuardActive(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }

    /** 【第32轮修102】跳跃无敌帧：伤害（Hurt 入口）→ 取消。 */
    @SubscribeEvent
    public static void onJumpGuardHurt(LivingHurtEvent event) {
        if (Boolean.TRUE.booleanValue()) { return; } // 【修277】跳跃无敌帧已删（用户点名下线；恒真包装保可达性）
        try {
            if (jumpGuardActive(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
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
                SilentWatch.count("EntityPurge");
            }
            // 【接手轮 · 2026-10-17】反境界看门狗：世界里只要有他们的实体 ⇒ 拆支柱（不依赖攻击路径）
            try {
                if (event.getServer() != null) {
                    for (ServerLevel lv : event.getServer().getAllLevels()) {
                        BoundaryPurge.watchdog(lv);
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【修334-W2】tick 停摆哨兵打点：这一行就是「剑还醒着」的证据；停摆 >5 秒哨兵会抓栈点名
            try {
                TickSentry.beat();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【修352-W17】存档层探针：level.dat 被「1 秒内反复改写」⇒ 告警（正常自动保存是分钟级）
            try {
                SaveProbe.onServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【修359-W25】区块 / 读世界守护：区块源被掉包、玩家所在区块读不到 ⇒ 告警 ＋ 强制加载兜底
            try {
                WorldReadGuard.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【修360-W26】光照哨兵：露天却天空光 < 4（物理不可能）⇒ 疑光照被抹 ⇒ 告警 ＋ 重算
            try {
                LightSentry.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【修364-W30】世界生成守护：种子被改 / 生成器被掉包（一生不变）⇒ 告警
            try {
                WorldGenGuard.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【修368-W34】玩家实例身份守护：同 UUID 实例被换 / 两 API 互校不一致 ⇒ 告警
            try {
                PlayerIdentityGuard.tickServer(event.getServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 不死必杀·追杀名单
            try {
                BaneCore.tickPursuit();
                Suppressor.tick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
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
                SilentWatch.count("EntityPurge");
            }
            // 世界法则接管（时间 / 天气 / 刷怪 / 死亡保护 / 区块 / 掉落物）
            try {
                WorldLaws.tick(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【第32轮修101】剑技：自我本源维护 + 因果断绝（学「永爱之刃2.2」）
            try {
                SwordTech.tickServer(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 第31轮修14：虚空出生平台（修坐标溢出 + 加载后兜底补齐；不受"代码对抗总开关"影响）
            try {
                VoidPlatformGuard.tick(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【2026-10-20】世界健康 canary：登录后检查区块/实体表/连接；异常写安全模式标记（下次启动生效）。
            try {
                WorldHealthCanary.tick(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 第31轮修19：「移动体检」诊断（每 20 tick 一行，定位"动不了"）
            try {
                com.terminalbane.client.MoveDiag.tickServer(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 第31轮修21：启动自检（第 250 tick 打一次：mixin 挂载 + 反射就位）
            try {
                SelfCheck.tickServer(ServerLifecycleHooks.getCurrentServer());
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // ===== 代码对抗（通用）=====
            // 【2026-10-20】安全/研究档：整块代码对抗（字节守卫/总线/回溯/清场）全部让路。
            if (!BaneConfig.safeMode && !BaneConfig.labMode) {
                try {
                    BaneBytecodeGuard.tick(true);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                try {
                    BusGuard.tick();
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                if (server != null) {
                    try {
                        TickGuard.tickServer(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    try {
                        GuardTicker.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    // 第31轮修11：字段回溯 / 实体列表守护 / 类指针守护 / 坐标守护
                    try {
                        FieldRollback.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    try {
                        EntityListGuard.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    try {
                        KlassGuard.tickServer(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    try {
                        PositionGuard.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    // 第31轮修12（B 组 6/7）：槽位级背包回溯 + 佩剑守护
                    try {
                        SlotRollback.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    try {
                        SwordGuard.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    // 第31轮修12（C 组 10/11/12）：清场（非原版实体 / 非原版方块 / 持剑领域）
                    try {
                        PurgeKit.tick(server);
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                    // 【第32轮修239】延迟手术补做：tick 遍历中入队的容器手术在这里（遍历外）统一执行，防 CME。
                    try {
                        StoragePurger.flushDeferred();
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }
    // ------------------------------------------------------------------ 客户端 tick

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            // 【第32轮修109】心跳（客户端通道；监听器看门狗用）
            try {
                BusGuard.heartbeat(false);
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 第31轮修19：「移动体检」诊断（客户端侧；哪怕关掉"代码对抗"也要能打日志）
            try {
                com.terminalbane.client.MoveDiag.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 第31轮修66：把“客户端在跑 / 世界已加载”告诉 agent（零反射渠道）——
            // agent 在 mod 加载期**不能**用 getMethod 探游戏类（会把 Forge 事件类用错 classloader 提前定义 ⇒ 崩）。
            try {
                writeReadyFlag();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 第31轮修64：**客户端幽灵清除** —— 服务端被「底层清除」摘掉后不会发移除包，
            // 客户端就会留下她的**模型 + 判定箱**一直画在眼前。
            try {
                purgeClientGhosts();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【修453】客户端半边统一入口（客户端线程）：类型清场客户端清扫 + NaN 朝向 + 经验球
            try {
                com.terminalbane.core.ClientHalf.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【第32轮修239】延迟手术补做（客户端侧同款：遍历外统一执行，防 CME）。
            try {
                StoragePurger.flushDeferred();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【第32轮修100】Boss 条清道夫（客户端）：按"被处决过的目标名"清理残留血条
            try {
                janitorBossBarsTick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 【第32轮修102】剑·锁定目标（客户端）：持剑 + 潜行 → 锁定最近敌人并平滑转视角
            try {
                com.terminalbane.client.SwordAim.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            // 第31轮修21：启动自检（客户端侧：数据包/粒子两个 mixin + 字体字段）
            try {
                SelfCheck.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
            if (true) {   // 恒真：块作用域（仅用于分组，不是分支）
                try {
                    BaneBytecodeGuard.tick(false);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                try {
                    BusGuard.tick();
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                try {
                    ClientLevel level = Minecraft.getInstance().level;
                    if (level != null) {
                        TickGuard.tickClient(level, Minecraft.getInstance().player);
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                try {
                    KlassGuard.tickClient();
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }

    // ------------------------------------------------------------------ 第31轮修66：就绪标记文件

    /** 上一次写给 agent 的就绪标记（只在状态变化时写盘，避免每秒 IO）。 */
    private static String lastReadyFlag = null;

    /**
     * 【第31轮修66】写 {@code /storage/emulated/0/FCL/tb_game_ready}：
     * <p>{@code world=0} = 客户端已经在跑（= mod 加载/构造都完事了，agent 可以安全反射客户端状态）；
     * {@code world=1} = 已经进世界（补课 / 主动反注入 可以开始动原版类）。
     * <p>为什么用文件：agent 与游戏在**不同 classloader**，静态变量互相看不见；
     * 而 agent 一旦在 mod 加载期对游戏类做反射（getMethod 会加载签名类型）就会把 Forge 的事件类弄坏。
     */
    private static void writeReadyFlag() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        String want = mc.level != null ? "world=1" : "world=0";
        if (want.equals(lastReadyFlag)) {
            return;
        }
        try {
            java.io.File f = new java.io.File("/storage/emulated/0/FCL/tb_game_ready");
            java.io.Writer w = new java.io.OutputStreamWriter(
                    new java.io.FileOutputStream(f), "UTF-8");
            try {
                w.write(want + "\n");
            // 【第32轮修240 g2】第二行 = 会话签名：伪造 world=1（mtime 合规就能骗过修68）从此无效
            w.write("# mac=" + TbMac.mac(want + "\n") + "\n");
                w.write("# " + java.time.LocalTime.now() + " 由 TerminalBane mod 写入（agent 用它当“游戏就绪”判据）\n");
            } finally {
                w.close();
            }
            lastReadyFlag = want;
            // 【修378】除了写文件（HMAC 兜底通道），再**直投 agent 内存**：同 JVM 内不走密钥/文件，
            //   彻底避免“文件 mac 与 agent 期望值不匹配 ⇒ 就绪门迟开 ~179s”的问题。桥断时静默跳过。
            TbMac.notifyReady(want);
            LOG.info("[TerminalBane] 就绪标记已更新：{}（文件+内存双通道；agent 优先读内存）", want);
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }

    // ------------------------------------------------------------------ 第31轮修64：客户端幽灵实体

    /** 上一次客户端幽灵扫描时刻（1 秒一次就够）。 */
    private static long lastGhostSweep = 0L;
    /** 【修327】在案类型「持续清场」兜底扫的上次时间（2 秒节流）。 */
    private static long lastInCaseSweep327 = 0L;
    /** 累计清掉的幽灵实体数（日志看得到）。 */
    private static int ghostPurged = 0;
    /** 【第32轮修210】每个 UUID 被清除的次数（识别“清了又回来/清不掉”的客户端残留）。 */
/** 幽灵复活计数（【修413】套容器保护壳：防对手清零后无限复活）。 */
    private static final java.util.Map<java.util.UUID, Integer> GHOST_TRIES =
            ContainerShield.map(new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Integer>(),
                    "EntityPurge.GHOST_TRIES");
    /** 【第32轮修100】客户端 Boss 条清道夫节流。 */
    private static long lastBarJanitor = 0L;
    /** 【修284 真名锚定②】entity id → {uuidLSB, uuidMSB, 记录时刻}（身份篡改侦测，60s 窗口）。 */
    private static final java.util.Map<Integer, long[]> ID_ANCHOR =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 【第31轮修64】把“服务端已压制、客户端还留着”的实体从**客户端**世界里摘掉。
     * <p>背景（实测）：服务端那侧我们已经把她从实体表 / tick 表 / 空间分区里摘干净了
     * （`/say @e` 与 `list` 都看不到她），可**客户端还留着她的模型和判定箱** ——
     * 因为我们是“绕过正常移除路径”直接摘容器的 ⇒ 服务端**从来没发过**
     * {@code ClientboundRemoveEntitiesPacket} ⇒ 客户端眼里她还在。
     * <p>做法：客户端每秒扫一遍 {@code ClientLevel}，凡是落在压制名单里的实体，
     * 就地做同一套“底层清除”（{@link StoragePurger#purge}）+ {@code setRemoved} ⇒ 模型 / 判定箱立刻消失。
     */
    private static void purgeClientGhosts() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            return;
        }
        long now = TrustedClock.monoMillis();
        // 【A4 · 2026-10-20】名单驱动的自适应节流：
        //   没有任何幽灵/在案类型 ⇒ 客户端实体表根本不用扫；有候选 ⇒ 500ms 一轮快速闭环。
        int ghostTracked = 0;
        int typeTracked = 0;
        try {
            ghostTracked = GhostRegistry.activeCount();
            typeTracked = TypePurge.inCaseCount();
        } catch (Throwable ignored) {
            /* 允许：读不到名单就按“有候选”处理（继续扫，不误判为空） */
            ghostTracked = 1;
        }
        if (ghostTracked == 0 && typeTracked == 0) {
            lastGhostSweep = now; // 推进节流，避免下一帧立即扫
            return;
        }
        if (now - lastGhostSweep < 500L) {
            return;
        }
        lastGhostSweep = now;
        List<Entity> ghosts = null;
        try {
            for (Entity en : level.entitiesForRendering()) {
                if (en == null || en.isRemoved()) {
                    continue;
                }
                // 【修284 真名锚定②】entity id → uuid 锚（60s 窗口）：同 id 窗口内换 UUID = 身份篡改实锤
                //（对手 ChangeEntitiesIDDataPacket/ChangeEntitiesUUIDDataPacket 手法——侦测即留证，名单不再单信 UUID）
                try {
                    long now284 = TrustedClock.monoMillis();
                    long lsb284 = en.getUUID().getLeastSignificantBits();
                    long msb284 = en.getUUID().getMostSignificantBits();
                    long[] prev284 = ID_ANCHOR.get(en.getId());
                    if (prev284 != null && now284 - prev284[2] <= 60_000L
                            && (prev284[0] != lsb284 || prev284[1] != msb284)) {
                        GuardEvents.reportThrottled("idanchor:" + en.getId(),
                                "【修284 真名锚定】实体 id=" + en.getId() + "（"
                                        + en.getType().getDescription().getString()
                                        + "）同 id 换 UUID=身份篡改实锤，已锚定留证");
                    }
                    ID_ANCHOR.put(en.getId(), new long[]{lsb284, msb284, now284});
                    if (ID_ANCHOR.size() > 4096) {
                        ID_ANCHOR.clear();
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                // 【第31轮修69】只按 UUID 判（不用含“同类型+同位置”的旧判据 —— 那会让正常生物隐身）
                // 【修301】追加**第二条判据**：**在案类型**（类型清场名单未过期）的实体，客户端也一律抹掉。
                // 定因（本车）：DeepCleanup 绕过正常移除路径 ⇒ 服务端从不发 ClientboundRemoveEntitiesPacket
                // ⇒ 客户端实体副本没人清（血条有清道夫，**实体副本一直没有**）⇒ 表现就是“猫的模型有时候还在”。
                // 老判据只认 UUID（防正常生物隐身）；「在案类型」是**类型级事实**（我方刚刚清过这个类型）⇒ 安全。
                // 注意：UUID 分支的原有行为**完全不改**。
                boolean ghostByUuid = false;
                try {
                    ghostByUuid = Suppressor.isClientGhostOnly(en);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                boolean ghostByType = false;
                try {
                    ghostByType = TypePurge.typeBanned(en.getClass().getName());
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                if (mc.player == en || (!ghostByUuid && !ghostByType)) {
                    continue;
                }
                if (ghostByType && !ghostByUuid) {
                    if (en.getClass().getName().startsWith("com.terminalbane")) {
                        continue; // 【修301】我方实体（TerminalBolt 等）即便在案也不在客户端抹
                    }
                    GuardEvents.reportThrottled("clientpurge301:" + en.getType().getDescription().getString(),
                            "【修301 客户端清场】在案类型实体仍在客户端 ⇒ 就地抹掉（"
                                    + en.getType().getDescription().getString() + "）");
                }
                if (ghosts == null) {
                    ghosts = new ArrayList<>();
                }
                ghosts.add(en);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
        if (ghosts == null) {
            return;
        }
        for (Entity en : ghosts) {
            try {
                DeepCleanup.onRemoved(en); // 【第32轮修96】顺手深度清理（共享静态名单 / 血条 / 补移除包）
                StoragePurger.purge(level, en);
                // 【第32轮修210】字段直写“已移除”（对手把 setRemoved 架空也能让它进入移除态）
                try {
                    Suppressor.forceRemovedReason(en);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
                }
                // 【第32轮修210】omnimobs 系：直接调它自家的完整删除链（含 ClientLevel 分支）→ 模型/判定箱彻底下线
                boolean theirs = false;
                if (en.getClass().getName().startsWith("flashfur.omnimobs")) {
                    theirs = OmniHealthBreaker.clientDelete(en);
                }
                // 【接手轮·为何这里**不用** KillService】本方法 = purgeClientGhosts()，跑在**客户端**；
                //   而 KillService 的第一道判据就是"客户端侧直接返回"（硬约束：只在服务端抹除）。
                en.setRemoved(Entity.RemovalReason.DISCARDED);
                ghostPurged++;
                // 【第32轮修210】同 UUID 反复出现 = 没清干净 → 计数并落日志（专查“模型还在”）
                int tries8 = GHOST_TRIES.merge(en.getUUID(), 1, Integer::sum);
                if (ghostPurged <= 5 || ghostPurged % 20 == 0 || tries8 == 3 || tries8 % 10 == 0) {
                    GuardEvents.report("客户端幽灵清除：已摘掉 " + ghostPurged
                            + " 次（" + en.getType().getDescription().getString()
                            + "）—— 服务端不会发移除包，所以这步必须由客户端自己做");
                    try {
                        LOG.info("[TerminalBane] 客户端幽灵清除：已摘 {} 次（{}，同 UUID 第 {} 次{}）",
                                ghostPurged, en.getType().getDescription().getString(), tries8,
                                theirs ? "，已走它自家删除链" : "");
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge");
                    }
                }
                if (GHOST_TRIES.size() > 256) {
                    GHOST_TRIES.clear();
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge");
            }
        }
    }

    // ------------------------------------------------------------------ 第32轮修100：客户端 Boss 条清道夫
    /** 【第32轮修100】2 秒节流后跑一遍 Boss 条清道夫。 */
    private static void janitorBossBarsTick() {
        long now = TrustedClock.monoMillis();
        if (now - lastBarJanitor < 2000L) {
            return;
        }
        lastBarJanitor = now;
        janitorBossBars();
    }

    /**
     * 【第32轮修100】客户端 Boss 条清道夫：凡标题里包含"已被我们处决过的目标名"的 boss 条，
     * 直接从客户端 BossHealthOverlay 里摘掉 —— 专治"服务端已摘、客户端还挂"或"被重新加回"的残留血条。
     * （纯客户端行为；判据 = 我们自己登记过的幽灵名，不认任何 mod。）
     */
    private static void janitorBossBars() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.gui == null) {
                return;
            }
            Object overlay = mc.gui.getBossOverlay();
            if (overlay == null) {
                return;
            }
            java.util.List<String> names = Suppressor.ghostNames();
            if (names.isEmpty()) {
                return;
            }
            java.lang.reflect.Field mapField = null;
            for (Class<?> k = overlay.getClass(); k != null && k != Object.class && mapField == null; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (java.util.Map.class.isAssignableFrom(f.getType())) {
                        mapField = f;
                        break;
                    }
                }
            }
            if (mapField == null) {
                return;
            }
            mapField.setAccessible(true);
            Object mapObj = mapField.get(overlay);
            if (!(mapObj instanceof java.util.Map)) {
                return;
            }
            java.util.Map<?, ?> map = (java.util.Map<?, ?>) mapObj;
            if (map.isEmpty()) {
                return;
            }
            java.util.Iterator<?> it = map.entrySet().iterator();
            int removed = 0;
            while (it.hasNext()) {
                java.util.Map.Entry<?, ?> en = (java.util.Map.Entry<?, ?>) it.next();
                String title = barTitle(en.getValue());
                if (title == null) {
                    continue;
                }
                for (String n : names) {
                    if (n != null && n.length() >= 4 && title.contains(n)) {
                        it.remove();
                        removed++;
                        // 【车45CZ · 修574】记账：清一条记一条（与「服务端闸门拒加」共用同一台账 ⇒ 判读重加轮数）
                        BossBarGate.noteCleared(title);
                        break;
                    }
                }
            }
            if (removed > 0) {
                GuardEvents.report("客户端 Boss 条清道夫：已移除 " + removed + " 条残留血条（服务端已摘 / 被重加的都清）");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
    }

    /** 取一条 boss 条标题（按形状找：0 参 + 返回 Component）。 */
    private static String barTitle(Object bar) {
        try {
            if (bar == null) {
                return null;
            }
            for (java.lang.reflect.Method m : bar.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == net.minecraft.network.chat.Component.class) {
                    m.setAccessible(true);
                    Object r = m.invoke(bar);
                    if (r instanceof net.minecraft.network.chat.Component c) {
                        return stripBarColors(c.getString());
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
        return null;
    }

    /** 去掉 § 色码。 */
    private static String stripBarColors(String s) {
        try {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\u00a7') {
                    i++;
                    continue;
                }
                sb.append(c);
            }
            return sb.toString().trim();
        } catch (Throwable ignored) {
            return s;
        }
    }

    // ------------------------------------------------------------------ 清扫（通用）

    /**
     * 一念删档：**敌对生物（Enemy）+ 全维度掉落物**。
     *
     * @return {@code [敌对生物数, 掉落物数]}
     */
    public static int[] scavengeAll(MinecraftServer server) {
        int mobs = 0;
        int items = 0;
        try {
            for (ServerLevel level : server.getAllLevels()) {
                mobs += sweepMonsters(level);
                items += clearItems(level);
            }
            GuardEvents.report("一念删档：敌对生物 " + mobs + " · 掉落物 " + items);
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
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
                            SilentWatch.count("EntityPurge");
                        }
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge");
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
                        SilentWatch.count("EntityPurge");
                    }
                }
            }
            if (killed > 0) {
                GuardEvents.reportThrottled("inCaseSweep327",
                        "【修327 在案类型清场】已强制清理 " + killed + " 个（对手重建多少次，2 秒内就清多少次）");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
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
                    SilentWatch.count("EntityPurge");
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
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
                    SilentWatch.count("EntityPurge");
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge");
        }
        return n;
    }
}