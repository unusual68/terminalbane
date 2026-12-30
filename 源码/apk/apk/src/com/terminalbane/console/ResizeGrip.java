package com.terminalbane.console;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * 【修805】面板右下角缩放手柄（从 {@code OverlayService} 抽出的第一个"按职责拆"单元）。
 *
 * <p>拆出来的理由不是行数好看：手柄只关心"拖 → 改窗口参数 → 存比例"，
 * 和面板的内容渲染毫无关系。放在 {@code OverlayService}（1300+ 行）里，
 * 每次改手柄都要在几百行无关代码里找位置。
 *
 * <p>宿主（{@link GripHost}）只需要给出三样东西：窗口管理器、当前参数、窗口根视图；
 * 尺寸存盘由宿主在 {@link GripHost#onResized} 里做（它才知道 Store 的键名约定）。
 */
public final class ResizeGrip {

    /** 手柄需要的宿主能力。 */
    public interface GripHost {
        WindowManager wm();

        WindowManager.LayoutParams params();

        View panelRoot();

        /** 松手时回调，参数是最终像素宽高。 */
        void onResized(int wPx, int hPx);
    }

    private ResizeGrip() {
    }

    /** 造一个 30dp 的手柄；宿主为 null 时返回一个不可交互的占位视图（防崩）。 */
    public static View create(Context c, final GripHost host) {
        View grip = new View(c);
        GradientDrawable d = Skin.round(c, 0x55FFFFFF, 10);
        d.setStroke(Skin.dp(c, 1), 0xAAFFFFFF);
        grip.setBackground(d);
        if (host == null) {
            return grip;
        }
        grip.setOnTouchListener(new View.OnTouchListener() {
            private float x0;
            private float y0;
            private int w0;
            private int h0;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                WindowManager.LayoutParams p = host.params();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        if (p == null) {
                            return false;
                        }
                        w0 = p.width;
                        h0 = p.height;
                        x0 = e.getRawX();
                        y0 = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (p == null || host.panelRoot() == null) {
                            return true;
                        }
                        Context ctx = v.getContext();
                        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                        int minW = Skin.dp(ctx, 260);
                        int minH = Skin.dp(ctx, 300);
                        int nw = Math.max(minW, Math.min(dm.widthPixels - Skin.dp(ctx, 12),
                                w0 + (int) (e.getRawX() - x0)));
                        int nh = Math.max(minH, Math.min(dm.heightPixels - Skin.dp(ctx, 12),
                                h0 + (int) (e.getRawY() - y0)));
                        p.width = nw;
                        p.height = nh;
                        try {
                            host.wm().updateViewLayout(host.panelRoot(), p);
                        } catch (Throwable ignored) {
                            /* 允许：窗口重建瞬间忽略 */
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (p == null) {
                            return true;
                        }
                        host.onResized(p.width, p.height);
                        return true;
                    default:
                        return false;
                }
            }
        });
        return grip;
    }

    /** 手柄的窗口位置参数（右下角，留 6dp 边距）。 */
    public static FrameLayout.LayoutParams layoutParams(Context c) {
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(
                Skin.dp(c, 30), Skin.dp(c, 30), Gravity.END | Gravity.BOTTOM);
        glp.setMargins(0, 0, Skin.dp(c, 6), Skin.dp(c, 6));
        return glp;
    }
}
