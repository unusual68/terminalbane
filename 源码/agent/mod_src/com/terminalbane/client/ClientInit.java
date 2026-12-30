package com.terminalbane.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.terminalbane.TerminalBaneMod;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraft.resources.ResourceLocation;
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

    /** 【P1 · 2026-10-19】H 键：全返回档位循环 1→2→3→4→1（从“潜行+右键短按”搬出来）。 */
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
     *  （第45G 定因：外部模组的 `外部防护日志` 线程会偷换 TCCL 并反复重定义我方该监听类，
     *  使那次构建跑到 `BuiltinClassLoader` → 找不到父类 `EntityEvent` → 我方 mod 被判 broken mod state → 崩）；
     *  ②对方「按 `@SubscribeEvent` 发现我方监听并顶替」的路子也随注解一起消失。
     *
     *  <p>注册时机选在客户端初始化（MOD 总线，晚于 mod construct），优先级仍为 HIGHEST、不接收已取消事件。
     */
    @SubscribeEvent
    public static void onClientSetup(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) {
        // 【20261224】启动同步提前到标题界面之前：原逻辑在首个客户端 tick 才把 all-return / 全局软空壳
        //   同步给 agent（标题界面后才开始批量重转换）。这里在 FMLClientSetupEvent（标题界面创建前）先执行；
        //   ClientEvents 的客户端 tick 仍调用同一方法兜底，AtomicBoolean 保证只同步一次。
        //   放在 clientHooks 早退之前：与旧 tick 路径一致，是否同步由 BaneConfig 开关本身决定。
        try {
            event.enqueueWork(() -> {
                ClientEvents.syncAllReturnOnStartup("客户端初始化");
            });
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientInit.startupSync", t);
        }
        event.enqueueWork(() -> ItemProperties.register(TerminalBaneMod.BANE_SWORD.get(),
                new ResourceLocation(TerminalBaneMod.MODID, "fancy"),
                (stack, level, entity, seed) -> com.terminalbane.core.BaneConfig.fancySword ? 1.0F : 0.0F));
        // 【perf653 · 2026-10-30】帧率采集（观测面，不受 clientHooks 管辖）：
        //   本局 fps-agent 420/420 行 `fps=?`（agent 侧 ClassNotFoundException + 连续 3 次就永久放弃）。
        //   这里装 mod 侧补位、并把真实 loader 交回 agent —— 详见 FpsSampler 的类注释。
        try {
            FpsSampler.install();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientInit.fps", t);
        }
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
        // 【20261225】改血死亡动画渲染前驱动点：RenderLivingEvent.Pre（LOWEST + receiveCanceled，手写注册不走 @SubscribeEvent）。
        //   放在 clientHooks 早退之前：纯视觉动画不依赖对抗面开关；渲染器绘制目标即按 UUID 强制闪红/倒地。
        registerDeathFxRender();
        try { ClientEvents.markBusRegistration(); }
        catch (Throwable ignored) { /* 允许：总线切换期间由 BusGuard 反射重新绑定 */ }
        // 【修651】★界面配色灌进皮肤字段★ —— 必须在这（客户端初始化），不能在 mod 构造函数里：
        //   本构造函数在专用服务器上也会跑，而 WanyueSkin 是客户端类（引 GuiGraphics/PoseStack）。
        //   为什么必须灌：皮肤绘制读的是 WanyueSkin 的静态字段，而它们默认 = 648/649 那版；
        //   用户在 properties 里手改 uiTextColor 后重启，若不灌就还是老颜色 ——
        //   症状正是最难查的「我改了配置、重启了、颜色没变」。
        //   注意放在 clientHooks 判断**之前**：配色是纯视觉，与"客户端功能开关"无关。
        try {
            com.terminalbane.client.ui.WanyueSkin.applyPalette();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientInit.palette", t);
        }
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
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

    /**
     * 【20261225】手写注册死亡动画的渲染前驱动（RenderLivingEvent.Pre）：LOWEST + receiveCanceled。
     * <p>不用 @SubscribeEvent：① 避免 Dedicated Server 注解扫描加载 client 事件类（历史事故见
     * EntityPurgeClient 注释）；② 不改 C5 事件优先级表。重复调用最多多挂一个等价监听（字段写入幂等，仅计数略增）。
     * <p>【20261225 根因修复】真正的倒地/红闪兜底在 {@code ClientDeathPoseMixin}（setupRotations 之后补翻转/恢复
     * deathTime + 重定向 getOverlayCoords），本监听只负责渲染前写字段与首帧自证。
     */
    private static void registerDeathFxRender() {
        try {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    net.minecraftforge.eventbus.api.EventPriority.LOWEST,
                    true,
                    net.minecraftforge.client.event.RenderLivingEvent.Pre.class,
                    ev -> com.terminalbane.client.ClientDeathRender.onRenderLivingPre(
                            (net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?>) ev));
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ClientInit.deathFxRender", t);
        }
    }

    /**
     * 【20261223】事件总线监听器被第三方摘除后，把 onClientSetup 里直接 addListener 的匿名/方法引用
     * 重新挂回 Forge 总线（BusGuard 探针失败时反射调用；只在确认被摘后调用）。
     * <p>旧 BusGuard 只重挂 RESURRECT_LIST 里的类监听；这四个 addListener 监听（尤其 EntityPurgeClient
     * 客户端 tick 心跳）被摘后永不恢复 ⇒ 02:36 局客户端 tick/心跳停摆约 180s。
     */
    public static void forceRebindBusListeners() {
        try {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    (net.minecraftforge.event.TickEvent.ClientTickEvent ev) -> {
                        if (ev.phase == net.minecraftforge.event.TickEvent.Phase.END) {
                            com.terminalbane.core.ClientLiveness.tick();
                        }
                    });
        } catch (Throwable ignored) {
        }
        // 【20261225】死亡动画渲染监听与存活心跳同级：总线监听被摘后同样重挂（不依赖 clientHooks）。
        registerDeathFxRender();
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks()) {
                return;
            }
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    net.minecraftforge.eventbus.api.EventPriority.HIGHEST,
                    false,
                    net.minecraftforge.client.event.RenderNameTagEvent.class,
                    com.terminalbane.client.EntityPurgeClient::onGhostNameTagHide);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    net.minecraftforge.eventbus.api.EventPriority.HIGHEST,
                    false,
                    net.minecraftforge.client.event.RenderLivingEvent.Pre.class,
                    ev -> com.terminalbane.client.EntityPurgeClient.onGhostRenderHide(
                            (net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?>) ev));
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    com.terminalbane.client.EntityPurgeClient::onClientTick);
        } catch (Throwable ignored) {
        }
    }
}