/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.client.renderer;

import com.hnhn.hmb.happy_moon_beach.entity.RainbowLightningEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.awt.Color;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LightningBoltRenderer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LightningBolt;
import org.joml.Matrix4f;

public final class RainbowLightningRenderer
extends LightningBoltRenderer {
    public RainbowLightningRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    public final void m_7392_(LightningBolt lightningBolt, float f, float f2, PoseStack poseStack, MultiBufferSource multiBufferSource, int n) {
        Object object;
        if (lightningBolt instanceof RainbowLightningEntity) {
            object = (RainbowLightningEntity)lightningBolt;
            if (object.flashes < 0) {
                object.m_146870_();
            }
        }
        object = new float[8];
        float[] fArray = new float[8];
        float f3 = 0.0f;
        float f4 = 0.0f;
        long l = lightningBolt.f_20859_;
        RandomSource randomSource = RandomSource.m_216335_((long)l);
        for (int i = 7; i >= 0; --i) {
            object[i] = (RainbowLightningEntity)f3;
            fArray[i] = f4;
            f3 += (float)(randomSource.m_188503_(11) - 5);
            f4 += (float)(randomSource.m_188503_(11) - 5);
        }
        VertexConsumer vertexConsumer = multiBufferSource.m_6299_(RenderType.m_110502_());
        Matrix4f matrix4f = poseStack.m_85850_().m_252922_();
        for (int i = 0; i < 4; ++i) {
            RandomSource randomSource2 = RandomSource.m_216335_((long)l);
            for (int j = 0; j < 3; ++j) {
                int n2 = 7;
                int n3 = 0;
                if (j > 0) {
                    n2 = 7 - j;
                }
                if (j > 0) {
                    n3 = n2 - 2;
                }
                reference var21_21 = object[n2] - f3;
                float f5 = fArray[n2] - f4;
                for (int k = n2; k >= n3; --k) {
                    reference var24_24 = var21_21;
                    float f6 = f5;
                    if (j == 0) {
                        var21_21 += (float)(randomSource2.m_188503_(11) - 5);
                        f5 += (float)(randomSource2.m_188503_(11) - 5);
                    } else {
                        var21_21 += (float)(randomSource2.m_188503_(31) - 15);
                        f5 += (float)(randomSource2.m_188503_(31) - 15);
                    }
                    float f7 = 0.1f + (float)i * 0.2f;
                    if (j == 0) {
                        f7 *= (float)k * 0.1f + 1.0f;
                    }
                    float f8 = 0.1f + (float)i * 0.2f;
                    if (j == 0) {
                        f8 *= ((float)k - 1.0f) * 0.1f + 1.0f;
                    }
                    this.quad(matrix4f, vertexConsumer, (float)var21_21, f5, k, (float)var24_24, f6, 0.45f, 0.45f, 0.5f, f7, f8, false, false, true, false, l);
                    this.quad(matrix4f, vertexConsumer, (float)var21_21, f5, k, (float)var24_24, f6, 0.45f, 0.45f, 0.5f, f7, f8, true, false, true, true, l);
                    this.quad(matrix4f, vertexConsumer, (float)var21_21, f5, k, (float)var24_24, f6, 0.45f, 0.45f, 0.5f, f7, f8, true, true, false, true, l);
                    this.quad(matrix4f, vertexConsumer, (float)var21_21, f5, k, (float)var24_24, f6, 0.45f, 0.45f, 0.5f, f7, f8, false, true, false, false, l);
                }
            }
        }
    }

    private final void quad(Matrix4f matrix4f, VertexConsumer vertexConsumer, float f, float f2, int n, float f3, float f4, float f5, float f6, float f7, float f8, float f9, boolean bl, boolean bl2, boolean bl3, boolean bl4, long l) {
        float f10;
        float f11;
        long l2 = System.currentTimeMillis();
        float f12 = (float)(l % 1000L) / 1000.0f;
        int n2 = Color.HSBtoRGB(f11, f10, switch ((int)(l2 / 1500L) % 5) {
            case 0 -> {
                f11 = ((float)(l2 % 1000L) / 1000.0f + f12) % 1.0f;
                f10 = 0.8f;
                yield 1.0f;
            }
            case 1 -> {
                f11 = ((float)(l2 % 2000L) / 2000.0f + f12) % 1.0f;
                f10 = 0.75f;
                yield 0.88f;
            }
            case 2 -> {
                f11 = ((float)(l2 % 800L) / 800.0f + f12) % 1.0f;
                f10 = 1.0f;
                yield 1.0f;
            }
            case 3 -> {
                f11 = ((float)(l2 % 1600L) / 1600.0f + f12) % 1.0f;
                f10 = 1.0f;
                yield 1.0f;
            }
            default -> {
                float var25_23 = 0.6f + 0.4f * (float)Math.sin((double)l2 / 150.0);
                f11 = ((float)(l2 % 1500L) / 1500.0f + f12 + 0.5f) % 1.0f;
                f10 = 1.0f;
                yield var25_23;
            }
        });
        float f13 = (float)(n2 >> 16 & 0xFF) / 255.0f;
        float f14 = (float)(n2 >> 8 & 0xFF) / 255.0f;
        float f15 = (float)(n2 & 0xFF) / 255.0f;
        float f16 = 1.0f;
        vertexConsumer.m_252986_(matrix4f, f + (bl ? f9 : -f9), (float)(n * 16), f2 + (bl2 ? f9 : -f9)).m_85950_(f13, f14, f15, f16).m_5752_();
        vertexConsumer.m_252986_(matrix4f, f3 + (bl ? f8 : -f8), (float)((n + 1) * 16), f4 + (bl2 ? f8 : -f8)).m_85950_(f13, f14, f15, f16).m_5752_();
        vertexConsumer.m_252986_(matrix4f, f3 + (bl3 ? f8 : -f8), (float)((n + 1) * 16), f4 + (bl4 ? f8 : -f8)).m_85950_(f13, f14, f15, f16).m_5752_();
        vertexConsumer.m_252986_(matrix4f, f + (bl3 ? f9 : -f9), (float)(n * 16), f2 + (bl4 ? f9 : -f9)).m_85950_(f13, f14, f15, f16).m_5752_();
    }
}

