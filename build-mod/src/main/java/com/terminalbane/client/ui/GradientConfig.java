package com.terminalbane.client.ui;

import com.terminalbane.core.TrustedClock;
import java.util.List;

/**
 * 「元设定权柄」UI 升级 —— 渐变配置（第29轮，参考 Secret 4.1 的 {@code ui/GradientConfig}）。
 * <p>
 * 一组颜色 + 速度 + 类型（横/竖/径向/流动/沿边框环绕）+ 方向。
 * {@link #getColorAt(float, long)} 会按 {@code type} 自动加上**时间偏移** → 就是"流动的彩虹"。
 */
public final class GradientConfig {

    /** 渐变类型（与 Secret 一致的五种）。 */
    public enum GradientType {
        /** 沿 X 轴。 */
        HORIZONTAL,
        /** 沿 Y 轴。 */
        VERTICAL,
        /** 以中心为圆心的径向。 */
        RADIAL,
        /** 横向 + 随时间流动。 */
        ANIMATED,
        /** 沿矩形周长环绕 + 随时间流动（用于动画描边）。 */
        BORDER_CIRCULAR
    }

    private final int[] colors;
    private final float speed;
    private final GradientType type;
    private final boolean clockwise;

    public GradientConfig(List<Integer> colors, float speed, GradientType type) {
        this(colors, speed, type, true);
    }

    public GradientConfig(List<Integer> colors, float speed, GradientType type, boolean clockwise) {
        this.colors = new int[colors.size()];
        for (int i = 0; i < this.colors.length; i++) {
            this.colors[i] = colors.get(i);
        }
        this.speed = speed <= 0.0F ? 1.0F : speed;
        this.type = type == null ? GradientType.HORIZONTAL : type;
        this.clockwise = clockwise;
    }

    /** 单色渐变（用于"纯色"面板）。 */
    public static GradientConfig solid(int color) {
        return new GradientConfig(List.of(color, color), 1.0F, GradientType.HORIZONTAL);
    }

    public GradientType getType() {
        return type;
    }

    public float getSpeed() {
        return speed;
    }

    public boolean isClockwise() {
        return clockwise;
    }

    public boolean isAnimated() {
        return type == GradientType.ANIMATED || type == GradientType.BORDER_CIRCULAR;
    }

    /** 取某个进度（0..1）处的颜色；{@code time} 用 {@code TrustedClock.monoMillis()}。 */
    public int getColorAt(float progress, long time) {
        if (colors.length == 0) {
            return 0xFFFFFFFF;
        }
        if (colors.length == 1) {
            return colors[0];
        }
        float offset = 0.0F;
        if (isAnimated()) {
            float period = 4000.0F / speed;
            offset = (time % (long) period) / period;
            if (!clockwise) {
                offset = -offset;
            }
        }
        float p = (progress + offset) % 1.0F;
        if (p < 0.0F) {
            p += 1.0F;
        }
        float scaled = p * colors.length;
        int i1 = ((int) scaled) % colors.length;
        int i2 = (i1 + 1) % colors.length;
        return ColorHelper.lerp(colors[i1], colors[i2], scaled - (int) scaled);
    }
}