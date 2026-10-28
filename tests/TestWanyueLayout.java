package com.terminalbane.client.ui;

/**
 * 【修648】婉月皮肤几何回归：**版面不许重叠**、正文带必须有高度、页片永远只占一行。
 *
 * <p>为什么要有它：这个仓库在“按钮压字 / 控件跑出屏幕”上出过四次事故（修405 / 551 / 552 / 553），
 * 每次都是用户截图之后才发现。现在的布局把所有带自上而下切（见 {@link WanyueLayout} 注释），
 * 这条测试就是那个不变量的机器版本。</p>
 *
 * <p><b>它抓到过一次真问题</b>（修647）：第一版页片按宽度自动折行，本测试立刻在 480×270 / 300×200
 * 上报「正文带为正」失败（页片 3~4 行把正文带吃光）。改成“一行 + 左右翻页”后才全绿。</p>
 *
 * <p><b>主入口</b>：直接构造真实的 {@code WanyueLayout}（Screen 用的就是它），不是复刻算法；
 * <b>反面对照</b>：{@link #foldedChipsHarmful} 独立按“折行”的坏算法重算一遍，判据必须能判出有害 ——
 * 否则本测试只是永远绿的摆设。</p>
 *
 * <p>另：{@link #referenceRatioChecks} 钉住“比例必须来自参照物”。
 * 参照物 {@code wanyue-n-key-ui} 的 {@code updateGeometry()} 写死了 panel 0.660/0.780、
 * header 0.115、sidebar 0.205 —— 我第一版自己改成了 0.92/0.92，看起来“更像现代 UI”，
 * 但那就<b>不是用户要的成品</b>。这条断言把六个比例与推导链一起钉死。</p>
 */
public final class TestWanyueLayout {

    private static int failed;
    private static int passed;

    public static void main(String[] args) {
        // 覆盖手机常见 GUI 缩放后的逻辑分辨率（含极窄、极矮、极宽）
        int[][] screens = {
                {320, 240}, {360, 240}, {427, 240}, {480, 270}, {640, 360},
                {854, 480}, {960, 540}, {1280, 720}, {1920, 1080}, {2340, 1080},
                {300, 200}, {2560, 1440}, {240, 180}
        };
        int[] chipCounts = {1, 3, 8, 11, 13, 26, 40};

        for (int[] s : screens) {
            for (int n : chipCounts) {
                checkBands(s[0], s[1], n);
            }
        }

        referenceRatioChecks();
        layoutConstantsChecks();

        // 反面对照：逐屏按“折行”的坏算法重算，必须至少在一屏上判出有害
        int badCases = 0;
        for (int[] s : screens) {
            for (int n : chipCounts) {
                if (foldedChipsHarmful(s[0], s[1], n, 3)) {
                    badCases++;
                }
            }
        }
        expect("反面对照至少在一个真实屏上判出折行有害", badCases > 0);

        System.out.println("== 婉月几何：通过 " + passed + " / 失败 " + failed + " ==");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 版面不变量

    private static void checkBands(int w, int h, int chips) {
        WanyueLayout L = new WanyueLayout(w, h, chips);
        String tag = w + "x" + h + " chips=" + chips + " per=" + L.chipPerRow;

        expect("面板在屏内 " + tag, L.panelX >= 0 && L.panelY >= 0
                && L.panelX + L.panelW <= w && L.panelY + L.panelH <= h);
        expect("正文带够高 " + tag, L.listBottom - L.listTop >= WanyueLayout.BODY_MIN_H);
        expect("搜索框在顶栏之下 " + tag, L.searchY >= L.panelY + L.headerH);
        expect("页片在搜索框之下 " + tag, L.chipTop >= L.searchY + L.searchH);
        expect("小节标题在页片之下 " + tag, L.titleTop >= L.chipTop + WanyueLayout.CHIP_H);
        expect("列表在标题之下 " + tag, L.listTop > L.titleTop);
        expect("列表底在面板内 " + tag, L.listBottom <= L.panelY + L.panelH);
        expect("行宽够用 " + tag, L.rowWidth >= 120);
        expect("侧栏不压内容区 " + tag, L.contentX > L.sidebarDividerX());

        // 顶栏三件套互不重叠：标题 < 重置 < 保存 < 关闭
        expect("顶栏按钮不压关闭钮 " + tag,
                L.saveX() + L.headerButtonW() <= L.closeCx() - L.closeD() / 2);
        expect("重置在保存左侧 " + tag, L.resetX() + L.headerButtonW() <= L.saveX());
        expect("顶栏按钮不出面板左界 " + tag, L.resetX() > L.panelX);

        // 大类页签：8 个都要放下，且最后一个不压面板底
        int tabs = 8;
        for (int i = 0; i < tabs; i++) {
            int ty = L.tabY(i, tabs);
            if (ty + L.tabH(tabs) > L.panelY + L.panelH) {
                expect("大类页签 " + i + " 跑出面板 " + tag, false);
                return;
            }
        }

        // 页片：窗口内每个都必须落在页片带之上、且不出左右边界
        int visible = Math.min(chips, L.chipPerRow);
        for (int slot = 0; slot < visible; slot++) {
            int cx = L.chipXAt(slot);
            if (cx < L.contentX || cx + L.chipW() > L.contentRight + 1
                    || L.chipTop + WanyueLayout.CHIP_H > L.titleTop) {
                expect("页片 " + slot + " 越界 " + tag, false);
                return;
            }
        }
        if (L.chipArrows) {
            expect("左箭头在页片右侧 " + tag, L.arrowLeftX() > L.chipXAt(visible - 1) + L.chipW() - 1);
            expect("右箭头不出内容区 " + tag, L.arrowRightX() + L.arrowW() <= L.contentRight + 1);
        }
        int current = Math.max(0, chips - 1);
        int winStart = L.chipWindowStart(current);
        expect("当前页在窗口内 " + tag,
                current >= winStart && current < winStart + Math.max(1, L.chipPerRow));
    }

    // ------------------------------------------------------------------ 比例必须来自参照物

    /**
     * 钉住参照物的六个比例与推导链。
     *
     * <p>用“反推”而不是“读常量”：从真实构造出来的 layout 反算出比例，再与参照物源码里的数字比。
     * 这样即使有人把常量改名、或者把公式换成别的等价写法，只要**结果**变了就会被抓到。</p>
     */
    private static void referenceRatioChecks() {
        // 选一块不受 max/min 下限干扰的屏：1600×900 ⇒ panel = 1056×702
        int w = 1600;
        int h = 900;
        WanyueLayout L = new WanyueLayout(w, h, 8);

        int expectPanelW = Math.round(w * 0.660F);
        int expectPanelH = Math.round(h * 0.780F);
        expect("面板宽 = 屏宽×0.660（参照物）", Math.abs(L.panelW - expectPanelW) <= 1);
        expect("面板高 = 屏高×0.780（参照物）", Math.abs(L.panelH - expectPanelH) <= 1);
        expect("顶栏高 = 面板高×0.115（参照物）", Math.abs(L.headerH - Math.round(L.panelH * 0.115F)) <= 1);

        // 侧栏 0.205，但在 76..116 之间夹住
        int rawSidebar = Math.round(L.panelW * 0.205F);
        int expectSidebar = Math.max(76, Math.min(116, rawSidebar));
        expect("侧栏宽 = clamp(面板宽×0.205, 76, 116)", L.sidebarW == expectSidebar);

        expect("内容左 = panelX + sidebar + max(8, panelW/48)",
                L.contentX == L.panelX + L.sidebarW + Math.max(8, L.panelW / 48));
        expect("内容右 = panelX + panelW - max(10, panelW/36)",
                L.contentRight == L.panelX + L.panelW - Math.max(10, L.panelW / 36));
        expect("搜索高 = clamp(面板高/12, 20, 28)",
                L.searchH == Math.max(20, Math.min(28, L.panelH / 12)));
        expect("搜索 y = panelY + headerH + 10", L.searchY == L.panelY + L.headerH + 10);
        expect("列表底 = panelY + panelH - 12", L.listBottom == L.panelY + L.panelH - 12);
        expect("关闭钮直径 = max(20, 面板高/14)", L.closeD() == Math.max(20, L.panelH / 14));

        // 极窄屏：面板必须让位给屏幕（min(屏-16, ...)）
        WanyueLayout tiny = new WanyueLayout(300, 200, 8);
        expect("极窄屏面板不超出屏幕", tiny.panelW <= 300 - 16 + 1 || tiny.panelW <= 300);
    }

    /** 行高常量必须与参照物 drawOption 的 28/42/44 一致。 */
    private static void layoutConstantsChecks() {
        expect("开关行高 = 28（参照物）", WanyueLayout.ROW_BOOL == 28);
        expect("数值行高 = 42（参照物）", WanyueLayout.ROW_NUM == 42);
        expect("文本行高 = 44（参照物）", WanyueLayout.ROW_STR == 44);
    }

    // ------------------------------------------------------------------ 反面对照

    /**
     * 按第一版（页片折行）的坏算法独立重算一次正文带高度。
     *
     * @return 折行在**本屏**上是否真的把正文带吃穿。
     *         <p>关键：这里不拿 WanyueLayout 的结论去“猜”，而是按坏算法自己算；
     *         折行在本屏无害 ⇒ 正确行为是**沉默**（不报错），否则就是误报。</p>
     */
    private static boolean foldedChipsHarmful(int w, int h, int chips, int foldedRows) {
        WanyueLayout good = new WanyueLayout(w, h, chips);
        int badChipBand = foldedRows * (WanyueLayout.CHIP_H + 4);
        int badTitleTop = good.chipTop + badChipBand + 8;
        int badListTop = badTitleTop + 15;
        boolean goodOk = good.listBottom - good.listTop >= WanyueLayout.BODY_MIN_H;
        boolean badDetected = (good.listBottom - badListTop) < WanyueLayout.BODY_MIN_H;
        if (!goodOk || !badDetected) {
            return false;
        }
        expect("反面对照：页片折 " + foldedRows + " 行被判出 " + w + "x" + h + " chips=" + chips, true);
        return true;
    }

    private static void expect(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("  ✗ " + name);
        }
    }
}
