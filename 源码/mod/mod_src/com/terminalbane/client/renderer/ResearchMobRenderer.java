package com.terminalbane.client.renderer;

import com.terminalbane.entity.ResearchMob;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;

/** 【修752】研究生物按 Mode 使用不同几何组，不再共用僵尸人形模型。 */
public class ResearchMobRenderer extends MobRenderer<ResearchMob, ResearchMobModel> {

    private static final ResourceLocation TEXTURE =
            new ResourceLocation("terminalbane", "textures/entity/research_mob.png");

    public ResearchMobRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new ResearchMobModel(ctx.bakeLayer(ResearchMobModel.LAYER)), 0.6F);
    }

    @Override
    public ResourceLocation getTextureLocation(ResearchMob entity) {
        return TEXTURE;
    }
}
