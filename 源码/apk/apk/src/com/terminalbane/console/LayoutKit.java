package com.terminalbane.console;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

/**
 * 布局铁律 + 安全构造器（修774）。
 *
 * <p>这个项目在手机上踩过三次测量坑，全部来自同一类写法，这里固化成规则：
 * <ol>
 *   <li><b>不要在 wrap_content 高度的父容器里用 {@code height=MATCH_PARENT}</b> ——
 *       实测会被算成 0（修763：卡片的左侧强调条让整张卡片高度变 0）；</li>
 *   <li><b>不要依赖"同一窗口里改子 view 可见性 + 改窗口参数"来重排</b> ——
 *       某些 ROM 不重新测量（修765/766：面板只剩一条，最后靠独立窗口解决）；</li>
 *   <li><b>不要用滚动容器承载"必须看得见"的东西</b> ——
 *       实测 HorizontalScrollView 在悬浮/受限布局里视口只给一个子项宽度（修772：tab 只剩一个字）。</li>
 * </ol>
 *
 * <p>新代码请用这里的构造器：{@link #wrap()}、{@link #matchWidth()}、{@link #weight(float)}、
 * {@link #fixed(int, int)}；需要整块可滚动的列表，用 {@link #listRow()} 配合普通的垂直 LinearLayout。
 */
public final class LayoutKit {

    private LayoutKit() {
    }

    /** 宽 match + 高 wrap（最常用，等价于安全的默认值）。 */
    public static LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    /** 宽高都 wrap。 */
    public static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    /** 等分行里的一个格子：宽 0 + weight。 */
    public static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w);
    }

    /** 固定像素尺寸（悬浮窗这类受限布局优先用它，别用 wrap）。 */
    public static LinearLayout.LayoutParams fixed(int wPx, int hPx) {
        return new LinearLayout.LayoutParams(wPx, hPx);
    }

    /** 列表行：宽 match + 高 wrap，可选上边距。 */
    public static LinearLayout.LayoutParams listRow(Context c, int topMarginDp) {
        LinearLayout.LayoutParams p = matchWidth();
        p.topMargin = Skin.dp(c, topMarginDp);
        return p;
    }

    /** 自检：给一个容器里的子 view 检查"高度 MATCH_PARENT"违规，返回违规个数（诊断用）。 */
    public static int auditMatchParentHeight(ViewGroup group) {
        if (group == null) {
            return 0;
        }
        int bad = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            if (lp != null && lp.height == ViewGroup.LayoutParams.MATCH_PARENT
                    && group.getLayoutParams() != null
                    && group.getLayoutParams().height == ViewGroup.LayoutParams.WRAP_CONTENT) {
                bad++;
            }
        }
        return bad;
    }
}
