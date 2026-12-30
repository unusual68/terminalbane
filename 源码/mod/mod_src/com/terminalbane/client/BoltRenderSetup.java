package com.terminalbane.client;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.client.renderer.TerminalBoltRenderer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第31轮修74】客户端注册：把我们的闪电实体挂上**专属渲染器**
 * （照 外部模组 在 {@code RegisterRenderers} 里注册 {@code RainbowLightningRender} 的做法）。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class BoltRenderSetup {

    private BoltRenderSetup() {
    }

    /** 【修626-AV】假玩家的玩家模型 layer（1.20.1 必须先注册 layer 再 bake）。 */
    @SubscribeEvent
    public static void onRegisterLayers(EntityRenderersEvent.RegisterLayerDefinitions event) {
        try {
            event.registerLayerDefinition(com.terminalbane.client.FakeHolderRenderer.LAYER,
                    () -> net.minecraft.client.model.geom.builders.LayerDefinition.create(
                            net.minecraft.client.model.PlayerModel.createMesh(
                                    net.minecraft.client.model.geom.builders.CubeDeformation.NONE, false),
                            64, 64));   // 玩家贴图是 64×64
            event.registerLayerDefinition(com.terminalbane.client.renderer.ResearchMobModel.LAYER,
                    com.terminalbane.client.renderer.ResearchMobModel::createBodyLayer);
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        try {
            event.registerEntityRenderer(com.terminalbane.TerminalBaneMod.FAKE_HOLDER.get(),
                    com.terminalbane.client.FakeHolderRenderer::new);   // 【修626-AV】假玩家
        } catch (Throwable ignored) {
        }
        try {
            event.registerEntityRenderer(TerminalBaneMod.TERMINAL_BOLT.get(), TerminalBoltRenderer::new);
            TerminalBaneMod.LOGGER.info("[TerminalBane] 闪电专属渲染器已注册（terminal_bolt → TerminalBoltRenderer）");
            // 【修286 治崩】剑御傀儡渲染器注册（2026-09-23 崩溃实锤：entityrenderer=null →
            // NPE EntityRenderer.shouldRender → 渲染线程崩）——Forge 自定义 EntityType 必须显式注册 renderer，
            // 没有自动 fallback；【修289 回退】改用通用 SwordWardenRenderer（HumanoidRenderer<Monster & Armed>
            // 通用约束，配合继承回退 Monster——修286 的 ZombieRenderer 只吃 Zombie 子类且 Zombie 版属性没接上）。
            event.registerEntityRenderer(TerminalBaneMod.SWORD_WARDEN.get(),
                    com.terminalbane.client.renderer.SwordWardenRenderer::new);
            TerminalBaneMod.LOGGER.info("[TerminalBane] 剑御傀儡渲染器已注册（sword_warden → SwordWardenRenderer）");
            // 【修696】归零兽渲染器（人形 Zombie 模型 + 自有贴图；不新增 layer）
            event.registerEntityRenderer(TerminalBaneMod.ANNIHILATION_BEAST.get(),
                    com.terminalbane.client.renderer.AnnihilationBeastRenderer::create);
            TerminalBaneMod.LOGGER.info("[TerminalBane] 归零兽渲染器已注册（annihilation_beast → AnnihilationBeastRenderer）");
            // 【修750】研究台六种生物共用渲染器
            event.registerEntityRenderer(TerminalBaneMod.RESEARCH_MOB.get(),
                    com.terminalbane.client.renderer.ResearchMobRenderer::new);
            TerminalBaneMod.LOGGER.info("[TerminalBane] 研究生物渲染器已注册（research_mob → ResearchMobRenderer）");
            // 【修1226/修1235】靶子改中立生物(PathfinderMob)后原版 ZombieRenderer 不再适用，
            //   改用通用 MobRenderer + 僵尸人形模型/原版贴图（外观不变，本质中立）
            event.registerEntityRenderer(TerminalBaneMod.TEST_DUMMY.get(),
                    com.terminalbane.client.renderer.TestDummyRenderer::new);
            TerminalBaneMod.LOGGER.info("[TerminalBane] 靶子渲染器已注册（test_dummy → TestDummyRenderer/中立生物）");
        } catch (Throwable t) {
            TerminalBaneMod.LOGGER.warn("[TerminalBane] 闪电渲染器注册失败（闪电会退回原版外观）：{}", t.toString());
        }
    }
}