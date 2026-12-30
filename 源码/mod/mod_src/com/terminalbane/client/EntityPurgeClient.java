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

    /** 【修1038】不死类客户端副本扫描节流（1s）。 */
    private static volatile long lastImmortalMs;

    // ------------------------------------------------------------------ 第32轮修105：幽灵渲染隐藏（通用做法的 RenderHideHandler）

    /** 【第32轮修105】客户端：被处决过的名字若还在渲染 → 取消它的实体渲染。
     *  <p>【2026-10-21 · 评审 P1-3】去掉 {@code @SubscribeEvent}：该注解会让 Forge 在**服务端**
     *  构造事件处理器时加载 {@code RenderLivingEvent}（client 类）⇒ DEDICATED_SERVER 注册失败。
     *  改为由 {@code ClientInit} 在客户端初始化时手写注册（与幽灵名牌同一套路）。 */
    public static void onGhostRenderHide(net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?> event) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            // 【修1116】模组生物渲染屏蔽：与 EntityRenderDispatcher 硬闸同判据（双保险）
            if (ModRenderFilter.hidden(event.getEntity())) {
                event.setCanceled(true);
                return;
            }
            if (ModeGate.skip("EntityPurge.ghostRender")) {
                return;
            }
            // 【修998】停摆自愈：已知会卡住渲染线程的第三方渲染器 ⇒ 直接不画（5 分钟自动过期）
            try {
                if (event.getRenderer() != null
                        && com.terminalbane.core.RenderHazard.isHazard(event.getRenderer())) {
                    event.setCanceled(true);
                    return;
                }
            } catch (Throwable ignored) {
                /* 允许：判定失败按原路径 */
            }
            // 【20261225】改血死亡动画窗口内：幽灵/类型隐藏让位给闪红+倒地（最多约 1.2 秒；窗口后照常隐藏/清理）。
            //   注意放在 ModRenderFilter/RenderHazard 之后：用户显式“屏蔽模组生物渲染”与卡死渲染器保护仍优先。
            if (ClientDeathFx.isActive(event.getEntity())) {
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
     *  <p>原因（第45G 定因）：Forge 的注解订阅扫描会在“构建事件处理器”时加载事件类，而外部模组的常驻线程
     *  {@code 外部防护日志} 会临时偷换上下文类加载器（TCCL）并反复重定义我方这个监听类，
     *  使那次构建跑到 {@code BuiltinClassLoader} 上 → 找不到父类 {@code EntityEvent} →
     *  {@code An error occurred building event handler} → 我方 mod 被判 broken mod state → 崩。
     *  去掉注解后，对方“按 {@code @SubscribeEvent} 发现并顶替我方监听”的路子也一并断掉。 */
    public static void onGhostNameTagHide(net.minecraftforge.client.event.RenderNameTagEvent event) {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            // 【修1116】模组生物渲染屏蔽：模型消失后名牌也要一起摘（否则浮空名字仍会露馅）
            if (ModRenderFilter.hidden(event.getEntity())) {
                event.setResult(net.minecraftforge.eventbus.api.Event.Result.DENY);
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

    /**
     * 【P0-1-2026-10-30 实机】客户端 entityStorage 兜底摘除（按对象身份，不看 id/UUID）。
     * <p>为什么必须做：1.20.1 的 ClientLevel.removeEntity 只走 getEntities().get(id)→setRemoved，
     * 而 entitiesForRendering() 读的是 entityStorage 的 Int2ObjectMap/UUID Map；副本若不是正常 add
     * 进来的，levelCallback 不会回调 ⇒ "removeEntity=true 但仍在列表"永久复现。
     */
    private static void clientStorageRemove(ClientLevel level, Entity target) {
        // 【P0-2026-10-30 实机】实现已收敛到 core（加入闸当场也要用同一份），这里只做委托。
        try {
            com.terminalbane.core.ClientGhostDrop.dropFromStorage(level, target);
        } catch (Throwable ignored) {
            /* 允许：客户端兜底失败不影响主流程 */
        }
    }

    /**
     * 【修1117】"这一帧这个实体的模型会不会被画"的统一对外判据。
     *
     * <p>由血条（{@code HealthBarOverlay}）等 <b>HUD 层</b>调用：模型既然不画了，
     * 读数就不该留在屏幕上——否则会出现"看不见它、准星却能读出它的血"的怪象。
     *
     * <p>与 {@link #onGhostRenderHide} 的判据顺序保持一致：
     * 模组生物屏蔽 → 幽灵/类型压制。{@code RenderHazard}（渲染器卡死保护）不算"隐藏"，不并入。
     */
    public static boolean modelHidden(net.minecraft.world.entity.Entity e) {
        if (e == null) {
            return false;
        }
        try {
            if (ModRenderFilter.peek(e)) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：判据异常按"可见"处理，宁可多画一条血条，不可误吞 */
        }
        return ghostHidden(e);
    }

    /**
     * 【修1125】**只判「幽灵/类型压制」，不含「模组生物渲染屏蔽」**。
     *
     * <p>为什么必须拆开：{@code hideModMobRender} 的产品语义是"画面里不画，但<b>还能盲打</b>"
     * （v46 用户明确要求）。而"已处决 / 已摘除 / 对手客户端幽灵"是<b>真的不该再被选中</b>。
     * 拾取闸（{@code ClientPickGuard}）只认后者——否则一开「屏蔽所有模组生物渲染」，
     * 所有模组生物都会变成打不到，等于把 v46 的功能废掉。
     *
     * <p>与 {@link #modelHidden} 的"后两条判据"完全同源，保证"血条判定"与"拾取判定"不会各说各话。
     */
    public static boolean ghostHidden(net.minecraft.world.entity.Entity e) {
        if (e == null) {
            return false;
        }
        try {
            // 【20261225】死亡动画窗口内不按“幽灵/状态隐藏”处理：否则 HiddenVisualGuardMixin/拾取闸会在
            //   动画还没播完时把目标藏掉；窗口结束后恢复原判据（血条/幽灵过滤不动）。
            if (ClientDeathFx.isActive(e)) {
                return false;
            }
            if (ModeGate.skip("EntityPurge.ghostRender")) {
                return false;
            }
            // 【20261222 · 建议 7.4】状态表/中和会话/灭绝类型：即使 ghostRenderHide 开关关闭也按隐藏处理，
            //   让拾取闸与准心血条同口径收起（只读状态，不含模组生物屏蔽）。
            if (com.terminalbane.core.EntityReadFilter.isStateHidden(e)) {
                return true;
            }
            return ghostRenderHide(e);
        } catch (Throwable ignored) {
            /* 允许：判据异常按"可见"处理 */
            return false;
        }
    }

    /** 名字是否命中「被处决过的幽灵名」（长度 ≥4 才比对，防误伤）。 */
    private static boolean ghostRenderHide(net.minecraft.world.entity.Entity e) {
        try {
            if (!BaneConfig.ghostRenderHide || e == null) {
                return false;
            }
            // 【修992】类型清场/压制类型也要隐藏渲染：篡改型Boss这类目标显示名/注册名都对不上幽灵名单，
            //   但它的"类型"是被我们明确压制过的 ⇒ 直接不画（判定箱由下面的客户端清扫负责）。
            try {
                if (com.terminalbane.core.Suppressor.typeBanned(e.getClass().getName())) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：判定失败退回名单比对 */
            }
            // 【P0-2】通用反自愈中和会话：已收容/已中和目标的同身份/自愈类副本不画。
            // 【20261227 热修】受 immortalRenderHide 开关约束：开关关（想“看得见”）时仅真正抹除态
            //   （EntityReadFilter.isStateHidden）隐藏；中和会话/自愈类名在未抹除前放行，避免关掉开关仍看不见。
            try {
                if (BaneConfig.immortalRenderHide && com.terminalbane.core.NeutralizeSession.shouldHide(e)) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：会话判定失败退回幽灵名单 */
            }
            // 【20261227 热修】只按 UUID 精确判幽灵，不再按“显示名/注册名包含幽灵名”匹配：
            //   复活型目标重建、同名同类重新生成的新实体（新 UUID）会被旧幽灵名误判成幽灵，
            //   导致模型不画、拾取/攻击被拦，看起来“看不见/打不到”。
            try {
                if (com.terminalbane.core.GhostRegistry.isRememberedGhost(e.getUUID())) {
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：判定失败按可见处理 */
            }
        } catch (Throwable t) {
            return false;
        }
        return false;
    }

    // ------------------------------------------------------------------ 【修992】类型压制清扫

    private static volatile long lastTypePurgeMs = 0L;

    /** 客户端每秒一次：把"类型已被压制"的本地副本摘掉（渲染 + 判定箱一起消失）。 */
    private static void purgeBannedTypes() {
        long now = System.currentTimeMillis();
        if (now - lastTypePurgeMs < 1000L) {
            return;
        }
        lastTypePurgeMs = now;
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        net.minecraft.client.multiplayer.ClientLevel lv = mc == null ? null : mc.level;
        if (lv == null) {
            return;
        }
        java.util.List<net.minecraft.world.entity.Entity> hit = new java.util.ArrayList<net.minecraft.world.entity.Entity>();
        try {
            for (net.minecraft.world.entity.Entity e : lv.entitiesForRendering()) {
                if (e == null || ClientDeathFx.isActive(e)) {
                    continue; // 【20261225】死亡动画窗口内不摘，窗口后下一轮照常清
                }
                try {
                    if (com.terminalbane.core.Suppressor.typeBanned(e.getClass().getName())) {
                        hit.add(e);
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个判定失败跳过 */
                }
            }
        } catch (Throwable ignored) {
            return;   // 表本身坏了：交给渲染闸，不在这一层硬闯
        }
        // 【修1103】聚合：本局 01:15~01:19 ThirdParty 复活风暴期一分钟摘了 722 条
        //   ⇒ 旧实现"每摘一条打一行"刷了 1190 行日志（占全日志 15%），风暴时还放大 IO 压力。
        //   现在：整轮摘完后**只打一条**（60 秒节流，带本轮计数与类型），逐条 id 不再进日志。
        // 【修1104】摘除方式升级：只 setRemoved 不够 —— 副本不是"正常 add"进来的 ⇒
        //   levelCallback.onRemove 不回调 ⇒ 只改了字段、还留在 entitiesForRendering
        //   ⇒ **渲染照旧、准心照旧能选中（碰撞箱还在）**，玩家视角就是"摘了又没摘、剑还打不中"。
        //   改走 ClientGhostDrop.drop：removeEntity + entityStorage 双表按对象身份摘除 + 补移除态。
        int n1103 = 0;
        int storageOnly1104 = 0;
        for (net.minecraft.world.entity.Entity e : hit) {
            try {
                boolean dropped = com.terminalbane.core.ClientGhostDrop.drop(lv, e);
                if (dropped) {
                    n1103++;
                } else {
                    // drop 返回 false = 连 storage 都没摘到：补一刀移除态，计数留痕
                    try {
                        e.setRemoved(net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                    } catch (Throwable ignored) {
                    }
                    storageOnly1104++;
                }
            } catch (Throwable ignored) {
                /* 允许：单个失败不影响其余 */
            }
        }
        if (n1103 > 0 || storageOnly1104 > 0) {
            String types1103 = hit.isEmpty() ? "-"
                    : hit.get(0).getClass().getSimpleName()
                    + (hit.size() > 1 ? " 等" + hit.size() + "个" : "");
            com.terminalbane.core.GuardEvents.reportThrottled("typeSweep992",
                    "[修992 类型清扫] 本轮摘客户端残留副本 " + n1103 + " 个（" + types1103
                            + "）" + (storageOnly1104 > 0 ? "｜storage未命中补刀 " + storageOnly1104 : ""));
        }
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
            // 【修1083】看门狗喂食（客户端）：BaneBytecodeGuard.heartbeat 原本全工程 0 调用，
            //   clientTicks 恒 0 ⇒ 看门狗对客户端的停顿判据从进世界起就开始累计（同 62 秒误报）。
            try {
                com.terminalbane.core.BaneBytecodeGuard.heartbeat(false);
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
            // 【修1310】第三方 Boss 客户端中和：收容成功后压住对方自愈、清血条表；
            //   世界切换/回主菜单自动解除（跨存档不误伤）。
            try {
                net.minecraft.client.Minecraft mcGuard = net.minecraft.client.Minecraft.getInstance();
                net.minecraft.client.multiplayer.ClientLevel guardLevel = mcGuard == null ? null : mcGuard.level;
                // 【P0-2】通用反自愈中和会话：封静态标志/缓存、换回真总线、摘同模块监听、清重复实体
                com.terminalbane.core.NeutralizeSession.onClientTick(guardLevel);
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#neutralize", ignored);
            }
            // 第31轮修64：**客户端幽灵清除** —— 服务端被「底层清除」摘掉后不会发移除包，
            // 客户端就会留下她的**模型 + 判定箱**一直画在眼前。
            try {
                purgeClientGhosts();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 【修1038】不死类客户端副本除名（篡改型Boss/篡改型生物：服务端收容后客户端副本仍可能在渲染/被打）
            try {
                purgeImmortalCopies();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#onClientTick", ignored);
            }
            // 【修992】被压制"类型"的客户端残留：每秒扫一次，把还在世界里的同类副本摘掉
            //   （对手的自定义通道会反复把同一个 Boss 塞回来，只靠"加入时拒绝"不够）。
            try {
                purgeBannedTypes();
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
                try {
                    // 【修738】客户端半边也巡检（假玩家/兽的客户端副本被换类 ⇒ 渲染与判定跟着错）
                    com.terminalbane.core.EntityIdentityGuard.tick(com.terminalbane.core.BaneConfig.klassGuard,
                            com.terminalbane.core.BaneConfig.klassGuardRestore);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#onClientTick", ignored);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#onClientTick", ignored);
        }
    }

    // ------------------------------------------------------------------ 【P0-3】渲染帧驱动（不依赖 clientTick）

    private static volatile long lastRenderDriveMs = 0L;

    /**
     * 【P0-3】渲染帧驱动兜底：客户端 tick 被外部冻结/长时间停摆时（旧日志「客户端已 24 秒没有 tick」），
     * 原来只由 {@link #onClientTick} 驱动的残影清除与中和会话维护会整段停摆，而渲染帧仍在继续
     * （模型/碰撞箱/血条照画）。这里由渲染线程（= 客户端主线程）每 250ms 节流驱动同一套维护：
     * {@code NeutralizeSession.onClientTick}、{@code purgeClientGhosts}、{@code purgeImmortalCopies}、
     * {@code purgeBannedTypes}、{@code janitorBossBarsTick}。
     * <p>只做维护与摘除，不做渲染判定（渲染判定在 {@code HiddenVisualGuardMixin} 直接读状态表/会话表）。
     * 与 {@link #onClientTick} 同线程重入安全：各子步骤内部自带 500ms/100ms 节流且表操作幂等。
     */
    public static void tickFromRender() {
        try {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            if (ModeGate.skip("EntityPurge.client")) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastRenderDriveMs < 250L) {
                return;
            }
            lastRenderDriveMs = now;
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            ClientLevel level = mc.level;
            if (level == null || mc.player == null) {
                return;
            }
            try {
                NeutralizeSession.onClientTick(level);
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#renderDrive", ignored);
            }
            try {
                purgeClientGhosts();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#renderDrive", ignored);
            }
            try {
                purgeImmortalCopies();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#renderDrive", ignored);
            }
            try {
                purgeBannedTypes();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#renderDrive", ignored);
            }
            try {
                janitorBossBarsTick();
            } catch (Throwable ignored) {
                SilentWatch.count("EntityPurge#renderDrive", ignored);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("EntityPurge#renderDrive", ignored);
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
    /**
     * 【修1007】主动驱离窗口：对手会"重注册渲染"，所以清一次就 30 秒不碰是反的。
     * 命中幽灵后在 {@link #EVICT_WINDOW_MS} 内**每 {@link #EVICT_STEP_MS} 复查一次**，窗口结束才进长冷却。
     */
    private static final long EVICT_WINDOW_MS = 10_000L;
    private static final long EVICT_STEP_MS = 200L;
    /** 【修1009】只认服务端包时，记下"见到但不动手"的次数。 */
    private static final java.util.concurrent.atomic.AtomicLong SERVER_AUTH_SEEN =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.Map<java.util.UUID, Long> EVICT_UNTIL =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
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
    /** 由加入闸（core）调用：以维度、实体 ID、UUID 登记待确认的摘除。 */
    public static void addPendingDrop(Entity entity) {
        PendingClientDrops.offer(entity);
    }

    /** 客户端 tick 续跑；只有实体确实离开 ID 映射和渲染枚举才 ACK。 */
    public static void drainPendingDrop() {
        PendingClientDrops.drain();
    }

    /** 【修1038】不死类（篡改型Boss/篡改型生物/第三方终端）客户端副本：按类名+对象身份从渲染枚举/实体存储摘除（节流 1s）。 */
    private static void purgeImmortalCopies() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            ClientLevel level = mc.level;
            if (level == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastImmortalMs < 1000L) {
                return;
            }
            lastImmortalMs = now;
            int n = 0;
            // 【修1310】先快照再摘：drop 现在会从 entitiesForRendering() 的原始 byId 表删条目，
            // 直接边遍历边删会 ConcurrentModificationException。
            java.util.List<Entity> snap = com.terminalbane.core.StoragePurger.copyAll(level.entitiesForRendering());
            for (Entity e : snap) {
                if (e == null || ClientDeathFx.isActive(e)) {
                    continue; // 【20261225】死亡动画窗口内不摘（最多 1.2 秒），窗口后照常
                }
                String cn = e.getClass().getName();
                boolean immortalName = com.terminalbane.core.ImmortalClass.isImmortalName(cn);
                boolean session = false;
                try {
                    session = com.terminalbane.core.NeutralizeSession.shouldHide(e);
                } catch (Throwable ignored) {
                }
                if (!immortalName && !session) {
                    continue;
                }
                // 【20261227 热修】immortalRenderHide=false（用户明确要“看得见”）⇒ 只摘真正已抹除状态的副本；
                //   中和会话/自愈类在未抹除前保留客户端可见，避免关掉开关仍被每秒摘掉而看不见。
                if (!BaneConfig.immortalRenderHide) {
                    boolean erased = false;
                    try {
                        erased = com.terminalbane.core.KillStateTable.isErased(e)
                                || com.terminalbane.core.EntityReadFilter.isStateHidden(e);
                    } catch (Throwable ignored) {
                    }
                    if (!erased) {
                        continue;
                    }
                }
                if (ClientGhostDrop.drop(level, e)) {
                    n++;
                }
            }
            if (n > 0) {
                LOG.info("[TerminalBane] 【修1038】客户端不死类副本已摘除 {} 个", n);
                ActionLedger.record("immortalClientPurge", "客户端不死类副本摘除 " + n + " 个");
            }
        } catch (Throwable t) {
            SilentWatch.count("EntityPurge#immortalCopies", t);
        }
    }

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
        // 【P0-2026-10-30 实机】加入闸"当场摘除"失败/漏掉的，会进 PENDING_DROP；
        //   只要名单非空就必须扫 —— 否则"幽灵清除"整条链可能因为名单为空而永远不跑
        //   （本局客户端 292 秒没 tick，相关日志 0 条，就是这个静默）。
        int pendingDrop = PendingClientDrops.size();
        if (ghostTracked == 0 && typeTracked == 0 && pendingDrop == 0) {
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
                // 【20261225】改血死亡动画窗口内先不摘（最多 1.2 秒）：让闪红/倒地播完；窗口后照常幽灵清理。
                if (mc.player == en || ClientDeathFx.isActive(en) || (!ghostByUuid && !ghostByType)) {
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
                boolean evicting = false;
                if (en.getUUID() != null) {
                    long nowA1 = System.currentTimeMillis();
                    Long until = EVICT_UNTIL.get(en.getUUID());
                    if (until == null) {
                        until = Long.valueOf(nowA1 + EVICT_WINDOW_MS);
                        EVICT_UNTIL.put(en.getUUID(), until);
                    } else if (nowA1 >= until.longValue()) {
                        EVICT_UNTIL.remove(en.getUUID());
                    }
                    evicting = nowA1 < until.longValue();
                    Long coolUntil = GHOST_COOL.get(en.getUUID());
                    if (coolUntil != null) {
                        if (nowA1 < coolUntil.longValue()) {
                            continue;
                        }
                        GHOST_COOL.remove(en.getUUID());
                        GHOST_TRIES.put(en.getUUID(), Integer.valueOf(0));
                    }
                }
                // 【修1009】服务端权威档：只记账、不改客户端实体表/渲染枚举（默认关＝保持现状）
                if (com.terminalbane.core.BaneConfig.clientPurgeServerAuthoritative) {
                    SERVER_AUTH_SEEN.incrementAndGet();
                    if (SERVER_AUTH_SEEN.get() <= 5L) {
                        GuardEvents.reportThrottled("clientAuth:" + en.getUUID(),
                                "§7【修1009】客户端只认服务端移除包：见到幽灵 " + en.getType().getDescription().getString()
                                        + "（id=" + en.getId() + "）但**不手写客户端表**");
                    }
                    continue;
                }
                DeepCleanup.onRemoved(en); // 【第32轮修96】顺手深度清理（共享静态名单 / 血条 / 补移除包）
                // 【修653】客户端必须走 ClientLevel.removeEntity 才会真正从客户端实体表/渲染枚举里下线；
                // 旧代码在这里调 StoragePurger.purge —— 它对客户端**硬返回 false**（只允许服务端），
                // 于是“已摘 N 次”只是在日志里摘，模型仍在（本局 21:58 泰坦重复 8 次实锤）。
                // 【修653b】删除前做身份校验：本文件自己在 :344-357 侦测“同 id 换 UUID=身份篡改”，
                //   按 id 删除必须先确认这个 id 现在指向的仍是同一个对象（防 id 复用误删别人）。
                boolean clientRemoved = false;
                try {
                    if (level.getEntity(en.getId()) == en) {
                        level.removeEntity(en.getId(), Entity.RemovalReason.DISCARDED);
                        clientRemoved = true;
                    }
                    // 【P0-2026-10-30 实机】同一 UUID 可能在渲染枚举里有多份（section/分区副本），
                    //   只按一个 id 删会“removeEntity=true 但仍在列表”。按 UUID 把重复副本逐个摘掉。
                    java.util.List<Entity> dup = new java.util.ArrayList<>();
                    for (Entity after : level.entitiesForRendering()) {
                        if (after != null && after != en
                                && en.getUUID() != null && en.getUUID().equals(after.getUUID())) {
                            dup.add(after);
                        }
                    }
                    for (Entity d : dup) {
                        level.removeEntity(d.getId(), Entity.RemovalReason.DISCARDED);
                        clientRemoved = true;
                    }
                    // 【P0-1-2026-10-30 实机】removeEntity 只摘 byId/onClientRemoval，不碰 entityStorage；
                    //   副本不是"正常 add"进来的 ⇒ levelCallback.onRemove 不跑 ⇒ 仍留在 entitiesForRendering。
                    //   这里做客户端侧兜底：直接把它从 storage 的 byId/byUuid 里按**对象身份**摘掉。
                    clientStorageRemove(level, en);
                } catch (Throwable t) {
                    SilentWatch.count("EntityPurge#clientRemove", t);
                }
                // 【接手轮·为何这里**不用** KillService】本方法 = purgeClientGhosts()，跑在**客户端**；
                //   而 KillService 的第一道判据就是"客户端侧直接返回"（硬约束：只在服务端抹除）。
                // 【修653b】★顺序★：先确认“渲染枚举里已经没有了”，再写 removed 字段。
                //   反过来写会让下一轮扫描在 `if (en.isRemoved()) continue;` 处早跳 ⇒ 永远不再重试、
                //   也永远没有日志（本轮复核 B2 指出的“比刷屏更糟的静默”）。
                boolean stillListed = false;
                try {
                    for (Entity after : level.entitiesForRendering()) {
                        if (after == en) {
                            stillListed = true;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                    stillListed = true; // 校验不了就不谎报成功
                }
                if (stillListed) {
                    // 【修653b】失败要计数 + 进冷却 + 限流留痕，否则“清不掉”这一路会彻底静默。
                    int failed = GHOST_TRIES.merge(en.getUUID(), 1, Integer::sum);
                    if (failed >= GHOST_MAX_TRIES) {
                        // 【修1007】驱离窗口内 = 短退避（200ms 后再打），窗口外才 30 秒冷却
                        long coolMs1007 = evicting ? EVICT_STEP_MS : GHOST_COOL_MS;
                        GHOST_COOL.put(en.getUUID(), Long.valueOf(System.currentTimeMillis() + coolMs1007));
                        GuardEvents.reportThrottled("ghostfail:" + en.getUUID(),
                                "客户端幽灵清除未生效：同一 UUID 已尝试 " + failed + " 次仍在渲染枚举里"
                                        + "（removeEntity 成功=" + clientRemoved + "）⇒ 冷却 "
                                        + (GHOST_COOL_MS / 1000) + " 秒后再试");
                    } else if (failed <= 2 || failed % 5 == 0) {
                        LOG.info("[TerminalBane] 客户端幽灵清除未生效：{} 仍在 entitiesForRendering"
                                        + "（第 {} 次，removeEntity={}）",
                                en.getType().getDescription().getString(), failed, clientRemoved);
                    }
                    continue;
                }
                // 确认已离开渲染枚举 ⇒ 再补字段（对手把 setRemoved 架空时仍能进移除态），并计数。
                try {
                    Suppressor.forceRemovedReason(en);
                } catch (Throwable ignored) {
                    SilentWatch.count("EntityPurge#purgeClientGhosts", ignored);
                }
                en.setRemoved(Entity.RemovalReason.DISCARDED);
                ghostPurged++;
                // 【第32轮修210】同 UUID 反复出现 = 没清干净 → 计数并落日志（专查“模型还在”）
                int tries8 = GHOST_TRIES.merge(en.getUUID(), 1, Integer::sum);
                // 【A1】到阈值 ⇒ 进冷却并只报一次（"清不掉"是服务端被拦住的事实，不是我方的失败循环）
                if (tries8 == GHOST_MAX_TRIES) {
                    try {
                        // 【修1007】驱离窗口内 = 短退避（200ms 后再打），窗口外才 30 秒冷却
                        long coolMs1007 = evicting ? EVICT_STEP_MS : GHOST_COOL_MS;
                        GHOST_COOL.put(en.getUUID(), Long.valueOf(System.currentTimeMillis() + coolMs1007));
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
                        LOG.info("[TerminalBane] 客户端幽灵清除：已摘 {} 次（{}，同 UUID 第 {} 次）",
                                ghostPurged, en.getType().getDescription().getString(), tries8);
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
        if (now - lastBarJanitor < 1000L) {   // 【修1039】每秒一次（用户"打完还有血条"要 5 秒内消失）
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
            // 【修1039】通用名单 = 幽灵名单（处决/收容成功会 registerGhost）+ BossBarPurge 血条名单
            java.util.List<String> names = new java.util.ArrayList<String>(Suppressor.ghostNames());
            try {
                names.addAll(com.terminalbane.core.BossBarPurge.deadNames());
            } catch (Throwable ignored) {
                /* 允许：名单读失败按幽灵名单继续 */
            }
            // 【修1297】names 为空也继续扫：孤儿尾号血条（形如 "<前缀>:<id>" 且客户端已无该实体）也要清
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
                boolean hit = false;
                for (String n : names) {
                    if (n != null && n.length() >= 4 && title.contains(n)) {
                        hit = true;
                        break;
                    }
                }
                // 【修1297】孤儿尾号血条：标题以 ":<id>" / "#<id>" / " <id>" 结尾，且客户端已查无此实体
                if (!hit) {
                    hit = orphanIdBar(mc, title);
                }
                if (hit) {
                    it.remove();
                    removed++;
                    // 【车45CZ · 修574】记账：清一条记一条（与「服务端闸门拒加」共用同一台账 ⇒ 判读重加轮数）
                    BossBarGate.noteCleared(title);
                }
            }
            if (removed > 0) {
                // 【修1039】统一日志：`[血条] 已清理：X`（可 grep 验收；另记账进 BossBarGate/BossBarPurge）
                com.terminalbane.core.BossBarPurge.noteClientCleared(removed);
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

    /** 【修1297】标题尾号 id 对应的实体在客户端已不存在 ⇒ 判定为残留血条（形如 "前缀:61"）。 */
    private static boolean orphanIdBar(Minecraft mc, String title) {
        try {
            if (title == null || mc == null || mc.level == null) {
                return false;
            }
            int end = title.length();
            int i = end;
            while (i > 0 && Character.isDigit(title.charAt(i - 1))) {
                i--;
            }
            if (i == end || i == 0) {
                return false;
            }
            char sep = title.charAt(i - 1);
            if (sep != ':' && sep != '#' && sep != ' ' && sep != '[' && sep != '-') {
                return false;
            }
            int id = Integer.parseInt(title.substring(i, end));
            if (id <= 0) {
                return false;
            }
            return mc.level.getEntity(id) == null;
        } catch (Throwable ignored) {
            return false;
        }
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
