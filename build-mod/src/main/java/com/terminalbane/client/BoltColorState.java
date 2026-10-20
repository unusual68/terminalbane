package com.terminalbane.client;

/**
 * 【第31轮修74 / 修76】闪电配色状态（仿 ArcaneVortex 的 {@code useType} 选色）。
 * <p>
 * 修76 升级：从“逐次调用递增色相”改为**按顶点位置取色** —— 顶点包装器
 * （{@code com.terminalbane.client.renderer.RainbowVertexConsumer}）每写一个顶点前，
 * 把该顶点的本地 Y 通过 {@link #setVertexY(double)} 告诉本类；颜色沿闪电高度变化，
 * 一整道闪电刚好走完一个色环（和它家“沿闪电渐变”的观感一致，
 * 也避免因“谁调用了多少次”而漂移）。
 * <p>
 * 配色（useType）：0=主题色、1=青白、2=紫罗兰、3=**彩虹**。
 */
public final class BoltColorState {
    /** 是否正在绘制“我方自定义闪电”。 */
    private static boolean active;
    /** 当前这道闪电的配色类型。 */
    private static int useType;
    /** 调用计数（保留：兜底/调试用）。 */
    private static int tick;
    /** 【修76】当前正在写的顶点本地 Y（沿高度渐变用）。 */
    private static double vertexY;

    private BoltColorState() {
    }

    public static void begin(int type) {
        active = true;
        useType = type;
        tick = 0;
        vertexY = 0.0D;
    }

    public static void end() {
        active = false;
        tick = 0;
        vertexY = 0.0D;
    }

    public static boolean active() {
        return active;
    }

    /** 【修76】渲染器每写一个顶点前告知“该顶点的本地 Y”（沿闪电高度渐变）。 */
    public static void setVertexY(double y) {
        vertexY = y;
    }

    /** 兼容旧调用（mixin 双保险仍会问它）：等价于 {@link #colorForVertex()}。 */
    public static int[] nextRgb() {
        return colorForVertex();
    }

    /** 当前顶点该用的颜色；{@code null} = 不改（保持传进来的值）。 */
    public static int[] colorForVertex() {
        tick++;
        switch (useType) {
            case 1:
                return new int[]{225, 245, 255};
            case 2:
                return new int[]{190, 150, 255};
            case 3:
                return rainbowByY();
            case 0:
            default:
                int[] theme = null;
                try {
                    theme = ColoredBolts.rgb();
                } catch (Throwable ignored) {
                }
                if (theme != null) {
                    return theme;
                }
                return new int[]{225, 245, 255};
        }
    }

    /**
     * 【修76】沿闪电高度的彩虹：每 1 个本地单位 ≈ 3° 色相。
     * 原版闪电几何高约 16~128 单位（自下而上 8 段 ×16），一整道刚好 ≈ 一个完整色环。
     */
    private static int[] rainbowByY() {
        double h = (vertexY * 3.0D) % 360.0D;
        if (h < 0.0D) {
            h += 360.0D;
        }
        return hsb((float) (h / 360.0D), 0.62F, 1.0F);
    }

    /** 简易 HSB→RGB（0..1 → 0..255；不依赖 java.awt）。 */
    private static int[] hsb(float h, float s, float v) {
        float r;
        float g;
        float b;
        int i = (int) (h * 6.0F);
        float f = h * 6.0F - i;
        float p = v * (1.0F - s);
        float q = v * (1.0F - f * s);
        float t = v * (1.0F - (1.0F - f) * s);
        switch (i % 6) {
            case 0:
                r = v;
                g = t;
                b = p;
                break;
            case 1:
                r = q;
                g = v;
                b = p;
                break;
            case 2:
                r = p;
                g = v;
                b = t;
                break;
            case 3:
                r = p;
                g = q;
                b = v;
                break;
            case 4:
                r = t;
                g = p;
                b = v;
                break;
            default:
                r = v;
                g = p;
                b = q;
                break;
        }
        return new int[]{(int) (r * 255.0F), (int) (g * 255.0F), (int) (b * 255.0F)};
    }
}