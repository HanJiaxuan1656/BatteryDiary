package com.bjut.batterydiary;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.*;

/** Shared spacing, typography, and native controls. All layout sizes here are in dp. */
final class Ui {
    static final int INK = 0xff132f2b, PINE = 0xff103e37, GREEN = 0xff08785c,
            MUTED = 0xff627570, MINT = 0xffe0f4e9, LIME = 0xffc6f685, PAPER = 0xfff3f6f4,
            WHITE = 0xffffffff, LINE = 0xffe7eeea, RED = 0xffb04427;
    final Context context;
    Ui(Context context) { this.context = context; }
    int dp(float value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    void pad(View v, int h, int vertical) { v.setPadding(dp(h), dp(vertical), dp(h), dp(vertical)); }
    LinearLayout column() {
        LinearLayout b = new LinearLayout(context);
        b.setOrientation(LinearLayout.VERTICAL);
        return b;
    }
    LinearLayout row() {
        LinearLayout b = new LinearLayout(context);
        b.setGravity(Gravity.CENTER_VERTICAL);
        return b;
    }
    GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }
    void action(View v, int color, int radius, Runnable click) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22087a5c),
                shape(color, radius), shape(WHITE, radius)));
        v.setFocusable(true);
        v.setOnClickListener(ignored -> click.run());
    }
    TextView text(String label, int size, int color, boolean bold) {
        TextView t = new TextView(context);
        t.setText(label);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }
    TextView note(String label) {
        TextView t = text(label, 13, MUTED, false);
        t.setLineSpacing(dp(3), 1);
        return t;
    }
    TextView number(int size, int color) {
        TextView t = text("", size, color, true);
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(11, size, 1, TypedValue.COMPLEX_UNIT_SP);
        return t;
    }
    ImageView icon(int drawable, int tint, int padding) {
        ImageView v = new ImageView(context);
        v.setImageResource(drawable);
        v.setColorFilter(tint);
        pad(v, padding, padding);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }
    void add(LinearLayout parent, View view, int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        p.topMargin = dp(gap);
        parent.addView(view, p);
    }
    void weight(LinearLayout row, View v) {
        row.addView(v, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
    }
    LinearLayout card(LinearLayout parent, int gap) {
        LinearLayout box = column();
        pad(box, 18, 18);
        box.setBackground(shape(WHITE, 22));
        add(parent, box, gap);
        return box;
    }
    void divider(LinearLayout parent) {
        View line = new View(context);
        line.setBackgroundColor(LINE);
        parent.addView(line, MATCH_PARENT, Math.max(1, dp(.7f)));
    }
    TextView pair(LinearLayout card, String title, String value) {
        LinearLayout r = row();
        pad(r, 0, 12);
        weight(r, text(title, 14, MUTED, false));
        TextView t = text(value, 15, INK, true);
        t.setGravity(Gravity.END);
        weight(r, t);
        add(card, r, 0);
        return t;
    }
    TextView metric(LinearLayout row, String caption) {
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView value = number(21, INK);
        value.setGravity(Gravity.CENTER);
        box.addView(value, MATCH_PARENT, dp(32));
        TextView label = text(caption, 12, MUTED, false);
        label.setGravity(Gravity.CENTER);
        box.addView(label);
        weight(row, box);
        return value;
    }
    LinearLayout segment(String[] names, int selection, IntConsumer onSelect) {
        LinearLayout group = row();
        group.setBackground(shape(0xffe6ede9, 15));
        pad(group, 4, 4);
        for (int i = 0; i < names.length; ++i) {
            final int index = i;
            boolean selected = selection == i;
            TextView item = text(names[i], 14, selected ? GREEN : MUTED, selected);
            item.setGravity(Gravity.CENTER);
            item.setMinHeight(dp(38));
            item.setSelected(selected);
            action(item, selected ? WHITE : 0, 12, () -> onSelect.accept(index));
            weight(group, item);
        }
        return group;
    }
    static String date(long time, String pattern) {
        return new SimpleDateFormat(pattern, Locale.CHINA).format(new Date(time));
    }
    static String decimal(double value, int digits, String suffix) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%." + digits + "f", value) + suffix : "—";
    }
    static String duration(long ms) {
        long minutes = ms / Analysis.MINUTE;
        if (minutes == 0) return "不足 1 分钟";
        if (minutes < 60) return minutes + " 分钟";
        return minutes / 60 + " 小时" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " 分");
    }
}
