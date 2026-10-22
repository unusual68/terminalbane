package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.client.cosmic.BaneCosmicShaders;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraftforge.api.distmarker.Dist;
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
    @SubscribeEvent
    public static void onComputeFov(net.minecraftforge.client.event.ComputeFovModifierEvent event) {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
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
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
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
            boolean sword = com.terminalbane.core.BaneGuard.holding(mc.player);
            boolean aliveNow = mc.player.getHealth() > 0.0F && !mc.player.isDeadOrDying();
            if (sword || aliveNow) {
                event.setCanceled(true);
                com.terminalbane.core.GuardEvents.reportThrottled("fakedeathui198",
                        "【假死防护】已拦截“假死”死亡界面（带剑金身）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修282】K 键独立处理器：不与任何防御段共享 try（防御段异常/卡顿不再饿死按键）+ 全程留痕。 */
    private static void handleOpenKey() {
        try {
            if (ClientInit.OPEN_KEY.consumeClick()) {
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

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        // 【接手轮 · 2026-10-16】★按键入口先于总闸★：K/J 必须在 clientHooks=false 时也能开界面
        //   （事故：总闸把按键处理也关了 ⇒ 只有一个"没注册的键"和一个"没注册的命令"）。
        //   阶段判据与原实现一致（只在 END 阶段处理），只是**提到早退之前**。
        try {
            if (event.phase == TickEvent.Phase.END) {
                handleOpenKey(); // 【修282】K/J 键最先处理（防御段再重也不饿死按键）
                handleSwordKeys(); // 【P1】G/H 全返回键位（同样先于总闸）
                // 【修 · 2026-10-20】世界诊断（60s 一行；不受 clientHooks 总闸影响）
                WorldDiagClient.tick();
            }
        } catch (Throwable t) {
            // 允许：按键处理失败只影响这一次开界面，不能连累客户端 tick
            com.terminalbane.core.SilentWatch.note("ClientEvents.openKey", t);
        }
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】以下是对抗/观测面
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
            // 【修339-W7】客户端冻结哨兵打点：「画面 / 输入回路还活着」的证据（>5 秒不打点即告警＋抓栈）
            try {
                com.terminalbane.core.ClientSentry.beat();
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
            // 【接手轮 · 2026-10-17】反境界·客户端半边：把他们的实体从本地实体表除名
            //   （服务端换容器管不到客户端副本 —— 用户实测"渲染和碰撞箱还在"就是这个）
            try {
                BoundaryClient.tick();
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
                    com.terminalbane.core.LagLedger.clientSample();
                } catch (Throwable ignored) {
                }
            } catch (Throwable ignored) {
            }
            // 第31轮修7：客户端核心对象守护（玩家/世界/字体被掉包 → 写回）
            try {
                ClientObjectGuard.tick();
            } catch (Throwable ignored) {
            }
            // 【第32轮修202】凋零音效静音：混沌凋灵借用原版“凋零”声音 → 周期性掐掉（默认开，可配置关）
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
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        if (event.phase == TickEvent.Phase.START) {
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
            // 第31轮修52：短别名 —— 万一 K 被别的 mod 占了 / 键位被改，还能开界面
            event.getDispatcher().register(Commands.literal("tb")
                    .executes(context -> {
                        Minecraft.getInstance().execute(
                                () -> Minecraft.getInstance().setScreen(new BaneConfigScreen()));
                        return 1;
                    }));
        } catch (Throwable ignored) {
        }
    }
}