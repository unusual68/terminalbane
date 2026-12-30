package com.terminalbane.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.terminalbane.entity.FakeHolder;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.ResourceLocation;

/**
 * 【修626-AV】**假玩家渲染器**：用**玩家模型 + 默认皮肤**渲染 {@link FakeHolder}，
 * 于是它在客户端看起来**就是一个玩家**（手里还拿着我方剑，手部物品由 LivingEntityRenderer 自动渲染）。
 */
public class FakeHolderRenderer extends LivingEntityRenderer<FakeHolder, PlayerModel<FakeHolder>> {

    /** 【修626-AV】玩家模型的 layer（在 RegisterLayerDefinitions 里注册，用 ctx.bakeLayer 取）。 */
    public static final net.minecraft.client.model.geom.ModelLayerLocation LAYER =
            new net.minecraft.client.model.geom.ModelLayerLocation(
                    new ResourceLocation("terminalbane", "fake_holder"), "main");

    public FakeHolderRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new PlayerModel<>(ctx.bakeLayer(LAYER), false), 0.5F);
    }

    @Override
    public ResourceLocation getTextureLocation(FakeHolder entity) {
        try {
            return DefaultPlayerSkin.getDefaultSkin(entity.getUUID());
        } catch (Throwable t) {
            return DefaultPlayerSkin.getDefaultSkin();
        }
    }

    @Override
    protected void scale(FakeHolder entity, PoseStack pose, float partialTick) {
        try {
            pose.scale(0.9375F, 0.9375F, 0.9375F);   // 与玩家一致的比例
        } catch (Throwable ignored) {
        }
    }
}
