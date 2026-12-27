package com.bjut.batterydiary;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import java.util.List;

import static com.bjut.batterydiary.Ui.*;

/** Time-scaled chart. Break paths at missing sensors, long gaps, or recorder restarts. */
@android.annotation.SuppressLint("ViewConstructor") // Never inflated from XML; requires a data snapshot.
final class TrendChart extends View {
    enum Metric {
        LEVEL("电量", "%", 0, R.color.green), TEMPERATURE("温度", "°C", 1, R.color.heat), POWER("功率", "W", 2, R.color.blue),
        SPEED("充电净增速", "%/分", 2, R.color.green);
        final String name, unit;
        final int decimals, color;
        Metric(String name, String unit, int decimals, int color) {
            this.name = name; this.unit = unit; this.decimals = decimals; this.color = color;
        }
        String format(double value) { return decimal(value, decimals, unit); }
    }
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path();
    private final List<Sample> points;
    private final Metric metric;
    private final int plotColor, muted, grid, surface;
    private final long start, end;
    private final float d;
    private final boolean interactive;
    private int selected = -1;
    private final double[] speeds;
    private float low, high;
    double min = Double.NaN, max = Double.NaN;
    int count;

    TrendChart(Context c, List<Sample> data, Metric metric, long start, long end, boolean interactive) {
        super(c);
        d = getResources().getDisplayMetrics().density;
        this.metric = metric;
        plotColor = c.getColor(metric.color);
        muted = c.getColor(R.color.muted);
        grid = c.getColor(R.color.line);
        surface = c.getColor(R.color.surface);
        // Keep new installations readable instead of squeezing several minutes into a pixel.
        long earliest = end, latest = start;
        this.points = data;
        this.interactive = interactive;
        // 净增速由一段采样共同决定，只计算一次；绘制和拖动都使用同一组数值。
        speeds = metric == Metric.SPEED ? ChargeAnalysis.speeds(points) : null;
        for (int i = 0; i < data.size(); i++) {
            Sample s = data.get(i);
            double v = valueAt(i);
            if (!Double.isFinite(v)) continue;
            earliest = Math.min(earliest, s.time);
            latest = Math.max(latest, s.time);
            if (count++ == 0) min = max = v;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        long margin = Math.max(Analysis.MINUTE, (latest - earliest) / 20);
        // 充电详情的两张图共用整段时间轴。换电源后或刚接入时，缺少速度的部分要留空。
        boolean trim = count > 1 && metric != Metric.SPEED;
        this.start = trim ? Math.max(start, earliest - margin) : start;
        this.end = Math.max(this.start + 1, trim ? Math.min(end, latest + margin) : end);
        if (count != 0) {
            if (metric == Metric.LEVEL) { low = 0; high = 100; }
            else if (metric == Metric.TEMPERATURE) {
                low = (float) Math.floor(min - 1); high = (float) Math.ceil(max + 1);
            } else {
                low = (float) Math.min(0, Math.floor(min));
                high = (float) Math.max(1, Math.ceil(max));
            }
            setContentDescription(metric.name + "最低 " + metric.format(min) + "，最高 " + metric.format(max));
        }
        setClickable(interactive && count > 0);
    }

    private double valueAt(int index) {
        if (speeds != null) return speeds[index];
        Sample s = points.get(index);
        if (metric == Metric.TEMPERATURE) return s.celsius();
        if (metric == Metric.POWER) return s.watts();
        return s.level;
    }
    private float left() { return (metric == Metric.SPEED ? 60 : 38)*d; }
    private float right() { return getWidth() - 6*d; }
    private float top() { return (interactive ? 32 : 13)*d; }
    private float bottom() { return getHeight() - 27*d; }
    private float x(Sample s) { return left() + (right()-left()) * (float)(s.time-start) / (end-start); }
    private float y(double value) { return bottom() - (float)(value-low) / (high-low) * (bottom()-top()); }

    private void label(Canvas c, String text, float x, float y, Paint.Align align, int color) {
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(color); ink.setTextSize(11*d); ink.setTextAlign(align);
        c.drawText(text, x, y, ink);
    }
    @Override protected void onDraw(Canvas c) {
        if (count == 0) {
            label(c, points.isEmpty() ? "此时段没有记录" : metric == Metric.SPEED ? "暂无连续的充电速度样本" : "设备未提供这项数据",
                    getWidth()/2f, getHeight()/2f, Paint.Align.CENTER, muted);
            return;
        }
        for (int i = 0; i <= 2; ++i) {
            float value = low + (high - low) * i / 2;
            float py = y(value);
            ink.setColor(grid); ink.setStrokeWidth(d);
            c.drawLine(left(), py, right(), py, ink);
            label(c, decimal(value, value % 1 == 0 ? 0 : 1, metric.unit), left()-6*d, py+4*d, Paint.Align.RIGHT, muted);
        }
        String pattern = end - start >= Analysis.DAY ? "M/d HH:mm" : "HH:mm";
        float base = getHeight() - 4*d;
        label(c, date(start, pattern), left(), base, Paint.Align.LEFT, muted);
        label(c, date((start+end)/2, pattern), (left()+right())/2, base, Paint.Align.CENTER, muted);
        label(c, date(end, pattern), right(), base, Paint.Align.RIGHT, muted);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(2.4f*d); ink.setStrokeCap(Paint.Cap.ROUND); ink.setStrokeJoin(Paint.Join.ROUND);
        ink.setColor(plotColor);
        line.rewind();
        Sample prev = null;
        int latest = -1;
        for (int i = 0; i < points.size(); i++) {
            Sample s = points.get(i);
            double v = valueAt(i);
            if (!Double.isFinite(v)) { prev = null; continue; }
            float px = x(s), py = y(v);
            if (prev != null && Analysis.adjacent(prev, s)) line.lineTo(px, py);
            else { line.moveTo(px, py); c.drawPoint(px, py, ink); }
            prev = s;
            latest = i;
        }
        c.drawPath(line, ink);
        int index = selected < 0 ? latest : selected;
        if (index < 0) return;
        Sample focus = points.get(index);
        float px = x(focus), py = y(valueAt(index));
        if (interactive) {
            ink.setStrokeWidth(d); ink.setColor(muted); ink.setAlpha(100);
            if (selected >= 0) c.drawLine(px, top(), px, bottom(), ink);
            label(c, date(focus.time, "M/d HH:mm") + "    " + metric.format(valueAt(index)),
                    right(), 14*d, Paint.Align.RIGHT, plotColor);
        }
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(surface); c.drawCircle(px, py, 5*d, ink);
        ink.setColor(plotColor); c.drawCircle(px, py, 3.5f*d, ink);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isClickable()) return super.onTouchEvent(e);
        if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) { selected = -1; invalidate(); return true; }
        float best = Float.POSITIVE_INFINITY;
        for (int i = 0; i < points.size(); i++) {
            float distance = Math.abs(x(points.get(i)) - e.getX());
            if (distance < best && Double.isFinite(valueAt(i))) { best = distance; selected = i; }
        }
        invalidate();
        if (e.getActionMasked() == MotionEvent.ACTION_UP) performClick();
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
