package com.terminalbane.client.ui;

/**
 * 「元设定权柄」UI 升级 —— 颜色工具（第29轮，参考 Secret 4.1 的 {@code ui/ColorHelper} + {@code util/ColorUtils}）。
 * <p>
 * 全部为纯计算，不碰渲染管线。颜色一律 ARGB int（{@code A<<24|R<<16|G<<8|B}）。
 */
public final class ColorHelper {

    private ColorHelper() {
    }

    public static int argb(int a, int r, int g, int b) {
        return (clamp(a) << 24) | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
    }

    public static int rgb(int r, int g, int b) {
        return argb(255, r, g, b);
    }

    /** {@code "RRGGBB"} / {@code "AARRGGBB"} / {@code "#RRGGBB"} → ARGB。 */
    public static int fromHex(String hex) {
        try {
            String s = hex.startsWith("#") ? hex.substring(1) : hex;
            long v = Long.parseLong(s, 16);
            if (s.length() <= 6) {
                v |= 0xFF000000L;
            }
            return (int) v;
        } catch (Throwable t) {
            return 0xFFFF00FF;
        }
    }

    public static int alpha(int color) {
        return (color >>> 24) & 0xFF;
    }

    public static int red(int color) {
        return (color >> 16) & 0xFF;
    }

    public static int green(int color) {
        return (color >> 8) & 0xFF;
    }

    public static int blue(int color) {
        return color & 0xFF;
    }

    /** 换透明度（保留 RGB）。 */
    public static int withAlpha(int color, int a) {
        return (color & 0x00FFFFFF) | (clamp(a) << 24);
    }

    /** 按比例乘透明度（0..1）。 */
    public static int mulAlpha(int color, float factor) {
        return withAlpha(color, (int) (alpha(color) * Math.max(0.0F, Math.min(1.0F, factor))));
    }

    /** 线性插值（t=0 → c1，t=1 → c2）。 */
    public static int lerp(int c1, int c2, float t) {
        float f = Math.max(0.0F, Math.min(1.0F, t));
        int a = (int) (alpha(c1) + (alpha(c2) - alpha(c1)) * f);
        int r = (int) (red(c1) + (red(c2) - red(c1)) * f);
        int g = (int) (green(c1) + (green(c2) - green(c1)) * f);
        int b = (int) (blue(c1) + (blue(c2) - blue(c1)) * f);
        return argb(a, r, g, b);
    }

    /** HSV → ARGB（h/s/v 均为 0..1）。 */
    public static int hsv(float h, float s, float v) {
        float hh = (h % 1.0F + 1.0F) % 1.0F * 6.0F;
        int i = (int) hh;
        float f = hh - i;
        float p = v * (1.0F - s);
        float q = v * (1.0F - s * f);
        float t = v * (1.0F - s * (1.0F - f));
        float r;
        float g;
        float b;
        switch (i % 6) {
            case 0 -> {
                r = v;
                g = t;
                b = p;
            }
            case 1 -> {
                r = q;
                g = v;
                b = p;
            }
            case 2 -> {
                r = p;
                g = v;
                b = t;
            }
            case 3 -> {
                r = p;
                g = q;
                b = v;
            }
            case 4 -> {
                r = t;
                g = p;
                b = v;
            }
            default -> {
                r = v;
                g = p;
                b = q;
            }
        }
        return rgb((int) (r * 255.0F), (int) (g * 255.0F), (int) (b * 255.0F));
    }

    /** 彩虹色：{@code progress} 0..1 环绕一周。 */
    public static int rainbow(float progress, float saturation, float brightness) {
        return hsv(progress, saturation, brightness);
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}