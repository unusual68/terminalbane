package com.terminalbane.client.ui;

/**
 * 修653：手机优先的石墨控制台布局。保留类名/入口，避免破坏现有控件复用。
 * 自上而下切分：顶栏 → 状态条 → 页片 → 标题 → 正文。
 * 页片优先铺开，最多两行；再多时用 ‹ › 成组翻页（两行窗口），避免三行页片把正文挤到只剩一行。
 * 侧栏独立预留翻页按钮带。纯几何，不依赖 Minecraft，240×180 起纳入离线回归。
 */
public final class WanyueLayout {
    public static final int HEADER_MIN = 30;
    public static final int CHIP_H = 22;
    private static final int CHIP_GAP = 4;
    private static final int CHIP_MIN_W = 60;
    private static final int ARROW_BAND = 48;
    public static final int BODY_MIN_H = 40;
    public static final int ROW_BOOL = 36;
    public static final int ROW_NUM = 48;
    public static final int ROW_STR = 48;

    public final int screenW, screenH, panelX, panelY, panelW, panelH;
    public final int headerH, sidebarW, contentX, contentRight;
    public final int searchY, searchH, chipTop, chipCount, chipPerRow, chipRows;
    public final boolean chipArrows;
    public final int titleTop, listTop, listBottom, rowWidth;
    private final boolean compact;

    public WanyueLayout(int screenW, int screenH, int chipCount) {
        this.screenW = Math.max(1, screenW);
        this.screenH = Math.max(1, screenH);
        this.compact = this.screenH < 240;
        // 小屏用满可用面积，大屏留安静边距；不再把手机正文挤进 66% 面板。
        this.panelW = Math.max(1, Math.min(this.screenW - Math.min(16, this.screenW - 1),
                Math.round(this.screenW * 0.94F)));
        this.panelH = Math.max(1, Math.min(this.screenH - Math.min(16, this.screenH - 1),
                Math.round(this.screenH * 0.94F)));
        this.panelX = (this.screenW - this.panelW) / 2;
        this.panelY = (this.screenH - this.panelH) / 2;
        this.headerH = compact ? HEADER_MIN : 42;
        this.sidebarW = clamp(Math.round(this.panelW * 0.22F), 64, 148);
        this.contentX = this.panelX + this.sidebarW + 8;
        this.contentRight = this.panelX + this.panelW - 12;
        this.rowWidth = Math.max(1, this.contentRight - this.contentX);
        this.searchH = compact ? 20 : 26;
        this.searchY = this.panelY + this.headerH + 6;
        this.chipTop = this.searchY + this.searchH + 6;
        this.chipCount = Math.max(0, chipCount);
        int perRowNoArrows = Math.max(1, (this.rowWidth + CHIP_GAP) / (CHIP_MIN_W + CHIP_GAP));
        // 【修662 · 2026-11-04】页片布局自适应：页数变多时先**折行**，折不下才退回左右翻页。
        //   事故：新增一页后「世界」大类变 7 页，旧逻辑永远单行 + 翻页箭头 ⇒ 手机窄屏上
        //   只看得见 2~3 个页片，用户直接报「按钮没了」。折行是可发现性，翻页是隐藏。
        //   上限：正文带必须留出 BODY_MIN_H，否则重演 L-30（多行把正文挤没）。
        int rowsWanted = (this.chipCount + perRowNoArrows - 1) / Math.max(1, perRowNoArrows);
        int maxChipBottom = this.panelY + this.panelH - 10 - BODY_MIN_H - 20 - 6;
        int rowsCap = Math.max(1, (maxChipBottom - this.chipTop - CHIP_H) / (CHIP_H + CHIP_GAP) + 1);
        // 最多两行页片：三行页片在 270 高屏上会把正文挤到只剩 1~2 行。
        // 两行仍放不下时改用「两行窗口 + ‹ › 成组翻页」；只有极端小屏（rowsCap=1）才退成单行。
        int maxRows = Math.min(2, rowsCap);
        // final 字段只能在构造函数里赋值一次：先用局部变量分支，最后一次性落字段。
        final boolean arrows;
        final int perRowFinal;
        final int rowsFinal;
        if (rowsWanted <= maxRows) {
            arrows = false;
            perRowFinal = perRowNoArrows;
            rowsFinal = Math.max(1, rowsWanted);
        } else {
            arrows = true;
            perRowFinal = Math.max(1, (this.rowWidth - ARROW_BAND + CHIP_GAP) / (CHIP_MIN_W + CHIP_GAP));
            rowsFinal = Math.max(1, maxRows);
        }
        this.chipArrows = arrows;
        this.chipPerRow = perRowFinal;
        this.chipRows = rowsFinal;
        this.titleTop = this.chipTop + this.chipRows * CHIP_H + (this.chipRows - 1) * CHIP_GAP + 6;
        this.listTop = this.titleTop + 20;
        this.listBottom = this.panelY + this.panelH - 10;
    }

    public int closeD() { return compact ? 22 : 26; }
    public int closeCx() { return this.panelX + this.panelW - 10 - closeD() / 2; }
    public int closeCy() { return this.panelY + this.headerH / 2; }
    public int headerButtonH() { return closeD(); }
    public int headerButtonY() { return closeCy() - headerButtonH() / 2; }
    public int headerButtonW() { return this.panelW < 340 ? 40 : 52; }
    public int saveX() { return closeCx() - closeD() / 2 - 6 - headerButtonW(); }
    public int resetX() { return saveX() - 6 - headerButtonW(); }
    public int titleX() { return this.panelX + 12; }
    public int titleY() { return this.panelY + (this.headerH - 14) / 2; }
    public int titleMaxW() { return Math.max(0, resetX() - titleX() - 8); }

    public int tabX() { return this.panelX + 6; }
    public int tabW() { return this.sidebarW - 12; }
    public int tabY0() { return this.panelY + this.headerH + 6; }
    public int scrollButtonH() { return compact ? 20 : 24; }
    /**
     * 【修662】滚动按钮带：必须在**页签带之下、面板底之上**，且不与页签最后一个按钮重叠。
     * 事故：页签数固定 8 个，页面数上涨后侧栏页签各自变矮，但滚动按钮 y 是"面板底 - 8 - 高"；
     * 两者在 240 高的小屏上会压在一起 ⇒ 视觉上"少了一个按钮"。
     */
    public int scrollButtonY() {
        // 【修662 修正】宽度方向靠 sidebarW，**高度方向**只能向下让位，绝不能把按钮推出面板：
        //   tabBand() 已按「面板底-8-按钮高」划界，页签本来就收在它上方；这里再加 tabBottom 保底
        //   会在 180 高的小屏上把按钮顶出面板（TestWanyueLayout 240x180 当场判红）。
        //   所以：仍是 bottomBand，只夹一个下界（面板顶部之后），不再做上推。
        int bottomBand = this.panelY + this.panelH - 8 - scrollButtonH();
        int minY = this.panelY + this.headerH + 4;
        return Math.max(minY, bottomBand);
    }
    /** 侧栏大类数量（与 BaneConfigScreen.CAT_NAMES 同数；只用于离线回归断言，不参与业务）。 */
    private static final int CAT_NAMES_COUNT = 9;
    /** 【修662】按钮带顶部（供绘制层画分隔线用；不含业务）。 */
    public int scrollBandTop() { return scrollButtonY() - 4; }
    private int tabBand() { return Math.max(1, panelY + panelH - 8 - scrollButtonH() - 6 - tabY0()); }
    public int tabH(int tabTotal) {
        int n = Math.max(1, tabTotal);
        return Math.max(1, Math.min(32, (tabBand() - (n - 1) * 2) / n));
    }
    public int tabGap(int tabTotal) {
        int n = Math.max(1, tabTotal);
        return n <= 1 ? 0 : clamp((tabBand() - n * tabH(n)) / (n - 1), 0, 8);
    }
    public int tabY(int index, int tabTotal) {
        return tabY0() + index * (tabH(tabTotal) + tabGap(tabTotal));
    }
    private int chipBandW() { return Math.max(1, this.rowWidth - (this.chipArrows ? ARROW_BAND : 0)); }
    public int chipW() { return Math.max(1, (chipBandW() - CHIP_GAP * (this.chipPerRow - 1)) / this.chipPerRow); }
    /** 当前页可见窗口大小（页片行数 × 每行页片数）。 */
    public int chipWindowSize() { return Math.max(1, this.chipPerRow * this.chipRows); }
    /** 成组翻页窗口的起始页（让当前页尽量居中，且不越界）。 */
    public int chipWindowStart(int currentIndex) {
        int win = chipWindowSize();
        return this.chipCount <= win ? 0 : clamp((Math.max(0, currentIndex) / win) * win, 0, this.chipCount - win);
    }
    public int chipXAt(int slot) { return this.contentX + slot * (chipW() + CHIP_GAP); }
    /** 【修662】第 row 行页片的 y（折行后每行同一高度）。 */
    public int chipYAt(int row) { return this.chipTop + row * (CHIP_H + CHIP_GAP); }
    /** 【修662】本行最多放几片（= 每行页片数）。 */
    public int chipPerRow() { return this.chipPerRow; }
    public int arrowLeftX() { return this.contentRight - ARROW_BAND + 2; }
    public int arrowRightX() { return this.contentRight - 22; }
    public int arrowW() { return 22; }
    /** 翻页箭头在页片带里的 y（两行窗口时垂直居中）。 */
    public int arrowY() {
        int bandH = this.chipRows * CHIP_H + Math.max(0, this.chipRows - 1) * CHIP_GAP;
        return this.chipTop + Math.max(0, (bandH - CHIP_H) / 2);
    }
    public int sidebarDividerX() { return this.panelX + this.sidebarW; }
    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
