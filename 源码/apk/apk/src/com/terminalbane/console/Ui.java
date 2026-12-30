package com.terminalbane.console;

import android.content.Context;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 旧界面工具（**已并入 Skin，这里只留转发 + 少量独有件**）。
 *
 * <p>【修788】合并来源：`Ui` 和 `Skin` 原来各有 10 个同名方法（card/column/dot/dp/kv/mono/row/scroll/
 * section/text），实现只保留在 {@link Skin} 一份；本类同名方法一律转调，调用点也全部改成 `Skin.*`。
 * 保留本类只为两件事：① 存量调用点的常量别名；② Button/EditText/HorizontalScrollView 这类
 * Skin 没提供的"安卓原生控件"构造。
 */
public final class Ui {

    public static final int BG = Skin.BG;
    public static final int CARD = Skin.CARD;
    public static final int CARD2 = Skin.INNER;
    public static final int TXT = Skin.TXT;
    public static final int DIM = Skin.DIM;
    public static final int ACCENT = Skin.CYAN;
    public static final int WARN = Skin.WARN;
    public static final int BAD = Skin.BAD;
    public static final int GOOD = Skin.GOOD;

    private Ui() {
    }

    // ------------------------------------------------------------------ 转发到 Skin

    public static int dp(Context c, int v) {
        return Skin.dp(c, v);
    }

    public static TextView text(Context c, String s, int color, int sp) {
        return Skin.text(c, s, color, sp);
    }

    public static TextView mono(Context c, String s, int color) {
        return Skin.mono(c, s, color);
    }

    public static LinearLayout row(Context c) {
        return Skin.row(c);
    }

    public static LinearLayout column(Context c) {
        return Skin.column(c);
    }

    public static ScrollView scroll(Context c, View child) {
        return Skin.scroll(c, child);
    }

    public static TextView section(Context c, String s) {
        return Skin.section(c, s, Skin.CYAN);
    }

    public static LinearLayout card(Context c, LinearLayout parent) {
        return Skin.card(c, parent, Skin.CYAN);
    }

    public static TextView dot(Context c, boolean ok, String label) {
        return Skin.dot(c, ok, label);
    }

    public static void kv(Context c, LinearLayout parent, String k, String v, int color) {
        Skin.kv(c, parent, k, v, color);
    }

    public static int colorOf(boolean ok) {
        return Skin.colorOf(ok);
    }

    public static void divider(Context c, LinearLayout parent) {
        parent.addView(Skin.line(c));
    }

    // ------------------------------------------------------------------ 独有件（Skin 没有对应实现）

    public static TextView title(Context c, String s) {
        // 【修1082-UI】标题升级：色块▌+ 粗体 18sp（原 16sp 单色平文字，层级感弱）。
        TextView t = new TextView(c);
        t.setText("▌ " + s);
        t.setTextColor(Skin.CYAN);
        t.setTextSize(18);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setPadding(0, Skin.dp(c, 12), 0, Skin.dp(c, 6));
        return t;
    }

    public static Button button(Context c, String s, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTextColor(Skin.TXT);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(Skin.dp(c, 8), Skin.dp(c, 4), Skin.dp(c, 8), Skin.dp(c, 4));
        // 【修1082-UI】原 Button 用系统默认灰底（Material 灰），与深色主题不搭；
        //   统一成 INNER 圆角描边（与 Skin.btn 同款视觉）。
        b.setBackground(Skin.outline(c, Skin.INNER, 10, Skin.LINE));
        b.setClickable(true);
        b.setOnClickListener(l);
        return b;
    }

    public static LinearLayout buttonRow(Context c, LinearLayout parent, String[] labels,
                                         View.OnClickListener[] ls) {
        LinearLayout r = Skin.row(c);
        for (int i = 0; i < labels.length; i++) {
            Button b = button(c, labels[i], ls != null && i < ls.length ? ls[i] : null);
            r.addView(b, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        parent.addView(r);
        return r;
    }

    public static TextView chip(Context c, String s, int color, View.OnClickListener l) {
        return Skin.pill(c, s, true, color, l);
    }

    public static HorizontalScrollView hscroll(Context c, View child) {
        HorizontalScrollView h = new HorizontalScrollView(c);
        h.setHorizontalScrollBarEnabled(false);
        h.addView(child, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return h;
    }

    public static EditText input(Context c, String hint) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setTextColor(Skin.TXT);
        e.setHintTextColor(0xFF6B7280);
        e.setTextSize(13);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setSingleLine(true);
        return e;
    }

    public static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }
}
