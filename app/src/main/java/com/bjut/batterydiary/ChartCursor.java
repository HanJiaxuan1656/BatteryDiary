package com.bjut.batterydiary;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** 横向拖动交给图表，纵向仍能滚动页面；浮窗夹在画布内，不被两侧边缘切断。 */
final class ChartCursor {
    private final View host;
    private final int slop;
    private final float d;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float downX, downY;
    ChartCursor(View host) {
        this.host = host;
        d = host.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(host.getContext()).getScaledTouchSlop();
        paint.setTextAlign(Paint.Align.CENTER);
    }
    void track(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); }
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE && host.getParent() != null) {
            float dx = Math.abs(e.getX()-downX);
            if (dx > slop && dx > Math.abs(e.getY()-downY)) host.getParent().requestDisallowInterceptTouchEvent(true);
        }
    }
    void draw(Canvas c, float at, String text) {
        float width = host.getWidth();
        if (width <= 24*d) return;
        paint.setTextSize(12*d);
        float measured = paint.measureText(text);
        if (measured > width-20*d) paint.setTextSize(12*d*(width-20*d)/measured);
        float half = Math.min(width/2, paint.measureText(text)/2+10*d);
        float x = Math.max(half, Math.min(width-half, at));
        paint.setColor(Ui.PINE);
        c.drawRoundRect(x-half, 0, x+half, 25*d, 9*d, 9*d, paint);
        paint.setColor(Ui.WHITE);
        c.drawText(text, x, 17*d, paint);
    }
}
