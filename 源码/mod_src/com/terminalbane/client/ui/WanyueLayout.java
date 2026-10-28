package com.terminalbane.client.ui;

/**
 * 「婉月」皮肤的几何布局（2026-10-29 · 修647）。
 *
 * <p>参照物是「左侧竖排大类 + 右侧内容 + 顶部页片 + 底部主按钮」：
 * <pre>
 * ┌──────────────────────────────────────────────┐
 * │ ▍标题                                  ( × ) │  headerH
 * ├────────┬─────────────────────────────────────┤
 * │ 大类1  │ 说明条：剑 · 3/11  范围·封印与斩杀半径│  infoH
 * │ 大类2  │ [页片][页片][页片]  ‹ ›             │  chipH（**永远只有一行**）
 * │ 大类3  │ ┌─ 正文：白色行卡片 ─────────────┐  │
 * │  ...   │ │                                │  │  正文带
 * │ 大类8  │ └────────────────────────────────┘  │
 * ├────────┴─────────────────────────────────────┤
 * │ [▲][▼][⤒]  提示            [ 保存并关闭 ]     │  footerH
 * └──────────────────────────────────────────────┘
 * </pre>
 *
 * <p><b>为什么单开一个类</b>：这个仓库在版面重叠上出过多次事故（修405/551/552/553 都是
 * “按钮压字 / 跑到屏幕外”）。重叠的根因从来不是“算错一个数”，而是<b>各区块各自算 y</b>。
 * 这里把每个带（header / info / chip / 正文 / footer）**按顺序自上而下切**，每个带只在自己的区间内取位，
 * 于是“两个控件抢同一块地方”在结构上就不成立。</p>
 *
 * <p><b>页片为什么只能一行</b>（这条是机器验证出来的，不是拍脑袋）：第一版让页片按宽度自动折成多行，
 * {@code tests/TestWanyueLayout.java} 立刻在 480×270 / 300×200 上报「正文带为正」失败 ——
 * 页片 3~4 行（≈84px）把正文带吃光了。改成“一行 + 左右翻页”后，正文带在任何屏上都是固定高度。</p>
 *
 * <p>纯几何、无状态、不碰渲染；{@code BaneConfigScreen} 在婉月皮肤下用它放控件与裁剪。
 * 本类**刻意不 import 任何 net.minecraft 类**，这样它能脱离客户端环境单测。</p>
 */
public final class WanyueLayout {

    /** 面板占屏比（留边，圆角才好看）。 */
    private static final float PANEL_W_RATIO = 0.92F;
    private static final float PANEL_H_RATIO = 0.92F;
    private static final int PANEL_MIN_W = 300;
    private static final int PANEL_MIN_H = 200;

    /** 顶栏高（标题 + 关闭钮）。 */
    public static final int HEADER_H = 34;
    /** 底栏高（保存按钮 + 滚动按钮）。 */
    public static final int FOOTER_H = 32;
    /** 说明条高。 */
    public static final int INFO_H = 22;
    /** 页片高（**永远一行**）。 */
    public static final int CHIP_H = 18;
    /** 页片之间/与翻页箭头之间的间距。 */
    private static final int CHIP_GAP = 4;
    /** 页片最小宽度（再窄中文就只剩一个字了）。 */
    private static final int CHIP_MIN_W = 46;
    /** 翻页箭头占的宽（两个箭头 + 间距）。 */
    private static final int ARROW_BAND = 40;
    /** 正文带最小高度（小于这个值就说明版面算法坏了，测试会判红）。 */
    public static final int BODY_MIN_H = 40;

    public final int screenW;
    public final int screenH;
    public final int panelX;
    public final int panelY;
    public final int panelW;
    public final int panelH;

    /** 侧栏宽（竖排大类）。 */
    public final int sidebarW;
    /** 内容区左/右边界。 */
    public final int contentX;
    public final int contentRight;

    /** 说明条。 */
    public final int infoTop;
    public final int infoH;
    /** 页片区（永远一行）。 */
    public final int chipTop;
    /** 本大类页片总数 / 一行放得下几个 / 是否需要翻页箭头。 */
    public final int chipCount;
    public final int chipPerRow;
    public final boolean chipArrows;

    /** 正文带：第一行行顶 / 下边界（不含）。 */
    public final int bodyTop;
    public final int bodyBottom;
    /** 正文可用宽度（行卡片就是这宽）。 */
    public final int rowWidth;

    public WanyueLayout(int screenW, int screenH, int chipCount) {
        this.screenW = Math.max(1, screenW);
        this.screenH = Math.max(1, screenH);

        int w = Math.min(this.screenW - 8, Math.max(PANEL_MIN_W, Math.round(this.screenW * PANEL_W_RATIO)));
        int h = Math.min(this.screenH - 8, Math.max(PANEL_MIN_H, Math.round(this.screenH * PANEL_H_RATIO)));
        this.panelW = Math.max(1, w);
        this.panelH = Math.max(1, h);
        this.panelX = (this.screenW - this.panelW) / 2;
        this.panelY = (this.screenH - this.panelH) / 2;

        // 侧栏：按比例给宽，再夹住上下限（下限保证两字页签放得下）
        this.sidebarW = clamp(Math.round(this.panelW * 0.22F), 68, 104);
        this.contentX = this.panelX + this.sidebarW + 10;
        this.contentRight = this.panelX + this.panelW - 12;

        // 内容区自上而下切带：说明条 → 页片（一行） → 正文
        this.infoTop = this.panelY + HEADER_H + 6;
        this.infoH = INFO_H;
        this.chipTop = this.infoTop + this.infoH + 4;

        this.chipCount = Math.max(0, chipCount);
        int usable = Math.max(1, this.contentRight - this.contentX);
        // 先按“不需要箭头”算一行能放几个；放不下再扣掉箭头区重算
        int perRowNoArrows = Math.max(1, (usable + CHIP_GAP) / (CHIP_MIN_W + CHIP_GAP));
        if (this.chipCount <= perRowNoArrows) {
            this.chipArrows = false;
            this.chipPerRow = Math.max(1, perRowNoArrows);
        } else {
            this.chipArrows = true;
            int narrowed = Math.max(1, (usable - ARROW_BAND + CHIP_GAP) / (CHIP_MIN_W + CHIP_GAP));
            this.chipPerRow = Math.max(1, narrowed);
        }

        this.bodyTop = this.chipTop + CHIP_H + 6;
        this.bodyBottom = this.panelY + this.panelH - FOOTER_H - 4;
        this.rowWidth = Math.max(120, this.contentRight - this.contentX);
    }

    // ------------------------------------------------------------------ 顶栏 / 底栏

    public int closeD() {
        return 22;
    }

    public int closeCx() {
        return this.panelX + this.panelW - 12 - closeD() / 2;
    }

    public int closeCy() {
        return this.panelY + HEADER_H / 2;
    }

    public int titleBarX() {
        return this.panelX + 14;
    }

    public int titleX() {
        return titleBarX() + 8;
    }

    public int titleY() {
        return this.panelY + (HEADER_H - 8) / 2;
    }

    public int footerButtonY() {
        return this.panelY + this.panelH - FOOTER_H + 6;
    }

    public int saveW() {
        return clamp(this.panelW / 4, 92, 132);
    }

    public int saveX() {
        return this.panelX + this.panelW - 12 - saveW();
    }

    public int saveH() {
        return 22;
    }

    public int saveY() {
        return this.panelY + this.panelH - FOOTER_H + 5;
    }

    // ------------------------------------------------------------------ 侧栏（大类）

    public int tabX() {
        return this.panelX + 8;
    }

    public int tabW() {
        return this.sidebarW - 16;
    }

    /** 侧栏可用高度（从标题下到页脚上）。 */
    private int tabBand() {
        int top = this.panelY + HEADER_H + 8;
        int bottom = this.panelY + this.panelH - FOOTER_H - 6;
        return Math.max(1, bottom - top);
    }

    public int tabY0() {
        return this.panelY + HEADER_H + 8;
    }

    /**
     * 每个大类页签的高：按可用高度**反算**，不写死。
     * <p>8 个大类要一起放下，所以高度由 {@code (可用高 - 7*间距)/8} 决定；间距能逐级压到 1px，
     * 页签高下限 10px —— 于是连 240×180 这种极限屏上也不会出现“最后一个页签压到底栏”。
     * 这 10px 是<b>取舍</b>：宁可页签挤一点，也不能让第 8 个大类点不到（点不到 = 功能消失）。</p>
     */
    public int tabH(int tabTotal) {
        int n = Math.max(1, tabTotal);
        int gap = tabGap(tabTotal);
        return clamp((tabBand() - (n - 1) * gap) / n, 10, 30);
    }

    /** 页签间距：能放 4px 就 4px，放不下自动压到 1px。 */
    public int tabGap(int tabTotal) {
        int n = Math.max(1, tabTotal);
        int band = tabBand();
        int wanted = 4;
        int minTab = 10;
        while (wanted > 1 && n * minTab + (n - 1) * wanted > band) {
            wanted--;
        }
        return Math.max(1, wanted);
    }

    public int tabY(int index, int tabTotal) {
        return tabY0() + index * (tabH(tabTotal) + tabGap(tabTotal));
    }

    // ------------------------------------------------------------------ 页片（永远一行）

    /** 页片区可用宽度（需要箭头时扣掉箭头区）。 */
    private int chipBandW() {
        int usable = Math.max(1, this.contentRight - this.contentX);
        return this.chipArrows ? Math.max(1, usable - ARROW_BAND) : usable;
    }

    public int chipW() {
        int perRow = Math.max(1, this.chipPerRow);
        int band = chipBandW();
        return Math.max(CHIP_MIN_W, (band - CHIP_GAP * (perRow - 1)) / perRow);
    }

    /**
     * 页片窗口的起始下标：让**当前页**始终可见（居中偏好，撞边界就贴边）。
     * <p>这是“一行页片”能表达 15 个页面的关键：翻页不靠猜，按当前页算。</p>
     */
    public int chipWindowStart(int currentIndex) {
        int perRow = Math.max(1, this.chipPerRow);
        if (this.chipCount <= perRow) {
            return 0;
        }
        int start = currentIndex - perRow / 2;
        return clamp(start, 0, this.chipCount - perRow);
    }

    /** 页片在窗口内的第 {@code slot} 格的 x（slot 从窗口起点算）。 */
    public int chipXAt(int slot) {
        return this.contentX + slot * (chipW() + CHIP_GAP);
    }

    /** 翻页箭头（‹ / ›）的矩形：{x, w}，两个按钮各 18px。 */
    public int arrowLeftX() {
        return this.contentRight - ARROW_BAND + 2;
    }

    public int arrowRightX() {
        return this.contentRight - 18;
    }

    public int arrowW() {
        return 18;
    }

    // ------------------------------------------------------------------ 其他

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public int sidebarDividerX() {
        return this.panelX + this.sidebarW;
    }
}
