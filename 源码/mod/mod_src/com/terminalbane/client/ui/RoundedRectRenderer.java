package com.terminalbane.client.ui;

import com.terminalbane.core.TrustedClock;
import net.minecraft.client.gui.GuiGraphics;

import com.terminalbane.core.BaneConfig;

/**
 * 「元设定权柄」UI 升级 —— 圆角矩形渲染器（第29轮，参考通用实现中的 {@code ui/RoundedRectRenderer}）。
 * <p>
 * 参考实现 用 {@code Tesselator + BufferBuilder} 手搓三角形；这里改成**逐扫描线 {@code GuiGraphics.fill}**
 * 的实现 —— 效果同为"圆角 + 渐变 + 沿周长流动的描边"，但**不碰渲染管线/缓冲/自定义 shader**，
 * 在手机（FCL + MobileGlues）上最稳，且不受 GL 翻译层影响。
 */
public final class RoundedRectRenderer {

    /** 横向渐变被切成几段（越大越平滑、fill 调用越多）。 */
    private static final int STRIPES = 4;

    private RoundedRectRenderer() {
    }

    // ------------------------------------------------------------------ 填充

    /** 统一圆角的圆角矩形填充。 */
    public static void fillRounded(GuiGraphics g, float x, float y, float w, float h, float radius,
                                   GradientConfig gradient, int fallbackColor) {
        fillRounded(g, x, y, w, h, radius, radius, radius, radius, gradient, fallbackColor);
    }

    /**
     * 四角独立圆角的填充（tl/tr/br/bl = 左上/右上/右下/左下）。
     * 渐变按 {@code gradient.getType()} 取色（HORIZONTAL/ANIMATED 走横向、
     * VERTICAL 走纵向、RADIAL 走中心距离、BORDER_CIRCULAR 在填充里退化为横向流动）。
     */
    public static void fillRounded(GuiGraphics g, float x, float y, float w, float h,
                                   float tl, float tr, float br, float bl,
                                   GradientConfig gradient, int fallbackColor) {
        if (w <= 0.0F || h <= 0.0F) {
            return;
        }
        // 【第32轮修86】流畅模式：有可用的纯色底板时，渐变一律退化成纯色（少几十~几百次 fill/帧）
        if (BaneConfig.uiSmooth && gradient != null && (fallbackColor >>> 24) != 0) {
            gradient = null;
        }
        long time = TrustedClock.monoMillis();
        float maxR = Math.min(w, h) / 2.0F;
        tl = Math.min(tl, maxR);
        tr = Math.min(tr, maxR);
        br = Math.min(br, maxR);
        bl = Math.min(bl, maxR);
        int ih = (int) Math.ceil(h);
        if (gradient == null) {
            int r = Math.round(tl);
            if (tl == tr && tr == br && br == bl && r > 1 && 3 + 4 * r < ih) {
                // 原阶梯路径按 floor 起点 / ceil 宽度取整，不能和普通扫描线混用。
                int xi = (int) Math.floor(x);
                int yi = (int) Math.floor(y);
                int wi = (int) Math.ceil(w);
                g.fill(xi, yi + r, xi + wi, yi + ih - r, fallbackColor);
                for (int i = 0; i < r; i++) {
                    float d = r - i - 0.5F;
                    int inset = (int) Math.round(r - Math.sqrt(Math.max(0.0F, r * r - d * d)));
                    int top = yi + i;
                    int bottom = yi + ih - 1 - i;
                    // 左右角与中央相接，可合成整行。极窄矩形仍保留原来的重叠次数。
                    if (inset < r && wi >= 2 * r) {
                        g.fill(xi + inset, top, xi + wi - inset, top + 1, fallbackColor);
                        g.fill(xi + inset, bottom, xi + wi - inset, bottom + 1, fallbackColor);
                    } else {
                        int ww = Math.max(1, r - inset);
                        for (int row = 0; row < 2; row++) {
                            int yy = row == 0 ? top : bottom;
                            g.fill(xi + r, yy, xi + wi - r, yy + 1, fallbackColor);
                            g.fill(xi + inset, yy, xi + inset + ww, yy + 1, fallbackColor);
                            g.fill(xi + wi - inset - ww, yy, xi + wi - inset, yy + 1, fallbackColor);
                        }
                    }
                }
            } else {
                fillSolidRows(g, x, y, w, h, tl, tr, br, bl, ih, fallbackColor);
            }
            return;
        }
        boolean horizontal = gradient.getType() == GradientConfig.GradientType.HORIZONTAL
                || gradient.getType() == GradientConfig.GradientType.ANIMATED;
        for (int dy = 0; dy < ih; dy++) {
            float insetLeft = inset(dy, h, tl, bl);
            float insetRight = inset(dy, h, tr, br);
            float left = x + insetLeft;
            float right = x + w - insetRight;
            if (right <= left) {
                continue;
            }
            int rowY = (int) (y + dy);
            if (horizontal) {
                int stripes = Math.max(1, Math.min(STRIPES, (int) ((right - left) / 6.0F)));
                float cell = (right - left) / stripes;
                for (int s = 0; s < stripes; s++) {
                    float sx = left + cell * s;
                    int color = colorAt(gradient, fallbackColor,
                            progressX(sx, x, w), progressY(rowY, y, h), time);
                    g.fill((int) sx, rowY, (int) (sx + cell + 1.0F), rowY + 1, color);
                }
            } else {
                int color = colorAt(gradient, fallbackColor,
                        progressX((left + right) / 2.0F, x, w), progressY(rowY, y, h), time);
                g.fill((int) left, rowY, (int) right, rowY + 1, color);
            }
        }
    }

    // 只合并像素边界完全相同且纵向连续的纯色行。负坐标截断可能产生重复行，
    // 此时必须单独绘制，才能保留半透明颜色原来的叠加次数。
    private static void fillSolidRows(GuiGraphics g, float x, float y, float w, float h,
                                      float tl, float tr, float br, float bl, int ih, int color) {
        int x0 = 0, x1 = 0, start = 0, end = 0;
        boolean pending = false;
        for (int dy = 0; dy < ih; dy++) {
            float left = x + inset(dy, h, tl, bl);
            float right = x + w - inset(dy, h, tr, br);
            if (right <= left) continue;
            int row = (int) (y + dy);
            int a = (int) left;
            int b = (int) (left + (right - left) + 1.0F); // 原单条 stripe 的右边界
            if (!pending || row != end || a != x0 || b != x1) {
                if (pending) g.fill(x0, start, x1, end, color);
                x0 = a;
                x1 = b;
                start = row;
                pending = true;
            }
            end = row + 1;
        }
        if (pending) g.fill(x0, start, x1, end, color);
    }

    // ------------------------------------------------------------------ 描边

    /** 统一圆角的圆角描边（沿周长取样，每点一个 2×2 方块 → 可做成流动彩虹）。 */
    public static void borderRounded(GuiGraphics g, float x, float y, float w, float h, float radius,
                                     GradientConfig gradient, int fallbackColor, int thickness) {
        borderRounded(g, x, y, w, h, radius, radius, radius, radius, gradient, fallbackColor, thickness);
    }

    /** 四角独立圆角的圆角描边。 */
    public static void borderRounded(GuiGraphics g, float x, float y, float w, float h,
                                     float tl, float tr, float br, float bl,
                                     GradientConfig gradient, int fallbackColor, int thickness) {
        if (w <= 0.0F || h <= 0.0F) {
            return;
        }
        // 【第32轮修86】流畅模式：渐变描边 →纯色描边（走 cheapBorder：fill 次数 O(1)，与边长无关）
        if (BaneConfig.uiSmooth && gradient != null && (fallbackColor >>> 24) != 0) {
            gradient = null;
        }
        long time = TrustedClock.monoMillis();
        float maxR = Math.min(w, h) / 2.0F;
        tl = Math.min(tl, maxR);
        tr = Math.min(tr, maxR);
        br = Math.min(br, maxR);
        bl = Math.min(bl, maxR);
        // 第30轮修3（性能）：纯色描边走「4 条长 fill + 4 个小圆弧」的廉价路径
        //（旧实现每条边每 5px 画一个 2×2 方块 —— 全宽面板一次就是三五百次 fill）
        if (gradient == null) {
            cheapBorder(g, x, y, w, h, tl, tr, br, bl, fallbackColor, thickness);
            return;
        }
        int seg = 5; // 直线段采样间距（像素）
        float perimeter = perimeter(w, h, tl, tr, br, bl);
        float walked = 0.0F;
        float arcSegments = Math.max(6.0F, tl + tr + br + bl);
        float arcStep = (float) (Math.PI / 2.0) / arcSegments;

        // 上边（从左圆的右端 → 右圆的左端）
        walked = drawLine(g, x + tl, y, x + w - tr, y, walked, perimeter, gradient, fallbackColor, time, thickness, seg);
        // 右上角
        walked = drawArc(g, x + w - tr, y + tr, tr, -90.0F, 0.0F, arcStep, walked, perimeter, gradient, fallbackColor, time, thickness);
        // 右边
        walked = drawLine(g, x + w, y + tr, x + w, y + h - br, walked, perimeter, gradient, fallbackColor, time, thickness, seg);
        // 右下角
        walked = drawArc(g, x + w - br, y + h - br, br, 0.0F, 90.0F, arcStep, walked, perimeter, gradient, fallbackColor, time, thickness);
        // 下边
        walked = drawLine(g, x + w - br, y + h, x + bl, y + h, walked, perimeter, gradient, fallbackColor, time, thickness, 5);
        // 左下角
        walked = drawArc(g, x + bl, y + h - bl, bl, 90.0F, 180.0F, arcStep, walked, perimeter, gradient, fallbackColor, time, thickness);
        // 左边
        walked = drawLine(g, x, y + h - bl, x, y + tl, walked, perimeter, gradient, fallbackColor, time, thickness, 5);
        // 左上角
        drawArc(g, x + tl, y + tl, tl, 180.0F, 270.0F, arcStep, walked, perimeter, gradient, fallbackColor, time, thickness);
    }

    /** 面板 = 底色渐变 + 流动描边（一行搞定）。 */
    public static void panel(GuiGraphics g, float x, float y, float w, float h, float radius,
                             GradientConfig fill, int fillFallback, GradientConfig border, int borderFallback) {
        fillRounded(g, x, y, w, h, radius, fill, fillFallback);
        borderRounded(g, x, y, w, h, radius, border, borderFallback, 1);
    }

    // ------------------------------------------------------------------ 廉价描边（纯色）

    /** 纯色圆角描边：4 条长 fill + 4 个小圆弧（fill 次数 O(1)，与边长无关）。 */
    private static void cheapBorder(GuiGraphics g, float x, float y, float w, float h,
                                    float tl, float tr, float br, float bl, int color, int thickness) {
        int t = Math.max(1, thickness);
        // 四条直边
        if (w - tl - tr > 0.0F) {
            g.fill((int) (x + tl), (int) y, (int) (x + w - tr), (int) y + t, color);
            g.fill((int) (x + bl), (int) (y + h - t), (int) (x + w - br), (int) y + (int) h, color);
        }
        if (h - tl - bl > 0.0F) {
            g.fill((int) x, (int) (y + tl), (int) x + t, (int) (y + h - bl), color);
            g.fill((int) (x + w - t), (int) (y + tr), (int) x + (int) w, (int) (y + h - br), color);
        }
        // 四个圆角（小步长采样，半径 ≤12 时最多 12 步）
        cheapArc(g, x + tl, y + tl, tl, 180.0F, 270.0F, color);
        cheapArc(g, x + w - tr, y + tr, tr, 270.0F, 360.0F, color);
        cheapArc(g, x + w - br, y + h - br, br, 0.0F, 90.0F, color);
        cheapArc(g, x + bl, y + h - bl, bl, 90.0F, 180.0F, color);
    }

    private static void cheapArc(GuiGraphics g, float cx, float cy, float r, float fromDeg, float toDeg, int color) {
        if (r <= 0.5F) {
            return;
        }
        // 第31轮修18（流畅度）：圆弧采样从"每半径 1 步（最多 12）"降到最多 4 步
        //（1px 描边的圆角在 GUI scale=3 下看不出差别，但每个描边省 8~12 次 fill）
        int steps = Math.max(2, Math.min(4, (int) Math.ceil(r / 2.0F)));
        for (int i = 0; i <= steps; i++) {
            float tt = (float) i / steps;
            double deg = Math.toRadians(fromDeg + (toDeg - fromDeg) * tt);
            int px = (int) (cx + (float) Math.cos(deg) * r);
            int py = (int) (cy + (float) Math.sin(deg) * r);
            g.fill(px - 1, py - 1, px + 1, py + 1, color);
        }
    }

    /**
     * 第31轮修18（流畅度）：**带 1px 描边的圆角矩形 = 2 次 fill**。
     * <p>
     * 做法：先画一个"外扩 thickness、半径 +thickness"的圆角矩形作为**描边色**，再在上面盖一层
     * 填色圆角矩形。等价于"填充 + 描边"，但把原来"填充(逐行) + 描边(4 长边 + 4 段圆弧)"的
     * 40~50 次 fill 压到 2 次（每层各自还走上面的廉价路径）。
     */
    public static void outlinedRounded(GuiGraphics g, float x, float y, float w, float h, float radius,
                                       int borderColor, int fillColor, int thickness) {
        float t = Math.max(1.0F, thickness);
        fillRounded(g, x - t, y - t, w + 2.0F * t, h + 2.0F * t, radius + t, null, borderColor);
        fillRounded(g, x, y, w, h, radius, null, fillColor);
    }

    /** 同上，但内层支持渐变（例如开关轨道"开"状态的青→蓝）。 */
    public static void outlinedRounded(GuiGraphics g, float x, float y, float w, float h, float radius,
                                       int borderColor, GradientConfig fillGradient, int fillFallback,
                                       int thickness) {
        float t = Math.max(1.0F, thickness);
        fillRounded(g, x - t, y - t, w + 2.0F * t, h + 2.0F * t, radius + t, null, borderColor);
        fillRounded(g, x, y, w, h, radius, fillGradient, fillFallback);
    }

    // ------------------------------------------------------------------ 内部

    private static float drawLine(GuiGraphics g, float x1, float y1, float x2, float y2, float walked,
                                 float perimeter, GradientConfig gradient, int fallbackColor, long time,
                                 int thickness, int seg) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len <= 0.001F) {
            return walked;
        }
        int steps = Math.max(1, (int) (len / seg));
        for (int i = 0; i <= steps; i++) {
            float t = (float) i / steps;
            walked += len / steps;
            dot(g, x1 + dx * t, y1 + dy * t, walked / perimeter, gradient, fallbackColor, time, thickness);
        }
        return walked;
    }

    private static float drawArc(GuiGraphics g, float cx, float cy, float radius, float fromDeg, float toDeg,
                                 float arcStep, float walked, float perimeter, GradientConfig gradient,
                                 int fallbackColor, long time, int thickness) {
        if (radius <= 0.5F) {
            return walked + (float) (Math.PI / 2.0) * radius;
        }
        float arcLen = (float) (Math.PI / 2.0) * radius;
        int steps = Math.max(2, (int) (Math.PI / 2.0 / arcStep));
        for (int i = 0; i <= steps; i++) {
            float t = (float) i / steps;
            double deg = Math.toRadians(fromDeg + (toDeg - fromDeg) * t);
            walked += arcLen / steps;
            dot(g, cx + (float) Math.cos(deg) * radius, cy + (float) Math.sin(deg) * radius,
                    walked / perimeter, gradient, fallbackColor, time, thickness);
        }
        return walked;
    }

    private static void dot(GuiGraphics g, float px, float py, float progress,
                            GradientConfig gradient, int fallbackColor, long time, int thickness) {
        int color = gradient == null ? fallbackColor : gradient.getColorAt(progress, time);
        int t = Math.max(1, thickness);
        g.fill((int) px - t, (int) py - t, (int) px + t, (int) py + t, color);
    }

    private static float perimeter(float w, float h, float tl, float tr, float br, float bl) {
        float straight = (w - tl - tr) + (h - tr - br) + (w - br - bl) + (h - bl - tl);
        float arcs = (float) (Math.PI / 2.0) * (tl + tr + br + bl);
        float p = straight + arcs;
        return p <= 0.001F ? 1.0F : p;
    }

    private static int colorAt(GradientConfig gradient, int fallbackColor, float px, float py, long time) {
        if (gradient == null) {
            return fallbackColor;
        }
        float progress;
        switch (gradient.getType()) {
            case RADIAL -> {
                float dx = px - 0.5F;
                float dy = py - 0.5F;
                progress = (float) Math.min(1.0, Math.sqrt(dx * dx + dy * dy) * 1.4142);
            }
            case VERTICAL -> progress = py;
            default -> progress = px;
        }
        return gradient.getColorAt(Math.max(0.0F, Math.min(1.0F, progress)), time);
    }

    /** 某一行（相对 y）的横向内缩量（左上/左下或右上/右下两角取对应半径）。 */
    private static float inset(float dy, float h, float radiusTop, float radiusBottom) {
        float d;
        float r;
        if (dy < radiusTop) {
            r = radiusTop;
            d = radiusTop - dy - 0.5F;
        } else if (dy >= h - radiusBottom) {
            r = radiusBottom;
            d = dy - (h - radiusBottom) + 0.5F;
        } else {
            return 0.0F;
        }
        if (r <= 0.0F) {
            return 0.0F;
        }
        float inside = r * r - d * d;
        if (inside <= 0.0F) {
            return r;
        }
        return r - (float) Math.sqrt(inside);
    }

    private static float progressX(float px, float x, float w) {
        return w <= 0.0F ? 0.0F : (px - x) / w;
    }

    private static float progressY(float py, float y, float h) {
        return h <= 0.0F ? 0.0F : (py - y) / h;
    }
}