package com.bjut.batterydiary;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** 电量文字由旁边的 TextView 朗读。仅充电时用闪电，避免用户误认放电时也在充电。 */
final class ChargeDial extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF circle = new RectF(12, 12, 124, 124);
    private final Path bolt = new Path();
    private final Shader glow = new LinearGradient(12, 104, 119, 39,
            new int[]{0xff35bed7, 0xff4fe9c3, 0xffc7fa9a}, null, Shader.TileMode.CLAMP);
    private int level = -1;
    private boolean charging;

    ChargeDial(Context context) {
        super(context);
        bolt.moveTo(73, 40); bolt.lineTo(48, 72); bolt.lineTo(65, 72);
        bolt.lineTo(60, 96); bolt.lineTo(89, 62); bolt.lineTo(71, 62); bolt.close();
    }
    void setLevel(int level, boolean charging) {
        if (this.level == level && this.charging == charging) return;
        this.level = level;
        this.charging = charging;
        invalidate();
    }
    @Override protected void onDraw(Canvas c) {
        float size = Math.min(getWidth(), getHeight());
        c.translate((getWidth()-size)/2, (getHeight()-size)/2);
        c.scale(size/136f, size/136f);
        boolean low = level >= 0 && level <= 20;
        int bright = low ? 0xffffca82 : Ui.LIME;
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(0x180d2034);
        c.drawCircle(68, 68, 65, ink);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(10);
        ink.setColor(0x30dff5ff);
        c.drawArc(circle, 125, 290, false, ink);
        if (level > 0) {
            ink.setColor(bright);
            if (!low) ink.setShader(glow);
            c.drawArc(circle, 125, 2.9f * level, false, ink);
            ink.setShader(null);
            c.save();
            c.rotate(125 + level*2.9f, 68, 68);
            ink.setStyle(Paint.Style.FILL);
            ink.setColor(0x38ffffff); c.drawCircle(124, 68, 9.5f, ink);
            ink.setColor(Ui.WHITE); c.drawCircle(124, 68, 5.5f, ink);
            ink.setColor(Ui.PINE); c.drawCircle(124, 68, 2.4f, ink);
            c.restore();
        }
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(1.5f);
        c.save();
        c.rotate(-145, 68, 68);
        for (int i=0; i<=20; i++) {
            ink.setColor(level > 0 && i*5 <= level ? bright : 0x55ffffff);
            c.drawLine(68, 22, 68, i%5 == 0 ? 27 : 24, ink);
            c.rotate(14.5f, 68, 68);
        }
        c.restore();
        if (level < 0) return;
        ink.setColor(bright);
        ink.setStyle(Paint.Style.FILL);
        if (charging) c.drawPath(bolt, ink);
        else {
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(3);
            c.drawRoundRect(47, 56, 86, 80, 6, 6, ink);
            c.drawLine(91, 65, 91, 71, ink);
            ink.setStyle(Paint.Style.FILL);
            if (level > 0) c.drawRoundRect(51, 60, 51+31*level/100f, 76, 3, 3, ink);
        }
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTextSize(11);
        ink.setColor(0xd0ffffff);
        c.drawText("0", 47, 119, ink);
        c.drawText("100", 82, 119, ink);
    }
}
