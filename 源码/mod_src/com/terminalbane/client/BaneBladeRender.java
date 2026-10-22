package com.terminalbane.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.client.obj.WavefrontObject;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * 【第32轮修144】「永爱之刃」3D 刀模型的渲染辅助（对应永爱体系的 BladeModelManager + BladeRenderState 精简版）。
 * <p>模型：assets/terminalbane/model/blade.obj（从永爱之刃 2.6 移植）；
 * 贴图：assets/terminalbane/model/blade.png。
 * <p>渲染按"组"取：blade（刀身）/ sheath（鞘）/ item_blade（物品展示图标）……
 */
public final class BaneBladeRender {

    public static final ResourceLocation MODEL_LOC = new ResourceLocation("terminalbane", "model/stredgeuniverse.obj");
    public static final ResourceLocation TEXTURE_LOC = new ResourceLocation("terminalbane", "model/stredgeuniverse.png");
    /** 【2026-10-21】星空物品皮肤：绿黑星尘版 3D 剑体贴图（由星空物品的色板/星点风格生成）。 */
    public static final ResourceLocation STAR_TEXTURE_LOC =
            new ResourceLocation("terminalbane", "model/stredgeuniverse_star.png");

    private static ResourceLocation texture() {
        try {
            return com.terminalbane.core.BaneConfig.starSwordSkin ? STAR_TEXTURE_LOC : TEXTURE_LOC;
        } catch (Throwable t) {
            return TEXTURE_LOC;
        }
    }

    private static WavefrontObject MODEL;
    private static boolean LOAD_FAILED;
    /** 【第32轮修185】加载诊断（每会话一次）。 */
    private static boolean MODEL_LOGGED;

    /** 懒加载 OBJ（首次渲染时加载；失败则记 FAILED，后续静默跳过——不刷屏不崩）。 */
    public static WavefrontObject model() {
        if (MODEL == null && !LOAD_FAILED) {
            try {
                MODEL = new WavefrontObject(MODEL_LOC);
                if (!MODEL_LOGGED) {
                    MODEL_LOGGED = true;
                    TerminalBaneMod.LOGGER.info("[3D刀] OBJ 已加载：" + MODEL_LOC);
                }
            } catch (Throwable t) {
                LOAD_FAILED = true;
                if (!MODEL_LOGGED) {
                    MODEL_LOGGED = true;
                    TerminalBaneMod.LOGGER.info("[3D刀] OBJ 加载失败：" + t);
                }
            }
        }
        return MODEL == null ? null : (LOAD_FAILED ? null : MODEL);
    }

    /** 渲染一个组（cutout 双面；颜色 0xFFFFFFFF=不染色）。 */
    public static void render(PoseStack pose, MultiBufferSource buffer, int light, String group) {
        WavefrontObject m = model();
        if (m == null) {
            return;
        }
        VertexConsumer vc = buffer.getBuffer(RenderType.entityCutoutNoCull(texture()));
        m.tessellateOnly(vc, pose, light, 0xFFFFFFFF, group);
    }

    /** 渲染"发光层"组（eyes=全亮自发光，对应永爱的 renderOverridedLuminous 同款用法）。 */
    public static void renderEmissive(PoseStack pose, MultiBufferSource buffer, int light, String group) {
        WavefrontObject m = model();
        if (m == null) {
            return;
        }
        VertexConsumer vc = buffer.getBuffer(RenderType.eyes(texture()));
        m.tessellateOnly(vc, pose, light, 0xFFFFFFFF, group);
    }

    private BaneBladeRender() {
    }
}