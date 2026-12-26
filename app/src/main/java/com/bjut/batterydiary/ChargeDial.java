package com.bjut.batterydiary;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** The numeric reading is exposed as adjacent, accessible text. */
final class ChargeDial extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF circle = new RectF(11, 11, 125, 125);
    private final Path bolt = new Path();
    private int level = -1;

    ChargeDial(Context context) {
        super(context);
        bolt.moveTo(73, 40); bolt.lineTo(48, 72); bolt.lineTo(65, 72);
        bolt.lineTo(60, 96); bolt.lineTo(89, 62); bolt.lineTo(71, 62); bolt.close();
    }
    void setLevel(int level) {
        if (this.level == level) return;
        this.level = level;
        invalidate();
    }
    @Override protected void onDraw(Canvas canvas) {
        float size = Math.min(getWidth(), getHeight());
        canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
        canvas.scale(size / 136f, size / 136f);
        int bright = level >= 0 && level <= 20 ? 0xffffc982 : Ui.LIME;
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(10);
        ink.setColor(0x2cffffff);
        canvas.drawArc(circle, -90, 360, false, ink);
        ink.setColor(bright);
        if (level > 0) canvas.drawArc(circle, -90, 3.6f * level, false, ink);
        ink.setStrokeWidth(1.6f);
        for (int i = 0; i < 60; ++i) {
            ink.setColor(i * 100 < level * 60 ? 0xaac6f685 : 0x33ffffff);
            canvas.drawLine(68, 21, 68, i % 5 == 0 ? 27 : 24, ink);
            canvas.rotate(6, 68, 68);
        }
        ink.setColor(level < 0 ? 0x55ffffff : bright);
        ink.setStyle(Paint.Style.FILL);
        canvas.drawPath(bolt, ink);
    }
}
