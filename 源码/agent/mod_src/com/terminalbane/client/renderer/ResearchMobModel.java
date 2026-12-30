package com.terminalbane.client.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.terminalbane.entity.ResearchMob;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.resources.ResourceLocation;

/** 【修752】研究生物按 Mode 使用不同几何组：不再所有生物共用一个人形模型。 */
public class ResearchMobModel extends EntityModel<ResearchMob> {

    public static final ModelLayerLocation LAYER = new ModelLayerLocation(
            new ResourceLocation("terminalbane", "research_mob"), "main");

    /** 每个 Mode 一个独立 Box（宽/高/深，单位=像素）；顺序必须与 Mode 一致。 */
    private static final float[][] BOXES = {
            {10, 22, 10}, // OBSERVER
            {12, 16, 18}, // ANCHOR_EATER
            {10, 24, 8},  // DECOY
            {9, 26, 9},   // SCRIBE
            {8, 6, 20},   // SILKWORM
            {12, 32, 10}, // TABLE_WARDEN
            {20, 28, 16}, // NULLIFIER_PRIME
            {8, 10, 12},  // ANCHOR_EATER_SWARM
            {22, 40, 16}, // TABLE_COLOSSUS
            {11, 23, 7},  // MIRROR_ENVOY
            {8, 6, 24},   // TIME_WORM
            {16, 30, 24}, // CAUSAL_DRAGON
            {14, 26, 14}, // CONTAINMENT_WARDEN
            {10, 20, 10}, // MIRROR_LEGION
            {14, 36, 14}, // WORLD_SAPLING
            {24, 44, 28}, // CAUSAL_DRAGON_PRIME
            {8, 6, 30},   // TIME_DEVOURER
            {16, 28, 16}, // ANCHOR_HIVE
            {28, 48, 20}  // NULLIFIER_GOD
    };

    private final ModelPart[] groups = new ModelPart[BOXES.length];

    public ResearchMobModel(ModelPart root) {
        for (int i = 0; i < BOXES.length; i++) {
            ModelPart part = root.getChild("m" + i);
            this.groups[i] = part;
        }
    }

    public static LayerDefinition createBodyLayer() {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        for (int i = 0; i < BOXES.length; i++) {
            float w = BOXES[i][0];
            float h = BOXES[i][1];
            float d = BOXES[i][2];
            root.addOrReplaceChild("m" + i,
                    CubeListBuilder.create().texOffs(0, 0).addBox(-w / 2.0F, 24.0F - h, -d / 2.0F, w, h, d),
                    PartPose.offset(0.0F, 0.0F, 0.0F));
        }
        return LayerDefinition.create(mesh, 64, 64);
    }

    @Override
    public void renderToBuffer(PoseStack pose, VertexConsumer buffer, int packedLight,
                               int packedOverlay, float red, float green, float blue, float alpha) {
        for (ModelPart g : groups) {
            if (g != null && g.visible) {
                g.render(pose, buffer, packedLight, packedOverlay, red, green, blue, alpha);
            }
        }
    }

    @Override
    public void setupAnim(ResearchMob entity, float limbSwing, float limbSwingAmount,
                          float ageInTicks, float netHeadYaw, float headPitch) {
        int active = entity.mode().ordinal();
        for (int i = 0; i < groups.length; i++) {
            ModelPart g = groups[i];
            if (g == null) continue;
            g.visible = i == active;
            if (g.visible) {
                g.yRot = netHeadYaw * ((float) Math.PI / 180.0F);
                g.xRot = headPitch * ((float) Math.PI / 180.0F) * 0.5F;
                g.z = (float) Math.sin(ageInTicks * 0.1F) * 0.5F;
            }
        }
    }
}
