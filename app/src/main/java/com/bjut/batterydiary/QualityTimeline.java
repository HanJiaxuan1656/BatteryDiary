package com.bjut.batterydiary;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import java.util.function.Consumer;

import static com.bjut.batterydiary.RecordingQuality.*;

/** 完整自然日等分四行，按实际经过的毫秒定位。夏令时切换日不能写死 24 小时。 */
@android.annotation.SuppressLint("ViewConstructor")
final class QualityTimeline extends View {
    private final Ui ui;
    private final RecordingQuality data;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final long start, length;
    private final String[] labels = new String[4];
    private final int[] colors = new int[State.values().length];
    private final Consumer<String> selection;
    private Span selected;
    private float downY;
    private final ChartCursor cursor = new ChartCursor(this);
    private final QualityPage.Position position;

    QualityTimeline(Ui ui, RecordingQuality data, QualityPage.Position position, Consumer<String> selection) {
        super(ui.context);
        this.position = position;
        this.ui = ui;
        this.data = data;
        this.selection = selection;
        for (State state : State.values()) colors[state.ordinal()] = color(ui, state);
        UsageReport.Range day = data.report.range;
        start = day.from;
        length = day.midnight(day.first.plusDays(1)) - start;
        for (int i=0; i<4; i++) labels[i] = Ui.date(start + length*i/4, "HH:mm");
        if (position.time >= start && position.time < start + length) select(position.time, true);
        setClickable(true);
        setContentDescription("全天采样时间轴，按时间从上到下排列。延迟 " + data.report.delays
                + " 次，中断 " + data.report.interruptions + " 次。下方列出异常时段。");
    }

    static int color(Ui ui, State state) {
        switch (state) {
            case NORMAL: return ui.green;
            case DELAY: return ui.context.getColor(R.color.delayed);
            case GAP: return ui.danger;
            default: return ui.context.getColor(R.color.unmeasured);
        }
    }
    private float left() { return ui.dp(46); }
    private float width() { return Math.max(1, getWidth() - left() - ui.dp(2)); }
    private float x(long time, long origin) { return left() + (time-origin) * 4f / length * width(); }

    @Override protected void onDraw(Canvas canvas) {
        float row = getHeight()/4f, h = ui.dp(8);
        paint.setTextSize(ui.dp(12));
        for (int i = 0; i < 4; i++) {
            float y = row*(i+.5f);
            long origin = start + length*i/4, end = start + length*(i+1)/4;
            paint.setColor(ui.muted);
            canvas.drawText(labels[i], 0, y + ui.dp(4), paint);
            clip.rewind();
            clip.addRoundRect(left(), y-h, left()+width(), y+h, ui.dp(5), ui.dp(5), Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            paint.setColor(ui.context.getColor(R.color.segment));
            canvas.drawRect(left(), y-h, left()+width(), y+h, paint);
            for (Span span : data.spans) {
                if (span.end <= origin) continue;
                if (span.start >= end) break;
                paint.setColor(colors[span.state.ordinal()]);
                canvas.drawRect(x(Math.max(origin, span.start), origin), y-h,
                        x(Math.min(end, span.end), origin), y+h, paint);
            }
            canvas.restore();
            if (position.time >= origin && position.time < end) {
                float selectedX = x(position.time, origin);
                paint.setStrokeWidth(ui.dp(2));
                paint.setColor(ui.ink);
                canvas.drawLine(selectedX, y-h-ui.dp(4), selectedX, y+h+ui.dp(4), paint);
            }
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        cursor.track(event);
        if (action == MotionEvent.ACTION_DOWN) downY = event.getY();
        if (action == MotionEvent.ACTION_CANCEL) return true;
        int selectedRow = Math.max(0, Math.min(3, (int)(4 * downY / getHeight())));
        float selectedX = Math.max(left(), Math.min(left()+width(), event.getX()));
        long t = start + length * selectedRow / 4 + Math.min(length/4-1,
                (long)((selectedX-left()) / width() * (length/4)));
        select(t, action == MotionEvent.ACTION_DOWN);
        invalidate();
        if (action == MotionEvent.ACTION_UP) performClick();
        return true;
    }
    private void select(long t, boolean force) {
        position.time = t;
        Span next = null;
        for (Span s : data.spans) {
            if (s.start <= t && t < s.end) { next = s; break; }
        }
        if (next != selected || force) {
            selected = next;
            selection.accept(next == null ? "尚未到达这个时段" : QualityPage.describe(next));
        }
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
