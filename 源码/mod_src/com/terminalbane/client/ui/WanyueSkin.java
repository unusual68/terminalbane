package com.terminalbane.client.ui;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * 「婉月」风格皮肤（2026-10-29 · 修648）。
 *
 * <p><b>配色与画法逐条对齐参照物</b>（{@code wanyue-n-key-ui} 的 {@code LegacyWanYueConfigScreen}），
 * 不再自己发挥：
 * <ul>
 *   <li>面板：{@code 0xF4FBFBFC}（几乎不透明的冷白）+ {@code 1px 0xD9FFFFFF} 亮边 + 圆角 {@code max(12, panelH/17)}；</li>
 *   <li>文字：主 {@code 0xFFF5F6F8}、次 {@code 0xFFD8DCE3}、更淡 {@code 0xFFAEB5BF}，但<b>参照物的文字是给深色底挑的</b>，
 *       见 {@link #tone(String)} —— 这里把颜色码整体映射成深色系，语义不变；</li>
 *   <li>页签：选中 {@code 0x1434383F} 淡底 + {@code 0.7px 0x24323840} 细边；悬停 {@code 0x0D34383F}；圆角 9；</li>
 *   <li>开关：轨道关 {@code 0xFFD7DADF}、开 = 半透明深色 {@code alpha<<24 | 0x00272A30}；白圆钮 15px；</li>
 *   <li>滑条：1px 细轨 {@code 0x70373C43} + 深色进度 + 7~8px 白圆钮；</li>
 *   <li>搜索框：{@code 0xFFE9ECEF} 胶囊（悬停 {@code 0xFFEFF1F3}、聚焦 {@code 0xFFF2F4F6}）。</li>
 * </ul>
 * </p>
 *
 * <p><b>为什么不铺深色卡片/深色选中块</b>：那是修647（第一版）我自己的发挥，与参照物不符。
 * 参照物整张面板是**浅灰白**的，控件都是“白底上的一点淡灰 + 细边”，没有一块实心黑。
 * 唯一例外是它的“主按钮（dirty 时）”和开关开态，用的是**半透明深色叠加**，不是实色黑。</p>
 *
 * <p><b>生效顺序</b>：{@link #active()}（= {@code BaneConfig.wanyueUi}）<b>优先于</b>
 * {@code BaneConfig.vanillaUi}。这是上一轮 L-29 的教训：旧开关默认 true 会把新皮肤整段挡掉。</p>
 */
public final class WanyueSkin {

    // ------------------------------------------------------------------ 配色（对齐参照物）

    /** 面板底（参照物 0xF4FBFBFC）。 */
    public static final int PANEL = 0xF4FBFBFC;
    public static final int PANEL_BORDER = 0xD9FFFFFF;
    /** 主文字（深色系：白底上要用深字，见 tone 的注释）。 */
    public static final int TEXT = 0xFF2B3037;
    public static final int TEXT_DIM = 0xFF5A6068;
    public static final int TEXT_MUTED = 0xFF8A9098;
    /** 页签选中底 / 悬停底（参照物 0x1434383F / 0x0D34383F）。 */
    public static final int TAB_SELECTED = 0x1434383F;
    public static final int TAB_HOVER = 0x0D34383F;
    /** 页签/控件细边（参照物 0x24323840）。 */
    public static final int HAIRLINE = 0x24323840;
    /** 行分隔线（参照物 0x1234383F）。 */
    public static final int ROW_DIVIDER = 0x1234383F;
    /** 开关轨道（关）。 */
    public static final int TRACK_OFF = 0xFFD7DADF;
    /** 开关/滑条滑钮（参照物 KNOB=0xFFF8F8FA）。 */
    public static final int KNOB = 0xFFF8F8FA;
    /** 滑条细轨（参照物 0x70373C43）。 */
    public static final int TRACK_LINE = 0x70373C43;
    /** 搜索框底（关/悬停/聚焦）。 */
    public static final int SEARCH = 0xFFE9ECEF;
    public static final int SEARCH_HOVER = 0xFFEFF1F3;
    public static final int SEARCH_FOCUS = 0xFFF2F4F6;
    /** 主操作（保存/开关开）的叠加色（参照物 activeAccent：半透明深色，不是实色黑）。 */
    public static final int ACCENT_RGB = 0x00272A30;

    private WanyueSkin() {
    }

    /** 当前是否走婉月皮肤。**优先于** {@code vanillaUi}（见类注释）。 */
    public static boolean active() {
        return BaneConfig.wanyueUi;
    }

    /** 半透明叠加色：{@code opacity} 0..1 → ARGB（对齐参照物 activeAccent）。 */
    public static int accent(float opacity) {
        int a = Mth.clamp(Math.round(opacity * 255.0F), 0, 255);
        return (a << 24) | ACCENT_RGB;
    }

    // ------------------------------------------------------------------ 面板与背景

    /** 背景：参照物只铺一层极淡白纱 {@code 0x18FFFFFF}（不是压黑）。 */
    public static void backdrop(GuiGraphics g, int width, int height) {
        g.fill(0, 0, width, height, 0x18FFFFFF);
    }

    /** 面板：圆角 {@code max(12, panelH/17)} + 冷白底 + 1px 亮边。 */
    public static void panel(GuiGraphics g, float x, float y, float w, float h, float radius) {
        RoundedRectRenderer.fillRounded(g, x, y, w, h, radius, null, PANEL);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, radius, null, PANEL_BORDER, 1);
    }

    /** 页签/页片：选中=淡底+细边、悬停=更淡的底、未选中=不铺底。 */
    public static void tab(GuiGraphics g, float x, float y, float w, float h, boolean selected, boolean hover) {
        float r = Math.min(9.0F, h / 2.0F);
        if (selected) {
            RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, TAB_SELECTED);
            RoundedRectRenderer.borderRounded(g, x, y, w, h, r, null, HAIRLINE, 1);
        } else if (hover) {
            RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, TAB_HOVER);
        }
    }

    /** 顶栏胶囊按钮（重置/保存）：底为半透明叠加，边为更淡的叠加。 */
    public static void headerButton(GuiGraphics g, float x, float y, float w, float h,
                                    boolean hover, boolean strong) {
        float r = h / 2.0F;
        RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, accent(strong ? (hover ? 1.0F : 0.90F) : (hover ? 0.15F : 0.08F)));
        RoundedRectRenderer.borderRounded(g, x, y, w, h, r, null, 0x22FFFFFF, 1);
    }

    /** 普通按钮（滚动/翻页等）：与顶栏按钮同一套，只是没有“强”态。 */
    public static void button(GuiGraphics g, float x, float y, float w, float h,
                              boolean hover, boolean pressed, boolean enabled) {
        float r = Math.min(8.0F, h / 2.0F);
        RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null,
                enabled ? accent(pressed ? 0.20F : (hover ? 0.15F : 0.07F)) : 0x08000000);
        RoundedRectRenderer.borderRounded(g, x, y, w, h, r, null, 0x22FFFFFF, 1);
    }

    /** 搜索胶囊。 */
    public static void search(GuiGraphics g, float x, float y, float w, float h, boolean focused, boolean hover) {
        float r = h / 2.0F;
        RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null,
                focused ? SEARCH_FOCUS : (hover ? SEARCH_HOVER : SEARCH));
        RoundedRectRenderer.borderRounded(g, x, y, w, h, r, null, focused ? 0x55323840 : HAIRLINE, 1);
    }

    /** 一条细分隔线。 */
    public static void divider(GuiGraphics g, float x, float y, float w) {
        g.fill((int) x, (int) y, (int) (x + w), (int) y + 1, HAIRLINE);
    }

    /** 行分隔线（比带分隔线更淡）。 */
    public static void rowDivider(GuiGraphics g, float x, float y, float w) {
        g.fill((int) x, (int) y, (int) (x + w), (int) y + 1, ROW_DIVIDER);
    }

    // ------------------------------------------------------------------ 控件

    /** 拨动开关：轨道 + 圆钮（参照物：轨道 40×20 圆角 10，钮 15px）。 */
    public static void switchTrack(GuiGraphics g, float x, float y, float w, float h, boolean on, boolean hover) {
        float r = h / 2.0F;
        RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, TRACK_OFF);
        if (on) {
            RoundedRectRenderer.fillRounded(g, x, y, w, h, r, null, accent(hover ? 1.0F : 0.94F));
        } else {
            RoundedRectRenderer.borderRounded(g, x, y, w, h, r, null, HAIRLINE, 1);
        }
        float knob = 15.0F;
        float kx = Mth.lerp(on ? 1.0F : 0.0F, x + 2.5F, x + w - knob - 2.5F);
        RoundedRectRenderer.fillRounded(g, kx, y + (h - knob) / 2.0F, knob, knob, knob / 2.0F, null, KNOB);
        RoundedRectRenderer.borderRounded(g, kx, y + (h - knob) / 2.0F, knob, knob, knob / 2.0F, null, 0x28FFFFFF, 1);
    }

    /** 滑条：1px 细轨 + 深色进度 + 白圆钮（参照物 drawNumeric/drawAttackStrengthSlider）。 */
    public static void slider(GuiGraphics g, float x, float y, float w, float h, float fraction, boolean hover) {
        float cy = y + h / 2.0F;
        float f = Mth.clamp(fraction, 0.0F, 1.0F);
        float knobX = x + w * f;
        // 细轨
        g.fill((int) x, (int) cy, (int) (x + w), (int) cy + 1, TRACK_LINE);
        // 进度（半透明深色）
        if (knobX > x) {
            g.fill((int) x, (int) cy, (int) knobX, (int) cy + 1, accent(0.98F));
        }
        // 圆钮
        float r = hover ? 8.0F : 7.0F;
        RoundedRectRenderer.fillRounded(g, knobX - r, cy - r + 0.5F, r * 2.0F, r * 2.0F, r, null, KNOB);
        RoundedRectRenderer.borderRounded(g, knobX - r, cy - r + 0.5F, r * 2.0F, r * 2.0F, r, null, 0x24FFFFFF, 1);
    }

    // ------------------------------------------------------------------ 文字（含可调放大）

    /** 文字放大档位：0=原始（1.00）… 3=最大（1.45）。 */
    public static final int TEXT_SCALE_MIN = 0;
    public static final int TEXT_SCALE_MAX = 3;

    /**
     * 当前文字放大倍率（0..3 ⇒ 1.00 / 1.15 / 1.30 / 1.45）。
     *
     * <p><b>为什么需要它</b>：参照物是 PC 界面（0.66 面板 + 9px 字），照搬到 6 寸手机上就是
     * “面板看得清、字看不清”（用户 2026-10-29 截图反馈）。改面板比例会破坏“像不像”，
     * 所以只放大**字**，不动几何 —— 两件事互不干扰。</p>
     *
     * <p><b>为什么用 PoseStack.scale 而不是改字号</b>：MC 的 {@code Font} 没有字号参数，只能按像素画。
     * 因此所有画字都必须走 {@link #text}/{@link #centered}，漏掉一处那处就还是小字。</p>
     */
    public static float textScale() {
        int step = Mth.clamp(BaneConfig.wanyueTextScale, TEXT_SCALE_MIN, TEXT_SCALE_MAX);
        return 1.0F + step * 0.15F;
    }

    /** 画一行主题文字（§颜色码先映射成深色系，再按给定颜色画；按 {@link #textScale()} 放大）。 */
    public static void text(GuiGraphics g, Font font, String raw, int x, int y, int color, boolean bold) {
        float scale = textScale();
        if (scale <= 1.001F) {
            g.drawString(font, component(raw, bold), x, y, color, false);
            return;
        }
        var pose = g.pose();
        pose.pushPose();
        pose.scale(scale, scale, 1.0F);
        g.drawString(font, component(raw, bold), Math.round(x / scale), Math.round(y / scale), color, false);
        pose.popPose();
    }

    /** 同上，按缩放后的宽度居中。 */
    public static void centered(GuiGraphics g, Font font, String raw, int cx, int y, int color, boolean bold) {
        text(g, font, raw, cx - width(font, raw, bold) / 2, y, color, bold);
    }

    /** 放大后的文字宽度（排版要用它，否则文字压到右边控件上）。 */
    public static int width(Font font, String raw, boolean bold) {
        return Math.round(font.width(plain(tone(raw))) * textScale());
    }

    /** 主题化 Component（给需要 Component 的旧调用点用）。 */
    public static Component component(String raw, boolean bold) {
        return Component.literal(tone(raw)).withStyle(style -> style.withBold(bold));
    }

    /**
     * 把“给深色底挑的”原版颜色码映射成白底可读的等价物。
     *
     * <p>为什么必须有：页面里 600 多处文案带 {@code §f/§7/§a}，全是按深色底挑的；
     * 直接铺到浅色面板上会变成“白底白字”。这里只改颜色码（§0-§f），样式码原样保留。</p>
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
            default: return code;
        }
    }

    /** 去掉颜色码后的纯文本（量宽用）。 */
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

    /** 把旧皮肤的浅色字压到深色系（按亮度判定，不认识的颜色原样返回）。 */
    public static int toneColor(int color) {
        int a = (color >>> 24) & 0xFF;
        int r = (color >> 16) & 0xFF;
        int g = (color >> 8) & 0xFF;
        int b = color & 0xFF;
        int luma = (r * 299 + g * 587 + b * 114) / 1000;
        if (luma < 150) {
            return color;
        }
        int mapped = luma >= 230 ? TEXT : (luma >= 190 ? TEXT_DIM : TEXT_MUTED);
        return (a << 24) | (mapped & 0x00FFFFFF);
    }
}
