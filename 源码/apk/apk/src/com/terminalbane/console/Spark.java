package com.terminalbane.console;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** 迷你折线（fps/tps 用）：固定窗口，最多 N 个点，自动缩放。 */
public class Spark extends View {

    private final List<Float> values = new ArrayList<Float>();
    private final Paint line = new Paint();
    private final Paint fill = new Paint();
    private final int max;
    private int color;

    public Spark(Context c, int color, int maxPoints) {
        super(c);
        this.color = color;
        this.max = Math.max(4, maxPoints);
        line.setAntiAlias(true);
        line.setStrokeWidth(Math.max(1f, Skin.dp(c, 2)));
        line.setStyle(Paint.Style.STROKE);
        line.setColor(color);
        fill.setAntiAlias(true);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor((color & 0x00FFFFFF) | 0x33000000);
        setBackground(Skin.round(c, Skin.INNER, 8));
    }

    public void push(float v) {
        values.add(Float.valueOf(v));
        while (values.size() > max) {
            values.remove(0);
        }
        invalidate();
    }

    public void setColor(int c) {
        color = c;
        line.setColor(c);
        fill.setColor((c & 0x00FFFFFF) | 0x33000000);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (values.size() < 2) {
            // 【修775】没有样本时画一条基线，别留一块莫名其妙的空块
            Paint base = new Paint();
            base.setColor(Skin.blend(Skin.DIM, Skin.INNER, 45));
            base.setStrokeWidth(Math.max(1f, Skin.dp(getContext(), 1)));
            float y = h / 2f;
            canvas.drawLine(0, y, w, y, base);
            return;
        }
        float maxV = 1f;
        for (Float f : values) {
            if (f != null && f > maxV) {
                maxV = f;
            }
        }
        float stepX = (float) w / (max - 1);
        int offset = max - values.size();
        Path p = new Path();
        boolean first = true;
        float lastX = 0;
        float lastY = h;
        for (int i = 0; i < values.size(); i++) {
            Float f = values.get(i);
            float v = f == null ? 0 : f;
            float x = (offset + i) * stepX + stepX / 2f;
            float y = h - Math.max(0f, Math.min(1f, v / maxV)) * (h - 2f) - 1f;
            if (first) {
                p.moveTo(x, y);
                first = false;
            } else {
                p.lineTo(x, y);
            }
            lastX = x;
            lastY = y;
        }
        Path area = new Path(p);
        area.lineTo(lastX, h);
        area.lineTo((offset) * stepX + stepX / 2f, h);
        area.close();
        canvas.drawPath(area, fill);
        canvas.drawPath(p, line);
    }
}
