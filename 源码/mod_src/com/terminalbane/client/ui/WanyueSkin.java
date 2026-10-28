package com.terminalbane.client.ui;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * 「婉月」风格皮肤（2026-10-29，参照用户给的 wanyue-n-key-ui）。
 *
 * <p>外观口径：<b>纯白圆角面板 + 深色文字 + 胶囊页签 + 圆角开关/滑条</b>。
 * 本类是这套皮肤的<b>唯一画法来源</b> —— 控件类只决定“画哪一种控件”（开关/滑条/按钮/页签），
 * 颜色与几何全在这里；下次换风格只改这一个文件，不必再动五个控件类。</p>
 *
 * <p><b>生效顺序</b>：{@link #active()}（= {@code BaneConfig.wanyueUi}）<b>优先于</b>
 * {@code BaneConfig.vanillaUi}。新皮肤开着时原版皮肤分支不会被走到；关掉新皮肤才回到
 * 原版/终端皮肤。这个优先级是刻意的：装上新版本应当立刻看到新界面，而不是被上一轮的
 * {@code vanillaUi=true} 悄悄挡掉（那种“开关写了却看不出效果”的事故在本仓库发生过多次）。</p>
 *
 * <p><b>为什么要 {@link #tone(String)}</b>：页面里 600 多处文案带 {@code §f/§7/§a} 这类原版颜色码，
 * 它们是按<b>深色底</b>挑的；直接铺到白面板上会变成“白底白字”。这里把颜色码整体映射到
 * 深色系等价物（白→黑、灰→深灰、亮绿→深绿…），语义不变、可读性保住，且不必改那 600 处文案。</p>
 */
public final class WanyueSkin {

    // ------------------------------------------------------------------ 配色（对齐参照物）

    /** 面板底（近白，略带冷调，和纯白卡片分层）。 */
    public static final int PANEL = 0xFFF7F9FB;
    /** 面板描边（比底色更白一点，做出“亮边”）。 */
    public static final int PANEL_BORDER = 0xFFFFFFFF;
    /** 正文（近黑）。 */
    public static final int TEXT = 0xFF2B3037;
    /** 次要文字。 */
    public static final int TEXT_DIM = 0xFF5A6068;
    /** 更淡的文字（页脚、占位）。 */
    public static final int TEXT_MUTED = 0xFF8A9098;
    /** 卡片底（普通）。 */
    public static final int CARD = 0xFFF8F9FA;
    /** 卡片底（悬停）。 */
    public static final int CARD_HOVER = 0xFFFFFFFF;
    /** 细分隔线。 */
    public static final int HAIRLINE = 0x24323840;
    /** 未选中胶囊底。 */
    public static final int PILL = 0xFFE9ECEF;
    /** 未选中胶囊底（悬停）。 */
    public static final int PILL_HOVER = 0xFFDDE2E6;
    /** 选中/主色（近黑）。 */
    public static final int SELECTED = 0xFF272A30;
    /** 开关轨道（关）。 */
    public static final int TRACK_OFF = 0xFFD7DADF;
    /** 开关/滑条滑钮。 */
    public static final int KNOB = 0xFFFFFFFF;
    /** 搜索框底。 */
    public static final int FIELD = 0xFFE9ECEF;

    private WanyueSkin() {
    }

    /** 当前是否走婉月皮肤。**优先于** {@code vanillaUi}（见类注释）。 */
    public static boolean active() {
        return BaneConfig.wanyueUi;
    }

    // ------------------------------------------------------------------ 面板与背景

    /** 全屏背景：压暗世界，让白面板浮起来（比纯白纱更稳：亮色世界里白底面板边缘会糊掉）。 */
    public static void backdrop(GuiGraphics g, int width, int height) {
        g.fill(0, 0, width, height, 0x66000000);
    }

    /** 圆角白面板 + 三层投影。 */
    public static void panel(GuiGraphics g, float x, float y, float w, float h, float radius) {
        RoundedRectRenderer.fillRounded(g, x - 4.0F, y - 2.0F, w + 8.0F, h + 8.0F, radius + 4.0F, null, 0x12000000);
        RoundedRectRenderer.fillRounded(g, x - 2.0F, y - 1.0F, w + 4.0F, h + 4.0F, radius + 2.0F, null, 0x1C000000);
        RoundedRectRenderer.fillRounded(g, x, y, w, h, radius, null, PANEL);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, radius, null, PANEL_BORDER, 1);
    }

    /** 行卡片：白底 + 发丝描边；悬停时纯白 + 更明显的边。 */
    public static void card(GuiGraphics g, float x, float y, float w, float h, float radius, boolean hover) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, radius, null, hover ? CARD_HOVER : CARD);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, radius, null, hover ? 0x40323840 : HAIRLINE, 1);
    }

    /** 一条细分隔线。 */
    public static void divider(GuiGraphics g, float x, float y, float w) {
        g.fill((int) x, (int) y, (int) (x + w), (int) y + 1, HAIRLINE);
    }

    // ------------------------------------------------------------------ 控件

    /** 胶囊（页签 / 页片 / 徽标）。选中 = 近黑底（文字由调用方画白）。 */
    public static void pill(GuiGraphics g, float x, float y, float w, float h, boolean selected, boolean hover) {
        float r = h / 2.0F;
        int fill = selected ? SELECTED : (hover ? PILL_HOVER : PILL);
        RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, fill);
    }

    /** 拨动开关：轨道 + 圆钮。 */
    public static void switchTrack(GuiGraphics g, float x, float y, float w, float h, boolean on, boolean hover) {
        float r = h / 2.0F;
        int fill;
        if (on) {
            fill = hover ? 0xFF34383F : SELECTED;
        } else {
            fill = hover ? 0xFFC7CCD2 : TRACK_OFF;
        }
        RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, fill);
        float knob = Math.max(6.0F, h - 4.0F);
        float kx = on ? x + w - knob - 2.0F : x + 2.0F;
        RoundedRectRenderer.fillRounded(g, kx, y + 2.0F, knob, knob, knob / 2.0F, null, KNOB);
    }

    /** 滑条：细轨道 + 深色进度 + 圆钮。 */
    public static void slider(GuiGraphics g, float x, float y, float w, float h, float fraction, boolean hover) {
        float track = Math.max(4.0F, h * 0.30F);
        float ty = y + (h - track) / 2.0F;
        float f = Mth.clamp(fraction, 0.0F, 1.0F);
        RoundedRectRenderer.fillRounded(g, x, ty, w, track, track / 2.0F, null, 0xFFE2E2E6);
        float filled = Math.max(track, w * f);
        RoundedRectRenderer.fillRounded(g, x, ty, Math.min(w, filled), track, track / 2.0F, null,
                hover ? 0xFF3A3F46 : SELECTED);
        float knob = Math.max(10.0F, h * 0.72F);
        float kx = x + (w - knob) * f;
        float ky = y + (h - knob) / 2.0F;
        RoundedRectRenderer.fillRounded(g, kx, ky, knob, knob, knob / 2.0F, null, KNOB);
        RoundedRectRenderer.borderRounded(g, kx, ky, knob, knob, knob / 2.0F, null, 0x55323840, 1);
    }

    /** 按钮：普通 = 浅灰；主按钮（保存）= 近黑。 */
    public static void button(GuiGraphics g, float x, float y, float w, float h,
                              boolean hover, boolean pressed, boolean enabled, boolean primary) {
        float r = Math.min(9.0F, h / 2.0F);
        int fill;
        if (!enabled) {
            fill = 0xFFEDEFF1;
        } else if (primary) {
            fill = pressed ? 0xFF111317 : (hover ? 0xFF3A3F46 : SELECTED);
        } else {
            fill = pressed ? 0xFFDCE1E5 : (hover ? 0xFFE6EAEE : 0xFFEFF2F4);
        }
        RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, fill);
        if (!primary) {
            RoundedRectRenderer.borderRounded(g, x, y, w, h, r, null, enabled ? 0x30323840 : 0x18323840, 1);
        }
    }

    /** 分段控件（枚举）：未选中 = 浅灰胶囊；选中 = 近黑胶囊。 */
    public static void segment(GuiGraphics g, float x, float y, float w, float h, boolean selected, boolean hover) {
        float r = Math.min(7.0F, h / 2.0F);
        if (selected) {
            RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, hover ? 0xFF34383F : SELECTED);
        } else {
            RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, hover ? PILL_HOVER : PILL);
        }
    }

    // ------------------------------------------------------------------ 文字

    /** 画一行主题文字：先把 {@code §} 颜色码映射到深色系，再按给定颜色画。 */
    public static void text(GuiGraphics g, Font font, String raw, int x, int y, int color, boolean bold) {
        g.drawString(font, component(raw, bold), x, y, color, false);
    }

    /** 同上，居中。 */
    public static void centered(GuiGraphics g, Font font, String raw, int cx, int y, int color, boolean bold) {
        String toned = tone(raw);
        g.drawString(font, component(toned, bold), cx - font.width(plain(toned)) / 2, y, color, false);
    }

    /** 主题化 Component（供需要 Component 的旧调用点复用）。 */
    public static Component component(String raw, boolean bold) {
        return Component.literal(tone(raw)).withStyle(style -> style.withBold(bold));
    }

    /**
     * 把“给深色底挑的”原版颜色码映射成白底可读的等价物。
     *
     * <p>只改颜色码（§0-§f），样式码（§l/§o/§n/§m/§k/§r）原样保留。</p>
     */
    public static String tone(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '§' && i + 1 < raw.length()) {
                out.append(ch).append(toneCode(raw.charAt(i + 1)));
                i++;
                continue;
            }
            out.append(ch);
        }
        return out.toString();
    }

    private static char toneCode(char code) {
        switch (Character.toLowerCase(code)) {
            case 'f': return '0';   // 白 → 黑
            case '7': return '8';   // 灰 → 深灰
            case 'a': return '2';   // 亮绿 → 深绿
            case 'b': return '3';   // 亮青 → 深青
            case 'c': return '4';   // 亮红 → 深红
            case 'd': return '5';   // 亮紫 → 深紫
            case 'e': return '6';   // 亮黄 → 金
            default: return code;   // §0-§6/§8/§9 与样式码原样
        }
    }

    /** 去掉颜色码后的纯文本（量宽用；宽度必须按“画出来的字”算，颜色码不占宽）。 */
    public static String plain(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '§' && i + 1 < raw.length()) {
                i++;
                continue;
            }
            out.append(ch);
        }
        return out.toString();
    }

    /** 主题文字颜色：把旧皮肤的浅色字压到深色系（按亮度判定，不认识的颜色原样返回）。 */
    public static int toneColor(int color) {
        int a = (color >>> 24) & 0xFF;
        int r = (color >> 16) & 0xFF;
        int g = (color >> 8) & 0xFF;
        int b = color & 0xFF;
        int luma = (r * 299 + g * 587 + b * 114) / 1000;
        if (luma < 150) {
            return color;               // 本来就够暗，原样
        }
        int mapped = luma >= 230 ? TEXT : (luma >= 190 ? TEXT_DIM : TEXT_MUTED);
        return (a << 24) | (mapped & 0x00FFFFFF);
    }
}
