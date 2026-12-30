package com.terminalbane.client.cosmic;

import com.terminalbane.TerminalBaneMod;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 本类只注册 TerminalBane 自己的闪电 shader。BANE_SWORD 使用 mods.toml 中声明的 Source of Annihilation
 * 客户端 cosmic loader，沿用其主刀 baked model、底图、mask 和紫色星空 pass；本类不覆写来源模组。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class BaneCosmicSetup {

    private BaneCosmicSetup() {
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        // 【接手轮 · 2026-10-15】同上：着色器是自家渲染的前提（失败已自带降级），不再被对抗总闸连坐。
        BaneCosmicShaders.onRegisterShaders(event);
    }
}
