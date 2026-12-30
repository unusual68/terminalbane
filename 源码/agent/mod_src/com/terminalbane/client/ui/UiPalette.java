package com.terminalbane.client.ui;

import com.terminalbane.core.BaneConfig;

/**
 * 【修651 · 2026-10-29】界面配色的**唯一映射表**（纯计算，不 import 任何 net.minecraft）。
 *
 * <h2>为什么单独一类</h2>
 * 用户要求「让界面可以调节各种颜色」。颜色原来是 {@link WanyueSkin} 里的 {@code static final} 常量，
 * 直接改成"读配置"会踩两个坑：
 * <ul>
 *   <li><b>测不了</b>：{@code WanyueSkin} 引 {@code Minecraft}/{@code PoseStack}，容器里跑不起来，
 *       于是"配色接线"这条只能靠肉眼看实机 —— 而"滑条拖了但渲染还读旧常量"恰好是最容易假绿的形态；</li>
 *   <li><b>散</b>：11 组「配置字段 → 皮肤字段」的对应关系如果写在渲染类里，加一项就得翻那一大片。</li>
 * </ul>
 * 抽出来以后：映射是纯函数、{@link #apply()} 可以被 {@code tests/TestUiPalette} 直接断言，
 * 而 {@link WanyueSkin} 只负责把结果拿去画。与 {@code WanyueLayout}（纯几何）同一套做法。
 */
public final class UiPalette {

    /** 面板底色（默认 0xF4FBFBFC = 几乎不透明的冷白）。 */
    public int panel;
    /** 面板描边色（默认 0xD9FFFFFF）。 */
    public int panelBorder;
    /** 主文字色（默认 0xFF2B3037）。 */
    public int text;
    /** 次要文字色（默认 0xFF5A6068）。 */
    public int textDim;
    /** 更淡文字色（默认 0xFF8A9098）。 */
    public int textMuted;
    /** 强调/主操作叠加色（默认 0x00272A30）。 */
    public int accentRgb;
    /** 页签选中底（默认 0x1434383F）。 */
    public int tabSelected;
    /** 页签悬停底（默认 0x0D34383F）。 */
    public int tabHover;
    /** 开关轨道（关）（默认 0xFFD7DADF）。 */
    public int trackOff;
    /** 开关/滑条圆钮（默认 0xFFF8F8FA）。 */
    public int knob;
    /** 搜索框底（默认 0xFFE9ECEF）。 */
    public int search;

    private UiPalette() {
    }

    /** 修653：迁移实现已搬进 core（BaneConfigIO.migrateLegacyUiPalette），这里只转发，
     *  避免 core→client 分层倒挂；自定义/缺失/坏值一律不迁移。 */
    public static boolean migrateLegacyDefaults(java.util.Properties properties) {
        return com.terminalbane.core.BaneConfig.migrateLegacyUiPalette(properties);
    }

    /** 用于派生细线/悬停色；绝不反写任何用户配置。 */
    public static int mix(int from, int to, float fraction) {
        float f = Math.max(0.0F, Math.min(1.0F, fraction));
        int result = 0;
        for (int shift = 0; shift <= 24; shift += 8) {
            int a = from >>> shift & 255;
            int b = to >>> shift & 255;
            result |= Math.round(a + (b - a) * f) << shift;
        }
        return result;
    }

    public static boolean isDark(int color) {
        return ((color >> 16 & 255) * 299 + (color >> 8 & 255) * 587 + (color & 255) * 114) < 140000;
    }

    /**
     * 按当前 {@code BaneConfig} 造一份配色快照。
     *
     * <p>★调用时机★：配置载入后（启动/热重载）与用户在「界面配色」页拖动滑条后。
     * 没调它时皮肤字段停在上一份快照上 —— 这是**刻意的**（见 {@code TestUiPalette} ③ 的反面对照）：
     * 同步点显式化以后，"改了没生效"只可能出在"忘了调 apply"，一眼就能定位；
     * 如果是每帧反射读配置，反而会因为读的是另一份字段而更难查。</p>
     */
    public static UiPalette fromConfig() {
        UiPalette p = new UiPalette();
        p.panel = BaneConfig.uiPanelColor;
        p.panelBorder = BaneConfig.uiPanelBorderColor;
        p.text = BaneConfig.uiTextColor;
        p.textDim = BaneConfig.uiTextDimColor;
        p.textMuted = BaneConfig.uiTextMutedColor;
        p.accentRgb = BaneConfig.uiAccentColor;
        p.tabSelected = BaneConfig.uiTabSelectedColor;
        p.tabHover = BaneConfig.uiTabHoverColor;
        p.trackOff = BaneConfig.uiTrackColor;
        p.knob = BaneConfig.uiKnobColor;
        p.search = BaneConfig.uiSearchColor;
        return p;
    }

    /** 把一份配色**导出成 11 个 int**（顺序同 {@link #ITEM_KEYS}），供灌回皮肤的那一侧使用。 */
    public int[] toArray() {
        return new int[]{panel, panelBorder, text, textDim, textMuted, accentRgb,
                tabSelected, tabHover, trackOff, knob, search};
    }

    /**
     * 每个可调项的名字（**顺序即界面顺序**）。
     * <p>加新配色项时改这一处 + {@link #fromConfig} + {@link #toArray} + WanyueSkin.applyPalette 三处，
     * 漏一处 {@code TestUiPalette} ④ 会逐项判红。</p>
     */
    public static final String[] ITEM_KEYS = {
            "uiPanelColor", "uiPanelBorderColor", "uiTextColor", "uiTextDimColor", "uiTextMutedColor",
            "uiAccentColor", "uiTabSelectedColor", "uiTabHoverColor", "uiTrackColor", "uiKnobColor",
            "uiSearchColor",
    };

    /**
     * 从 {@code BaneConfig} 取某一项（按 {@link #ITEM_KEYS} 的下标）。测试与自检用。
     * @return -1 = 下标越界
     */
    public static int readKey(int index) {
        switch (index) {
            case 0: return BaneConfig.uiPanelColor;
            case 1: return BaneConfig.uiPanelBorderColor;
            case 2: return BaneConfig.uiTextColor;
            case 3: return BaneConfig.uiTextDimColor;
            case 4: return BaneConfig.uiTextMutedColor;
            case 5: return BaneConfig.uiAccentColor;
            case 6: return BaneConfig.uiTabSelectedColor;
            case 7: return BaneConfig.uiTabHoverColor;
            case 8: return BaneConfig.uiTrackColor;
            case 9: return BaneConfig.uiKnobColor;
            case 10: return BaneConfig.uiSearchColor;
            default: return -1;
        }
    }
}
