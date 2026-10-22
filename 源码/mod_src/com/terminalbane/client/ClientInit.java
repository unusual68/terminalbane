package com.terminalbane.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.terminalbane.TerminalBaneMod;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端初始化（第20轮）：注册"打开控制台"的按键。默认 <b>K</b>，可在原版"按键设置"里改。
 * （手机上不方便按键盘时的替代：聊天栏输 {@code /terminalbane}，见 {@link ClientEvents}。）
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientInit {

    public static final KeyMapping OPEN_KEY = new KeyMapping(
            "key.terminalbane.open",                 // 描述（语言键）
            GLFW.GLFW_KEY_K,                          // 默认 K
            "key.categories.terminalbane"             // 分类
    );

    /** 【修626-AE】J 键：清屏模式（拦一切非原版界面 / 第三方叠加层）。 */
    public static final KeyMapping PURGE_KEY = new KeyMapping(
            "key.terminalbane.purge",                 // 描述（语言键）
            GLFW.GLFW_KEY_J,                          // 默认 J
            "key.categories.terminalbane"             // 分类
    );

    /** 【P1 · 2026-10-19】G 键：全返回开关（从“潜行+左键”搬出来，防战斗误触）。 */
    public static final KeyMapping ALLRETURN_KEY = new KeyMapping(
            "key.terminalbane.allreturn",            // 描述（语言键）
            GLFW.GLFW_KEY_G,                          // 默认 G
            "key.categories.terminalbane"             // 分类
    );

    /** 【P1 · 2026-10-19】H 键：全返回档位循环 1→2→3→1（从“潜行+右键短按”搬出来）。 */
    public static final KeyMapping ALLRETURN_LEVEL_KEY = new KeyMapping(
            "key.terminalbane.allreturn_level",       // 描述（语言键）
            GLFW.GLFW_KEY_H,                          // 默认 H
            "key.categories.terminalbane"             // 分类
    );

    private ClientInit() {
    }

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        // 【接手轮 · 2026-10-16】★不再受 clientHooks 管辖★：K/J 是**我方自己的界面入口**，
        //   不是"对第三方的对抗手段"。实测事故（用户报障）：clientHooks=false 时这里早退 ⇒
        //   按键**根本没注册** ⇒ 按 K 打不开界面、而且**原版"按键设置"里也找不到这一条**（没注册就没条目，
        //   所以连改键的地方都没有）。与上次修的"模型 loader/着色器被连坐"是同一类错误。
        try {
            event.register(OPEN_KEY);
            event.register(PURGE_KEY); // 【修626-AE】J = 清屏模式开关
            event.register(ALLRETURN_KEY); // 【P1】G = 全返回开关
            event.register(ALLRETURN_LEVEL_KEY); // 【P1】H = 全返回档位
        } catch (Throwable t) {
            // 允许：注册失败只损失按键入口（还有 /terminalbane 兜底），但必须留痕
            com.terminalbane.core.SilentWatch.note("ClientInit.registerKeys", t);
        }
    }

    /** 【修512 · 车45H】手写注册「幽灵名牌隐藏」监听（替代 {@link com.terminalbane.core.EntityPurge} 里的
     *  {@code @SubscribeEvent} 自动订阅）。
     *
     *  <p>两重目的：①不再让 Forge 的注解扫描在启动早期去“构建 `RenderNameTagEvent` 的事件处理器”
     *  （第45G 定因：回响的 `artemis-agent-defense` 线程会偷换 TCCL 并反复重定义我方该监听类，
     *  使那次构建跑到 `BuiltinClassLoader` → 找不到父类 `EntityEvent` → 我方 mod 被判 broken mod state → 崩）；
     *  ②对方「按 `@SubscribeEvent` 发现我方监听并顶替」的路子也随注解一起消失。
     *
     *  <p>注册时机选在客户端初始化（MOD 总线，晚于 mod construct），优先级仍为 HIGHEST、不接收已取消事件。
     */
    @SubscribeEvent
    public static void onClientSetup(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) {
        // 【2026-10-21 · 评审 P0-1】★存活心跳先注册，不受 clientHooks 管辖★：
        //   clientHooks=false 只表示“客户端功能关”，不表示“客户端死了”。
        //   旧版 ChainMatrix 把 ClientHalf.ROUNDS 当存活证据 ⇒ 关掉功能就永久误判链停摆。
        try {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    (net.minecraftforge.event.TickEvent.ClientTickEvent ev) -> {
                        if (ev.phase == net.minecraftforge.event.TickEvent.Phase.END) {
                            com.terminalbane.core.ClientLiveness.tick();
                        }
                    });
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientInit.liveness", t);
        }
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    net.minecraftforge.eventbus.api.EventPriority.HIGHEST,
                    false,
                    net.minecraftforge.client.event.RenderNameTagEvent.class,
                    com.terminalbane.client.EntityPurgeClient::onGhostNameTagHide);
            // 【2026-10-21 · 评审 P1-3】幽灵渲染隐藏也改为客户端手写注册：
            //   服务端扫描 @SubscribeEvent 时不会再去加载 RenderLivingEvent。
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    net.minecraftforge.eventbus.api.EventPriority.HIGHEST,
                    false,
                    net.minecraftforge.client.event.RenderLivingEvent.Pre.class,
                    ev -> com.terminalbane.client.EntityPurgeClient.onGhostRenderHide(
                            (net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?>) ev));
            // 客户端 tick 也手写注册（EntityPurge 不再有 @SubscribeEvent 的 client tick）
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    com.terminalbane.client.EntityPurgeClient::onClientTick);
        } catch (Throwable ignored) {
            /* 允许：客户端监听注册失败只损失渲染隐藏，不能拖垮客户端初始化 */
        }
    }
}