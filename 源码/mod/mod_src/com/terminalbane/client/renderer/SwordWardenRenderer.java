package com.terminalbane.client.renderer;

import com.terminalbane.entity.SwordWarden;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;

/**
 * 【第32轮修289】剑御傀儡渲染器。
 * <p>治崩链：修283 漏注册渲染器（entityrenderer=null NPE 崩）→ 修286 改继承 Zombie 修渲染却把
 * EntityAttributeCreationEvent 属性搞丢（右键蛋 NPE 放不出）→ 修289 回退 Monster + 本类。
 * MobRenderer 上界=Mob 吃 Monster（1.20.1 无 Armed 接口、HumanoidMobRenderer 要 Armed——均编译实证排除）；
 * 借原版 Zombie 人形模型（外观=人形傀儡）。
 */
public class SwordWardenRenderer
        extends MobRenderer<SwordWarden, HumanoidModel<SwordWarden>> {

    private static final ResourceLocation TEXTURE =
            new ResourceLocation("textures/entity/zombie/zombie.png");

    public SwordWardenRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new HumanoidModel<>(ctx.bakeLayer(ModelLayers.ZOMBIE)), 0.5F);
        // 【第32轮修297】手持物层：原版 ZombieRenderer 自带 ItemInHandLayer（画手上物品），
        // 自定义渲染器**必须自己加** —— 否则服务端有剑（SwordWarden.tick 里 setItemSlot）、
        // 客户端就是不画 ⇒ 实测「生物手上没有剑」的根因。
        this.addLayer(new net.minecraft.client.renderer.entity.layers.ItemInHandLayer<>(
                this, ctx.getItemInHandRenderer()));
    }

    @Override
    public ResourceLocation getTextureLocation(SwordWarden entity) {
        return TEXTURE;
    }
}