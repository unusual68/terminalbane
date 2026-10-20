package com.terminalbane.client.renderer;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.terminalbane.client.BoltColorState;
import org.joml.Matrix4f;

/**
 * 【第31轮修76】顶点级“彩虹消费者”（**照 ArcaneVortex 的 LightningRainbow 思路**：
 * 它家是逐四边形写渐变颜色；我们在**顶点级**接管颜色，只要渲染器用我们包的 buffer，
 * 颜色就 100% 由我们决定，不依赖任何 mixin 钩子）。
 * <p>
 * 规则：
 * <ul>
 *   <li>每写一个顶点前，记下该顶点**本地 Y**（{@link BoltColorState#setVertexY(double)}）；
 *       颜色从它算 ⇒ 沿闪电高度渐变的彩虹（一整道 ≈ 一个色环，同它家“沿闪电渐变”的观感）；</li>
 *   <li>{@code color(...)} 的 r/g/b 换成我们的调色板；**alpha ×2.0**（原版只有 0.3 上下，太暗）后封顶 1.0；</li>
 *   <li>其余调用（uv / overlay / light / normal / endVertex）原样转发 —— 顶点元素顺序与底层完全一致，
 *       不会破坏 BufferBuilder 的元素台账。</li>
 * </ul>
 */
public final class RainbowVertexConsumer implements VertexConsumer {

    /** 亮度倍率。 */
    private static final float BRIGHT = 2.0F;
    private final VertexConsumer delegate;

    public RainbowVertexConsumer(VertexConsumer delegate) {
        this.delegate = delegate;
    }

    // ---------- 顶点：顺手记录 Y ----------

    @Override
    public VertexConsumer vertex(double x, double y, double z) {
        setY(y);
        delegate.vertex(x, y, z);
        return this;
    }

    // 注：接口里没有 vertex(float,float,float) 三参版（只有 double 版 / Matrix4f 版 / 13 参版），
    // 所以这里不定义它（修76 编译修正）。

    @Override
    public VertexConsumer vertex(Matrix4f matrix, float x, float y, float z) {
        setY(y);
        delegate.vertex(matrix, x, y, z);
        return this;
    }

    @Override
    public void vertex(float x, float y, float z, float r, float g, float b, float a,
                       float u, float v, int overlay, int light,
                       float nx, float ny, float nz) {
        setY(y);
        int[] c = pick();
        float a2 = boost(a);
        if (c == null) {
            delegate.vertex(x, y, z, r, g, b, a2, u, v, overlay, light, nx, ny, nz);
        } else {
            delegate.vertex(x, y, z, c[0] / 255.0F, c[1] / 255.0F, c[2] / 255.0F, a2, u, v, overlay, light, nx, ny, nz);
        }
    }

    // ---------- 颜色：截胡 ----------

    @Override
    public VertexConsumer color(int r, int g, int b, int a) {
        int[] c = pick();
        int a2 = Math.round(boost(a / 255.0F) * 255.0F);
        if (c == null) {
            delegate.color(r, g, b, a2);
        } else {
            delegate.color(c[0], c[1], c[2], a2);
        }
        return this;
    }

    @Override
    public VertexConsumer color(float r, float g, float b, float a) {
        int[] c = pick();
        float a2 = boost(a);
        if (c == null) {
            delegate.color(r, g, b, a2);
        } else {
            delegate.color(c[0] / 255.0F, c[1] / 255.0F, c[2] / 255.0F, a2);
        }
        return this;
    }

    // ---------- 其余：原样转发 ----------

    @Override
    public VertexConsumer uv(float u, float v) {
        delegate.uv(u, v);
        return this;
    }

    @Override
    public VertexConsumer overlayCoords(int u, int v) {
        delegate.overlayCoords(u, v);
        return this;
    }

    @Override
    public VertexConsumer uv2(int u, int v) {
        delegate.uv2(u, v);
        return this;
    }

    @Override
    public VertexConsumer normal(float x, float y, float z) {
        delegate.normal(x, y, z);
        return this;
    }

    @Override
    public void endVertex() {
        delegate.endVertex();
    }

    @Override
    public void defaultColor(int r, int g, int b, int a) {
        delegate.defaultColor(r, g, b, a);
    }

    @Override
    public void unsetDefaultColor() {
        delegate.unsetDefaultColor();
    }

    // ---------- 内部 ----------

    private static void setY(double y) {
        try {
            BoltColorState.setVertexY(y);
        } catch (Throwable ignored) {
        }
    }

    /** 当前顶点该用的颜色；不在“我方闪电渲染中” → null（保持原色）。 */
    private static int[] pick() {
        try {
            if (!BoltColorState.active()) {
                return null;
            }
            return BoltColorState.colorForVertex();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** alpha 放大（更亮）。 */
    private static float boost(float a) {
        try {
            if (!BoltColorState.active()) {
                return a;
            }
            float v = a * BRIGHT;
            if (v < 0.3F) {
                v = 0.3F;
            }
            if (v > 1.0F) {
                v = 1.0F;
            }
            return v;
        } catch (Throwable ignored) {
            return a;
        }
    }
}
