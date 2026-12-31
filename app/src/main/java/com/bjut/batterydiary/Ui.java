package com.bjut.batterydiary;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.function.IntConsumer;

import static android.view.ViewGroup.LayoutParams.*;

/** Shared spacing, typography, and native controls. All layout sizes here are in dp. */
final class Ui {
    // The hero stays dark in either theme; other colors follow this Activity's resources.
    static final int PINE = 0xff102c42, LIME = 0xff9af5d4, WHITE = 0xffffffff;
    final int ink, green, muted, mint, paper, surface, line, danger, heat, blue, blueTint, onGreen;
    final Context context;
    final boolean compact;
    Ui(Context context) {
        this.context = context;
        // 页面最大宽度 580dp。小屏、分屏或放大系统文字时，三栏指标改成逐行显示，
        // 避免把「12 小时 30 分」挤进固定高度或通过缩小字号抵消用户的设置。
        android.content.res.Configuration config = context.getResources().getConfiguration();
        compact = Math.min(config.screenWidthDp, 580) < 350 * config.fontScale;
        ink = context.getColor(R.color.ink);
        green = context.getColor(R.color.green);
        muted = context.getColor(R.color.muted);
        mint = context.getColor(R.color.mint);
        paper = context.getColor(R.color.paper);
        surface = context.getColor(R.color.surface);
        line = context.getColor(R.color.line);
        danger = context.getColor(R.color.danger);
        heat = context.getColor(R.color.heat);
        blue = context.getColor(R.color.blue);
        blueTint = context.getColor(R.color.blue_tint);
        onGreen = context.getColor(R.color.on_green);
    }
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
        if (color == surface) d.setStroke(Math.max(1, dp(.5f)), line);
        return d;
    }
    void empty(LinearLayout box, String title, String hint) {
        empty(box, R.drawable.ic_chart, title, hint);
    }
    void empty(LinearLayout box, int symbol, String title, String hint) {
        LinearLayout message = column();
        message.setGravity(Gravity.CENTER);
        pad(message, 4, 18);
        ImageView icon = icon(symbol, green, 13);
        icon.setBackground(shape(mint, 19));
        message.addView(icon, dp(54), dp(54));
        TextView t = text(title, 16, ink, true);
        t.setGravity(Gravity.CENTER);
        add(message, t, 10);
        TextView desc = note(hint);
        desc.setGravity(Gravity.CENTER);
        add(message, desc, 5);
        add(box, message, 0);
    }

    GradientDrawable hero() {
        return new HeroBackground(this);
    }
    void heroAction(View v, Runnable click) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22ffffff), hero(), shape(WHITE, 26)));
        v.setFocusable(true);
        v.setOnClickListener(ignored -> click.run());
    }
    void explanation(LinearLayout parent, String title, String detail) {
        TextView link = text(title + "  ›", 14, green, true);
        link.setMinimumHeight(dp(44));
        link.setGravity(Gravity.CENTER_VERTICAL);
        action(link, 0, 12, () -> new android.app.AlertDialog.Builder(context).setTitle(title)
                .setMessage(detail).setPositiveButton("关闭", null).show());
        add(parent, link, 2);
    }
    void action(View v, int color, int radius, Runnable click) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf((green & 0xffffff) | 0x22000000),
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
        TextView t = text(label, 13, muted, false);
        t.setLineSpacing(dp(3), 1);
        return t;
    }
    TextView dotLabel(String label, int color, int size) {
        TextView text = text(label, size, color, true);
        GradientDrawable dot = shape(color, 4);
        dot.setSize(dp(7), dp(7));
        text.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
        text.setCompoundDrawablePadding(dp(7));
        return text;
    }
    TextView heading(String label, int symbol) {
        TextView heading = text(label, 17, ink, true);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        Drawable glyph = context.getDrawable(symbol).mutate();
        glyph.setTint(green);
        glyph.setBounds(0, 0, dp(21), dp(21));
        heading.setCompoundDrawablesRelative(glyph, null, null, null);
        heading.setCompoundDrawablePadding(dp(7));
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        return heading;
    }

    Switch switchControl(boolean checked) {
        Switch control = new Switch(context);
        control.setShowText(false);
        control.setSwitchMinWidth(dp(48));
        ColorStateList colors = new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{green, context.getColor(R.color.unmeasured)});
        GradientDrawable track = shape(0, 16);
        track.setSize(dp(48), dp(24));
        track.setColor(colors);
        GradientDrawable thumb = shape(WHITE, 12);
        thumb.setSize(dp(24), dp(24));
        thumb.setStroke(dp(3), colors);
        control.setTrackDrawable(track);
        control.setThumbDrawable(thumb);
        control.setSplitTrack(false);
        control.setChecked(checked);
        return control;
    }
    // 电压、温度与系统状态常连续多次相同。相等时不触发 TextView 重新排版。
    static void update(TextView view, CharSequence value) {
        if (android.text.TextUtils.equals(value, view.getText())) return;
        // 只在可见数值确实改变时轻淡入；不滚动伪造中间电量，不给后台添加循环动画。
        if (view.isShown() && view.getWidth() > 0 && view.length() > 0
                && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.animate().cancel();
            view.setAlpha(.70f);
            view.animate().alpha(1f).setDuration(145).start();
        }
        view.setText(value);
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
        box.setBackground(shape(surface, 22));
        add(parent, box, gap);
        return box;
    }
    void divider(LinearLayout parent) { divider(parent, 0); }
    void divider(LinearLayout parent, int gap) {
        View divider = new View(context);
        divider.setBackgroundColor(line);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, Math.max(1, dp(.7f)));
        params.topMargin = dp(gap);
        parent.addView(divider, params);
    }
    TextView pair(LinearLayout card, String title, String value) {
        LinearLayout r = row();
        pad(r, 0, 12);
        weight(r, text(title, 14, muted, false));
        TextView t = text(value, 15, ink, true);
        t.setGravity(Gravity.END);
        weight(r, t);
        add(card, r, 0);
        return t;
    }
    void compareRow(LinearLayout box, String caption, String first, String second) {
        LinearLayout row = row();
        pad(row, 0, 10);
        weight(row, text(caption, 14, muted, false));
        for (String value : new String[]{first, second}) {
            TextView cell = text(value, 14, caption.isEmpty() ? green : ink, true);
            cell.setGravity(Gravity.END);
            weight(row, cell);
        }
        add(box, row, 0);
        divider(box);
    }
    TextView metric(LinearLayout row, String caption) { return metric(row, caption, false); }
    TextView metric(LinearLayout row, String caption, boolean dark) {
        int labelColor = dark ? 0xffc4dce6 : muted, valueColor = dark ? WHITE : ink;
        if (compact) return metricLine(row, caption, labelColor, valueColor);
        if (row.getChildCount() != 0) {
            View separator = new View(context);
            separator.setBackgroundColor(dark ? 0x30ffffff : line);
            row.addView(separator, Math.max(1, dp(.7f)), dp(28));
        }
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView value = number(dark ? 19 : 21, valueColor);
        value.setGravity(Gravity.CENTER);
        box.addView(value, MATCH_PARENT, dp(32));
        TextView label = text(caption, 13, labelColor, false);
        label.setGravity(Gravity.CENTER);
        box.addView(label);
        weight(row, box);
        return value;
    }
    TextView metricLine(LinearLayout group, String caption, int labelColor, int valueColor) {
        group.setOrientation(LinearLayout.VERTICAL);
        LinearLayout line = row();
        pad(line, 0, 5);
        weight(line, text(caption, 13, labelColor, false));
        TextView value = text("", 15, valueColor, true);
        value.setGravity(Gravity.END);
        line.addView(value, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.35f));
        add(group, line, 0);
        return value;
    }
    LinearLayout metricSelector(String[] names, int selection, IntConsumer onSelect) {
        return segment(names, selection, onSelect, true);
    }
    LinearLayout segment(String[] names, int selection, IntConsumer onSelect) {
        return segment(names, selection, onSelect, false);
    }
    private LinearLayout segment(String[] names, int selection, IntConsumer onSelect, boolean secondary) {
        LinearLayout group = row();
        if (!secondary) {
            group.setBackground(shape(context.getColor(R.color.segment), 15));
            pad(group, 4, 4);
        }
        for (int i = 0; i < names.length; ++i) {
            final int index = i;
            boolean selected = selection == i;
            int foreground = secondary ? green : onGreen;
            TextView item = text(names[i], secondary && !compact ? 16 : 14, selected ? foreground : muted, selected);
            item.setGravity(Gravity.CENTER);
            item.setMinHeight(dp(secondary ? 48 : 40));
            item.setSelected(selected);
            if (secondary) {
                // 二级指标用下划线，避免与上方的时间范围混淆。保留整列的点击范围。
                GradientDrawable underline = shape(selected ? green : 0, 2);
                underline.setSize(dp(30), dp(3));
                item.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, underline);
                item.setCompoundDrawablePadding(dp(9));
                item.setPadding(0, dp(10), 0, 0);
                if (selected) item.setTypeface(Typeface.DEFAULT_BOLD);
            }
            action(item, selected && !secondary ? green : 0, 12, () -> { if (!selected) onSelect.accept(index); });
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
    static String time(long ms) {
        if (ms == 0) return "0 分钟";
        if (ms < Analysis.MINUTE) return ms < 1000 ? "不足 1 秒" : ms / 1000 + " 秒";
        return duration(ms);
    }
    static String interval(long ms) {
        if (ms < Analysis.MINUTE || ms >= Analysis.HOUR) return time(ms);
        long seconds = ms / 1000 % 60;
        return ms / Analysis.MINUTE + " 分" + (seconds == 0 ? "钟" : " " + seconds + " 秒");
    }
    static String pct(double value) {
        return Double.isFinite(value) ? percentagePoints(value) + "%" : "—";
    }
    static String percentagePoints(double value) {
        return value > 0 && value < .05 ? "<0.1" : decimal(value, 1, "");
    }
    static String coverage(UsageReport report) {
        return coveragePct(report.coverage());
    }
    static String recordingCoverage(UsageReport report) {
        return coveragePct(report.recordingCoverage());
    }
    private static String coveragePct(double value) {
        return value < 100 && value >= 99.95 ? ">99.9%" : pct(value);
    }
    // 例如 79.98% 四舍五入后是 80.0%，不能让用户看到“80.0%，覆盖不足 80%”。
    static String coverage(UsageReport report, int threshold) {
        double value = report.coverage();
        return value < threshold && value >= threshold - .05 ? "<" + threshold + "%" : coveragePct(value);
    }
    static String netChange(int drop) {
        return drop == 0 ? "电量净变化为零"
                : (drop > 0 ? "净降 " : "净升 ") + Math.abs(drop) + " 个百分点";
    }
    static String gapNote(UsageReport report) {
        return report.longGaps + " 段采样间隔超过 15 分钟，共 " + time(report.gapDuration)
                + "。首尾合计" + netChange(report.gapNetDrop) + "，未计入掉电。";
    }
    static String recoveryNote(UsageReport.Totals t) {
        return "解锁亮屏中有 " + time(t.recovered) + " 来自系统补录，只计时长，不估算掉电。";
    }
    static String rate(double value) {
        return Double.isFinite(value) ? pct(value) + "/h" : "—";
    }
    static String duration(long ms) {
        long minutes = ms / Analysis.MINUTE;
        if (minutes == 0) return "不足 1 分钟";
        if (minutes < 60) return minutes + " 分钟";
        return minutes / 60 + " 小时" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " 分");
    }
}
