package com.terminalbane.client.renderer;

import com.terminalbane.entity.TestDummy;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;

/**
 * 【修1235】靶子渲染器：TestDummy 由 Zombie 改为中立生物 PathfinderMob 后，
 * 原版 ZombieRenderer 只吃 Zombie 子类，故改用通用的 MobRenderer + 僵尸人形模型层，
 * 贴图沿用原版僵尸（保持玩家熟悉的靶子外观）。不新增 model layer / 不碰共享资源。
 */
public class TestDummyRenderer extends MobRenderer<TestDummy, HumanoidModel<TestDummy>> {

    private static final ResourceLocation TEXTURE =
            new ResourceLocation("textures/entity/zombie/zombie.png");

    public TestDummyRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new HumanoidModel<>(ctx.bakeLayer(ModelLayers.ZOMBIE)), 0.5F);
    }

    @Override
    public ResourceLocation getTextureLocation(TestDummy entity) {
        return TEXTURE;
    }
}
