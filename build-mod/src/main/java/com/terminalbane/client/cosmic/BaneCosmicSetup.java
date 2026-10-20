package com.terminalbane.client.cosmic;

import com.terminalbane.TerminalBaneMod;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 客户端注册（第30轮）：
 * <ul>
 *   <li>自研模型 loader {@code terminalbane:bane_cosmic}；</li>
 *   <li>剑用的两个 core shader（辉光 / 星空）。</li>
 * </ul>
 *
 * <p>【接手轮 · 2026-10-15】★这两项**不再受 {@code clientHooks} 总闸管辖**★。
 *
 * <p>事故（实机日志实证，10-15 19:04 那局）：{@code clientHooks=false} 时本类两个事件处理器一起早退
 * ⇒ 模型 loader 没人注册 ⇒ 游戏加载 {@code terminalbane:models/item/bane_sword.json} 直接失败：
 * <pre>
 * Failed to load model terminalbane:models/item/bane_sword.json
 *   Model loader 'terminalbane:bane_cosmic' not found.
 *   Registered loaders: endlesschaos:cosmic, forge:elements, forge:obj, …
 * </pre>
 * ⇒ 剑在游戏里变成**空模型**（"看不见的剑"），而玩家只会以为"mod 坏了"。
 *
 * <p>为什么这叫"连坐"：{@code clientHooks} 的语义是**对抗手段总闸**（关掉我们对《别人》的渲染写回 /
 * HUD / 输入钩子），而**模型 loader 与自家着色器是"我们自己的内容怎么显示"** —— 不是钩子、不碰任何第三方。
 * 一起关掉等于"关掉对抗"顺手"把自己的剑删了"，还会污染 A/B 诊断（车45CF 当时拿
 * {@code clientHooks=false} 当"客户端层整层关"的对照组，而那个对照组的"物品空白"里
 * 混着"我方剑自己没模型"这一项）。
 *
 * <p>视觉层仍有**它自己的**开关，不需要靠总闸：{@code fancySword}（星空层是否启用）、
 * {@code shaderLazyLoad}（按需注册）、{@code swordLightning} / {@code hitLightningUseType}（闪电配色）；
 * 着色器注册失败会被 catch 成"退回无光辉光"，模型侧另有 {@code BaneCosmicShaders.ready()} 判据做优雅降级
 * （见 {@code BaneCosmicModel}：只有 ready 时才附加星空 pass，renderType 为 null 时跳过）。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class BaneCosmicSetup {

    private BaneCosmicSetup() {
    }

    @SubscribeEvent
    public static void onRegisterGeometryLoaders(ModelEvent.RegisterGeometryLoaders event) {
        // 【接手轮 · 2026-10-15】无 clientHooks 早退：模型 loader 属于**内容注册** —— 关了它，
        //   物品 json 里的 "loader": "terminalbane:bane_cosmic" 没人认领 ⇒ 剑直接没有模型。
        try {
            event.register("bane_cosmic", BaneCosmicLoader.INSTANCE);
        } catch (Throwable t) {
            TerminalBaneMod.LOGGER.warn("[TerminalBane] 剑模型 loader 注册失败：{}", t.toString());
        }
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        // 【接手轮 · 2026-10-15】同上：着色器是自家渲染的前提（失败已自带降级），不再被对抗总闸连坐。
        BaneCosmicShaders.onRegisterShaders(event);
    }
}
