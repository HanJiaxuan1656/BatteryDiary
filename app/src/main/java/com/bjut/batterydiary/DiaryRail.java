package com.bjut.batterydiary;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 日记左侧的时间线。只有同日、连续且在当前筛选可见的两段才相连。 */
@android.annotation.SuppressLint("ViewConstructor")
final class DiaryRail extends View {
    private final Ui ui;
    private final boolean up, down;
    private final int color;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    DiaryRail(Ui ui, boolean up, boolean down, int color) {
        super(ui.context);
        this.ui = ui;
        this.up = up;
        this.down = down;
        this.color = color;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onDraw(Canvas canvas) {
        float x = ui.dp(8), y = getHeight()/2f;
        paint.setStrokeWidth(ui.dp(2));
        paint.setColor(ui.context.getColor(R.color.unmeasured));
        if (up) canvas.drawLine(x, 0, x, y, paint);
        if (down) canvas.drawLine(x, y, x, getHeight(), paint);
        paint.setColor(ui.paper);
        canvas.drawCircle(x, y, ui.dp(8), paint);
        paint.setColor(color);
        canvas.drawCircle(x, y, ui.dp(5), paint);
    }
}
