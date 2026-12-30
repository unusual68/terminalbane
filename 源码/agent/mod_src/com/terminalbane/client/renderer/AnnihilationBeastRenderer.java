package com.terminalbane.client.renderer;

import com.terminalbane.entity.AnnihilationBeast;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;

/**
 * 【修696】归零兽渲染器：沿用剑御傀儡的“原版 Zombie 人形模型 + 自有贴图”方案，
 * 不新增 layer / 不覆盖共享资源。
 */
public class AnnihilationBeastRenderer
        extends MobRenderer<AnnihilationBeast, HumanoidModel<AnnihilationBeast>> {

    private static final ResourceLocation TEXTURE =
            new ResourceLocation("terminalbane", "textures/entity/annihilation_beast.png");

    /** 【修725】注册时留一份真渲染器：对手模组把 dispatcher/表换成 EmptyEntityRenderer 时兜底仍能画。 */
    private static volatile AnnihilationBeastRenderer INSTANCE;

    public AnnihilationBeastRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new HumanoidModel<>(ctx.bakeLayer(ModelLayers.ZOMBIE)), 0.6F);
    }

    /** 注册工厂（BoltRenderSetup 用），顺便缓存实例。 */
    public static AnnihilationBeastRenderer create(EntityRendererProvider.Context ctx) {
        AnnihilationBeastRenderer r = new AnnihilationBeastRenderer(ctx);
        INSTANCE = r;
        return r;
    }

    /** 兜底自绘用：注册过就有；没有则 null。 */
    public static AnnihilationBeastRenderer fallback() {
        return INSTANCE;
    }

    @Override
    public ResourceLocation getTextureLocation(AnnihilationBeast entity) {
        return TEXTURE;
    }
}
