package com.terminalbane.console;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 视觉层：色板、渐变、圆角、胶囊、状态点、标题栏。
 *
 * <p>设计取向（手机上远看也要清楚）：深色底 + 青/紫双强调 + 卡片分层 + 统一 12dp 间距；
 * 所有圆角/描边都走 {@link GradientDrawable}，不依赖 XML drawable。
 */
public final class Skin {

    /** 背景（更深，衬托卡片）。 */
    public static final int BG = 0xFF0B0E14;
    /** 卡片底。 */
    public static final int CARD = 0xFF151A23;
    /** 卡片内层（行/输入框）。 */
    public static final int INNER = 0xFF1D2430;
    /** 描边。 */
    public static final int LINE = 0xFF232B38;
    /** 主文字。 */
    public static final int TXT = 0xFFE8EEF7;
    /** 次文字。 */
    public static final int DIM = 0xFF8B98A9;
    /** 强调（青）。 */
    public static final int CYAN = 0xFF22D3EE;
    /** 强调（紫）。 */
    public static final int VIOLET = 0xFFA78BFA;
    public static final int GOOD = 0xFF34D399;
    public static final int WARN = 0xFFFBBF24;
    public static final int BAD = 0xFFF87171;

    private Skin() {
    }

    public static int dp(Context c, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    public static GradientDrawable round(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable outline(Context c, int color, int radiusDp, int lineColor) {
        GradientDrawable g = round(c, color, radiusDp);
        g.setStroke(Math.max(1, dp(c, 1)), lineColor);
        return g;
    }

    /** 对角渐变（悬浮球/强调块）。 */
    public static GradientDrawable gradient(Context c, int from, int to, int radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{from, to});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /**
     * 卡片：底 + 描边 + **顶部**强调条。
     *
     * <p>【修763】原来强调条在左侧且 height=MATCH_PARENT，父容器高度是 WRAP_CONTENT
     * ⇒ Android 测量时出现"高度循环依赖"，实测结果是**卡片高度被算成 0**（面板挡在屏幕上却一片空白）。
     * 现在改成水平条（宽 MATCH_PARENT / 高固定 3dp），彻底避开这个坑。
     */
    /** 卡片（默认青色强调条）：与旧 `Ui.card` 同签名，合并调用点用。 */
    public static LinearLayout card(Context c, LinearLayout parent) {
        return card(c, parent, CYAN);
    }

    /** 分组小标题（默认青色）：与旧 `Ui.section` 同签名。 */
    public static TextView section(Context c, String s) {
        return section(c, s, CYAN);
    }

    /** 通过/失败配色（旧 `Ui.colorOf`）。 */
    public static int colorOf(boolean ok) {
        return ok ? GOOD : BAD;
    }

    public static LinearLayout card(Context c, LinearLayout parent, int accent) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(outline(c, CARD, 14, LINE));
        box.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 12));

        View bar = new View(c);
        bar.setBackground(round(c, accent, 2));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(2, dp(c, 3)));
        bp.bottomMargin = dp(c, 8);
        box.addView(bar, bp);

        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, 8);
        parent.addView(box, p);
        return box;
    }

    /** 卡片里的小标题。 */
    public static TextView head(Context c, String s, int accent) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(accent);
        t.setTextSize(13);
        t.setPadding(0, 0, 0, dp(c, 6));
        return t;
    }

    // ================================================================== v67 视觉升级

    /**
     * 玻璃卡片：自上而下的极淡强调渐变 + 顶部高光描边 + 圆角。
     *
     * <p>和 {@link #card} 的区别：card 只有一根顶部色条，适合"信息块"；
     * glass 整块带渐变与高光，适合"可操作分区"，两者叠在同一页也不打架。
     */
    public static LinearLayout glass(Context c, LinearLayout parent, int accent) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{blend(accent, 0xFF1A2130, 10), 0xFF12161E});
        g.setCornerRadius(dp(c, 16));
        g.setStroke(Math.max(1, dp(c, 1)), blend(accent, LINE, 28));
        box.setBackground(g);
        box.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 12));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, 10);
        parent.addView(box, p);
        return box;
    }

    /**
     * 玻璃卡片的卡头：左侧 3dp 竖条 + 标题 + 可选副标题 + 右侧动作。
     * 返回整行，调用方直接 add 进 card 即可。
     */
    public static LinearLayout cardHead(Context c, String title, String sub, int accent, View right) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, 0, dp(c, 8));

        View bar = new View(c);
        bar.setBackground(round(c, accent, 2));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(c, 3), dp(c, 15));
        bp.rightMargin = dp(c, 8);
        row.addView(bar, bp);

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(c);
        t.setText(title);
        t.setTextColor(TXT);
        t.setTextSize(13);
        t.setSingleLine(true);
        col.addView(t);
        if (sub != null && sub.length() > 0) {
            TextView s = new TextView(c);
            s.setText(sub);
            s.setTextColor(blend(accent, DIM, 40));
            s.setTextSize(10);
            s.setSingleLine(true);
            col.addView(s);
        }
        row.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (right != null) {
            row.addView(right);
        }
        return row;
    }

    /** 左右淡出的分割线（比纯色线柔和，不切碎版面）。 */
    public static View dividerFade(Context c) {
        View v = new View(c);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00FFFFFF, LINE, 0x00FFFFFF});
        v.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        lp.topMargin = dp(c, 8);
        lp.bottomMargin = dp(c, 2);
        v.setLayoutParams(lp);
        return v;
    }

    /**
     * 统一按压反馈：按下缩到 0.96 + 微透明，抬起弹回。
     *
     * <p>返回 false 让 View 继续走自己的 onTouchEvent ⇒ OnClickListener 不受影响。
     */
    public static void press(View v) {
        if (v == null) {
            return;
        }
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        view.animate().scaleX(0.96f).scaleY(0.96f)
                                .alpha(0.82f).setDuration(70).start();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        view.animate().scaleX(1f).scaleY(1f)
                                .alpha(1f).setDuration(120).start();
                        break;
                    default:
                        break;
                }
                return false;
            }
        });
    }

    /** 小状态灯：外圈半透明光晕 + 实心点（比纯文字 ● 更有"活着"的感觉）。 */
    public static LinearLayout lamp(Context c, int color) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        View glow = new View(c);
        glow.setBackground(round(c, blend(color, 0xFF000000, 22), 5));
        h.addView(glow, new LinearLayout.LayoutParams(dp(c, 10), dp(c, 10)));
        return h;
    }

    /** 发光的实心圆点（View）。 */
    public static View dotView(Context c, int color, int sizeDp) {
        View v = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setStroke(Math.max(1, dp(c, 1)), blend(color, 0xFFFFFFFF, 45));
        v.setBackground(g);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return v;
    }

    /** 迷你标签（key:value 的紧凑版，用于状态胶囊条）。 */
    public static TextView tag(Context c, String k, String v, int color) {
        TextView t = new TextView(c);
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        int s = sb.length();
        sb.append(k);
        sb.setSpan(new android.text.style.ForegroundColorSpan(DIM), s, sb.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s = sb.length();
        sb.append(" ").append(v);
        sb.setSpan(new android.text.style.ForegroundColorSpan(color), s, sb.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        t.setText(sb);
        t.setTextSize(11);
        t.setSingleLine(true);
        GradientDrawable g = round(c, blend(color, CARD, 12), 9);
        g.setStroke(Math.max(1, dp(c, 1)), blend(color, LINE, 38));
        t.setBackground(g);
        t.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        return t;
    }

    /** 圆角方标（logo / 图标底座）。 */
    public static TextView tile(Context c, String glyph, int accent, int sizeDp, int radiusDp) {
        TextView t = new TextView(c);
        t.setText(glyph);
        t.setTextColor(filledText(accent));
        t.setTextSize(sizeDp > 34 ? 16 : 13);
        t.setGravity(Gravity.CENTER);
        t.setBackground(gradient(c, accent, blend(accent, 0xFF000000, 35), radiusDp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp));
        t.setLayoutParams(lp);
        return t;
    }

    public static TextView text(Context c, String s, int color, int sp) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(sp);
        t.setLineSpacing(0f, 1.12f);
        t.setPadding(0, dp(c, 2), 0, dp(c, 2));
        return t;
    }

    public static TextView mono(Context c, String s, int color) {
        TextView t = text(c, s, color, 10);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        return t;
    }

    /** 胶囊按钮：filled 或描边。 */
    public static TextView pill(Context c, String label, boolean filled, int color,
                                View.OnClickListener l) {
        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(12);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 12), dp(c, 7), dp(c, 12), dp(c, 7));
        if (filled) {
            t.setTextColor(filledText(color));
            t.setBackground(round(c, color, 18));
        } else {
            t.setTextColor(color);
            t.setBackground(outline(c, 0x00000000, 18, color));
        }
        if (l != null) {
            t.setOnClickListener(l);
        }
        press(t);
        return t;
    }

    /** 填充色上的文字：亮色底用深字，暗色底用白字。 */
    static int filledText(int bg) {
        int r = Color.red(bg);
        int g = Color.green(bg);
        int b = Color.blue(bg);
        int lum = (r * 299 + g * 587 + b * 114) / 1000;
        return lum > 150 ? 0xFF0B0E14 : 0xFFFFFFFF;
    }

    /**
     * 面板里的按钮（用 TextView 实现，带最小高度）。
     *
     * <p>为什么不用 Button：Button 有自己的 minWidth/minHeight 与 allCaps，在窄面板里会挤成一团；
     * TextView + padding + 最小高度在悬浮窗这种受限布局里更可控。
     */
    public static TextView btn(Context c, String label, View.OnClickListener l) {
        TextView t = new TextView(c);
        t.setText(label);
        t.setTextSize(12);
        t.setTextColor(TXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 8), dp(c, 7), dp(c, 8), dp(c, 7));
        t.setMinHeight(dp(c, 38));
        t.setMinWidth(dp(c, 40));
        t.setBackground(outline(c, INNER, 10, LINE));
        t.setClickable(true);
        if (l != null) {
            t.setOnClickListener(l);
        }
        press(t);
        return t;
    }

    /** 颜色混合（a 占 pct%）。 */
    public static int blend(int a, int b, int pct) {
        int p = Math.max(0, Math.min(100, pct));
        int r = (Color.red(a) * p + Color.red(b) * (100 - p)) / 100;
        int g = (Color.green(a) * p + Color.green(b) * (100 - p)) / 100;
        int bl = (Color.blue(a) * p + Color.blue(b) * (100 - p)) / 100;
        return Color.rgb(r, g, bl);
    }

    /** 顶部渐变标题栏：大标题 + 副标题 + 右侧动作。 */
    public static LinearLayout header(Context c, String title, String sub, int accent,
                                     View right) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{blend(accent, CARD, 22), CARD});
        g.setCornerRadius(dp(c, 18));
        g.setStroke(Math.max(1, dp(c, 1)), blend(accent, LINE, 35));
        h.setBackground(g);
        h.setPadding(dp(c, 14), dp(c, 12), dp(c, 12), dp(c, 12));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(c);
        t.setText(title);
        t.setTextColor(TXT);
        t.setTextSize(18);
        t.setLetterSpacing(0.02f);
        t.setShadowLayer(6f, 0f, 2f, blend(accent, 0xFF000000, 60));
        col.addView(t);
        if (sub != null && sub.length() > 0) {
            TextView st = new TextView(c);
            st.setText(sub);
            st.setTextColor(blend(accent, DIM, 45));
            st.setTextSize(11);
            col.addView(st);
        }
        h.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (right != null) {
            h.addView(right);
        }
        return h;
    }

    /** 状态徽标（圆角 + 色点 + 文字）。 */
    public static TextView badge(Context c, String text, int color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(11);
        t.setPadding(dp(c, 10), dp(c, 5), dp(c, 10), dp(c, 5));
        GradientDrawable g = round(c, blend(color, CARD, 18), 12);
        g.setStroke(Math.max(1, dp(c, 1)), blend(color, LINE, 45));
        t.setBackground(g);
        return t;
    }

    /** 下划线式 tab 条（选中：强调色 + 2dp 底线）。 */
    public static LinearLayout tabBar(Context c, String[] labels, int selected, int accent,
                                      View.OnClickListener[] ls) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < labels.length; i++) {
            final boolean on = i == selected;
            LinearLayout one = new LinearLayout(c);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER);
            one.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 6));
            TextView t = new TextView(c);
            t.setText(labels[i]);
            t.setTextSize(13);
            t.setTextColor(on ? accent : DIM);
            t.setGravity(Gravity.CENTER);
            one.addView(t);
            View line = new View(c);
            line.setBackgroundColor(on ? accent : 0x00000000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    dp(c, on ? 22 : 0), Math.max(2, dp(c, 2)));
            lp.topMargin = dp(c, 4);
            one.addView(line, lp);
            one.setClickable(true);
            if (ls != null && i < ls.length && ls[i] != null) {
                one.setOnClickListener(ls[i]);
            }
            bar.addView(one, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        return bar;
    }

    /** 滑块式开关（track + thumb），返回容器；点击回调由调用方给。 */
    public static LinearLayout sliderSwitch(Context c, boolean on, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));
        int w = dp(c, 42);
        int h = dp(c, 24);
        box.setMinimumWidth(w);
        GradientDrawable track = round(c, on ? blend(GOOD, CARD, 45) : INNER, 12);
        track.setStroke(Math.max(1, dp(c, 1)), on ? GOOD : LINE);
        box.setBackground(track);
        box.setLayoutParams(new LinearLayout.LayoutParams(w, h));

        View thumb = new View(c);
        GradientDrawable tg = round(c, on ? GOOD : DIM, 10);
        thumb.setBackground(tg);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18));
        tp.leftMargin = on ? dp(c, 19) : dp(c, 2);
        box.addView(thumb, tp);
        if (l != null) {
            box.setOnClickListener(l);
            thumb.setClickable(false);
        }
        press(box);
        return box;
    }

    /** 带图标的按钮（emoji + 文字）。 */
    public static TextView iconBtn(Context c, String icon, String label,
                                   View.OnClickListener l) {
        TextView t = new TextView(c);
        t.setText(icon + "\n" + label);
        t.setTextSize(11);
        t.setTextColor(TXT);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0f, 1.1f);
        // 【修837】原来 52dp 高 + 上下 8dp padding，三行排下来又高又挤
        t.setPadding(dp(c, 4), dp(c, 5), dp(c, 4), dp(c, 5));
        t.setMinHeight(dp(c, 40));
        t.setBackground(outline(c, INNER, 12, LINE));
        t.setClickable(true);
        if (l != null) {
            t.setOnClickListener(l);
        }
        press(t);
        return t;
    }

    /** 分段控件（3 段以内）：选中项填充半透明强调色，未选只描边。 */
    public static LinearLayout seg(Context c, String[] labels, int selected, int accent,
                                   View.OnClickListener[] ls) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < labels.length; i++) {
            boolean on = i == selected;
            TextView b = new TextView(c);
            b.setText(labels[i]);
            b.setTextSize(13);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(c, 6), dp(c, 10), dp(c, 6), dp(c, 10));
            if (on) {
                b.setTextColor(accent);
                GradientDrawable g = round(c, (accent & 0x00FFFFFF) | 0x33000000, 11);
                g.setStroke(Math.max(1, dp(c, 1)), accent);
                b.setBackground(g);
            } else {
                b.setTextColor(DIM);
                b.setBackground(outline(c, INNER, 11, LINE));
            }
            b.setClickable(true);
            if (ls != null && i < ls.length && ls[i] != null) {
                b.setOnClickListener(ls[i]);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = i == labels.length - 1 ? 0 : dp(c, 4);
            row.addView(b, lp);
        }
        return row;
    }

    /** 危险动作按钮（红描边 + 深底）。 */
    public static TextView danger(Context c, String label, View.OnClickListener l) {
        TextView t = btn(c, label, l);
        t.setTextColor(BAD);
        GradientDrawable g = round(c, 0x33F87171, 10);
        g.setStroke(Math.max(1, dp(c, 1)), BAD);
        t.setBackground(g);
        return t;
    }

    /** 【修966】带图标的开关按钮：开着绿字绿底+绿描边，关着灰字灰底；点击后由调用方重绘。 */
    public static TextView toggleIconBtn(Context c, String icon, String label, boolean on,
                                         View.OnClickListener l) {
        TextView t = iconBtn(c, icon, label, l);
        paintToggle(t, on);
        return t;
    }

    /** 只重绘开关色，不重建 View（点击即时反馈用）。 */
    public static void paintToggle(TextView t, boolean on) {
        if (t == null) {
            return;
        }
        t.setTextColor(on ? GOOD : DIM);
        GradientDrawable g = round(t.getContext(), on ? 0x3334D399 : INNER, 12);
        g.setStroke(Math.max(1, dp(t.getContext(), 1)), on ? GOOD : LINE);
        t.setBackground(g);
    }

    /** 开关式按钮：开着=绿字绿底，关着=灰字灰底。 */
    public static TextView toggleBtn(Context c, String label, boolean on, View.OnClickListener l) {
        TextView t = btn(c, label + (on ? " · ON" : " · OFF"), l);
        t.setTextColor(on ? GOOD : DIM);
        GradientDrawable g = round(c, on ? 0x3334D399 : INNER, 10);
        g.setStroke(Math.max(1, dp(c, 1)), on ? GOOD : LINE);
        t.setBackground(g);
        return t;
    }

    /** 多行输入框（anatomy 编辑用）。 */
    public static android.widget.EditText multiline(Context c, String hint) {
        android.widget.EditText e = new android.widget.EditText(c);
        e.setHint(hint);
        e.setTextColor(TXT);
        e.setHintTextColor(0xFF6B7280);
        e.setTextSize(11);
        e.setTypeface(android.graphics.Typeface.MONOSPACE);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setSingleLine(false);
        e.setMinLines(6);
        e.setBackground(outline(c, INNER, 10, LINE));
        e.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
        return e;
    }

    /** 状态点 + 文案。 */
    public static TextView dot(Context c, boolean ok, String label) {
        TextView t = text(c, (ok ? "● " : "○ ") + label, ok ? GOOD : BAD, 12);
        return t;
    }

    /** 分组小标题（带色条）。 */
    public static TextView section(Context c, String s, int accent) {
        TextView t = new TextView(c);
        t.setText("▌ " + s);
        t.setTextColor(accent);
        t.setTextSize(12);
        t.setPadding(0, dp(c, 6), 0, dp(c, 4));
        return t;
    }

    /** 细分割线。 */
    public static View line(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1))));
        return v;
    }

    /** 数值条（进度感）：满宽 100%，value/max。 */
    public static View bar(Context c, int color, float ratio) {
        View track = new View(c);
        track.setBackground(round(c, INNER, 4));
        LinearLayout holder = new LinearLayout(c);
        View fill = new View(c);
        fill.setBackground(round(c, color, 4));
        float r = ratio < 0 ? 0 : (ratio > 1 ? 1 : ratio);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, dp(c, 6), Math.max(0.02f, r));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(c, 6), Math.max(0.0001f, 1f - r));
        holder.addView(fill, fp);
        holder.addView(new View(c), sp);
        holder.setBackground(round(c, INNER, 4));
        holder.setPadding(0, 0, 0, 0);
        return holder;
    }

    /** 一行 key: value。 */
    public static void kv(Context c, LinearLayout parent, String k, String v, int color) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        TextView kk = text(c, k, DIM, 12);
        kk.setWidth(dp(c, 92));
        r.addView(kk);
        r.addView(text(c, v, color, 12));
        parent.addView(r);
    }

    /** 横向滚动的胶囊条。 */
    public static HorizontalScrollView chips(Context c, View child) {
        HorizontalScrollView h = new HorizontalScrollView(c);
        h.setHorizontalScrollBarEnabled(false);
        h.addView(child, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return h;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 28));
        return l;
    }

    public static ScrollView scroll(Context c, View child) {
        ScrollView s = new ScrollView(c);
        s.setBackgroundColor(BG);
        s.addView(child, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    /** 分类色（按大类索引取，稳定不刺眼）。 */
    public static int accentFor(int i) {
        int[] colors = {CYAN, VIOLET, GOOD, WARN, BAD, 0xFF60A5FA, 0xFFF472B6};
        return colors[Math.abs(i) % colors.length];
    }

    /**
     * 【修1082-UI】仪表块：渐变底圆角块 + 大数值 + 小标签（状态页首屏 2×2 用）。
     * dim=true 时整块降饱和（桥断/数据缺失时用）。
     */
    public static LinearLayout statTile(Context c, String big, String label, int accent, boolean dim) {
        int a = dim ? blend(accent, DIM, 55) : accent;
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        GradientDrawable g = gradient(c, blend(a, CARD, 30), CARD, 14);
        g.setStroke(Math.max(1, dp(c, 1)), blend(a, LINE, 40));
        box.setBackground(g);
        box.setPadding(dp(c, 8), dp(c, 10), dp(c, 8), dp(c, 10));
        TextView v = new TextView(c);
        v.setText(big);
        v.setTextColor(a);
        v.setTextSize(17);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        box.addView(v);
        TextView l = new TextView(c);
        l.setText(label);
        l.setTextColor(dim ? blend(DIM, CARD, 30) : DIM);
        l.setTextSize(10);
        l.setGravity(Gravity.CENTER);
        l.setSingleLine(true);
        l.setPadding(0, dp(c, 3), 0, 0);
        box.addView(l);
        return box;
    }

    /** 仪表行：把 tiles 按每行 per 个等权排布，加入 parent。 */
    public static void statGrid(LinearLayout parent, Context c, View[] tiles, int per) {
        int n = tiles == null ? 0 : tiles.length;
        for (int i = 0; i < n; i += per) {
            LinearLayout row = row(c);
            for (int j = 0; j < per; j++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.rightMargin = j == per - 1 ? 0 : dp(c, 6);
                if (i + j < n) {
                    row.addView(tiles[i + j], lp);
                } else {
                    row.addView(new View(c), lp);   // 占位保持等宽
                }
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = dp(c, 6);
            parent.addView(row, rp);
        }
    }

    /** escalation 档位配色（观测/防御/反制/清场 语义色）。 */
    public static int escalationColor(String level) {
        if (level == null) {
            return DIM;
        }
        String s = level.toLowerCase(java.util.Locale.ROOT);
        if (s.startsWith("observe") || s.contains("观测")) {
            return DIM;
        }
        if (s.startsWith("defend") || s.contains("防御")) {
            return GOOD;
        }
        if (s.startsWith("counter") || s.contains("反制")) {
            return WARN;
        }
        if (s.startsWith("purge") || s.contains("清场")) {
            return BAD;
        }
        return CYAN;
    }
}
