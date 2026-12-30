package com.terminalbane.client.ui;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * 修653：石墨 · 青紫控制台。沿用 WanyueSkin API 与 wanyueUi 配置键。
 * 颜色来自用户配置；派生线条/悬停色只参与渲染，不回写配置。
 * wanyueUi 优先于 vanillaUi，禁用后仍走原有界面。
 */
public final class WanyueSkin {
    public static int PANEL = 0xFA171B24;
    public static int PANEL_BORDER = 0xFF3B465B;
    public static int TEXT = 0xFFF1F5FC;
    public static int TEXT_DIM = 0xFFC4CEDD;
    public static int TEXT_MUTED = 0xFF9AAAC0;
    public static int TAB_SELECTED = 0xFF233F4B;
    public static int TAB_HOVER = 0xFF293345;
    public static int TRACK_OFF = 0xFF48556B;
    public static int KNOB = 0xFFF1F5FC;
    public static int SEARCH = 0xFF222B39;
    public static int ACCENT_RGB = 0x007363CD;
    public static int HAIRLINE = 0xFF354155;
    public static int ROW_DIVIDER = 0xFF2B3546;
    public static int TRACK_LINE = 0xFF48556B;
    public static int SEARCH_HOVER = 0xFF293345;
    public static int SEARCH_FOCUS = 0xFF303B50;
    public static int SECONDARY = 0xFF67D8E5;
    public static int SECTION = 0xFF222B39;
    public static int SURFACE = 0xFF1C222D;

    private WanyueSkin() {}

    public static void applyPalette() {
        int[] c = UiPalette.fromConfig().toArray();
        PANEL = c[0];
        PANEL_BORDER = c[1];
        TEXT = c[2];
        TEXT_DIM = c[3];
        TEXT_MUTED = c[4];
        ACCENT_RGB = c[5];
        TAB_SELECTED = c[6];
        TAB_HOVER = c[7];
        TRACK_OFF = c[8];
        KNOB = c[9];
        SEARCH = c[10];
        HAIRLINE = UiPalette.mix(PANEL, PANEL_BORDER, 0.80F);
        ROW_DIVIDER = UiPalette.mix(PANEL, PANEL_BORDER, 0.40F);
        TRACK_LINE = TRACK_OFF;
        SEARCH_HOVER = UiPalette.mix(SEARCH, TEXT, 0.06F);
        SEARCH_FOCUS = UiPalette.mix(SEARCH, TEXT, 0.12F);
        SECTION = UiPalette.mix(PANEL, TAB_SELECTED, 0.55F);
        SURFACE = UiPalette.mix(PANEL, SEARCH, 0.30F);
        SECONDARY = (ACCENT_RGB & 0xFFFFFF) == 0x7363CD ? 0xFF67D8E5
                : UiPalette.mix(0xFF000000 | ACCENT_RGB, TEXT, 0.32F);
    }

    public static boolean active() { return BaneConfig.wanyueUi; }
    public static int accent(float opacity) {
        int a = Mth.clamp(Math.round(opacity * 255.0F), 0, 255);
        return (a << 24) | (ACCENT_RGB & 0xFFFFFF);
    }

    public static void colorSwatch(GuiGraphics g, int x, int y, int w, int h, int color) {
        for (int yy = 0; yy < h; yy += 4) {
            for (int xx = 0; xx < w; xx += 4) {
                g.fill(x + xx, y + yy, x + Math.min(w, xx + 4), y + Math.min(h, yy + 4),
                        ((xx / 4 + yy / 4) & 1) == 0 ? 0xFF788393 : 0xFFC8CDD3);
            }
        }
        g.fill(x, y, x + w, y + h, color);
        g.fill(x, y, x + w, y + 1, PANEL_BORDER);
        g.fill(x, y + h - 1, x + w, y + h, PANEL_BORDER);
        g.fill(x, y, x + 1, y + h, PANEL_BORDER);
        g.fill(x + w - 1, y, x + w, y + h, PANEL_BORDER);
    }
    public static void colorSwatchFrame(GuiGraphics g, int x, int y, int w, int h) {}

    public static void backdrop(GuiGraphics g, int width, int height) {
        g.fill(0, 0, width, height, 0xC00B0E15);
    }
    public static void panel(GuiGraphics g, float x, float y, float w, float h, float radius) {
        RoundedRectRenderer.fillRounded(g, x, y + 3, w, h, radius, null, 0x50000000);
        RoundedRectRenderer.fillRounded(g, x, y, w, h, radius, null, PANEL);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, radius, null, PANEL_BORDER, 1);
    }
    public static void tab(GuiGraphics g, float x, float y, float w, float h, boolean selected, boolean hover) {
        float r = Math.min(6.0F, h / 2.0F);
        if (selected || hover) {
            RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, selected ? TAB_SELECTED : TAB_HOVER);
        }
        if (selected) {
            RoundedRectRenderer.borderRounded(g, x, y, w, h, r, null, SECONDARY, 1);
            g.fill((int) x + 1, (int) y + 4, (int) x + 3, (int) (y + h) - 4, SECONDARY);
        }
    }
    public static void headerButton(GuiGraphics g, float x, float y, float w, float h, boolean hover, boolean strong) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, 6, null,
                strong ? accent(hover ? 1.0F : 0.92F) : (hover ? SEARCH_HOVER : SEARCH));
        RoundedRectRenderer.borderRounded(g, x, y, w, h, 6, null,
                strong ? accent(1.0F) : HAIRLINE, 1);
    }
    public static void button(GuiGraphics g, float x, float y, float w, float h,
                              boolean hover, boolean pressed, boolean enabled) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, 6, null,
                enabled ? (pressed ? TAB_SELECTED : (hover ? SEARCH_HOVER : SEARCH)) : SURFACE);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, 6, null, hover ? SECONDARY : HAIRLINE, 1);
    }
    public static void search(GuiGraphics g, float x, float y, float w, float h, boolean focused, boolean hover) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, 6, null,
                focused ? SEARCH_FOCUS : (hover ? SEARCH_HOVER : SEARCH));
        RoundedRectRenderer.borderRounded(g, x, y, w, h, 6, null, focused ? SECONDARY : HAIRLINE, 1);
    }
    public static void divider(GuiGraphics g, float x, float y, float w) {
        g.fill((int) x, (int) y, (int) (x + w), (int) y + 1, HAIRLINE);
    }
    public static void rowDivider(GuiGraphics g, float x, float y, float w) {
        g.fill((int) x, (int) y, (int) (x + w), (int) y + 1, ROW_DIVIDER);
    }
    /** 组标题与正文面有不同明度，色条不承担唯一分类信息。 */
    public static void section(GuiGraphics g, int x, int y, int w, int h) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, 5, null, SECTION);
        g.fill(x + 1, y + 5, x + 3, y + h - 5, SECONDARY);
    }

    public static void switchTrack(GuiGraphics g, float x, float y, float w, float h, boolean on, boolean hover) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, h / 2.0F, null,
                on ? accent(hover ? 1.0F : 0.94F) : TRACK_OFF);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, h / 2.0F, null,
                on ? SECONDARY : HAIRLINE, 1);
        float knob = Math.min(15.0F, h - 4);
        float kx = on ? x + w - knob - 2.5F : x + 2.5F;
        RoundedRectRenderer.fillRounded(g, kx, y + (h - knob) / 2, knob, knob, knob / 2, null, KNOB);
    }
    public static void slider(GuiGraphics g, float x, float y, float w, float h, float fraction, boolean hover) {
        float cy = y + h / 2.0F;
        float knobX = x + w * Mth.clamp(fraction, 0.0F, 1.0F);
        g.fill((int) x, (int) cy - 1, (int) (x + w), (int) cy + 2, TRACK_LINE);
        if (knobX > x) g.fill((int) x, (int) cy - 1, (int) knobX, (int) cy + 2, SECONDARY);
        float r = hover ? 6.0F : 5.0F;
        RoundedRectRenderer.fillRounded(g, knobX - r, cy - r, r * 2, r * 2, r, null, KNOB);
    }

    public static final int TEXT_SCALE_MIN = 0;
    public static final int TEXT_SCALE_MAX = 3;
    public static float textScale() {
        return 1.0F + Mth.clamp(BaneConfig.wanyueTextScale, TEXT_SCALE_MIN, TEXT_SCALE_MAX) * 0.15F;
    }
    public static int textHeight() { return (int) Math.ceil(9 * textScale()); }
    public static void text(GuiGraphics g, Font font, String raw, int x, int y, int color, boolean bold) {
        float scale = textScale();
        var pose = g.pose();
        pose.pushPose();
        try {
            pose.translate(x, y, 0);
            pose.scale(scale, scale, 1.0F);
            g.drawString(font, component(raw, bold), 0, 0, color, false);
        } finally {
            pose.popPose();
        }
    }
    public static void centered(GuiGraphics g, Font font, String raw, int cx, int y, int color, boolean bold) {
        // 旧 BaneButton 调用点按原始 8px 居中；在汇合点补齐放大后的竖直偏移。
        text(g, font, raw, cx - width(font, raw, bold) / 2,
                y - Math.round((textScale() - 1.0F) * 4), color, bold);
    }
    public static int width(Font font, String raw, boolean bold) {
        return (int) Math.ceil(font.width(component(raw, bold)) * textScale());
    }
    public static String fit(Font font, String raw, int maxWidth, boolean bold) {
        if (raw == null || maxWidth <= 0) return "";
        if (width(font, raw, bold) <= maxWidth) return raw;
        if (width(font, "…", bold) > maxWidth) return "";
        String clean = plain(raw);
        int end = 0;
        while (end < clean.length()) {
            int next = clean.offsetByCodePoints(end, 1);
            if (width(font, clean.substring(0, next) + "…", bold) > maxWidth) break;
            end = next;
        }
        return clean.substring(0, end) + "…";
    }
    public static Component component(String raw, boolean bold) {
        return Component.literal(tone(raw)).withStyle(style -> style.withBold(bold));
    }
    public static String tone(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '§' && i + 1 < raw.length()) {
                out.append(ch).append(toneCode(raw.charAt(++i)));
            } else out.append(ch);
        }
        return out.toString();
    }
    private static char toneCode(char code) {
        char c = Character.toLowerCase(code);
        if (UiPalette.isDark(PANEL)) {
            switch (c) {
                case '0': return 'f';
                case '8': return '7';
                case '1': case '9': return 'b';
                case '2': return 'a';
                case '3': return 'b';
                case '4': return 'c';
                case '5': return 'd';
                default: return code;
            }
        }
        switch (c) {
            case 'f': return '0';
            case '7': return '8';
            case 'a': return '2';
            case 'b': return '3';
            case 'c': return '4';
            case 'd': return '5';
            case 'e': return '6';
            default: return code;
        }
    }
    public static String plain(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '§' && i + 1 < raw.length()) i++;
            else out.append(ch);
        }
        return out.toString();
    }
    public static int toneColor(int color) {
        int luma = ((color >> 16 & 255) * 299 + (color >> 8 & 255) * 587 + (color & 255) * 114) / 1000;
        if (UiPalette.isDark(PANEL)) return luma < 100 ? (color & 0xFF000000) | (TEXT_DIM & 0xFFFFFF) : color;
        if (luma < 150) return color;
        int mapped = luma >= 230 ? TEXT : (luma >= 190 ? TEXT_DIM : TEXT_MUTED);
        return (color & 0xFF000000) | (mapped & 0xFFFFFF);
    }
}
