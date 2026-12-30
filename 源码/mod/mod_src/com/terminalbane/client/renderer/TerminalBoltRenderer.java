package com.terminalbane.client.renderer;

import com.terminalbane.core.TrustedClock;
import com.mojang.blaze3d.vertex.PoseStack;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.client.BoltColorState;
import com.terminalbane.entity.TerminalBolt;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LightningBoltRenderer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.terminalbane.client.cosmic.BaneCosmicShaders;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import org.joml.Matrix4f;

/**
 * 【第31轮修74 / 修76】「元设定权柄」闪电的专属渲染器 —— 渲染路径完全向 外部模组 对齐：
 * <ul>
 *   <li>几何：原版 {@link LightningBoltRenderer}（形状与原版一致，它家也是同一套形状算法）；</li>
 *   <li>颜色：**不再依赖 mixin 染色钩子** —— 把 buffer 包成 {@link RainbowBufferSource}
 *       （内层 {@link RainbowVertexConsumer}），从源头接管每个顶点的颜色
 *       （沿闪电高度渐变彩虹，等价它家 {@code quadWithGradient} 的观感）；</li>
 *   <li>亮度：alpha ×2.0（原版只有 0.3 上下 —— 用户反馈“闪电还是不明显”）。</li>
 * </ul>
 * 配色由 {@link BoltColorState}（useType：0 主题 / 1 青白 / 2 紫罗兰 / 3 彩虹）驱动。
 */
public class TerminalBoltRenderer extends EntityRenderer<TerminalBolt> {

    /** 【修76】前几次渲染留痕（日志验收用）。 */
    private static final java.util.concurrent.atomic.AtomicInteger LOG_LEFT =
            new java.util.concurrent.atomic.AtomicInteger(5);
    /** 原版闪电渲染器：只借它的几何/光照/朝向处理。 */
    private final LightningBoltRenderer delegate;

    public TerminalBoltRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.delegate = new LightningBoltRenderer(context);
        // 【第32轮修138】预加载闪电 shader 的全白纹理（避免首次渲染时才懒加载 / 缺失回退到紫黑格）。
        try {
            net.minecraft.client.Minecraft.getInstance().getTextureManager().getTexture(BaneCosmicShaders.BOLT_WHITE);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void render(TerminalBolt bolt, float yaw, float partial, PoseStack pose,
                       MultiBufferSource buffer, int light) {
        boolean began = false;
        int useType = 0;
        try {
            useType = bolt == null ? 0 : bolt.getUseType();
        } catch (Throwable ignored) {
        }
        // 【第32轮修138】"抄闪电着色器"：3=动态彩虹 / 4=金色 → 走对手模组同款 shader（几何 + 着色照抄）。
        try {
            if (bolt != null && (useType == 3 || useType == 4)
                    && renderWithShader(bolt, pose, buffer, light, useType == 4)) {
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            // 把本道闪电的配色挂到渲染线程状态上（顶点包装器会读它）
            BoltColorState.begin(useType);
            began = true;
            if (LOG_LEFT.getAndDecrement() > 0) {
                TerminalBaneMod.LOGGER.info(
                        "[TerminalBane] 闪电渲染（旧路径）：useType={} | 顶点消费者=Rainbow | 亮度×2.0",
                        useType);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (bolt != null) {
                // 【第31轮修76】把 buffer 包一层：顶点级接管颜色（不依赖 mixin 染色钩子）
                delegate.render(bolt, yaw, partial, pose, new RainbowBufferSource(buffer), light);
            }
        } catch (Throwable ignored) {
        } finally {
            if (began) {
                try {
                    BoltColorState.end();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------ 【第32轮修138】"抄闪电着色器"：照抄对手模组 RainbowLightingRenderer / GoldLightingRenderer

    /** 用 shader 渲染（照抄对手模组的几何：8 段折线 × 4 层 × 3 分支；颜色由 fsh 与顶点色融合）。 */
    private boolean renderWithShader(TerminalBolt bolt, PoseStack pose, MultiBufferSource buffer, int light, boolean gold) {
        RenderType type = gold ? BaneCosmicShaders.boltGold() : BaneCosmicShaders.boltRainbow();
        if (type == null) {
            return false; // shader 未就绪 → 退回旧路径（原版几何 + 顶点染色）
        }
        try {
            drawBoltGeometry(bolt, pose, buffer.getBuffer(type));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 照抄对手模组的闪电几何（逐行对照 RainbowLightingRenderer#render 与 renderQuad）。 */
    private void drawBoltGeometry(TerminalBolt bolt, PoseStack pose, VertexConsumer consumer) {
        float[] xOffsets = new float[8];
        float[] zOffsets = new float[8];
        float x = 0.0F;
        float z = 0.0F;
        RandomSource random = RandomSource.create(bolt.seed);
        for (int i = 7; i >= 0; --i) {
            xOffsets[i] = x;
            zOffsets[i] = z;
            x += (float) (random.nextInt(11) - 5);
            z += (float) (random.nextInt(11) - 5);
        }
        Matrix4f matrix = pose.last().pose();
        float timeOffset = (float) (TrustedClock.monoMillis() % 20000L) / 2000.0F;
        float brightnessScale = (float) (0.22D + 0.65D * (1.0D - (double) (bolt.level().getSkyDarken() / 12000.0F)));
        float pulse = (float) (Math.sin((double) TrustedClock.monoMillis() / 200.0D) * 0.15D + 0.85D);
        pulse *= brightnessScale;
        for (int layer = 0; layer < 4; ++layer) {
            RandomSource layerRandom = RandomSource.create(bolt.seed);
            for (int branch = 0; branch < 3; ++branch) {
                int endSegment = 7;
                int startSegment = 0;
                if (branch > 0) {
                    endSegment = 7 - branch;
                    startSegment = endSegment - 2;
                }
                float prevX = xOffsets[endSegment] - x;
                float prevZ = zOffsets[endSegment] - z;
                for (int segment = endSegment; segment >= startSegment; --segment) {
                    float currentX = prevX;
                    float currentZ = prevZ;
                    if (branch == 0) {
                        prevX += (float) (layerRandom.nextInt(11) - 5);
                        prevZ += (float) (layerRandom.nextInt(11) - 5);
                    } else {
                        prevX += (float) (layerRandom.nextInt(31) - 15);
                        prevZ += (float) (layerRandom.nextInt(31) - 15);
                    }
                    float width1 = 0.1F + (float) layer * 0.2F;
                    if (branch == 0) {
                        width1 *= (float) segment * 0.1F + 1.0F;
                    }
                    float width2 = 0.1F + (float) layer * 0.2F;
                    if (branch == 0) {
                        width2 *= ((float) segment - 1.0F) * 0.1F + 1.0F;
                    }
                    float layerHueOffset = (float) layer * 0.08F;
                    float baseHue = timeOffset + (float) segment / 8.0F + (float) branch * 0.05F + layerHueOffset;
                    float hue2 = baseHue + 0.125F;
                    this.renderQuad(matrix, consumer, prevX, prevZ, segment, currentX, currentZ, width1, width2, false, false, true, false, baseHue, hue2, layer, pulse);
                    this.renderQuad(matrix, consumer, prevX, prevZ, segment, currentX, currentZ, width1, width2, true, false, true, true, baseHue, hue2, layer, pulse);
                    this.renderQuad(matrix, consumer, prevX, prevZ, segment, currentX, currentZ, width1, width2, true, true, false, true, baseHue, hue2, layer, pulse);
                    this.renderQuad(matrix, consumer, prevX, prevZ, segment, currentX, currentZ, width1, width2, false, true, false, false, baseHue, hue2, layer, pulse);
                }
            }
        }
    }

    /** 照抄对手模组的 renderQuad（四朝向面片；顶点色 = HSV 渐变，供 fsh 的 vertexColor 调制）。 */
    private void renderQuad(Matrix4f matrix, VertexConsumer consumer,
                            float x1, float z1, int y, float x2, float z2,
                            float width1, float width2,
                            boolean flipX1, boolean flipZ1, boolean flipX2, boolean flipZ2,
                            float hue1, float hue2, int layer, float pulse) {
        float innerFactor = 1.0F - (float) layer / 4.0F;
        float saturation = 0.6F + (float) layer * 0.15F;
        float brightness = (1.0F + innerFactor * 0.5F) * pulse;
        float alpha = 0.9F - (float) layer * 0.15F;
        float[] rgb1 = hsvToRgb(hue1, saturation, Math.min(brightness, 1.0F));
        float[] rgb2 = hsvToRgb(hue2, saturation, Math.min(brightness, 1.0F));
        if (layer == 0) {
            float whiteBoost = 0.4F;
            for (int i = 0; i < 3; ++i) {
                rgb1[i] = Math.min(1.0F, rgb1[i] + whiteBoost);
                rgb2[i] = Math.min(1.0F, rgb2[i] + whiteBoost);
            }
        }
        float u = 0.0F;
        float v = 0.0F;
        int overlay = net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY;
        int light = 240;
        float nx = 0.0F;
        float ny = 1.0F;
        float nz = 0.0F;
        consumer.vertex(matrix, x1 + (flipX1 ? width2 : -width2), (float) y * 16.0F, z1 + (flipZ1 ? width2 : -width2)).color(rgb1[0], rgb1[1], rgb1[2], alpha).uv(u, v).overlayCoords(overlay).uv2(light).normal(nx, ny, nz).endVertex();
        consumer.vertex(matrix, x2 + (flipX1 ? width1 : -width1), (float) (y + 1) * 16.0F, z2 + (flipZ1 ? width1 : -width1)).color(rgb2[0], rgb2[1], rgb2[2], alpha).uv(u, v).overlayCoords(overlay).uv2(light).normal(nx, ny, nz).endVertex();
        consumer.vertex(matrix, x2 + (flipX2 ? width1 : -width1), (float) (y + 1) * 16.0F, z2 + (flipZ2 ? width1 : -width1)).color(rgb2[0], rgb2[1], rgb2[2], alpha).uv(u, v).overlayCoords(overlay).uv2(light).normal(nx, ny, nz).endVertex();
        consumer.vertex(matrix, x1 + (flipX2 ? width2 : -width2), (float) y * 16.0F, z1 + (flipZ2 ? width2 : -width2)).color(rgb1[0], rgb1[1], rgb1[2], alpha).uv(u, v).overlayCoords(overlay).uv2(light).normal(nx, ny, nz).endVertex();
    }

    /** 照抄对手模组的 hsvToRgb。 */
    private static float[] hsvToRgb(float h, float s, float v) {
        float b;
        float g;
        float r;
        h -= (float) Math.floor(h);
        if (h < 0.0F) {
            h += 1.0F;
        }
        float c = v * s;
        float h6 = h * 6.0F;
        float xx = c * (1.0F - Math.abs(h6 % 2.0F - 1.0F));
        float m = v - c;
        if (h6 < 1.0F) {
            r = c;
            g = xx;
            b = 0.0F;
        } else if (h6 < 2.0F) {
            r = xx;
            g = c;
            b = 0.0F;
        } else if (h6 < 3.0F) {
            r = 0.0F;
            g = c;
            b = xx;
        } else if (h6 < 4.0F) {
            r = 0.0F;
            g = xx;
            b = c;
        } else if (h6 < 5.0F) {
            r = xx;
            g = 0.0F;
            b = c;
        } else {
            r = c;
            g = 0.0F;
            b = xx;
        }
        return new float[]{Math.min(1.0F, Math.max(0.0F, r + m)),
                Math.min(1.0F, Math.max(0.0F, g + m)),
                Math.min(1.0F, Math.max(0.0F, b + m))};
    }

    @Override
    public ResourceLocation getTextureLocation(TerminalBolt bolt) {
        try {
            return delegate.getTextureLocation(bolt);
        } catch (Throwable ignored) {
            return net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS;
        }
    }
}