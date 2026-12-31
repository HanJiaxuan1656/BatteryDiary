package com.bjut.batterydiary;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import java.util.List;

import static com.bjut.batterydiary.Ui.*;

/** Time-scaled chart. Break paths at missing sensors, long gaps, or recorder restarts. */
@android.annotation.SuppressLint("ViewConstructor") // Never inflated from XML; requires a data snapshot.
final class TrendChart extends View {
    enum Metric {
        LEVEL("电量", "%", 0, R.color.blue), TEMPERATURE("温度", "°C", 1, R.color.heat), POWER("功率", "W", 2, R.color.blue),
        SPEED("充电净增速", "%/分", 2, R.color.green);
        final String name, unit;
        final int decimals, color;
        Metric(String name, String unit, int decimals, int color) {
            this.name = name; this.unit = unit; this.decimals = decimals; this.color = color;
        }
        String format(double value) { return decimal(value, decimals, unit); }
    }
    private final ChartCursor cursor = new ChartCursor(this);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path(), pluggedLine = new Path();
    private final Path area = new Path();
    private Shader shade;
    private final Path charging = new Path(), discharging = new Path();
    private final List<Sample> points;
    private final Metric metric;
    private final int plotColor, muted, grid, surface, green, blue;
    private final long start, end;
    private final float d;
    private final boolean interactive, timeline;
    private int selected = -1, beforeGesture = -1;
    private java.util.function.LongConsumer selection;
    // 只索引本指标有效的采样点。趋势图持有的是本次查询的快照，不会原地追加数据。
    private final int[] valid;
    private boolean ordered = true;
    private float[] starts = new float[0], pluggedStarts = new float[0];
    private final String[] timeLabels = new String[3], scaleLabels = new String[3];
    private String focusLabel, valueLabel, timeLabel;
    private java.util.function.BiConsumer<String, String> readout;
    private final String description;
    private final double[] speeds;
    private float low, high, axisWidth;
    double min = Double.NaN, max = Double.NaN;
    int count;
    boolean inferredPower, unknownPower;

    TrendChart(Context c, List<Sample> data, Metric metric, long start, long end, boolean interactive) {
        this(c, data, metric, start, end, interactive, null);
    }

    TrendChart(Context c, List<Sample> data, Metric metric, TrendWindow window) {
        this(c, data, metric, window.from, window.to, true, window);
    }

    private TrendChart(Context c, List<Sample> data, Metric metric, long start, long end,
                       boolean interactive, TrendWindow window) {
        super(c);
        timeline = window != null;
        d = getResources().getDisplayMetrics().density;
        this.metric = metric;
        plotColor = c.getColor(metric.color);
        muted = c.getColor(R.color.muted);
        grid = c.getColor(R.color.line);
        surface = c.getColor(R.color.surface);
        green = c.getColor(R.color.green);
        blue = c.getColor(R.color.blue);
        // Keep new installations readable instead of squeezing several minutes into a pixel.
        long earliest = end, latest = start;
        this.points = data;
        this.interactive = interactive;
        valid = new int[data.size()];
        boolean hasSamples = false;
        // 净增速由一段采样共同决定，只计算一次；绘制和拖动都使用同一组数值。
        speeds = metric == Metric.SPEED ? ChargeAnalysis.speeds(points) : null;
        for (int i = 0; i < data.size(); i++) {
            Sample s = data.get(i);
            if (timeline && (s.time < start || s.time > end)) continue;
            hasSamples = true;
            if (metric == Metric.POWER) {
                inferredPower |= s.units.current(s) == SensorUnits.Status.INFERRED;
                unknownPower |= s.units.current(s) == SensorUnits.Status.UNKNOWN;
            }
            double v = valueAt(i);
            if (!Double.isFinite(v)) continue;
            earliest = Math.min(earliest, s.time);
            latest = Math.max(latest, s.time);
            if (count == 0) min = max = v;
            else if (s.time <= data.get(valid[count-1]).time) ordered = false;
            valid[count++] = i;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        long margin = Math.max(Analysis.MINUTE, (latest - earliest) / 20);
        // 充电详情的两张图共用整段时间轴。换电源后或刚接入时，缺少速度的部分要留空。
        boolean trim = !timeline && count > 1 && metric != Metric.SPEED;
        this.start = trim ? Math.max(start, earliest - margin) : start;
        this.end = Math.max(this.start + 1, trim ? Math.min(end, latest + margin) : end);
        String pattern = this.end - this.start >= Analysis.DAY ? "M/d HH:mm" : "HH:mm";
        if (this.end - this.start < 2 * Analysis.MINUTE) pattern = "HH:mm:ss";
        axisWidth = (metric == Metric.SPEED ? 60 : 38) * d;
        ink.setTextSize(12*d);
        for (int i = 0; i <= 2; i++) timeLabels[i] = date(this.start + (this.end - this.start) * i / 2, pattern);
        if (count != 0) {
            if (metric == Metric.LEVEL) {
                // 全图固定百分比刻度；局部放大时保留上下两格余量，平缓的小幅掉电也能看清。
                boolean zoomed = window != null && !window.full();
                low = zoomed ? (float) Math.max(0, min - 2) : 0;
                high = zoomed ? (float) Math.min(100, max + 2) : 100;
            } else if (metric == Metric.TEMPERATURE) {
                low = (float) Math.floor(min - 1); high = (float) Math.ceil(max + 1);
            } else {
                low = (float) Math.min(0, Math.floor(min));
                high = (float) Math.max(1, Math.ceil(max));
            }
            for (int i = 0; i <= 2; i++) {
                float value = low + (high - low) * i / 2;
                scaleLabels[i] = decimal(value, value % 1 == 0 ? 0 : 1, metric.unit);
                axisWidth = Math.max(axisWidth, ink.measureText(scaleLabels[i]) + 7*d);
            }
            description = metric.name + "最低 " + metric.format(min) + "，最高 " + metric.format(max);
            updateFocus(-1);
        } else {
            description = !hasSamples ? "此时段没有记录" : metric == Metric.SPEED ? "暂无连续的充电速度样本" : unknownPower ? "电流单位待核对" : "设备未提供这项数据";
            setContentDescription(description);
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
    private float left() { return axisWidth; }
    private float right() { return getWidth() - 8*d; }
    private float top() { return (interactive ? 32 : 13)*d; }
    // 电量线本身表示接电状态；温度、功率保留独立色条，缺失传感器也能看电源记录。
    private boolean showStrip() { return timeline && metric != Metric.LEVEL; }
    private float bottom() { return getHeight() - (showStrip() ? 40 : 27)*d; }
    private float x(Sample s) { return left() + (right()-left()) * (float)(s.time-start) / (end-start); }
    private float y(double value) { return bottom() - (float)(value-low) / (high-low) * (bottom()-top()); }

    private void label(Canvas c, String text, float x, float y, Paint.Align align, int color) {
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(color); ink.setTextSize(12*d); ink.setTextAlign(align);
        c.drawText(text, x, y, ink);
    }

    // 坐标只依赖尺寸和这批读数。拖动时复用曲线，不能把无读数、重启和长缺口两侧连起来。
    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (showStrip()) buildTimeline();
        line.rewind();
        pluggedLine.rewind();
        area.rewind();
        // 每条连续曲线独立封闭到基线，停录、传感器缺失及跨段的位置保持透明。
        boolean fill = metric != Metric.SPEED && count > 1 && bottom() > top();
        int rgb = plotColor & 0x00ffffff;
        shade = fill ? new LinearGradient(0, top(), 0, bottom(), rgb | 0x33000000,
                rgb | 0x03000000, Shader.TileMode.CLAMP) : null;
        float[] dots = new float[2 * count];
        int length = 0, pluggedOffset = dots.length;
        float lastX = 0;
        for (int j = 0; j < count; j++) {
            int i = valid[j];
            Sample s = points.get(i);
            float px = x(s), py = y(valueAt(i));
            boolean powered = metric == Metric.LEVEL && s.plugged();
            Path segment = powered ? pluggedLine : line;
            Sample prior = j > 0 && valid[j-1] == i-1 ? points.get(i-1) : null;
            if (prior != null && Analysis.adjacent(prior, s)
                    && (metric != Metric.LEVEL || prior.plugged() == s.plugged())) {
                segment.lineTo(px, py);
            } else {
                segment.moveTo(px, py);
                if (fill) {
                    if (j > 0) { area.lineTo(lastX, bottom()); area.close(); }
                    area.moveTo(px, bottom());
                }
                // 单点段也要可见。临时数组两端分别收集两种颜色，布局后只缓存用到的坐标。
                if (powered) {
                    dots[--pluggedOffset] = py;
                    dots[--pluggedOffset] = px;
                } else {
                    dots[length++] = px;
                    dots[length++] = py;
                }
            }
            if (fill) area.lineTo(px, py);
            lastX = px;
        }
        if (fill) { area.lineTo(lastX, bottom()); area.close(); }
        starts = java.util.Arrays.copyOf(dots, length);
        pluggedStarts = java.util.Arrays.copyOfRange(dots, pluggedOffset, dots.length);
    }

    // 只标出有连续观测的同一电源状态。两种颜色之间留白，不猜测插拔瞬间或缺口里的状态；
    // 温度、电流等传感器缺失不影响电源标记。合并连续区间，避免长图每帧绘制上万根小线。
    private void buildTimeline() {
        charging.rewind();
        discharging.rewind();
        float y = bottom() + 13*d;
        for (int i = 0; i < points.size();) {
            Sample first = points.get(i++), last = first;
            while (i < points.size()) {
                Sample next = points.get(i);
                if (!Analysis.adjacent(last, next) || last.plugged() != next.plugged()) break;
                last = next;
                i++;
            }
            if (first == last || last.time <= start || first.time >= end) continue;
            Path band = first.plugged() ? charging : discharging;
            band.moveTo(Math.max(left(), x(first)), y);
            band.lineTo(Math.min(right(), x(last)), y);
        }
    }
    @Override protected void onDraw(Canvas c) {
        if (showStrip()) {
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(5*d);
            ink.setStrokeCap(Paint.Cap.BUTT);
            ink.setColor(green);
            c.drawPath(charging, ink);
            ink.setColor(blue);
            c.drawPath(discharging, ink);
        }
        float base = getHeight() - 4*d;
        label(c, timeLabels[0], left(), base, Paint.Align.LEFT, muted);
        if (right() - left() > 3 * ink.measureText(timeLabels[1]) + 12*d) {
            label(c, timeLabels[1], (left()+right())/2, base, Paint.Align.CENTER, muted);
        }
        label(c, timeLabels[2], right(), base, Paint.Align.RIGHT, muted);
        if (count == 0) {
            label(c, description, getWidth()/2f, getHeight()/2f, Paint.Align.CENTER, muted);
            return;
        }
        for (int i = 0; i <= 2; ++i) {
            float value = low + (high - low) * i / 2;
            float py = y(value);
            ink.setColor(grid); ink.setStrokeWidth(d);
            c.drawLine(left(), py, right(), py, ink);
            label(c, scaleLabels[i], left()-6*d, py+4*d, Paint.Align.RIGHT, muted);
        }
        if (shade != null) {
            ink.setShader(shade);
            c.drawPath(area, ink);
            ink.setShader(null);
        }
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(2.7f*d); ink.setStrokeCap(Paint.Cap.ROUND); ink.setStrokeJoin(Paint.Join.ROUND);
        ink.setColor(plotColor);
        c.drawPoints(starts, ink);
        c.drawPath(line, ink);
        if (metric == Metric.LEVEL) {
            ink.setColor(green);
            c.drawPoints(pluggedStarts, ink);
            c.drawPath(pluggedLine, ink);
        }
        int index = selected < 0 ? valid[count-1] : selected;
        Sample focus = points.get(index);
        float px = x(focus), py = y(valueAt(index));
        int focusColor = metric == Metric.LEVEL && focus.plugged() ? green : plotColor;
        if (interactive) {
            ink.setStrokeWidth(d); ink.setColor(muted); ink.setAlpha(100);
            if (selected >= 0) c.drawLine(px, top(), px, bottom(), ink);
            if (selected >= 0) cursor.draw(c, px, focusLabel);
            else if (!timeline) label(c, focusLabel, right(), 14*d, Paint.Align.RIGHT, focusColor);
        }
        ink.setStyle(Paint.Style.FILL);
        ink.setColor((focusColor & 0x00ffffff) | 0x28000000); c.drawCircle(px, py, 8*d, ink);
        ink.setColor(surface); c.drawCircle(px, py, 5*d, ink);
        ink.setColor(focusColor); c.drawCircle(px, py, 3.5f*d, ink);
    }

    private void updateFocus(int index) {
        selected = index;
        int i = index < 0 ? valid[count-1] : index;
        Sample s = points.get(i);
        String power = !timeline ? "" : s.plugged() ? "  ·  接电" : "  ·  未接电";
        String stamp = date(s.time, end - start < 2 * Analysis.MINUTE ? "M/d HH:mm:ss" : "M/d HH:mm");
        timeLabel = stamp + power;
        valueLabel = metric.format(valueAt(i));
        focusLabel = timeLabel + "    " + valueLabel;
        if (readout != null) readout.accept(valueLabel, timeLabel);
        setContentDescription(index < 0 ? description : description + "，选中 " + focusLabel);
    }

    void bindReadout(java.util.function.BiConsumer<String, String> listener) {
        readout = listener;
        if (count > 0) readout.accept(valueLabel, timeLabel);
    }

    long zoomFocus() {
        return selected >= 0 ? points.get(selected).time : start + (end - start) / 2;
    }

    // 刷新或切换指标后下标可能变化。只恢复同一时刻唯一有效的值，缺读数时不借用附近样本。
    void bindSelection(long time, java.util.function.LongConsumer listener) {
        selection = listener;
        if (time < 0) return;
        int match = -1;
        for (int j = 0; j < count; j++) {
            long t = points.get(valid[j]).time;
            if (ordered && t > time) break;
            if (t != time) continue;
            if (match >= 0) { match = -1; break; }
            match = valid[j];
        }
        if (match >= 0) updateFocus(match);
        else selection.accept(-1);
    }

    // 正常记录按时间递增，只需比较触点左右的两个有效读数。用户回拨系统时间时保留写入顺序。
    private int nearest(float touch) {
        if (!ordered || right() <= left()) {
            int best = valid[0];
            float distance = Math.abs(x(points.get(best)) - touch);
            for (int j = 1; j < count; j++) {
                float next = Math.abs(x(points.get(valid[j])) - touch);
                if (next < distance) { best = valid[j]; distance = next; }
            }
            return best;
        }
        int lo = 0, hi = count;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (x(points.get(valid[mid])) < touch) lo = mid + 1;
            else hi = mid;
        }
        if (lo == count || (lo > 0 && touch - x(points.get(valid[lo-1])) <= x(points.get(valid[lo])) - touch)) lo--;
        return valid[lo];
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isClickable()) return super.onTouchEvent(e);
        cursor.track(e);
        // 父级 ScrollView 接管纵滑时恢复上一次确认的选点；拖动预览不写入页面状态。
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) beforeGesture = selected;
        int next = action == MotionEvent.ACTION_CANCEL ? beforeGesture : nearest(e.getX());
        if (next != selected) {
            updateFocus(next);
            invalidate();
        }
        if (action == MotionEvent.ACTION_UP) {
            if (selection != null) selection.accept(points.get(selected).time);
            performClick();
        }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
