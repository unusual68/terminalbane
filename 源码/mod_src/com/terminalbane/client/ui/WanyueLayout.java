package com.terminalbane.client.ui;

/**
 * 「婉月」皮肤的几何布局（2026-10-29 · 修648）。
 *
 * <p><b>本文件的比例全部来自参照物源码</b>（{@code wanyue-n-key-ui} 的
 * {@code LegacyWanYueConfigScreen.updateGeometry()}），不是估的：
 * <pre>
 * panelW = min(w-16, max(300, w*0.660))      panelH = min(h-16, max(260, h*0.780))
 * headerH = max(30, panelH*0.115)            sidebarW = clamp(panelW*0.205, 76, 116)
 * contentX = panelX + sidebarW + max(8, panelW/48)
 * contentRight = panelX + panelW - max(10, panelW/36)
 * searchH = max(20, min(28, panelH/12))      searchY = panelY + headerH + 10
 * listBottom = panelY + panelH - 12
 * </pre>
 * </p>
 *
 * <p>版面带（自上而下，各带互不重叠）：
 * <pre>
 * ┌───────────────────────────────────────────────┐
 * │ 婉月 · 设置                  [重置][保存]  (×) │  headerH
 * ├────────┬──────────────────────────────────────┤
 * │ 基础   │ ( 搜索设置            )               │  搜索胶囊
 * │ 战斗   │ [页片][页片][页片]  ‹ ›              │  页片一行（我方多出来的层次）
 * │ 其它   │ 战斗 · 处决与暴击                     │  小节标题
 * │ 风格   │ 悖论裁定一刀必杀              (开关)  │  行（文字 + 右侧控件 + 分隔线）
 * │  ...   │ 无穷湮灭半径   0.5        ●────      │
 * └────────┴──────────────────────────────────────┘
 * </pre>
 * </p>
 *
 * <p><b>为什么单开一个类</b>：这个仓库在版面重叠上出过多次事故（修405/551/552/553 都是
 * “按钮压字 / 跑到屏幕外”）。重叠的根因不是“算错一个数”，而是<b>各区块各自算 y</b>。
 * 这里每个带按顺序自上而下切，每个带只在自己的区间取位，“两个控件抢同一块地方”结构上不成立。</p>
 *
 * <p><b>页片为什么必须一行</b>（修647 的教训 L-30）：按宽度自动折行是乘法（行数×行高），
 * 别的带是加法 ⇒ 屏幕越矮抢得越狠，480×270 上会把正文带吃成负数。这里页片永远一行，
 * 放不下就左右翻页；大类页签高度由可用高度反算。</p>
 *
 * <p>纯几何、无状态、不碰渲染，且<b>刻意不 import 任何 net.minecraft 类</b> ——
 * 这样 {@code tests/TestWanyueLayout.java} 能脱离客户端直接单测。</p>
 */
public final class WanyueLayout {

    // ---- 参照物比例（改这几个数就是改“像不像”）----
    private static final float PANEL_W_RATIO = 0.660F;
    private static final float PANEL_H_RATIO = 0.780F;
    private static final float HEADER_RATIO = 0.115F;
    private static final float SIDEBAR_RATIO = 0.205F;

    public static final int HEADER_MIN = 30;
    /** 页片高（一行）。 */
    public static final int CHIP_H = 16;
    private static final int CHIP_GAP = 4;
    private static final int CHIP_MIN_W = 44;
    private static final int ARROW_BAND = 36;
    /** 正文带最小高度（低于它说明版面算法坏了，测试会判红）。 */
    public static final int BODY_MIN_H = 40;

    /** 行高（与参照物 drawOption 一致）。 */
    public static final int ROW_BOOL = 28;
    public static final int ROW_NUM = 42;
    public static final int ROW_STR = 44;

    public final int screenW;
    public final int screenH;
    public final int panelX;
    public final int panelY;
    public final int panelW;
    public final int panelH;

    /** 顶栏高（按面板高算）。 */
    public final int headerH;
    /** 侧栏宽（竖排大类）。 */
    public final int sidebarW;
    public final int contentX;
    public final int contentRight;

    /** 搜索胶囊。 */
    public final int searchY;
    public final int searchH;
    /** 页片（永远一行）。 */
    public final int chipTop;
    public final int chipCount;
    public final int chipPerRow;
    public final boolean chipArrows;
    /** 小节标题（“战斗 · 处决与暴击”）。 */
    public final int titleTop;
    /** 正文（列表）带。 */
    public final int listTop;
    public final int listBottom;
    /** 行卡片可用宽度。 */
    public final int rowWidth;

    public WanyueLayout(int screenW, int screenH, int chipCount) {
        this.screenW = Math.max(1, screenW);
        this.screenH = Math.max(1, screenH);

        // —— 参照物 updateGeometry() 的逐行翻译（顺序都不能换）——
        int viewportW = Math.max(1, this.screenW - 16);
        int viewportH = Math.max(1, this.screenH - 16);
        this.panelW = Math.max(1, Math.min(viewportW, Math.max(300, Math.round(this.screenW * PANEL_W_RATIO))));
        this.panelH = Math.max(1, Math.min(viewportH, Math.max(260, Math.round(this.screenH * PANEL_H_RATIO))));
        this.panelX = (this.screenW - this.panelW) / 2;
        this.panelY = (this.screenH - this.panelH) / 2;

        this.headerH = Math.max(HEADER_MIN, Math.round(this.panelH * HEADER_RATIO));
        this.sidebarW = clamp(Math.round(this.panelW * SIDEBAR_RATIO), 76, 116);
        this.contentX = this.panelX + this.sidebarW + Math.max(8, this.panelW / 48);
        this.contentRight = this.panelX + this.panelW - Math.max(10, this.panelW / 36);
        this.searchH = Math.max(20, Math.min(28, this.panelH / 12));
        this.searchY = this.panelY + this.headerH + 10;

        // 页片（参照物没有这一层：它 4 个类目就装完了，我方 8 类共 69 页 ⇒ 需要第二层导航）
        this.chipTop = this.searchY + this.searchH + 7;
        this.chipCount = Math.max(0, chipCount);
        int usable = Math.max(1, this.contentRight - this.contentX);
        int perRowNoArrows = Math.max(1, (usable + CHIP_GAP) / (CHIP_MIN_W + CHIP_GAP));
        if (this.chipCount <= perRowNoArrows) {
            this.chipArrows = false;
            this.chipPerRow = Math.max(1, perRowNoArrows);
        } else {
            this.chipArrows = true;
            this.chipPerRow = Math.max(1, (usable - ARROW_BAND + CHIP_GAP) / (CHIP_MIN_W + CHIP_GAP));
        }

        this.titleTop = this.chipTop + CHIP_H + 8;
        this.listTop = this.titleTop + 15;
        this.listBottom = this.panelY + this.panelH - 12;
        this.rowWidth = Math.max(120, this.contentRight - this.contentX);
    }

    // ------------------------------------------------------------------ 顶栏

    public int closeD() {
        return Math.max(20, this.panelH / 14);
    }

    public int closeCx() {
        return this.panelX + this.panelW - 14 - closeD() / 2;
    }

    public int closeCy() {
        return this.panelY + 10 + closeD() / 2;
    }

    public int headerButtonH() {
        return Math.max(18, closeD() - 2);
    }

    public int headerButtonY() {
        return this.panelY + 10;
    }

    public int headerButtonW() {
        return 46;
    }

    public int saveX() {
        return this.panelX + this.panelW - 14 - closeD() - 8 - headerButtonW();
    }

    public int resetX() {
        return saveX() - 6 - headerButtonW();
    }

    public int titleX() {
        return this.panelX + 14;
    }

    public int titleY() {
        return this.panelY + 12;
    }

    // ------------------------------------------------------------------ 侧栏（大类）

    public int tabX() {
        return this.panelX + 10;
    }

    public int tabW() {
        return this.sidebarW - 20;
    }

    private int tabBand() {
        int top = this.panelY + this.headerH + 10;
        int bottom = this.panelY + this.panelH - 10;
        return Math.max(1, bottom - top);
    }

    public int tabY0() {
        return this.panelY + this.headerH + 10;
    }

    /** 页签高：参照物口径 clamp(20,25, available/count - 3)，下限压到 12 以适配 8 大类。 */
    public int tabH(int tabTotal) {
        int n = Math.max(1, tabTotal);
        return clamp(tabBand() / n - 3, 12, 25);
    }

    public int tabGap(int tabTotal) {
        int n = Math.max(1, tabTotal);
        int avail = tabBand() - n * tabH(tabTotal);
        return clamp(n <= 1 ? 0 : avail / (n - 1), 1, 12);
    }

    public int tabY(int index, int tabTotal) {
        return tabY0() + index * (tabH(tabTotal) + tabGap(tabTotal));
    }

    // ------------------------------------------------------------------ 页片（一行）

    private int chipBandW() {
        int usable = Math.max(1, this.contentRight - this.contentX);
        return this.chipArrows ? Math.max(1, usable - ARROW_BAND) : usable;
    }

    public int chipW() {
        int perRow = Math.max(1, this.chipPerRow);
        return Math.max(CHIP_MIN_W, (chipBandW() - CHIP_GAP * (perRow - 1)) / perRow);
    }

    public int chipWindowStart(int currentIndex) {
        int perRow = Math.max(1, this.chipPerRow);
        if (this.chipCount <= perRow) {
            return 0;
        }
        return clamp(currentIndex - perRow / 2, 0, this.chipCount - perRow);
    }

    public int chipXAt(int slot) {
        return this.contentX + slot * (chipW() + CHIP_GAP);
    }

    public int arrowLeftX() {
        return this.contentRight - ARROW_BAND + 2;
    }

    public int arrowRightX() {
        return this.contentRight - 16;
    }

    public int arrowW() {
        return 16;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public int sidebarDividerX() {
        return this.panelX + this.sidebarW;
    }
}
