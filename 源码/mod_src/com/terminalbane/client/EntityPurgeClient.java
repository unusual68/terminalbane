package com.terminalbane.client;

import com.terminalbane.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * 【2026-10-21 · 评审 P1-3】EntityPurge 的客户端半边。
 *
 * <p>为什么单独一个类：{@code EntityPurge} 是 core 类，DEDICATED_SERVER 也会注册；
 * 事件总线 {@code registerClass} 会 {@code getMethods()}，类验证期把 {@code Minecraft/ClientLevel}
 * 拉进来就会 RuntimeDistCleaner。客户端监听现在只在 {@link ClientInit} 里手写注册。
 */
public final class EntityPurgeClient {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    // ------------------------------------------------------------------ 第32轮修105：幽灵渲染隐藏（学「超现实幻想」的 RenderHideHandler）

    /** 【第32轮修105】客户端：被处决过的名字若还在渲染 → 取消它的实体渲染。
     *  <p>【2026-10-21 · 评审 P1-3】去掉 {@code @SubscribeEvent}：该注解会让 Forge 在**服务端**
     *  构造事件处理器时加载 {@code RenderLivingEvent}（client 类）⇒ DEDICATED_SERVER 注册失败。
     *  改为由 {@code ClientInit} 在客户端初始化时手写注册（与幽灵名牌同一套路）。 */
    public static void onGhostRenderHide(net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?> event) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            if (ModeGate.skip("EntityPurge.ghostRender")) {
                return;
            }
            if (ghostRenderHide(event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onGhostRenderHide", ignored);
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
            if (ModeGate.skip("EntityPurge.ghostName")) {
                return;
            }
            if (event.getEntity() != null && ghostRenderHide(event.getEntity())) {
                // 【CR88n · 2026-10-27】原实现是 event.setCanceled(true) —— 但 RenderNameTagEvent
                //   在 1.20.1 Forge 里**不是 @Cancelable**（只有 @Event.HasResult），调用会抛
                //   UnsupportedOperationException 并被下面的 catch 吞掉 ⇒ 幽灵名牌隐藏**从未生效过**。
                //   实机铁证（10-27 11:08:20 latest_game.log）：
                //     [CR85e 静默定因] EntityPurge#onGhostNameTagHide 首次：UnsupportedOperationException:
                //     Attempted to call Event#setCanceled() on a non-cancelable event @ Event.setCanceled:79
                //   正确做法：setResult(DENY)。Forge 的 EntityRenderer 补丁里判据就是
                //     if (getResult() != DENY && (getResult() == ALLOW || this.shouldShowName(...)))
                //   ⇒ DENY 直接跳过名牌绘制，不需要 Component 为 null（setContent(null) 反而会 NPE）。
                event.setResult(net.minecraftforge.eventbus.api.Event.Result.DENY);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onGhostNameTagHide", ignored);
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
                SilentWatch.count("EntityPurge#ghostNameCache", ignored);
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

    // ------------------------------------------------------------------ 客户端 tick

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
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 第31轮修19：「移动体检」诊断（客户端侧；哪怕关掉"代码对抗"也要能打日志）
            try {
                com.terminalbane.client.MoveDiag.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 第31轮修66：把“客户端在跑 / 世界已加载”告诉 agent（零反射渠道）——
            // agent 在 mod 加载期**不能**用 getMethod 探游戏类（会把 Forge 事件类用错 classloader 提前定义 ⇒ 崩）。
            try {
                writeReadyFlag();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 【2026-10-21 · 评审 P0-1】安全/研究档：客户端幽灵清除/对象守护/血条清理/自瞄全部让路；
            //   心跳、移动诊断、就绪标记仍保留（只观测）。
            if (ModeGate.skip("EntityPurge.client")) {
                return;
            }
            // 第31轮修64：**客户端幽灵清除** —— 服务端被「底层清除」摘掉后不会发移除包，
            // 客户端就会留下她的**模型 + 判定箱**一直画在眼前。
            try {
                purgeClientGhosts();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 【修453】客户端半边统一入口（客户端线程）：类型清场客户端清扫 + NaN 朝向 + 经验球
            try {
                com.terminalbane.core.ClientHalf.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 【第32轮修239】延迟手术补做（客户端侧同款：遍历外统一执行，防 CME）。
            try {
                StoragePurger.flushDeferred();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 【第32轮修100】Boss 条清道夫（客户端）：按"被处决过的目标名"清理残留血条
            try {
                janitorBossBarsTick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 【第32轮修102】剑·锁定目标（客户端）：持剑 + 潜行 → 锁定最近敌人并平滑转视角
            try {
                com.terminalbane.client.SwordAim.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 第31轮修21：启动自检（客户端侧：数据包/粒子两个 mixin + 字体字段）
            try {
                SelfCheck.tickClient();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            if (true) {   // 恒真：块作用域（仅用于分组，不是分支）
                try {
                    BaneBytecodeGuard.tick(false);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#onClientTick", ignored);
                }
                try {
                    BusGuard.tick();
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#onClientTick", ignored);
                }
                try {
                    ClientLevel level = Minecraft.getInstance().level;
                    if (level != null) {
                        TickGuard.tickClient(level, Minecraft.getInstance().player);
                    }
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#onClientTick", ignored);
                }
                try {
                    KlassGuard.tickClient();
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#onClientTick", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onClientTick", ignored);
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
            SilentWatch.count("EntityPurge#writeReadyFlag", ignored);
        }
    }

    // ------------------------------------------------------------------ 第31轮修64：客户端幽灵实体

    /** 上一次客户端幽灵扫描时刻（1 秒一次就够）。 */
    private static long lastGhostSweep = 0L;
    /** 【修327】在案类型「持续清场」兜底扫的上次时间（2 秒节流）。 */
    private static long lastInCaseSweep327 = 0L;
    /** 累计清掉的幽灵实体数（日志看得到）。 */
    private static int ghostPurged = 0;
    // ── 【A1 · 2026-10-22】同 UUID 反复清不掉时的**冷却**：实机 6 分钟里同一只幽灵被"已摘"到 180 次
    //   （服务端被对手拦住、不发移除包 ⇒ 客户端一直看得见它 ⇒ 我们每轮再抹一次，纯烧 CPU）。
    //   现在：同一 UUID 连续清 8 次仍出现 ⇒ 冷却 30 秒（这期间不再 DeepCleanup/抹除），到点再试。
    private static final int GHOST_MAX_TRIES = 8;
    private static final long GHOST_COOL_MS = 30_000L;
    private static final java.util.Map<java.util.UUID, Long> GHOST_COOL =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();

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
            // 【2026-10-25】必须把 GHOSTS 也算进来：HealthOnlyAttack 钉死的目标不进 Suppressor.LIST，
            //   只看 activeCount() 会让客户端扫描永远提前 return，残影无人清。
            ghostTracked = GhostRegistry.activeCount() + GhostRegistry.ghostCount();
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
                    SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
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
                    SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
                }
                boolean ghostByType = false;
                try {
                    ghostByType = TypePurge.typeBanned(en.getClass().getName());
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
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
            SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
        }
        if (ghosts == null) {
            return;
        }
        for (Entity en : ghosts) {
            try {
                // 【A1】同 UUID 已连续清 GHOST_MAX_TRIES 次仍在 ⇒ 说明服务端被拦住（对手不发移除包）
                //   ⇒ 冷却 GHOST_COOL_MS，期间不再清理（避免 180 次/6 分钟的忙等）。
                if (en.getUUID() != null) {
                    long nowA1 = System.currentTimeMillis();
                    Long coolUntil = GHOST_COOL.get(en.getUUID());
                    if (coolUntil != null) {
                        if (nowA1 < coolUntil.longValue()) {
                            continue;
                        }
                        GHOST_COOL.remove(en.getUUID());
                        GHOST_TRIES.put(en.getUUID(), Integer.valueOf(0));
                    }
                }
                DeepCleanup.onRemoved(en); // 【第32轮修96】顺手深度清理（共享静态名单 / 血条 / 补移除包）
                StoragePurger.purge(level, en);
                // 【第32轮修210】字段直写“已移除”（对手把 setRemoved 架空也能让它进入移除态）
                try {
                    Suppressor.forceRemovedReason(en);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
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
                // 【A1】到阈值 ⇒ 进冷却并只报一次（"清不掉"是服务端被拦住的事实，不是我方的失败循环）
                if (tries8 == GHOST_MAX_TRIES) {
                    try {
                        GHOST_COOL.put(en.getUUID(), Long.valueOf(System.currentTimeMillis() + GHOST_COOL_MS));
                        GuardEvents.reportThrottled("ghostcool:" + en.getUUID(),
                                "客户端幽灵清除：同一 UUID 已清 " + tries8 + " 次仍在（服务端被拦/不发移除包）"
                                        + " ⇒ 冷却 " + (GHOST_COOL_MS / 1000) + " 秒后再试");
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
                    }
                }
                if (ghostPurged <= 5 || ghostPurged % 20 == 0 || tries8 == 3 || tries8 % 10 == 0) {
                    GuardEvents.report("客户端幽灵清除：已摘掉 " + ghostPurged
                            + " 次（" + en.getType().getDescription().getString()
                            + "）—— 服务端不会发移除包，所以这步必须由客户端自己做");
                    try {
                        LOG.info("[TerminalBane] 客户端幽灵清除：已摘 {} 次（{}，同 UUID 第 {} 次{}）",
                                ghostPurged, en.getType().getDescription().getString(), tries8,
                                theirs ? "，已走它自家删除链" : "");
                    } catch (Throwable ignored) {
                        SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
                    }
                }
                if (GHOST_TRIES.size() > 256) {
                    GHOST_TRIES.clear();
                }
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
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
            SilentWatch.count("EntityPurge#janitorBossBars", ignored);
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
            SilentWatch.count("EntityPurge#barTitle", ignored);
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

}
