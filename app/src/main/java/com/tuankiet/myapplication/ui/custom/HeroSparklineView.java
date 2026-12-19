package com.tuankiet.myapplication.ui.custom;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import com.tuankiet.myapplication.model.AnalyticsData;

import java.util.List;

/**
 * Draws the minimalist white sparkline curve with circular nodes inside the Home Hero Card
 * from real stored analytics history.
 */
public class HeroSparklineView extends View {

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();

    private float[] points = new float[0];

    public HeroSparklineView(Context context) {
        super(context);
        init();
    }

    public HeroSparklineView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public HeroSparklineView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        float density = getResources().getDisplayMetrics().density;
        linePaint.setColor(Color.argb(235, 255, 255, 255));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.4f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        dotPaint.setColor(Color.WHITE);
        dotPaint.setStyle(Paint.Style.FILL);
    }

    public void setMetrics(@Nullable List<AnalyticsData.DayMetric> history) {
        if (history == null || history.isEmpty()) {
            this.points = new float[0];
            invalidate();
            return;
        }
        int maxVal = 0;
        for (AnalyticsData.DayMetric m : history) {
            if (m.getTotal() > maxVal) {
                maxVal = m.getTotal();
            }
        }
        float[] normalized = new float[history.size()];
        for (int i = 0; i < history.size(); i++) {
            int val = history.get(i).getTotal();
            normalized[i] = history.get(i).isKnown() ? (maxVal > 0 ? (float) val / maxVal : 0f) : Float.NaN;
        }
        this.points = normalized;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float density = getResources().getDisplayMetrics().density;
        float padX = 10f * density;
        float padY = 6f * density;
        float usableW = w - padX * 2f;
        float usableH = h - padY * 2f;

        if (points.length == 0) {
            return;
        }

        if (points.length == 1) {
            if (Float.isNaN(points[0])) return;
            float cx = w / 2f;
            float cy = padY + usableH * (1f - points[0]);
            canvas.drawLine(padX, cy, w - padX, cy, linePaint);
            canvas.drawCircle(cx, cy, 4.2f * density, dotPaint);
            return;
        }

        linePath.reset();
        float[] xs = new float[points.length];
        float[] ys = new float[points.length];

        for (int i = 0; i < points.length; i++) {
            xs[i] = padX + (usableW * i) / (points.length - 1);
            ys[i] = padY + usableH * (1f - points[i]);
            if (Float.isNaN(points[i])) continue;
            if (i == 0 || Float.isNaN(points[i - 1])) {
                linePath.moveTo(xs[i], ys[i]);
            } else {
                linePath.lineTo(xs[i], ys[i]);
            }
        }

        canvas.drawPath(linePath, linePaint);

        for (int i = 0; i < points.length; i++) {
            if (Float.isNaN(points[i])) continue;
            boolean isLatest = (i == points.length - 1);
            float radius = (isLatest ? 4.2f : 2.8f) * density;
            canvas.drawCircle(xs[i], ys[i], radius, dotPaint);
        }
    }
}
