package com.bjut.batterydiary;

import android.graphics.Canvas;
import android.graphics.Paint;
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
        setClickable(true);
        setContentDescription(description());
    }
    private String description() {
        Analysis.Estimate p = points.get(selected);
        return date(p.time, "M/d HH:mm") + "    " + (design > 0 ? decimal(p.value(design), 1, "%") + "  ·  " : "")
                + decimal(p.mah, 0, " mAh");
    }
    private float left() { return ui.dp(49); }
    private float width() { return Math.max(1, getWidth()-left()-ui.dp(7)); }
    private float x(int i) { return left()+width()*i/(points.size()-1); }
    private float y(int i) {
        return ui.dp(32) + (getHeight()-ui.dp(57)) * (float)((high-points.get(i).value(design))/(high-low));
    }
    @Override protected void onDraw(Canvas c) {
        paint.setTextSize(ui.dp(11)); paint.setTextAlign(Paint.Align.RIGHT);
        cursor.draw(c, x(selected), getContentDescription().toString());
        for (int i=0; i<=2; i++) {
            float py = ui.dp(32) + i*(getHeight()-ui.dp(57))/2f;
            paint.setStrokeWidth(ui.dp(1)); paint.setColor(ui.line);
            c.drawLine(left(), py, left()+width(), py, paint);
            double v = high-(high-low)*i/2;
            paint.setColor(ui.muted);
            c.drawText(decimal(v, v%1 == 0 ? 0 : 1, design > 0 ? "%" : ""), left()-ui.dp(6), py+ui.dp(4), paint);
        }
        String pattern = date(points.get(0).time, "M/d").equals(date(points.get(points.size()-1).time, "M/d")) ? "HH:mm" : "M/d";
        c.drawText(date(points.get(points.size()-1).time, pattern), left()+width(), getHeight()-ui.dp(4), paint);
        paint.setTextAlign(Paint.Align.LEFT);
        c.drawText(date(points.get(0).time, pattern), left(), getHeight()-ui.dp(4), paint);
        paint.setColor(ui.green); paint.setStrokeWidth(ui.dp(2));
        for (int i=0; i<points.size(); i++) {
            if (i > 0) c.drawLine(x(i-1), y(i-1), x(i), y(i), paint);
            if (points.size() <= 32) c.drawCircle(x(i), y(i), ui.dp(3), paint);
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
