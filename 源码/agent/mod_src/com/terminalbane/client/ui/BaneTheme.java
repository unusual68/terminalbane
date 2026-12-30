package com.terminalbane.client.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.List;

/**
 * 「元设定权柄」视觉主题 v2（第30轮修1）——**换风格**：
 * 从「玻璃 + 流动彩虹」改成**「终端 · 全息」**：
 * <ul>
 *   <li>纯色深底 + 青蓝细描边 + 左侧强调条（不做彩虹、不做扫光）；</li>
 *   <li>标题 / 分类 / 按钮统一用单色系（青 #38E1FF ↔ 蓝紫 #7AA2FF）；</li>
 *   <li>接口保持不变（外部调用点不需要大改）。</li>
 * </ul>
 */
public final class BaneTheme {

    // ------------------------------------------------------------------ 配色

    /** 主色（青）。 */
    public static final int ACCENT = 0xFF38E1FF;
    /** 副色（蓝紫，用于渐变另一头）。 */
    public static final int ACCENT2 = 0xFF7AA2FF;
    /** 警示色。 */
    public static final int DANGER = 0xFFFF6B8A;
    /** 通过色。 */
    public static final int OK = 0xFF58E6A8;
    /** 正文色。 */
    public static final int TEXT = 0xFFDCE8FF;
    /** 暗字。 */
    public static final int TEXT_DIM = 0xFF8EA0C0;
    /** 更暗的字（页脚等）。 */
    public static final int TEXT_FAINT = 0xFF5C6A88;

    /** 面板底。 */
    public static final int PANEL_BG = 0xF00B111E;
    /** 面板描边。 */
    public static final int PANEL_BORDER = 0xFF1E3350;
    /** 面板顶栏。 */
    public static final int PANEL_HEAD = 0xFF10192B;
    /** 行底（普通）。 */
    public static final int ROW_BG = 0x77101A2C;
    /** 行底（悬停）。 */
    public static final int ROW_BG_HOVER = 0xCC18263E;
    /** 行底（分类标题）。 */
    public static final int ROW_BG_HEAD = 0xFF122036;
    /** 行描边（悬停）。 */
    public static final int ROW_BORDER = 0x883A6B96;

    // ------------------------------------------------------------------ 兼容旧名字（原来是彩虹渐变，现在都是单色系）

    /** 描边用的细渐变（青→蓝紫，静止；不再是彩虹）。 */
    public static final GradientConfig RAINBOW_BORDER = new GradientConfig(
            List.of(ACCENT, ACCENT2, ACCENT), 0.0F, GradientConfig.GradientType.HORIZONTAL);

    /** 填充用的淡渐变。 */
    public static final GradientConfig RAINBOW_FILL = new GradientConfig(
            List.of(0xCC16233C, 0xCC0E1626), 0.0F, GradientConfig.GradientType.VERTICAL);

    /** 面板底。 */
    public static final GradientConfig PANEL_FILL = new GradientConfig(
            List.of(PANEL_BG, 0xF0080D16), 0.0F, GradientConfig.GradientType.VERTICAL);

    /** 暗幕。 */
    public static final GradientConfig SCRIM_FILL = new GradientConfig(
            List.of(0xB0000000, 0xD8060A12), 0.0F, GradientConfig.GradientType.VERTICAL);

    /** 普通行。 */
    public static final GradientConfig ROW_FILL = new GradientConfig(
            List.of(ROW_BG, ROW_BG), 0.0F, GradientConfig.GradientType.VERTICAL);

    /** 分类行。 */
    public static final GradientConfig ROW_FILL_HEAD = new GradientConfig(
            List.of(ROW_BG_HEAD, ROW_BG_HEAD), 0.0F, GradientConfig.GradientType.VERTICAL);

    /** 圆角半径。 */
    public static final float RADIUS_PANEL = 8.0F;
    /** 行圆角。 */
    public static final float RADIUS_ROW = 5.0F;

    private BaneTheme() {
    }

    // ------------------------------------------------------------------ 常用画法

    /** 面板：纯色底 + 细描边 + 顶栏 + 左强调条。 */
    public static void panel(GuiGraphics g, float x, float y, float w, float h, float radius) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, radius, PANEL_FILL, PANEL_BG);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, radius, null, PANEL_BORDER, 1);
        if (h > 30.0F) {
            RoundedRectRenderer.fillRounded(g, x + 1.0F, y + 1.0F, w - 2.0F, 15.0F, radius - 1.0F,
                    null, PANEL_HEAD);
            RoundedRectRenderer.fillRounded(g, x + 1.0F, y + 16.0F, w - 2.0F, 1.0F, 0.0F,
                    null, 0x552C4A70);
        }
        // 左侧强调条
        RoundedRectRenderer.fillRounded(g, x + 2.0F, y + 4.0F, 2.0F, Math.max(0.0F, h - 8.0F), 1.0F,
                null, ACCENT);
    }

    /** 暗幕（全屏）——第30轮修3（性能）：直接一次 fill，不再逐扫描线画圆角/渐变。 */
    public static void scrim(GuiGraphics g, int width, int height) {
        g.fill(0, 0, width, height, 0xC8060A12);
    }

    /**
     * 标题字（原来的"彩虹字"，现在 = 青→蓝紫的静态渐变，逐字符取色）。
     * 返回文字宽度。
     */
    public static int rainbowText(GuiGraphics g, Font font, String text, int x, int y, long time, float phase) {
        float cursor = x;
        int n = Math.max(1, text.length());
        for (int i = 0; i < text.length(); i++) {
            String ch = String.valueOf(text.charAt(i));
            float p = Math.max(0.0F, Math.min(1.0F, (i / (float) n) + phase));
            int color = ColorHelper.lerp(ACCENT, ACCENT2, p);
            g.drawString(font, ch, (int) cursor, y, color, true);
            cursor += font.width(ch);
        }
        return (int) (cursor - x);
    }

    /** 胶囊（页签/徽标）—— 单色系。第31轮修18：改成「外描边 + 内填充」两次 fill 的廉价画法。 */
    public static void capsule(GuiGraphics g, float x, float y, float w, float h, boolean active, int fillColor) {
        float r = h / 2.0F;
        RoundedRectRenderer.outlinedRounded(g, x, y, w, h, r,
                active ? ACCENT : 0x4438E1FF,
                active ? 0xCC16304A : fillColor, 1);
        if (active) {
            RoundedRectRenderer.fillRounded(g, x + 2.0F, y + h - 2.0F, w - 4.0F, 1.0F, 0.0F, null, ACCENT);
        }
    }

    /** 一条细分隔线（左右渐隐）。第31轮修18：从"每像素一次 fill"（全宽面板要 700+ 次）压成 2 次渐变 fill。 */
    public static void separator(GuiGraphics g, float x, float y, float w) {
        try {
            float half = w / 2.0F;
            g.fillGradient((int) x, (int) y, (int) (x + half), (int) y + 1, 0x0038E1FF, ACCENT);
            g.fillGradient((int) (x + half), (int) y, (int) (x + w), (int) y + 1, ACCENT, 0x0038E1FF);
        } catch (Throwable t) {
            g.fill((int) x, (int) y, (int) (x + w), (int) y + 1, ACCENT);
        }
    }
}