package com.terminalbane.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * 【第32轮修144】「永爱之刃」3D 刀模型渲染器（TEISR）。
 * <p>对应永爱体系的 SlashBladeTEISR：第一人称 / 物品展示 / 其他视角分别渲染 OBJ 的不同组。
 * <p>各视角的"摆放公式"移植自永爱（含 1/128 比例、item 展示缩放、130 偏移等）；
 * 第一人称额外把刀身长轴从 OBJ 的 -X 转到画面"向上"（刀柄端锚在物品原点）。
 */
public class BaneBladeTEISR extends BlockEntityWithoutLevelRenderer {

    public BaneBladeTEISR() {
        super(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels());
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext ctx, PoseStack pose, MultiBufferSource buffer,
                             int light, int overlay) {
        try {
            switch (ctx) {
                case FIRST_PERSON_LEFT_HAND:
                case FIRST_PERSON_RIGHT_HAND:
                    renderFirstPerson(pose, buffer, light);
                    break;
                case GUI:
                    // 【第32轮修146】物品栏：中心对齐 → 0.008 缩放 → item_blade
                    //（照抄「永爱之刃」SlashBladeTEISR 的 GUI 公式：0.008）
                    pose.pushPose();
                    pose.translate(0.5f, 0.5f, 0.5f);
                    pose.scale(0.008f, 0.008f, 0.008f);
                    BaneBladeRender.render(pose, buffer, light, "item_blade");
                    pose.popPose();
                    break;
                case FIXED:
                    // 【第32轮修146】展示框：中心对齐 → Y180 → 0.0095 → item_blade（照抄永爱 FIXED 公式）
                    pose.pushPose();
                    pose.translate(0.5f, 0.5f, 0.5f);
                    pose.mulPose(Axis.YP.rotationDegrees(180.0f));
                    pose.scale(0.0095f, 0.0095f, 0.0095f);
                    BaneBladeRender.render(pose, buffer, light, "item_blade");
                    pose.popPose();
                    break;
                case GROUND:
                    // 【第32轮修146】掉落物：中心对齐 → 抬 0.15 → 0.005 → item_blade（照抄永爱 GROUND 公式）
                    pose.pushPose();
                    pose.translate(0.5f, 0.5f, 0.5f);
                    pose.translate(0.0f, 0.15f, 0.0f);
                    pose.scale(0.005f, 0.005f, 0.005f);
                    BaneBladeRender.render(pose, buffer, light, "item_blade");
                    pose.popPose();
                    break;
                default:
                    // 【第32轮修146】第三人称 / 头饰 / 其他：中心对齐 → 0.0095 → item_blade（照抄永爱"其他"分支）
                    pose.pushPose();
                    pose.translate(0.5f, 0.5f, 0.5f);
                    pose.scale(0.0095f, 0.0095f, 0.0095f);
                    BaneBladeRender.render(pose, buffer, light, "item_blade");
                    pose.popPose();
                    break;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 第一人称：不清矩阵——直接叠在「BaneSwordClientExtensions」已摆好的姿态上
     * （applyForgeHandTransform 仍会先于 TEISR 被调用，周一调好的"手位 / 举剑到中央"全部保留）。
     * <p>刀身对齐：OBJ 长轴为 -X（刀柄端 x≈-35）→ 绕 Z 转 -90° 后长轴朝 +Y（向上），
     * 再把刀柄端平移到原点（translate 的 35 与缩放同为 OBJ 单位）。
     */
    private void renderFirstPerson(PoseStack pose, MultiBufferSource buffer, int light) {
        pose.pushPose();
        // —— 【修144c】照抄永爱第一人称"全链"（清矩阵 → 它家外部矩阵 → 它家内部矩阵）——
        // 背景：上一版"叠在原版物品矩阵上"导致刀尺寸/距离完全不对（2.8格长的刀贴在镜头上）。
        // 永爱是在 TEISR 里"清空矩阵"后自己摆的——我们照抄（手位骨骼用近似值替代）。
        float pitch = 0.0f;
        try {
            if (Minecraft.getInstance().player != null) {
                pitch = Minecraft.getInstance().player.getXRot();
            }
        } catch (Throwable ignored) {
        }
        // 外部层（相机空间）：前移0.5 → 翻转 → 横向拉宽 → 跟随俯仰
        pose.last().pose().identity();
        pose.last().normal().identity();
        pose.translate(0.0f, 0.0f, -0.5f);
        pose.mulPose(Axis.ZP.rotationDegrees(180.0f));
        pose.scale(1.2f, 1.0f, 1.0f);
        pose.mulPose(Axis.XP.rotationDegrees(-pitch));
        // 内部层（人偶空间）：motionYOffset / motionScale / 翻转
        pose.translate(0.0f, 1.5f, 0.0f);
        pose.scale(0.125f, 0.125f, 0.125f);
        pose.mulPose(Axis.ZP.rotationDegrees(180.0f));
        // 手位近似（替代 hardpointA 骨骼）：人偶空间"胸前持刀"位 —— 可调
        pose.translate(0.0f, 1.35f, -0.15f);
        // 模型单位层：先按 obj 单位把刀摆正（刀尖 -X → 朝上；柄底 +62 → 手位），再统一缩放到人偶空间
        pose.scale(0.0625f, 0.0625f, 0.0625f);
        pose.mulPose(Axis.ZP.rotationDegrees(-90.0f));
        pose.translate(-62.0f, 0.0f, 0.0f);
        BaneBladeRender.render(pose, buffer, light, "blade");
        BaneBladeRender.renderEmissive(pose, buffer, light, "blade_luminous");
        pose.popPose();
    }
}