package com.bjut.batterydiary;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;

/** 深色读数卡。只在尺寸变化时生成右侧等高线，给数字留出纯色区域。 */
final class HeroBackground extends GradientDrawable {
    private final Path contours = new Path(), clip = new Path();
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);

    HeroBackground(Ui ui) {
        super(Orientation.BL_TR, new int[]{0xff10263e, 0xff10394b, 0xff08645f});
        setCornerRadius(ui.dp(26));
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1, ui.dp(.7f)));
        stroke.setColor(0x196be8c6);
    }

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        float w = bounds.width(), h = bounds.height();
        clip.rewind();
        clip.addRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom,
                getCornerRadius(), getCornerRadius(), Path.Direction.CW);
        contours.rewind();
        for (int i = 0; i < 13; i++) {
            float t = i / 12f;
            contours.moveTo(w * (.48f + .3f*t), -h * .1f);
            contours.cubicTo(w * (.73f + .22f*t), h * .22f, w * (.35f + .37f*t),
                    h * (.55f + .23f*t), w * 1.07f, h * (.59f + .4f*t));
        }
    }

    @Override public void draw(Canvas canvas) {
        super.draw(canvas);
        canvas.save();
        canvas.clipPath(clip);
        canvas.translate(getBounds().left, getBounds().top);
        canvas.drawPath(contours, stroke);
        canvas.restore();
    }
}
