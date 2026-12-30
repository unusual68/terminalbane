package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.client.cosmic.BaneCosmicShaders;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 客户端事件（第20轮）：
 * <ul>
 *   <li>每 tick 轮询 {@link ClientInit#OPEN_KEY}（默认 K）→ 打开「元设定权柄 · 根源中枢」；</li>
 *   <li>注册客户端命令 {@code /terminalbane} → 直接打开控制台（手机上最好用）。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, value = Dist.CLIENT)
public final class ClientEvents {
    /** 【审查P2-1】渲染帧观测到的配置纪元（volatile 读的落点，防 JIT 消除）。 */
    private static volatile long OBSERVED_CONFIG_EPOCH = 0L;
    private static volatile Object registeredBus;
    /** 【修1112】死亡界面防线自检只打一次。 */
    private static final java.util.concurrent.atomic.AtomicBoolean DEATH_FIX_ONCE =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** 【全返回 · 打开即生效】启动时把 mod 开关同步到 agent（持久化的开/关状态，无需玩家先按 G）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean ALLRETURN_SYNC_ONCE =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 【20261224】启动同步（全返回 / 全局软空壳）：原逻辑在首个客户端 tick 才执行，
     * 现由 {@link ClientInit#onClientSetup} 在标题界面之前提前调用；客户端 tick 里仍调用本方法兜底。
     * {@link #ALLRETURN_SYNC_ONCE} 保证只执行一次，重复调用直接返回 false（不重复触发 agent 重转换）。
     *
     * @param why 触发来源（只进日志："客户端初始化" / "tick兜底"）
     * @return true = 本次调用真正执行了同步；false = 之前已同步过
     */
    public static boolean syncAllReturnOnStartup(String why) {
        if (!ALLRETURN_SYNC_ONCE.compareAndSet(false, true)) {
            return false;
        }
        try {
            // 【20261225 · 性能安全】仍先关闭持久化的高开销全局回响开关（globalMixinStrip/eventGate/callStrip）。
            //   否则每次进世界都会自动扫 14k 类并整批重转 ~108 个原版宿主（实测 1FPS、服务端落后 40s）。
            boolean heavyEcho = false;
            try {
                heavyEcho = com.terminalbane.core.EchoSwitches.startupSafeReset(why);
            } catch (Throwable ignored) {
            }
            boolean oldAll = com.terminalbane.core.BaneConfig.allReturnEnabled;
            boolean oldSoft = com.terminalbane.core.BaneConfig.echoSoftShell;
            boolean oldAgent = com.terminalbane.client.AgentBridge.allReturnAuto()
                    || com.terminalbane.client.AgentBridge.allReturnStructural();
            // 【20261227 · 热修】启动不再强制开启全局全返回：按配置文件的值同步（默认关）。
            //   事故：上一轮通用化移除了内置盟友/框架保护后，启动强制 allReturn=true 会把第三方
            //   Mixin 插件、MixinExtras 与渲染基建一起自动全返回/包 <clinit>，导致主界面文字异常、
            //   进入世界时渲染优化模组的 WorldSlice 加载失败（NoClassDefFoundError）。
            //   现在仍由 ClientInit.onClientSetup 在标题界面前调用，但只把配置状态同步给 agent；
            //   玩家可在主界面后按 G / 控制器右键 / K 界面显式开启，启动不会再替玩家打开。
            //   agent 侧 ALLRETURN_ARMED 闸仍保证磁盘上旧 allReturnAuto=true 不会提前生效。
            boolean want = com.terminalbane.core.BaneConfig.allReturnEnabled;
            boolean synced = false;
            try {
                synced = com.terminalbane.core.AllReturnActions.setEnabled(want,
                        "启动按配置(" + (why == null ? "启动" : why) + ")");
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("ClientEvents.allReturnStartupSync", t);
            }
            com.terminalbane.TerminalBaneMod.LOGGER.info(
                    "[全返回·打开即生效] 启动按配置同步（{}）：allReturnEnabled={}｜旧值 allReturnEnabled={}｜echoSoftShell={}｜agent.allReturnAuto/Structural={}｜高开销回响开关复位={}｜本局{}｜agent同步={}",
                    why == null ? "启动" : why,
                    Boolean.valueOf(want), Boolean.valueOf(oldAll), Boolean.valueOf(oldSoft), Boolean.valueOf(oldAgent),
                    Boolean.valueOf(heavyEcho), want ? "开(用户配置)" : "关(默认/配置)",
                    synced ? "已调度" : "待重试(pending)");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientEvents.allReturnSync", t);
        }
        return true;
    }

    /** P1：总线被替换/监听器被摘后由 BusGuard 反射调用，重新挂回客户端监听器。 */
    public static void ensureBusRegistration() {
        ensureBusRegistration(false);
    }

    /** 【20261223】探针失败时强制重挂（即使 bus 引用没变、或 listeners 表读不到）。 */
    public static void forceBusRegistration() {
        ensureBusRegistration(true);
    }

    private static void ensureBusRegistration(boolean force) {
        try {
            Object bus = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            if (!(bus instanceof net.minecraftforge.eventbus.api.IEventBus ibus)) {
                return;
            }
            // 【20261223】★修：旧实现只比 bus 引用。对手摘的是“本总线上的监听器”而不是换引用时，
            //   registeredBus == bus ⇒ 这里直接 return，ClientEvents 永不重挂（02:36:54 局：客户端 tick
            //   停摆 180s、Render thread 实际在 limitDisplayFPS 正常待机，属于事件监听器被摘，不是渲染死锁）。
            if (!force && bus == registeredBus
                    && com.terminalbane.core.BusGuard.isListenerPresent(ClientEvents.class)) {
                return;
            }
            try {
                ibus.unregister(ClientEvents.class);
            } catch (Throwable ignored) {
            }
            ibus.register(ClientEvents.class);
            registeredBus = bus;
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("ClientEvents.rebind", ignored);
        }
    }

    /** 注解订阅已由 Forge 完成时记录当前总线，避免首次重复注册。 */
    public static void markBusRegistration() {
        try { registeredBus = net.minecraftforge.common.MinecraftForge.EVENT_BUS; }
        catch (Throwable ignored) { /* 允许：总线尚未初始化时由下一轮探针重试 */ }
    }
    /** 【修626-BR】即将打开**创造背包**时先扫一遍物品注册表 —— 这次崩溃就发生在这一步之后。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void terminalbane$onScreenOpening(net.minecraftforge.client.event.ScreenEvent.Opening event) {
        try {
            if (event.getNewScreen() instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen) {
                com.terminalbane.core.RegistryNameAudit.audit("打开创造背包前");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修626-BR】客户端退出世界时也跑一次（这次崩溃就发生在客户端退世界那一步）。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void terminalbane$onLoggingOut(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut event) {
        try {
            com.terminalbane.core.RegistryNameAudit.audit("客户端退出世界");
        } catch (Throwable ignored) {
        }
        // 【20261222 · 建议 7.5】退出世界清服务端快照镜像，避免下一存档/下一服沿用旧 ERASED/类型
        try {
            com.terminalbane.core.KillStateTable.clearRemote();
            com.terminalbane.core.ExtinctionStore.clearRemote();
        } catch (Throwable ignored) {
        }
    }

    /** 【CR73】旧配置迁移的一次性提示：进世界后把 `[配置迁移]` 结论发到聊天栏（不靠用户翻日志）。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void terminalbane$onLoggingIn(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn event) {
        try {
            String note = com.terminalbane.core.BaneConfig.consumeMigrationNote();
            if (note == null || note.isEmpty()) {
                return;
            }
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                mc.player.displayClientMessage(
                        net.minecraft.network.chat.Component.literal("[TerminalBane] " + note), false);
            }
        } catch (Throwable ignored) {
            /* 允许：聊天栏提示失败不影响进世界 */
        }
    }


    private ClientEvents() {
    }

    /** 【第32轮修114】蓄力时序删去：按住右键（≥0.3 秒）期间视场角轻微拉近（蓄力感）。 */
    /** 【P0-2026-10-30】客户端 tick 计数（待摘兜底节流用）。 */
    private static int clientTickCount;

    @SubscribeEvent
    public static void onComputeFov(net.minecraftforge.client.event.ComputeFovModifierEvent event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            net.minecraft.client.player.LocalPlayer p = Minecraft.getInstance().player;
            if (p == null || !com.terminalbane.core.BaneConfig.swordStall) {
                return;
            }
            if (p.isUsingItem() && p.getUseItem().getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                int dur = p.getUseItem().getUseDuration();
                int used = dur - p.getUseItemRemainingTicks();
                if (used >= 6) {
                    event.setNewFovModifier(event.getNewFovModifier() * 0.86F);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修198】“假死”死亡界面拦截：带剑（金身）/已存活时禁止弹出原版死亡界面。 */
    @SubscribeEvent
    public static void onScreenOpening(net.minecraftforge.client.event.ScreenEvent.Opening event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!com.terminalbane.core.BaneConfig.clientObjectGuard) {
                return;
            }
            if (!(event.getNewScreen() instanceof net.minecraft.client.gui.screens.DeathScreen)) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) {
                return;
            }
            // 【修1113】判据从"当前手持 + 客户端血"改为"护体优先"：
            //   本局实锤——主手被换成对手剑的 14 秒里 holding=false，血又被写成 0 ⇒ 这条最早的
            //   ScreenEvent.Opening 闸整段放行（它是 setScreen 之前的第一道，漏了后面才补）。
            //   wardedNow 含魂绑/剑契/最近持剑 10s 宽限；真死时 phase=REAL_DEAD ⇒ wardedNow=false，不误拦。
            boolean wardedNow198 = com.terminalbane.core.HolderWard.wardedNow(mc.player);
            boolean pendingNow = com.terminalbane.core.PlayerLifecycleCoordinator
                    .protectedRecoveryPending(mc.player.getUUID());
            boolean aliveNow = mc.player.getHealth() > 0.0F && !mc.player.isDeadOrDying()
                    && mc.player.deathTime <= 0;
            // 【修1120】持剑即吞：此刻确实有剑 ⇒ 连服务端真死（CombatKill）的界面也关。
            //   与 wardedNow 的区别：这里不看剑契/魂绑/10 秒宽限，只认"此刻手里/背包里有剑"。
            boolean holdNow = com.terminalbane.core.BaneConfig.swallowRealDeath
                    && com.terminalbane.core.BaneGuard.holding(mc.player)
                    && !com.terminalbane.core.ServerDeathMark.forced();
            if (com.terminalbane.core.PlayerWardPolicy.closeDeathScreen(
                    wardedNow198, true, pendingNow, aliveNow, holdNow)) {
                event.setCanceled(true);
                com.terminalbane.core.GuardEvents.reportThrottled("fakedeathui198",
                        "【假死防护】已拦截“假死”死亡界面（护体=" + wardedNow198
                                + "/待恢复=" + pendingNow + "/本地活着=" + aliveNow
                                + "/持剑=" + holdNow + "）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修282】K 键独立处理器：不与任何防御段共享 try（防御段异常/卡顿不再饿死按键）+ 全程留痕。 */
    private static void handleOpenKey() {
        try {
            if (ClientInit.OPEN_KEY.consumeClick()) {
                HostileScreenGuard.noteUserInput();
                com.terminalbane.core.GuardEvents.reportThrottled("kkey282",
                        "[修282 K键] 已按下 → 打开控制台…");
                Minecraft.getInstance().setScreen(new BaneConfigScreen());
                com.terminalbane.TerminalBaneMod.LOGGER.info("[修282 K键] setScreen 已调用（界面已交给渲染）");
            }
        } catch (Throwable t) {
            com.terminalbane.TerminalBaneMod.LOGGER.error("[修282 K键] 打开失败（异常露头）：{}", String.valueOf(t));
        }
    }

    /** 【P1 · 2026-10-19】全返回独立键位（G 开关 / H 档位）：放在 clientHooks 早退之前，总闸关也照用。 */
    private static void handleSwordKeys() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            while (ClientInit.ALLRETURN_KEY.consumeClick()) {
                com.terminalbane.item.BaneSwordItem.toggleAllReturn(mc.player);
            }
            while (ClientInit.ALLRETURN_LEVEL_KEY.consumeClick()) {
                com.terminalbane.item.BaneSwordItem.cycleAllReturnLevel(mc.player);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientEvents.swordKeys", t);
        }
    }

    private static volatile long LAST_CLIENT_TICK_MS;
    private static final java.util.concurrent.atomic.AtomicLong SLOW_CLIENT_TICKS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【20261227 热修】真实键鼠输入打点：给 HostileScreenGuard 识别"按键触发、tick 轮询打开"的第三方面板。 */
    @SubscribeEvent
    public static void onRawKeyInput(InputEvent.Key event) {
        try {
            HostileScreenGuard.noteUserInput();
        } catch (Throwable ignored) {
        }
    }

    /** 【20261227 热修】鼠标输入打点（同上；只记时间，不读内容）。 */
    @SubscribeEvent
    public static void onRawMouseInput(InputEvent.MouseButton event) {
        try {
            HostileScreenGuard.noteUserInput();
        } catch (Throwable ignored) {
        }
    }

    /** 【2026-12-17】客户端 tick 计时包装：慢拍打一行，用来区分“低帧来自客户端每 tick 任务”还是渲染/服务端。 */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        long t0 = System.nanoTime();
        try {
            onClientTickBody(event);
        } finally {
            try {
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                long prev = LAST_CLIENT_TICK_MS;
                LAST_CLIENT_TICK_MS = ms;
                if (event != null && event.phase == TickEvent.Phase.END && (ms >= 80L || prev >= 80L)) {
                    long n = SLOW_CLIENT_TICKS.incrementAndGet();
                    if (n == 1L || n % 20L == 0L) {
                        com.terminalbane.TerminalBaneMod.LOGGER.warn(
                                "[客户端tick耗时] {}ms（上一拍 {}ms；慢拍累计 {}）",
                                Long.valueOf(ms), Long.valueOf(prev), Long.valueOf(n));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void onClientTickBody(TickEvent.ClientTickEvent event) {
        // 【20261225】客户端死亡动画（闪红/倒地）每 tick 推进；只处理服务端标记的改血死亡态目标。
        if (event != null && event.phase == TickEvent.Phase.END) {
            try {
                com.terminalbane.client.ClientDeathFx.tick(net.minecraft.client.Minecraft.getInstance());
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("ClientEvents.deathFx", t);
            }
        }
        // 【2026-12-16】玩家还在死亡界面 ⇒ 续期服务端真死/强杀标记（>180 秒不失效，界面保护不丢）
        try {
            net.minecraft.client.Minecraft mcMark = net.minecraft.client.Minecraft.getInstance();
            if (mcMark != null && mcMark.player != null
                    && mcMark.screen instanceof net.minecraft.client.gui.screens.DeathScreen
                    && com.terminalbane.core.ServerDeathMark.active()) {
                com.terminalbane.core.ServerDeathMark.refresh();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientEvents.deathMarkRefresh", t);
        }
        // 【20261224】启动同步已提前到 ClientInit.onClientSetup（FMLClientSetupEvent，标题界面之前）；
        //   这里保留首个客户端 tick 兜底：若 onClientSetup 的调度因故没跑到，仍由这里补上（CAS 保证只跑一次）。
        syncAllReturnOnStartup("tick兜底");
        // 【20261225】标题界面也会跑客户端 tick：若客户端初始化时 agent 未就绪/写入失败（pending），
        //   这里每 tick（内部 2→4→…→30s 退避）早补发，保证在进入世界前就激活全返回。
        try {
            com.terminalbane.core.AllReturnActions.reconcilePending();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientEvents.allReturnPending", t);
        }
        // 【修1112】一次性自检：把死亡界面四层防线依赖的开关实际值打出来（配置错位时一眼可见）。
        if (DEATH_FIX_ONCE.compareAndSet(false, true)) {
            try {
                com.terminalbane.TerminalBaneMod.LOGGER.info(
                        "[修1112 死亡界面防线] hudRescue={}／healthAlwaysFull={}（封条={}）／clientHooks={}／defenseEnabled={}／damageMode={}",
                        com.terminalbane.core.BaneConfig.hudRescue,
                        com.terminalbane.core.BaneConfig.healthAlwaysFull,
                        com.terminalbane.core.DefenseSeal.healthAlwaysFull(),
                        com.terminalbane.core.DefenseSeal.clientHooks(),
                        com.terminalbane.core.DefenseSeal.defenseEnabled(),
                        com.terminalbane.core.DefenseSeal.damageMode());
                // 【修1114】两端一致性：本机是否存在服务端会话（联机到别人服时为 OFFLINE）。
                com.terminalbane.TerminalBaneMod.LOGGER.info(
                        "[修1114 两端一致性] 本机会话相位={}／{}（联机到别人的服时相位=OFFLINE 属正常，真死以网络包为准）",
                        com.terminalbane.core.PlayerLifecycleCoordinator.phase(
                                net.minecraft.client.Minecraft.getInstance().player == null
                                        ? null
                                        : net.minecraft.client.Minecraft.getInstance().player.getUUID()),
                        com.terminalbane.core.ServerDeathMark.line());
            } catch (Throwable ignored) {
                /* 允许：自检失败不影响 tick */
            }
        }
        // 【修1110】客户端 tick **开始**：抢先把被掉包的玩家类换回来 + 记录卡死取证基线。
        //   必须是 START：移动是在 tick 中段（Level.tickEntities → LocalPlayer.tick → travel）跑的，
        //   等 END 再换回，本 tick 的移动已经跑在对手子类上了（12-05 16:43 局"进世界就动不了"的根因）。
        try {
            if (event.phase == TickEvent.Phase.START) {
                com.terminalbane.client.ClientObjectGuard.preTick();
                com.terminalbane.client.StuckForensics.tickStart();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientEvents.preTick1110", t);
        }
        // 【接手轮 · 2026-10-16】★按键入口先于总闸★：K/J 必须在 clientHooks=false 时也能开界面
        //   （事故：总闸把按键处理也关了 ⇒ 只有一个"没注册的键"和一个"没注册的命令"）。
        //   阶段判据与原实现一致（只在 END 阶段处理），只是**提到早退之前**。
        try {
            if (event.phase == TickEvent.Phase.END) {
                handleOpenKey(); // 【修282】K/J 键最先处理（防御段再重也不饿死按键）
                handleSwordKeys(); // 【P1】G/H 全返回键位（同样先于总闸）
                // 【修1121】界面封禁的状态记忆 + 已封禁界面的 tick 级关闭（渲染层另有静音，双保险）。
                try {
                    net.minecraft.client.Minecraft mc1221 = net.minecraft.client.Minecraft.getInstance();
                    com.terminalbane.client.HostileScreenGuard.noteState(mc1221);
                    if (mc1221.screen != null
                            && com.terminalbane.client.HostileScreenGuard.banned(
                                    mc1221.screen.getClass().getName())) {
                        mc1221.setScreen(null);
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("ClientEvents.screenBan1121", t);
                }
                // 【修1119】死亡界面接管哨兵：从 10 秒 ticker 挪到这里（每 tick 驱动，内部 200ms 节流）。
                //   原来挂在 PlayerRendererRestore 的 10 秒 ticker 上 ⇒ 接管屏能在屏幕上停 10 秒才写回。
                DeathScreenWatch.tick();
                // 【修 · 2026-10-20】世界诊断（60s 一行；不受 clientHooks 总闸影响）
                WorldDiagClient.tick();
            }
        } catch (Throwable t) {
            // 允许：按键处理失败只影响这一次开界面，不能连累客户端 tick
            com.terminalbane.core.SilentWatch.note("ClientEvents.openKey", t);
        }
        // P1：存活心跳必须独立于 clientHooks；先打点，再允许对抗面早退。
        try {
            com.terminalbane.core.ClientSentry.beat();
        } catch (Throwable ignored) {
            /* 允许：心跳失败不能连累客户端 tick */
        }
        // 【修1110】卡死取证（位置 5 秒不动 ⇒ 强制落一行现场）+ 客户端饥饿夹取 + 漏 tick 补跑。
        //   同样放在总闸之前：这两件事既是修复也是取证，clientHooks=false 时更需要它们。
        try {
            if (event.phase == TickEvent.Phase.END) {
                com.terminalbane.client.StuckForensics.tickEnd();
                com.terminalbane.client.PlayerTickKeepaliveClient.tick();
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientEvents.tickEnd1110", t);
        }
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】以下是对抗/观测面
        // 【修429】agent 侧心跳停摆的对照与取证（内部 10s 节流；mod 侧观察位活得更久）
        try {
            com.terminalbane.core.AgentSilenceWatch.tick();
        } catch (Throwable ignored) {
        }
        // 【2026-10-21 · 评审 P0-1】安全/研究档：客户端对抗面（对象写回/选项夹取/幽灵清除/渲染保护）全部让路。
        //   按键、世界诊断（上方）仍保留，方便在安全模式下取证；但不再改客户端状态。
        if (com.terminalbane.core.ModeGate.skip("ClientEvents")) {
            return;
        }
        try {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            // 【接手轮】K/J 的 handleOpenKey() 已**提到本方法最前**（保证 clientHooks=false 时也能开界面），
            //   这里不再重复调用（consumeClick 会消费点击，重复调用虽无害但属冗余）。
            // 【P0-2026-10-30 实机】待摘兜底：每 20 tick 一次，不依赖任何"名单非空"与"清扫节流"双闸。
            try {
                if ((clientTickCount++ % 20) == 0) {
                    EntityPurgeClient.drainPendingDrop();
                }
            } catch (Throwable ignored) {
            }
            // 【修354-W21】状态对账：客户端血量/饥饿/旁观 与 服务端事实不一致 ⇒ 告警
            try {
                com.terminalbane.core.StateProbe.tickClient();
            } catch (Throwable ignored) {
            }
            // 【修361-W27】渲染管线对象守护（gameRenderer/levelRenderer/entityRenderDispatcher/window 被掉包）
            try {
                RenderObjectGuard.tick();
            } catch (Throwable ignored) {
            }
            // 【修362-W28】输入 / 画面守卫（keyAttack 被换 ⇒ 剑不能用；fov/renderDistance/sensitivity/gamma 越界）
            // 【修362-W28】输入 / 画面守卫（keyAttack 被换 ⇒ 剑不能用；fov/renderDistance/sensitivity/gamma 越界）
            try {
                InputFaceGuard.tick();
            } catch (Throwable ignored) {
            }
            // 【修686】坐标护栏：对手把客户端写到 (-999,-999,-999)→NaN 之后，渲染线程会钉死在
            //   LevelRenderer.setupRender（13:27/16:09/17:06 三局同一签名）。坏值进渲染前按回去。
            try {
                PositionSanityClient.tick();
            } catch (Throwable ignored) {
            }
            // 【接手轮 · 复核 P2】`mineDiag()` 原来**零调用者**（死代码），而它恰是"瞄准方块却挖不动"
            //   的现场取证（keyAttack 按住 + 命中方块 + 却没在破坏 ⇒ 每 1s 记一条）。接进 tick。
            try {
                mineDiag();
            } catch (Throwable ignored) {
                /* 允许：诊断本身失败不影响 tick */
            }
            // 【接手轮 · 复核 P2】★逐个 try★：原来 DeathRescue 与后面四项共用一层 try，
            //   DeathRescue 一抛异常就把 CameraGuard / WardenKeeper / PuppetRenderGuard / LagLedger
            //   **整段跳过**（与本文件注释里"修282 K 键被饿死"是同一类问题）。
            try {
                DeathRescue.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            // 【修672】死亡界面**残留**清除：对手（DeathMinecraft）直接写 Minecraft.screen 字段，
            //   绕过 ScreenEvent.Opening；它的类被我们换回原版之后那个界面对象还挂着 ⇒ 原版照样渲染它。
            //   这里每 tick 看一次：第三方死亡界面 + 本地活着 ⇒ 清掉。
            try {
                DeathScreenPurge.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            // 【修673】★根因层★：对手的 第三方死亡名单 用**静态 UUID 集合**记"谁死了"，只看名单不看血量；
            //   DeathRenderer 每帧按它把死亡界面渲进自己的 RenderTarget 再换屏 ⇒ 绕过 Minecraft.screen，
            //   清 screen 对它无效（21:43 局截图：界面盖在暂停菜单/我们的设置页上面）。
            //   这里每 tick 把本地玩家 UUID 从那几个集合里摘掉 ⇒ isDeath 恒 false ⇒ 它自然不画。
            // 【修676】客户端实体表回插：对手用 DISCARDED 把本地玩家从**客户端**区块实体表摘掉，
            //   我们只拦住了服务端的 setRemoved ⇒ say @e / forge entity list 搜不到自己
            //   （2026-11-09 01:04 局：LocalPlayer 在 x=-999,y=-999,z=-999 且 wasn't found in section）。
            //   这里每 tick 检查并在缺表时把**同一实例**放回去（不 new、不换 UUID）。
            try {
                LocalPlayerReinsert.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            // 【修699】假玩家客户端同实例锚：服务端在、客户端模型却没了（11-12 11:35 局）。
            try {
                FakeHolderClientAnchor.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            // 【修680】只有服务端原实例的真血仍>0、会话确在受保护恢复窗口时，
            //   才依据服务端线程发布的快照纠正 LocalPlayer 的零血与残留原版死亡界面。
            //   服务端实际死亡/失联时一律不伪造存活（11:46 局的恢复失败仍需另查）。
            try {
                ClientHealthRestore.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            // 【修692】用户要求：客户端血量恒 20（含死亡界面关闭；只对本地玩家）
            try {
                ClientHealthPin.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            // 【修693c · A7】客户端 null 实体哨兵：SoA 的 renderLevel 全取消是黑屏 DoS，至少不能静默
            try {
                ClientNullSentinel.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            // 【修682】实体数量探针：FPS 掉到 0 时，日志里必须有一个可量化的数字，
            //   否则只能靠 Frustum 热点反推（13:27 局就是这样，无法判断是刷实体还是别的原因）。
            //   5 秒一次、O(1) 读 byId.size()，只读不清理。
            try {
                EntityCountProbe.tick();
            } catch (Throwable ignored) {
                /* 允许：单项失败不连累后续守卫 */
            }
            try {
                try {
                    CameraGuard.tick();
                } catch (Throwable ignored) {
                }
                // 【车45EU · 修611】傀儡客户端副本上报：把"客户端看得见哪些傀儡"摆给服务端侧，
                // 服务端据此对"在册但客户端没有"的傀儡补发加入包（治"服务端活着却看不见"）。
                try {
                    com.terminalbane.core.WardenKeeper.clientTick();
                } catch (Throwable ignored) {
                }
                // 【车45EV · 修612】傀儡渲染守卫（客户端半边）：渲染器被换/被抹 ⇒ 按基线写回；
                // 隐形旗标、濒死(dead/deathTime) 归位 ⇒ 防"副本还在但看不见 / 被 tickDeath 自摘"。
                try {
                    PuppetRenderGuard.tick();
                } catch (Throwable ignored) {
                }
                // 【车45EZ · 修616】客户端帧率归因：帧率<20 连续 3 采 ⇒ 写「帧率现场」（实体数/手持/GUI/我方渲染闸）
                try {
                    com.terminalbane.core.FrameHotspot.ensureStarted();   // 【修1291】幂等；不再依赖台账 flush 那条链
                    com.terminalbane.core.LagLedger.clientSample();
                } catch (Throwable ignored) {
                }
            } catch (Throwable ignored) {
            }
            // 第31轮修7：客户端核心对象守护（玩家/世界/字体被掉包 → 写回）
            try {
                ClientObjectGuard.tick();
            } catch (Throwable ignored) {
                /* 允许：客户端对象守护失败不影响 tick 主链 */
            }
            // 【第32轮修202】凋零音效静音：第三方 Boss 借用原版“凋零”声音 → 周期性掐掉（默认开，可配置关）
            try {
                if (com.terminalbane.core.BaneConfig.muteWitherSounds && (++witherMuteTick % 20 == 0)) {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc != null && mc.getSoundManager() != null) {
                        for (String sid : WITHER_SOUND_IDS) {
                            try {
                                mc.getSoundManager().stop(new net.minecraft.resources.ResourceLocation("minecraft", sid), null);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // 第31轮修25：客户端玩家包围盒自愈（零尺寸 → 重建，否则 collide() 会把位移整段吃掉）
            try {
                PosTrace.healBoundingBox();
            } catch (Throwable ignored) {
            }
            // 【修282】K 键处理移此段末尾之前已独立（见下方 handleOpenKey）
        } catch (Throwable t) {
            // 【修294 · 分级留痕】客户端 tick 主链是关键路径：异常不再静默
            //（修282 的「K 键被饿死」就是这条链上抛异常被吞掉导致整段失效、无痕可查）
            com.terminalbane.core.PathTrace.fail("ClientEvents.onClientTick", t);
        }
    }

    /**
     * 第30轮：每帧把「已经过去多少秒」写进剑的辉光/星空着色器（time uniform）。
     * 失败只是让特效静态化，绝不影响渲染。
     */
    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        // 【审查P2-1】每渲染帧读一次配置纪元：volatile 读建立 happens-before，
        //   使主线程 toggle0() 写入的配置字段对本帧后续所有读可见（ARM 弱内存序必需）。
        //   读到值赋给静态字段，避免 JIT 把无副作用的读消除。
        if (event.phase == TickEvent.Phase.START) {
            OBSERVED_CONFIG_EPOCH = com.terminalbane.core.BaneConfig.CONFIG_EPOCH;
            // 【20261225】改血死亡动画：每渲染帧起点（在 GameRenderer.render/关卡渲染之前）按真实时间推进名单内目标，
            //   不依赖实体 tick / 服务端移除；纯渲染回调读取同一客户端实体字段时也能看到闪红+倒地。
            try {
                com.terminalbane.client.ClientDeathFx.frameTick();
            } catch (Throwable ignored) {
                /* 允许：死亡动画帧驱动异常不连累渲染 */
            }
            // 【修653】自家视觉 uniform 不属于客户端干预；关 clientHooks 不得冻结星空开关。
            // 【修702】渲染帧前坐标钉住：END tick 的修复可能被对手随后写的 NaN 覆盖。
            try {
                FakeHolderClientAnchor.pinForRender();
            } catch (Throwable ignored) {
                /* 允许：渲染帧保护失败不连累星空 */
            }
            // 【修725】先清旧客户端副本/补活副本三表，再让 probe/兜底看到干净的实体列表。
            try {
                BeastClientAnchor.tick();
            } catch (Throwable ignored) {
                /* 允许：客户端锚失败不连累渲染 */
            }
            // 【修703】渲染提交层三件（顺序要紧：probe 先读上一帧的渲染事件账，再清帧账）
            try {
                FakeHolderRenderProbe.tick();
            } catch (Throwable ignored) {
                /* 允许：取证失败不影响渲染帧 */
            }
            try {
                FakeHolderRenderGuard.tick();
            } catch (Throwable ignored) {
                /* 允许：宿主写回失败不影响渲染帧 */
            }
            try {
                FakeHolderFallbackRender.beginFrame();
            } catch (Throwable ignored) {
                /* 允许：帧账清理失败最多多画一帧兜底，不影响正常渲染 */
            }
            try {
                BaneCosmicShaders.tickFrame();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【第32轮修184】挖掘诊断（临时）：按住左键+准心对着方块，但“破坏未开始” → 记一条日志。 */
    private static long MINE_DIAG_LAST;
    /** 【第32轮修202】凋零音效静音：节拍 + 目标声音。 */
    private static int witherMuteTick;
    private static final String[] WITHER_SOUND_IDS =
            {"entity.wither.ambient", "entity.wither.hurt", "entity.wither.death", "entity.wither.spawn"};
    private static void mineDiag() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.gameMode == null || mc.hitResult == null) {
                return;
            }
            // 【2026-10-21】创造模式是瞬破，`isDestroying()` 本来就不会为 true；
            //   旧判据把“已经瞬破”误报成“破坏未开始”，日志刷屏。只诊断生存模式。
            if (mc.gameMode.getPlayerMode() != net.minecraft.world.level.GameType.SURVIVAL) {
                return;
            }
            if (mc.options.keyAttack.isDown()
                    && mc.hitResult.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK
                    && !mc.gameMode.isDestroying()) {
                long now = TrustedClock.monoMillis();
                if (now - MINE_DIAG_LAST > 5000L) {
                    MINE_DIAG_LAST = now;
                    net.minecraft.world.item.ItemStack held = mc.player.getMainHandItem();
                    com.terminalbane.TerminalBaneMod.LOGGER.info("[挖掘诊断] 左键按住+准心对方块，但破坏未开始（held={} mode={}）",
                            held.isEmpty() ? "empty" : String.valueOf(held.getItem()),
                            String.valueOf(mc.gameMode.getPlayerMode()));
                }
            }
        } catch (Throwable ignored) {
        }
    }
    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        // 【接手轮 · 2026-10-16】★不再受 clientHooks 管辖★：这是文档里写明的"退路"——
        //   {@code ClientInit} 的类注释就写着"手机上不方便按键盘时的替代：聊天栏输 /terminalbane"。
        //   实测事故：clientHooks=false 时这里被关 ⇒ 按键没注册 + 命令也没注册 = **一个入口都没有**。
        try {
            event.getDispatcher().register(Commands.literal("terminalbane")
                    .executes(context -> {
                        Minecraft.getInstance().execute(
                                () -> Minecraft.getInstance().setScreen(new BaneConfigScreen()));
                        return 1;
                    }));
            // 【20261223-4】移除 /silentLoveSword 别名：那是按对方模组命令名做的特判，违反"不针对"；/terminalbane 与 /tb 保留。
            // 第31轮修52：短别名 —— 万一 K 被别的 mod 占了 / 键位被改，还能开界面
            event.getDispatcher().register(Commands.literal("tb")
                    .executes(context -> {
                        Minecraft.getInstance().execute(
                                () -> Minecraft.getInstance().setScreen(new BaneConfigScreen()));
                        return 1;
                    })
                    // 【修757】/tb bridge：手机上没有控制台，桥起没起、token 对不对必须能就地查。
                    .then(Commands.literal("bridge").executes(context -> {
                        Minecraft mc = Minecraft.getInstance();
                        mc.execute(() -> {
                            if (mc.player != null) {
                                mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                        "[TerminalBane] " + com.terminalbane.core.BaneBridge.line()));
                            }
                        });
                        return 1;
                    })));
        } catch (Throwable ignored) {
        }
    }
}