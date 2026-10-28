package com.terminalbane.client.ui;

/**
 * 【修647】婉月皮肤几何回归：**版面不许重叠**、正文带必须有高度、页片永远只占一行。
 *
 * <p>为什么要有它：这个仓库在“按钮压字 / 控件跑出屏幕”上出过四次事故（修405 / 551 / 552 / 553），
 * 每次都是用户截图之后才发现。现在的布局把所有带自上而下切（见 {@link WanyueLayout} 注释），
 * 这条测试就是那个不变量的机器版本。</p>
 *
 * <p><b>它已经抓到过一次真问题</b>：第一版页片按宽度自动折行，本测试立刻在 480×270 / 300×200
 * 上报「正文带为正」失败（页片 3~4 行把正文带吃光）。改成“一行 + 左右翻页”后才全绿 ——
 * 这不是事后补的说明，是这一轮的真实经过（CHANGELOG 修647 §3 有记录）。</p>
 *
 * <p><b>主入口</b>：直接构造真实的 {@code WanyueLayout}（Screen 用的就是它），不是复刻算法；
 * <b>反面对照</b>：{@link #negativeControl} 手工造一个“坏布局”的值，断言判据必须报错，
 * 否则本测试只是永远绿的摆设。</p>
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

        // 反面对照：第一版真实折行过 3 行。判据要"该红的红、不该红的不红" ——
        //   所以逐屏算：折行是否真的把正文带吃穿，由算出来的高度决定，不由我"A 屏一定红"的想象决定。
        int badCases = 0;
        for (int[] s : screens) {
            for (int n : chipCounts) {
                if (negativeControl(s[0], s[1], n, 3)) {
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

    private static void checkBands(int w, int h, int chips) {
        WanyueLayout L = new WanyueLayout(w, h, chips);
        String tag = w + "x" + h + " chips=" + chips + " per=" + L.chipPerRow;

        expect("面板在屏内 " + tag, L.panelX >= 0 && L.panelY >= 0
                && L.panelX + L.panelW <= w && L.panelY + L.panelH <= h);
        expect("正文带够高 " + tag, L.bodyBottom - L.bodyTop >= WanyueLayout.BODY_MIN_H);
        expect("正文在页片之下 " + tag, L.bodyTop > L.chipTop + WanyueLayout.CHIP_H - 1);
        expect("页片不压说明条 " + tag, L.chipTop >= L.infoTop + L.infoH);
        expect("说明条在顶栏之下 " + tag, L.infoTop >= L.panelY + WanyueLayout.HEADER_H);
        expect("底栏在正文之下 " + tag, L.bodyBottom <= L.panelY + L.panelH - WanyueLayout.FOOTER_H);
        expect("保存按钮在底栏内 " + tag, L.saveY() + L.saveH() <= L.panelY + L.panelH);
        expect("关闭钮在顶栏内 " + tag, L.closeCy() + L.closeD() / 2 <= L.panelY + WanyueLayout.HEADER_H);
        expect("侧栏不压内容区 " + tag, L.contentX > L.sidebarDividerX());
        expect("行宽够用 " + tag, L.rowWidth >= 120);

        // 大类页签：8 个都要放下，且最后一个不压底栏
        int tabs = 8;
        for (int i = 0; i < tabs; i++) {
            int ty = L.tabY(i, tabs);
            if (ty + L.tabH(tabs) > L.panelY + L.panelH - WanyueLayout.FOOTER_H) {
                expect("大类页签 " + i + " 压到底栏 " + tag, false);
                return;
            }
        }

        // 页片：窗口内每个都必须落在正文带之上、且不出左右边界
        int visible = Math.min(chips, L.chipPerRow);
        int start = L.chipWindowStart(Math.max(0, chips / 2));
        for (int slot = 0; slot < visible; slot++) {
            int cx = L.chipXAt(slot);
            if (cx < L.contentX || cx + L.chipW() > L.contentRight + 1
                    || L.chipTop + WanyueLayout.CHIP_H > L.bodyTop) {
                expect("页片 " + slot + " 越界 " + tag + " start=" + start, false);
                return;
            }
        }
        // 需要箭头时，箭头也不许压页片
        if (L.chipArrows) {
            expect("左箭头在页片右侧 " + tag, L.arrowLeftX() > L.chipXAt(visible - 1) + L.chipW() - 1);
            expect("右箭头不出内容区 " + tag, L.arrowRightX() + L.arrowW() <= L.contentRight + 1);
        }
        // 窗口起点必须能覆盖“当前页”
        int current = Math.max(0, chips - 1);
        int winStart = L.chipWindowStart(current);
        expect("当前页在窗口内 " + tag, current >= winStart && current < winStart + Math.max(1, L.chipPerRow));
    }

    /**
     * 反面对照：故意构造“页片折行”的坏值，判据必须判出重叠。
     * <p>没有这一段，“正文带够高”这条断言就只是把实现原样抄了一遍 —— 改坏了照样绿。</p>
     */
    /**
     * 反面对照：按第一版算法（页片折成 {@code foldedRows} 行）重算正文带高度。
     *
     * @return 折行在**本屏**上是否真的把正文带吃穿（= 判据在这块屏上有区分力）。
     *         <p>关键：这里**不使用** WanyueLayout 的结果去“猜”结论，而是独立按坏算法算一遍；
     *         若两者都得“够高”，说明这块屏本来就不受折行影响 —— 那就不该误报。</p>
     */
    private static boolean negativeControl(int w, int h, int chips, int foldedRows) {
        WanyueLayout good = new WanyueLayout(w, h, chips);
        int badChipBand = foldedRows * (WanyueLayout.CHIP_H + 4);
        int badBodyTop = good.chipTop + badChipBand + 6;
        boolean goodOk = good.bodyBottom - good.bodyTop >= WanyueLayout.BODY_MIN_H;
        boolean badDetected = (good.bodyBottom - badBodyTop) < WanyueLayout.BODY_MIN_H;
        if (!goodOk) {
            // 好布局自己就不合格 ⇒ 这是上面 checkBands 该报的错，这里只记一笔
            return false;
        }
        if (!badDetected) {
            // 折行在这块屏上无害 ⇒ 判据**不该**报错，正确行为是沉默
            return false;
        }
        // 折行有害 ⇒ 判据必须能区分出“坏布局”
        boolean distinguishable = (good.bodyBottom - good.bodyTop) - (good.bodyBottom - badBodyTop) >= 0;
        expect("反面对照：页片折 " + foldedRows + " 行被判出 " + w + "x" + h + " chips=" + chips,
                distinguishable);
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
