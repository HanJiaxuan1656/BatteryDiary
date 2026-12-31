package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import static android.view.ViewGroup.LayoutParams.*;
import static com.bjut.batterydiary.Ui.*;
import static com.bjut.batterydiary.UsageReport.*;

final class UsagePage {
    private final MainActivity app;
    private final Ui ui;
    private final AppIcons icons = new AppIcons();
    private LocalDate selected; // null follows today, including at midnight
    private int period;
    private int limit = 12;
    private Ranking order = Ranking.DROP, parentOrder = Ranking.DROP;
    // 从周报或每日明细点进某一天时，记住来源和阅读位置。手动选日期不堆积返回历史。
    private int parentMode = DAY, parentOffset, parentLimit;
    private LocalDate parentDate;
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA);

    UsagePage(MainActivity app, Ui ui, Bundle state) {
        this.app = app;
        this.ui = ui;
        if (state != null) {
            if (state.containsKey("selectedDay")) selected = LocalDate.ofEpochDay(state.getLong("selectedDay"));
            period = state.getInt("period");
            limit = state.getInt("usageLimit", 12);
            order = Ranking.values()[state.getInt("usageOrder")];
            parentOrder = Ranking.values()[state.getInt("reportOrder")];
            parentMode = state.getInt("reportMode", DAY);
            parentOffset = state.getInt("reportOffset");
            parentLimit = state.getInt("reportLimit", 12);
            if (state.containsKey("reportDate")) parentDate = LocalDate.ofEpochDay(state.getLong("reportDate"));
        }
    }
    void save(Bundle out) {
        if (selected != null) out.putLong("selectedDay", selected.toEpochDay());
        out.putInt("period", period);
        out.putInt("usageLimit", limit);
        out.putInt("usageOrder", order.ordinal());
        if (fromReport()) {
            out.putInt("reportOrder", parentOrder.ordinal());
            out.putInt("reportMode", parentMode);
            out.putInt("reportOffset", parentOffset);
            out.putInt("reportLimit", parentLimit);
            if (parentDate != null) out.putLong("reportDate", parentDate.toEpochDay());
        }
    }
    Range range() {
        return new Range(selected, period, System.currentTimeMillis(), ZoneId.systemDefault(), NightSettings.read(app));
    }
    void openToday() {
        parentMode = DAY;
        selected = null;
        period = DAY;
        limit = 12;
        app.navigate(MainActivity.USAGE);
    }
    private void select(LocalDate date, int mode) {
        parentMode = DAY;
        selected = date == null || date.equals(LocalDate.now()) ? null : date;
        period = mode;
        limit = 12;
        app.changePeriod(0);
    }
    private void openDay(LocalDate day) {
        parentMode = period;
        // 记住点入的那一周或那个月，避免跨过周一或月初后返回到新的时间段。
        parentDate = selected == null ? LocalDate.now() : selected;
        parentOffset = app.readingPosition();
        parentLimit = limit;
        parentOrder = order;
        selected = day.equals(LocalDate.now()) ? null : day;
        period = DAY;
        limit = 12;
        app.changePeriod(0);
    }
    boolean fromReport() { return parentMode != DAY; }
    String returnLabel() { return parentMode == WEEK ? "返回周报" : "返回月报"; }
    void returnToReport() {
        if (!fromReport()) return;
        period = parentMode;
        selected = parentDate;
        limit = parentLimit;
        order = parentOrder;
        parentMode = DAY;
        app.changePeriod(parentOffset);
    }
    private void calendar(Range r) {
        LocalDate today = LocalDate.now(), d = selected == null ? today : selected;
        DatePickerDialog dialog = new DatePickerDialog(app, (v, y, m, day) -> select(LocalDate.of(y, m+1, day), DAY),
                d.getYear(), d.getMonthValue()-1, d.getDayOfMonth());
        dialog.getDatePicker().setMinDate(r.midnight(today.minusDays(29)));
        dialog.getDatePicker().setMaxDate(System.currentTimeMillis());
        dialog.show();
    }
    private TextView button(String caption, int size, Runnable click) {
        TextView b = ui.text(caption, size, ui.green, true);
        b.setGravity(Gravity.CENTER);
        b.setMinimumHeight(ui.dp(46));
        b.setMinWidth(ui.dp(44));
        ui.action(b, 0, 14, click);
        return b;
    }
    private void dates(LinearLayout body, Range r) {
        ui.add(body, ui.segment(new String[]{"按日", "按周", "按月"}, period, i -> select(selected, i)), 0);
        LinearLayout row = ui.row();
        LocalDate today = LocalDate.now();
        TextView prev = button("‹", 24, () -> select(r.first.minusDays(1), period));
        prev.setContentDescription("上一时段");
        if (!r.first.isAfter(today.minusDays(29))) prev.setVisibility(View.INVISIBLE);
        row.addView(prev);
        String label = period == DAY ? (r.first.equals(today) ? "今天  ·  " : "") + SHORT.format(r.first)
                : SHORT.format(r.first) + " – " + SHORT.format(r.last);
        String display = label;
        if (ui.compact) {
            DateTimeFormatter brief = DateTimeFormatter.ofPattern("M/d", Locale.CHINA);
            display = period == DAY ? (r.first.equals(today) ? "今天  " : "") + brief.format(r.first)
                    : brief.format(r.first) + " – " + brief.format(r.last);
        }
        TextView date = button(display + "  ﹀", 15, () -> calendar(r));
        if (!ui.compact) {
            date.setMaxLines(1);
            date.setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        date.setContentDescription(label + "，选择日期");
        ui.weight(row, date);
        TextView next = button("›", 24, () -> select(r.last.plusDays(1), period));
        next.setContentDescription("下一时段");
        if (!r.last.isBefore(today)) next.setVisibility(View.INVISIBLE);
        row.addView(next);
        if (r.last.isBefore(today)) {
            String now = period == WEEK ? "本周" : period == MONTH ? "本月" : "今天";
            TextView current = button(now, 14, () -> select(null, period));
            current.setContentDescription("回到" + now);
            row.addView(current);
        }
        ui.add(body, row, 4);
        if (r.clipped) ui.add(body, ui.note("仅显示最近 30 天内的部分。"), 4);
    }
    private void metric(LinearLayout row, String name, String value) {
        if (ui.compact) {
            ui.metricLine(row, name, 0xffcce1d9, WHITE).setText(value);
            return;
        }
        LinearLayout box = ui.column();
        TextView v = ui.number(20, WHITE);
        v.setText(value);
        box.addView(v, MATCH_PARENT, ui.dp(29));
        ui.add(box, ui.text(name, 12, 0xffcce1d9, false), 2);
        ui.weight(row, box);
    }
    private void hero(LinearLayout body, UsageReport report, TextView ranking) {
        Totals t = report.total;
        LinearLayout card = ui.card(body, 4);
        card.setBackground(ui.hero());
        LinearLayout title = ui.row();
        ui.weight(title, ui.dotLabel("解锁亮屏时间", LIME, 14));
        if (ranking != null) {
            TextView jump = ui.text("应用排行  ↓", 14, LIME, true);
            jump.setGravity(Gravity.CENTER_VERTICAL);
            jump.setMinimumHeight(ui.dp(44));
            ui.action(jump, 0, 10, () -> app.scrollToSection(ranking));
            title.addView(jump);
            ui.pad(card, 18, 10);
        }
        ui.add(card, title, 0);
        TextView value = ui.compact ? ui.text("", 25, WHITE, true) : ui.number(34, WHITE);
        value.setText(t.hasData() ? time(t.unlocked) : "暂无记录");
        if (ui.compact) ui.add(card, value, 5); else card.addView(value, MATCH_PARENT, ui.dp(56));
        LinearLayout row = ui.row();
        metric(row, "累计掉电", t.covered == 0 ? "—" : pct(t.drop));
        metric(row, "亮屏掉电", t.covered == 0 ? "—" : pct(t.litDrop));
        metric(row, "锁屏及息屏", t.covered == 0 ? "—" : pct(t.offDrop + t.lockedDrop));
        ui.add(card, row, 10);
        LinearLayout summary = ui.card(body, 12);
        ui.pad(summary, 16, 8);
        // 采样正常时只保留一行入口；中断、延迟、停录和补录仍在摘要旁直接解释。
        if (report.range.daily && report.recordingTime() > 0 && report.delays == 0 && report.interruptions == 0
                && report.boundaryCount == 0 && t.recovered == 0 && !ui.compact) {
            LinearLayout links = ui.row();
            TextView details = button("时段记录覆盖率 " + coverage(report) + "  ·  采样详情  ›", 13, () -> samplingDetails(report));
            details.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            ui.weight(links, details);
            links.addView(button("记录质量  ›", 14, () -> app.quality(report.range.first)));
            ui.add(summary, links, 0);
            if (t.charging > 0) ui.add(summary, ui.note("接电亮屏 " + time(t.charging) + "，只计时长。"), 4);
            return;
        }
        if (report.recordingTime() > 0) {
            String separator = ui.compact ? "\n" : "  ·  ";
            ui.add(summary, ui.text("开录覆盖率 " + recordingCoverage(report) + separator + "有效记录 " + time(t.covered), 14, ui.ink, true), 6);
            String periodCoverage = report.range.weekly ? coverage(report, WeeklyReport.MIN_COVERAGE) : coverage(report);
            String recent = period == DAY && report.lastSample > 0 ? "最近采样 " + date(report.lastSample, "HH:mm:ss")
                    : "开录时长 " + time(report.recordingTime());
            ui.add(summary, ui.note("时段记录覆盖率 " + periodCoverage + separator + recent), 4);
            String cadence = report.delays == 0 && report.interruptions == 0 ? "间隔均小于 3 分钟"
                    : "延迟 " + report.delays + " 次  ·  中断 " + report.interruptions + " 次";
            TextView details = button("采样详情  ·  " + cadence + "  ›", 14, () -> samplingDetails(report));
            details.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            ui.add(summary, details, 0);
            if (t.recovered > 0) ui.add(summary, ui.note(recoveryNote(t)), 4);
            if (period == MONTH && Double.isFinite(t.litRate())) ui.add(summary, ui.note("未接电亮屏掉电 " + rate(t.litRate())), 4);
            if (t.charging > 0) ui.add(summary, ui.note("接电亮屏 " + time(t.charging) + "，只计时长。"), 4);
        }
        if (report.boundaryCount > 0) {
            ui.add(summary, ui.note("记录段之间空白 " + report.boundaryCount + " 次，共 "
                    + time(report.boundaryTime) + "。这部分不计入开录覆盖率。"), 4);
        }
        if (period == DAY && report.lastSample > 0 && report.recordingTime() == 0) {
            ui.add(summary, ui.note("最近采样 " + date(report.lastSample, "HH:mm:ss")), 4);
        }
        if (report.longGaps > 0) {
            String pattern = period == DAY ? "HH:mm" : "M/d HH:mm";
            ui.add(summary, ui.note(gapNote(report) + "最近一次：" + date(report.lastGapStart, pattern)
                    + " – " + date(report.lastGapEnd, pattern) + "，" + report.lastGapFromLevel + "% → "
                    + report.lastGapToLevel + "%。"), 4);
            if (report.pendingGaps > 0 && UsageCapture.allowed(app)) {
                ui.add(summary, button("补录缺失时长", 15, () -> confirmRecovery(report)), 4);
            }
        }
        if (report.interruptedTime > report.gapDuration) ui.add(summary, ui.note("中断时长含跨时段缺口，只统计落在所选时段的部分，不拆分电量。"), 4);
        if (report.interruptedTime > 0) ui.add(summary, button("如何减少采样中断？", 14, app::backgroundSettings), 0);
        if (report.range.daily) {
            if (summary.getChildCount() != 0) ui.divider(summary, 4);
            ui.add(summary, button("查看当天记录质量  ›", 14, () -> app.quality(report.range.first)), 0);
        } else if (summary.getChildCount() == 0) body.removeView(summary);
    }
    private void samplingDetails(UsageReport report) {
        Sample a = report.longestFrom, b = report.longestTo;
        String screen = a.screen == Sample.OFF ? "息屏" : a.screen == Sample.LOCKED ? "锁屏亮屏" : "解锁亮屏";
        String pattern = "M/d HH:mm:ss";
        String message = "开录覆盖率 " + recordingCoverage(report) + "  ·  时段记录覆盖率 " + coverage(report)
                + "\n开录时长 " + time(report.recordingTime()) + "  ·  有效记录 " + time(report.total.covered)
                + (report.lastSample > 0 ? "\n最近采样 " + date(report.lastSample, pattern) : "")
                + "\n开录覆盖率只计算每次开录首尾采样之间的时间，不含停录或重启之间的空白。时段记录覆盖率按所选时段已过去的时间计算。"
                + "\n\n正常（不足 3 分钟）\n" + time(report.total.covered - report.delayedTime)
                + "\n\n延迟（3–15 分钟）\n" + report.delays + " 次，共 " + time(report.delayedTime)
                + (report.offBatteryDelays == 0 ? "" : "\n其中 " + report.offBatteryDelays + " 次开始时未接电且息屏，系统休眠可能拉长间隔。")
                + "\n\n中断（超过 15 分钟）\n" + report.interruptions + " 次，共 " + time(report.interruptedTime)
                + "\n\n最长间隔：" + Ui.interval(b.time - a.time)
                + "\n" + date(a.time, pattern) + " – " + date(b.time, pattern)
                + "\n起点状态：" + screen + (a.plugged() ? " · 接电" : " · 未接电")
                + "\n\n正常和延迟都计入有效记录。中断不估算掉电。跨时段的间隔按完整长度分类，累计时长只算所选部分。";
        new AlertDialog.Builder(app).setTitle("采样详情").setMessage(message)
                .setPositiveButton("关闭", null).show();
    }
    private void confirmRecovery(UsageReport report) {
        new AlertDialog.Builder(app).setTitle("补录" + SHORT.format(report.range.first) + "的应用时长？")
                .setMessage("仅查询当天旧版连续记录中的 " + report.pendingGaps + " 段采样缺口。旧版没有保存当时的授权状态，可能包含当时未授权的时段。\n\n"
                        + "将根据系统保留的应用切换和锁屏事件，在本机保存前台应用包名和时段，仅补时长，不补电量。系统没有保留的记录无法恢复。")
                .setNegativeButton("取消", null).setPositiveButton("确认补录", (d, i) ->
                        Journal.get(app).recoverLegacy(report.range, duration -> {
                            if (app.isDestroyed() || app.isFinishing()) return;
                            String message = duration == null ? "补录失败，请检查使用情况访问权限和存储空间。"
                                    : duration == 0 ? "没有找到可确认的前台时段，未添加记录。" : "已补录 " + time(duration) + "，不计入掉电。";
                            Toast.makeText(app, message, Toast.LENGTH_LONG).show();
                            app.reload(false);
                        })).show();
    }
    private void dailyCard(LinearLayout body, UsageReport report, DailyReport daily) {
        Totals t = report.total;
        LinearLayout box = ui.card(body, 12);
        LinearLayout title = ui.row();
        ui.weight(title, ui.heading("每日电池报告", R.drawable.ic_journal));
        String stamp = report.range.first.equals(LocalDate.now()) ? "截至 " + date(report.range.to, "HH:mm")
                : SHORT.format(report.range.first);
        title.addView(ui.text(stamp, 13, ui.muted, false));
        ui.add(box, title, 0);
        ui.compareRow(box, "未接电", "当天", "前 7 天");
        ui.compareRow(box, "解锁亮屏", rate(t.litRate()), rate(daily.previousLit));
        ui.compareRow(box, "息屏", rate(t.offRate()), rate(daily.previousOff));
        String change = difference("亮屏", t.litRate(), daily.previousLit);
        if (change == null) change = difference("息屏", t.offRate(), daily.previousOff);
        if (change != null) ui.add(box, ui.text(change, 14, ui.green, true), 12);
        App top = daily.leadingApp;
        if (top != null) {
            ui.add(box, ui.text("已识别的应用中，“" + top.label + "”在前台时整机掉电最多。前台共 "
                    + time(top.used) + "，其中 " + time(top.measuredDischarge())
                    + " 未接电且有采样，这段时间整机约掉电 " + pct(top.drop) + "。", 14, ui.ink, false), 10);
        }
        if (!Double.isFinite(t.litRate()) || !Double.isFinite(t.offRate())) {
            String missing = !Double.isFinite(t.litRate()) ? "亮屏不足 " + Totals.MIN_LIT_MINUTES + " 分钟" : "";
            if (!Double.isFinite(t.offRate())) missing += (missing.isEmpty() ? "" : "、") + "息屏不足 " + Totals.MIN_OFF_HOURS + " 小时";
            ui.add(box, ui.note("未接电有效采样中，" + missing + "，不估算对应掉电率。"), 8);
        }
        ui.explanation(box, "前 7 天如何比较？", "前 7 天不含当天，按有效时长加权。每项至少需要 " + DailyReport.MIN_DAYS + " 天达标记录。未接电亮屏至少 10 分钟、息屏至少 1 小时才计入对应的对照。");
    }
    private String difference(String state, double current, double baseline) {
        double delta = current - baseline;
        if (!Double.isFinite(delta) || Math.abs(delta) < .1) return null;
        return state + "时每小时比前 7 天" + (delta > 0 ? "多" : "少") + "掉 "
                + decimal(Math.abs(delta), 1, " 个百分点。");
    }
    void render(LinearLayout body, UsageReport report, DailyReport daily, WeeklyReport weekly, boolean unavailable) {
        dates(body, report.range);
        Totals t = report.total;
        TextView ranking = report.apps.isEmpty() ? null : ui.heading("", R.drawable.ic_usage);
        hero(body, report, ranking);
        if (ranking != null && report.range.daily) showRanking(body, ranking, report);
        if (daily != null) {
            if (t.covered > 0) dailyCard(body, report, daily);
            ReportCards cards = new ReportCards(ui);
            if (!daily.peaks.isEmpty()) cards.peaks(body, daily);
            cards.standby(body, daily.standby, app::editNight);
        }
        if (weekly != null && (weekly.sampledDays > 0 || weekly.previousDays > 0)) {
            new ReportCards(ui).weekly(body, weekly, this::openDay);
        }
        boolean allowed = UsageCapture.allowed(app), recording = RecorderService.running();
        boolean showStart = !recording && report.range.last.equals(LocalDate.now());
        if (showStart || !allowed || unavailable || !t.hasData()) {
            LinearLayout box = ui.card(body, 12);
            if (showStart) {
                ui.add(box, ui.note(t.hasData() ? "记录已停止，以下仅包含已记录的时段。" : "开启连续记录后，才会统计解锁亮屏时间和用电变化。"), 0);
                ui.add(box, button("开启连续记录", 15, app::startTracking), 0);
            } else if (!t.hasData()) {
                ui.empty(box, "这个时段还没有有效记录", "停录期间不统计，采样中断时不估算掉电。");
            }
            if (!allowed) {
                if (showStart) ui.divider(box);
                ui.add(box, ui.note("应用排行需要“使用情况访问权限”。只在本机保存前台应用和时间，最多约 30 天。不授权也能看亮屏时间。"), 6);
                ui.add(box, button("授权应用统计", 15, this::permission), 0);
            } else if (unavailable) ui.add(box, ui.note("系统暂时未提供应用切换记录，无法识别的时间不分给任何应用。"), 6);
        }
        if (ranking != null) {
            if (!report.range.daily) showRanking(body, ranking, report);
        } else if (allowed && t.unlocked > 0) {
            ui.add(body, ui.note("尚未识别到前台应用。请确认已授权并在开启记录后切换应用。"), 16);
        }
        if (t.unlocked > report.identified && (allowed || !report.apps.isEmpty())) {
            ui.add(body, ui.note("未识别的亮屏时间 " + time(t.unlocked - report.identified) + "，掉电 "
                    + pct(Math.max(0, t.litDrop - report.attributed)) + "。"), 10);
        }
        ui.add(body, button("近 7 天与 30 天对比", 15, this::compare), 10);
        if (period != DAY && !report.days.isEmpty()) {
            ui.add(body, ui.text("每日明细", 18, ui.ink, true), 20);
            ui.add(body, ui.note("日期  /  解锁亮屏时间  /  累计掉电，点按查看当天。"), 6);
            LinearLayout box = ui.card(body, 12);
            ui.pad(box, 16, 4);
            for (LocalDate d = report.range.last; !d.isBefore(report.range.first); d = d.minusDays(1)) {
                LocalDate day = d;
                Totals totals = report.days.get(day);
                if (!d.equals(report.range.last)) ui.divider(box);
                LinearLayout row = ui.row();
                ui.pad(row, 0, 15);
                ui.weight(row, ui.text(SHORT.format(day), 14, ui.ink, true));
                ui.weight(row, ui.text(totals == null ? "无记录" : time(totals.unlocked), 13, ui.muted, false));
                row.addView(ui.text((totals == null || totals.covered == 0 ? "—" : pct(totals.drop)) + "  ›", 14, ui.green, true));
                ui.action(row, 0, 12, () -> openDay(day));
                ui.add(box, row, 0);
            }
        }
        ui.add(body, button("如何判断电池日记自身耗电？", 14, this::validation), 6);
    }
    private void showRanking(LinearLayout body, TextView title, UsageReport report) {
        ui.add(body, title, 18);
        LinearLayout section = ui.card(body, 10);
        ui.pad(section, 16, 6);
        ranking(section, title, report);
    }
    private void ranking(LinearLayout section, TextView title, UsageReport report) {
        section.removeAllViews();
        title.setText(order == Ranking.TIME || report.total.covered == 0 ? "前台应用时长"
                : order == Ranking.RATE ? "前台期间掉电速度" : "前台期间掉电排行");
        ui.add(section, ui.metricSelector(new String[]{"掉电量", "使用时长", "掉电速度"}, order.ordinal(), i -> {
            order = Ranking.values()[i];
            limit = 12;
            ranking(section, title, report);
        }), 0);
        ui.divider(section);
        String hint = order == Ranking.RATE ? "按未接电时的整机掉电计算，前台有效采样不足 "
                + Totals.MIN_LIT_MINUTES + " 分钟显示“—”。" : order == Ranking.TIME
                ? "前台时长包含接电使用和系统补录，这两部分不估算掉电。"
                : "按前台时长分摊整机掉电，包含屏幕和后台消耗，不代表应用独立耗电。";
        ui.add(section, ui.note(report.total.covered == 0 ? "只有系统补录时长，不估算掉电。" : hint), 8);
        LinearLayout box = ui.column();
        ui.add(section, box, 4);
        appendApps(box, report, report.ranked(order), 0);
    }
    // 排行已经按所选时段完整算好，翻页只追加新行，避免重新查询应用事件和重建旧图标。
    private void appendApps(LinearLayout box, UsageReport report, List<App> sorted, int start) {
        int end = Math.min(limit, sorted.size());
        for (int i = start; i < end; i++) {
            if (i > 0) ui.divider(box);
            appRow(box, sorted.get(i), report);
        }
        if (end < sorted.size()) ui.add(box, button("查看更多应用", 14, () -> {
            box.removeViewAt(box.getChildCount()-1);
            limit = end + 12;
            appendApps(box, report, sorted, end);
        }), 0);
    }
    private void compare() {
        LinearLayout box = ui.column();
        ui.pad(box, 20, 10);
        ScrollView scroll = new ScrollView(app);
        scroll.addView(box);
        ui.add(box, ui.note("正在汇总记录…"), 0);
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle("近期用电对比")
                .setView(scroll).setPositiveButton("关闭", null).show();
        Journal.get(app).compare(comparison -> {
            if (!dialog.isShowing() || app.isFinishing() || app.isDestroyed()) return;
            box.removeAllViews();
            if (comparison == null) {
                ui.add(box, ui.note("无法读取用电记录，请检查剩余存储空间。"), 0);
                return;
            }
            UsageReport week = comparison.week, month = comparison.month;
            ui.compareRow(box, "", "近 7 天", "近 30 天");
            ui.compareRow(box, "有记录天数", week.days.size()+" 天", month.days.size()+" 天");
            ui.compareRow(box, "开录覆盖率", recordingCoverage(week), recordingCoverage(month));
            ui.compareRow(box, "时段记录覆盖率", coverage(week), coverage(month));
            ui.compareRow(box, "亮屏掉电率", rate(week.total.litRate()), rate(month.total.litRate()));
            ui.compareRow(box, "息屏掉电率", rate(week.total.offRate()), rate(month.total.offRate()));
            ui.add(box, ui.note("两个时段都包含今天。掉电率按未接电时的总掉电与对应时长计算，亮屏只算已解锁时段。亮屏不足 "
                    + Totals.MIN_LIT_MINUTES + " 分钟、息屏不足 " + Totals.MIN_OFF_HOURS + " 小时显示“—”。记录较少时请谨慎比较。"), 12);
        });
    }
    private void appRow(LinearLayout box, App item, UsageReport report) {
        LinearLayout row = ui.row();
        ui.pad(row, 0, 14);
        TextView icon = ui.text(item.label.isEmpty() ? "?" : item.label.substring(0, item.label.offsetByCodePoints(0, 1)), 16, ui.green, true);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(ui.shape(ui.mint, 13));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        icons.bind(icon, item.pkg, ui.dp(38));
        row.addView(icon, ui.dp(38), ui.dp(38));
        LinearLayout copy = ui.column();
        ui.pad(copy, 10, 0);
        TextView name = ui.text(item.label, 15, ui.ink, true);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        ui.add(copy, name, 0);
        String segments = item.groups.size() + " 段";
        if (order != Ranking.TIME) segments = time(item.used) + "  ·  " + segments;
        ui.add(copy, ui.text(segments, 12, ui.muted, false), 4);
        ui.weight(row, copy);
        LinearLayout values = ui.column();
        values.setGravity(ui.compact ? Gravity.START : Gravity.END);
        boolean timeOnly = item.measuredDischarge() == 0;
        String estimate = item.recovered > 0 ? "系统补录" : "接电使用";
        if (!timeOnly) estimate = "约 " + pct(item.drop);
        if (item.recovered > 0 && item.recovered < item.used) {
            ui.add(copy, ui.text("含补录 " + time(item.recovered), 12, ui.green, false), 3);
        }
        String ratio = report.total.drop > 0 ? "占总掉电 " + pct(item.share(report.total.drop)) : "暂无掉电";
        String primary = order == Ranking.TIME ? time(item.used) : order == Ranking.RATE ? rate(item.dischargeRate()) : estimate;
        String secondary = order == Ranking.DROP ? (timeOnly ? "仅计时长" : ratio) : estimate;
        ui.add(values, ui.text(primary, 15, ui.green, true), 0);
        TextView share = ui.text(secondary, 12, ui.muted, false);
        share.setGravity(ui.compact ? Gravity.START : Gravity.END);
        ui.add(values, share, 4);
        if (ui.compact) ui.add(copy, values, 6); else row.addView(values);
        row.addView(ui.text("  ›", 18, ui.muted, false));
        ui.action(row, 0, 12, () -> detail(item, report));
        ui.add(box, row, 0);
    }
    private void detail(App item, UsageReport report) {
        ScrollView scroll = new ScrollView(app);
        LinearLayout box = ui.column();
        ui.pad(box, 22, 10);
        scroll.addView(box);
        ui.add(box, ui.note(item.pkg), 0);
        ui.pair(box, "前台使用", preciseTime(item.used));
        if (item.plugged > 0) ui.pair(box, "接电使用", time(item.plugged));
        if (item.recovered > 0) ui.pair(box, "系统补录（仅计时长）", preciseTime(item.recovered));
        if (item.measuredDischarge() > 0) {
            if (item.recovered + item.plugged > 0) ui.pair(box, "参与掉电估算", preciseTime(item.measuredDischarge()));
            ui.pair(box, "期间整机掉电", "约 " + pct(item.drop));
            ui.pair(box, "整机掉电速度", Double.isFinite(item.dischargeRate()) ? rate(item.dischargeRate())
                    : "不足 " + Totals.MIN_LIT_MINUTES + " 分钟");
            ui.pair(box, "占累计掉电", pct(item.share(report.total.drop)));
        }
        ui.add(box, ui.note("切出不超过 " + MERGE_MINUTES + " 分钟会合并展示，点按可展开。切出期间不计入本应用的时长和掉电。接电只计时长，短时掉电估算误差较大。"), 4);
        groupPage(box, item.groups, item.groups.size(), report.range);
        new AlertDialog.Builder(app).setTitle(item.label).setView(scroll).setPositiveButton("关闭", null).show();
    }
    private void groupPage(LinearLayout box, List<Group> groups, int end, Range range) {
        int start = Math.max(0, end - 20);
        for (int i = end - 1; i >= start; --i) {
            Group g = groups.get(i);
            if (i == groups.size()-1 || !range.day(g.start).equals(range.day(groups.get(i+1).start))) {
                ui.add(box, ui.text(SHORT.format(range.day(g.start)), 14, ui.green, true), 18);
            }
            ui.divider(box);
            LinearLayout header = ui.column();
            ui.pad(header, 0, 12);
            // 排行与明细都按合并后的时段展示，原始片段只在展开时出现。
            String expand = g.parts.size() == 1 ? "" : "  ﹀";
            ui.add(header, ui.text(interval(g, false) + expand, 15, ui.ink, true), 0);
            ui.add(header, ui.note(summary(g)), 4);
            ui.add(box, header, 0);
            if (g.parts.size() > 1) {
                LinearLayout details = ui.column();
                details.setBackground(ui.shape(ui.mint, 12));
                ui.pad(details, 10, 10);
                details.setVisibility(View.GONE);
                ui.add(box, details, 0);
                ui.action(header, 0, 12, () -> {
                    if (details.getChildCount() == 0) for (Part p : g.parts) {
                        ui.add(details, ui.text(interval(p, true) + "  ·  " + summary(p), 13, ui.ink, false), 5);
                    }
                    details.setVisibility(details.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                });
            }
        }
        if (start > 0) {
            TextView more = button("查看更早时段", 14, () -> {
                box.removeViewAt(box.getChildCount()-1);
                groupPage(box, groups, start, range);
            });
            ui.add(box, more, 6);
        }
    }
    private String interval(Part p, boolean precise) {
        String format = precise || p.start % Analysis.MINUTE >= 1000 || p.end % Analysis.MINUTE >= 1000
                || p.end - p.start < Analysis.MINUTE ? "HH:mm:ss" : "HH:mm";
        return date(p.start, format) + " – " + date(p.end, format);
    }
    private String preciseTime(long ms) {
        long seconds = ms / 1000 % 60;
        if (ms < Analysis.MINUTE || seconds == 0) return time(ms);
        return time(ms).replace("分钟", "分") + " " + seconds + " 秒";
    }
    private String summary(Part p) {
        if (p.recovered > 0) return preciseTime(p.used) + "  ·  系统补录，仅计时长";
        String loss = p.used == p.plugged ? "接电使用" : "掉电约 " + pct(p.drop);
        if (p.plugged > 0 && p.plugged < p.used) loss += "  ·  接电 " + time(p.plugged);
        return preciseTime(p.used) + "  ·  " + loss;
    }
    void permission() {
        new AlertDialog.Builder(app).setTitle("应用使用情况访问权限")
                .setMessage("授权后，连续记录期间会从系统读取前台应用切换、亮屏和锁屏事件，采样中断时尝试补录应用时长。包名和时段仅保存在本机约 30 天。不会读取消息、屏幕内容或网络流量。\n\n在系统设置中选择“"
                        + app.getString(R.string.app_name) + "”即可授权或撤销。撤销不会清除已有日记。")
                .setNegativeButton("取消", null).setPositiveButton("去设置", (d, i) -> {
                    try { app.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
                    catch (ActivityNotFoundException | SecurityException e) { unavailable(); }
                }).show();
    }
    void validation() {
        new AlertDialog.Builder(app).setTitle("验证电池日记自身耗电")
                .setMessage("在系统电池用量中查看“" + app.getString(R.string.app_name) + "”的后台耗电。应用排行显示的是前台期间整机掉电，不能代替这个数值。\n\n选两晚相同的 8 小时，保持起始电量、网络和后台应用接近，不充电。第一晚停录，第二晚开启记录。分别记下睡前和起床时的系统电量，再比较两晚掉电。检查开录当晚服务是否仍在运行，重复几组再判断。")
                .setNegativeButton("关闭", null).setPositiveButton("系统电池用量", (d, i) -> {
                    try { app.startActivity(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY)); }
                    catch (ActivityNotFoundException | SecurityException e) {
                        try { app.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + app.getPackageName()))); }
                        catch (ActivityNotFoundException | SecurityException unsupported) { unavailable(); }
                    }
                }).show();
    }
    private void unavailable() { Toast.makeText(app, "请在系统设置中手动查找该选项", Toast.LENGTH_LONG).show(); }
}
