package com.terminalbane.client.renderer;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

/**
 * 【第31轮修76】把最外层的 {@link MultiBufferSource} 包一层：
 * 每个 {@link RenderType} 的 buffer 都换成 {@link RainbowVertexConsumer}，
 * 于是**整条渲染路径上写出的每个顶点颜色**都经过我们（不依赖 mixin）。
 * <p>
 * 照 ArcaneVortex 的做法对照：它家是 {@code RainbowLightningRender} 里自建几何 +
 * 自写颜色；我们几何借原版、颜色在 buffer 层接管 —— 效果等价，且更抗版本变化。
 */
public final class RainbowBufferSource implements MultiBufferSource {

    private final MultiBufferSource delegate;

    public RainbowBufferSource(MultiBufferSource delegate) {
        this.delegate = delegate;
    }

    @Override
    public VertexConsumer getBuffer(RenderType type) {
        return new RainbowVertexConsumer(delegate.getBuffer(type));
    }
}