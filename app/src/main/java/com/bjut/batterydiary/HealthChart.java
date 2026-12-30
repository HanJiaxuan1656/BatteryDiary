package com.bjut.batterydiary;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import java.util.List;
import static com.bjut.batterydiary.Ui.*;

/** The x-axis is completed estimates in recording order, not interpolated daily values. */
@android.annotation.SuppressLint("ViewConstructor")
final class HealthChart extends View {
    private final ChartCursor cursor = new ChartCursor(this);
    private final Ui ui;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Analysis.Estimate> points;
    private final int design;
    private final double low, high;
    private final String[] scale = new String[3];
    private final String firstLabel, lastLabel;
    private final Path curve = new Path();
    private final float axisWidth;
    private int selected;

    HealthChart(Ui ui, List<Analysis.Estimate> points, int design) {
        super(ui.context);
        this.ui = ui;
        this.points = points;
        this.design = design;
        selected = points.size()-1;
        double min = Double.POSITIVE_INFINITY, max = 0;
        for (Analysis.Estimate p : points) {
            min = Math.min(min, p.value(design)); max = Math.max(max, p.value(design));
        }
        double pad = Math.max((max-min)*.2, design > 0 ? 1 : 50);
        low = Math.max(0, Math.floor(min-pad)); high = Math.ceil(max+pad);
        String firstDay = date(points.get(0).time, "M/d");
        String lastDay = date(points.get(selected).time, "M/d");
        boolean sameDay = firstDay.equals(lastDay);
        firstLabel = sameDay ? date(points.get(0).time, "HH:mm") : firstDay;
        lastLabel = sameDay ? date(points.get(selected).time, "HH:mm") : lastDay;
        paint.setTextSize(ui.dp(11));
        float widest = 0;
        for (int i = 0; i < scale.length; i++) {
            double v = high - (high - low) * i / 2;
            scale[i] = decimal(v, v%1 == 0 ? 0 : 1, design > 0 ? "%" : "");
            widest = Math.max(widest, paint.measureText(scale[i]));
        }
        axisWidth = Math.max(ui.dp(49), widest + ui.dp(7));
        setClickable(true);
        setContentDescription(description());
    }
    private String description() {
        Analysis.Estimate p = points.get(selected);
        return date(p.time, "M/d HH:mm") + "    " + (design > 0 ? decimal(p.value(design), 1, "%") + "  ·  " : "")
                + decimal(p.mah, 0, " mAh");
    }
    private float left() { return axisWidth; }
    private float width() { return Math.max(1, getWidth()-left()-ui.dp(7)); }
    private float x(int i) { return left()+width()*i/(points.size()-1); }
    private float y(int i) {
        return ui.dp(32) + (getHeight()-ui.dp(57)) * (float)((high-points.get(i).value(design))/(high-low));
    }
    // 拖动游标时复用坐标、刻度和日期，避免每帧重排整段充电历史。
    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        curve.rewind();
        curve.moveTo(x(0), y(0));
        for (int i = 1; i < points.size(); i++) curve.lineTo(x(i), y(i));
    }

    @Override protected void onDraw(Canvas c) {
        paint.setTextAlign(Paint.Align.RIGHT);
        cursor.draw(c, x(selected), getContentDescription().toString());
        for (int i=0; i<=2; i++) {
            float py = ui.dp(32) + i*(getHeight()-ui.dp(57))/2f;
            paint.setStrokeWidth(ui.dp(1)); paint.setColor(ui.line);
            c.drawLine(left(), py, left()+width(), py, paint);
            paint.setColor(ui.muted);
            c.drawText(scale[i], left()-ui.dp(6), py+ui.dp(4), paint);
        }
        c.drawText(lastLabel, left()+width(), getHeight()-ui.dp(4), paint);
        paint.setTextAlign(Paint.Align.LEFT);
        c.drawText(firstLabel, left(), getHeight()-ui.dp(4), paint);
        paint.setColor(ui.green); paint.setStrokeWidth(ui.dp(2));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(curve, paint);
        paint.setStyle(Paint.Style.FILL);
        if (points.size() <= 32) {
            for (int i=0; i<points.size(); i++) c.drawCircle(x(i), y(i), ui.dp(3), paint);
        }
        paint.setColor(ui.mint); c.drawCircle(x(selected), y(selected), ui.dp(7), paint);
        paint.setColor(ui.green); c.drawCircle(x(selected), y(selected), ui.dp(4), paint);
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) return true;
        cursor.track(e);
        int index = Math.round((e.getX()-left())/width()*(points.size()-1));
        index = Math.max(0, Math.min(points.size()-1, index));
        if (selected != index) {
            selected = index;
            setContentDescription(description());
            invalidate();
        }
        if (e.getActionMasked() == MotionEvent.ACTION_UP) performClick();
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
