package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.LocalDate;
import java.util.function.Consumer;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static com.bjut.batterydiary.Ui.*;
import static com.bjut.batterydiary.UsageReport.*;

/** 分析页的掉电线索、周报和夜间对照。只展示数据库线程已经算好的结果。 */
final class ReportCards {
    private final Ui ui;
    ReportCards(Ui ui) { this.ui = ui; }

    void weekly(LinearLayout body, WeeklyReport report, Consumer<LocalDate> openDay) {
        UsageReport week = report.current, before = report.previous;
        LinearLayout box = ui.card(body, 12);
        LinearLayout title = ui.row();
        ui.weight(title, ui.text("每周用电报告", 17, ui.ink, true));
        title.addView(ui.note("每日掉电（%）"));
        ui.add(box, title, 0);
        dayBars(box, week, openDay);
        ui.add(box, ui.note("点星期看当天，横线表示无有效采样。"), 4);
        boolean priorData = report.previousDays > 0;
        ui.compareRow(box, "时段汇总", "所选周", "上周同期");
        ui.compareRow(box, "采样天数", report.sampledDays + " 天", priorData ? report.previousDays + " 天" : "—");
        ui.compareRow(box, "时段覆盖率", coverage(week, WeeklyReport.MIN_COVERAGE),
                priorData ? coverage(before, WeeklyReport.MIN_COVERAGE) : "—");
        ui.compareRow(box, "亮屏掉电率", rate(week.total.litRate()), priorData ? rate(before.total.litRate()) : "—");
        ui.compareRow(box, "息屏掉电率", rate(week.total.offRate()), priorData ? rate(before.total.offRate()) : "—");
        if (before == null) {
            ui.add(box, ui.note("上周同期超出近 30 天范围，不作对比。"), 10);
            return;
        }
        boolean partial = week.range.to < week.range.midnight(week.range.last.plusDays(1));
        String end = partial ? date(before.range.to, "M/d HH:mm") : date(before.range.to - 1, "M/d");
        LinearLayout comparison = ui.row();
        comparison.setMinimumHeight(ui.dp(44));
        ui.weight(comparison, ui.note("上周：" + date(before.range.from, "M/d") + " – " + end));
        comparison.addView(ui.text("对比依据  ›", 14, ui.green, true));
        ui.action(comparison, 0, 10, () -> weeklyDetails(report));
        ui.add(box, comparison, 0);
        if (report.sampledDays == 0 || !priorData) {
            ui.add(box, ui.note((priorData ? "所选周" : "上周同期") + "没有有效采样，暂不比较。"), 0);
        } else if (!Double.isFinite(report.lit.change()) && !Double.isFinite(report.off.change())) {
            ui.add(box, ui.note("两周覆盖率都须达到 " + WeeklyReport.MIN_COVERAGE + "%，且按星期配对后至少有 "
                    + WeeklyReport.MIN_DAYS + " 对达标日，才比较变化。"), 0);
        } else {
            ui.add(box, ui.text("按星期配对，只比较达标日的未接电时段：", 14, ui.ink, true), 0);
            weeklyChange(box, "亮屏", report.lit.change());
            weeklyChange(box, "息屏", report.off.change());
        }
    }

    private void weeklyDetails(WeeklyReport report) {
        String message = "表格汇总两个时段的全部有效记录。所选周还没结束时，上周也只算到相同星期、相同时间。掉电率只计算未接电时段。"
                + "\n\n趋势按星期配对。例如，本周二和上周二都满足时长要求，才一起计入。每周覆盖率须达到 "
                + WeeklyReport.MIN_COVERAGE + "%，每项至少要有 " + WeeklyReport.MIN_DAYS + " 对达标日。"
                + "\n\n解锁亮屏：每天至少 " + Totals.MIN_LIT_MINUTES + " 分钟"
                + pairedNote(report.lit)
                + "\n\n息屏：每天至少 " + Totals.MIN_OFF_HOURS + " 小时"
                + pairedNote(report.off)
                + "\n\n分别用配对日的累计掉电除以对应时长，再比较两周速率。判断使用未取整的数值。系统补录不参与计算。";
        new AlertDialog.Builder(ui.context).setTitle("每周对比依据").setMessage(message)
                .setPositiveButton("关闭", null).show();
    }

    private String pairedNote(WeeklyReport.PairedRates rates) {
        return "\n达标 " + rates.days + " 对" + (Double.isFinite(rates.change())
                ? "\n所选周 " + rate(rates.current) + "  ·  上周 " + rate(rates.previous) : "，暂不比较。");
    }

    private void weeklyChange(LinearLayout box, String state, double change) {
        if (!Double.isFinite(change)) return;
        String trend = Math.abs(change) < .1 ? "掉电率与上周接近。"
                : "每小时比上周" + (change > 0 ? "多" : "少") + "掉 " + decimal(Math.abs(change), 1, " 个百分点。");
        ui.add(box, ui.text(state + trend, 14, ui.green, true), 5);
    }

    private void dayBars(LinearLayout box, UsageReport week, Consumer<LocalDate> openDay) {
        LinearLayout bars = ui.compact ? ui.column() : ui.row();
        LocalDate monday = week.range.first.minusDays(week.range.first.getDayOfWeek().getValue()-1);
        double max = 1;
        for (Totals t : week.days.values()) max = Math.max(max, t.drop);
        for (int i = 0; i < 7; i++) {
            LocalDate day = monday.plusDays(i);
            Totals t = week.days.get(day);
            boolean selectable = !day.isBefore(week.range.first) && !day.isAfter(week.range.last);
            boolean measured = t != null && t.covered > 0;
            String label = "周" + "一二三四五六日".charAt(i);
            if (ui.compact) {
                // 窄屏七等分后不足以容纳百分数和触控区域，改成可点的日期行。
                if (selectable) {
                    LinearLayout line = ui.row();
                    line.setMinimumHeight(ui.dp(48));
                    ui.weight(line, ui.text(label + "  " + day.getMonthValue() + "/" + day.getDayOfMonth(), 14, ui.ink, true));
                    line.addView(ui.text((measured ? pct(t.drop) : "—") + "  ›", 14, ui.green, true));
                    ui.action(line, 0, 8, () -> openDay.accept(day));
                    ui.add(bars, line, 0);
                }
                continue;
            }
            LinearLayout column = ui.column();
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView value = ui.number(12, measured ? ui.ink : ui.muted);
            value.setGravity(Gravity.CENTER);
            value.setText(measured ? percentagePoints(t.drop) : selectable ? "—" : "");
            column.addView(value, MATCH_PARENT, ui.dp(22));
            // 7 个等宽触控区。未到日期和缺测日不画柱子；真实零掉电仍显示 0.0。
            int height = measured && t.drop > 0 ? Math.max(ui.dp(2), (int)Math.round(ui.dp(54) * t.drop / max)) : 0;
            View bar = new View(ui.context);
            bar.setBackground(ui.shape(ui.green, 4));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ui.dp(16), height);
            params.topMargin = ui.dp(58) - height;
            column.addView(bar, params);
            TextView name = ui.text(label, 12, selectable ? ui.green : ui.muted, selectable);
            name.setGravity(Gravity.CENTER);
            ui.add(column, name, 6);
            if (selectable) {
                column.setContentDescription(label + "，" + (measured ? "掉电 " + pct(t.drop) : "无有效采样") + "，查看当天");
                ui.action(column, 0, 8, () -> openDay.accept(day));
            }
            ui.weight(bars, column);
        }
        ui.add(box, bars, 12);
    }

    void peaks(LinearLayout body, DailyReport daily) {
        LinearLayout box = ui.card(body, 12);
        LinearLayout title = ui.row();
        ui.weight(title, ui.text("掉电较快的时段", 17, ui.ink, true));
        title.addView(ui.text("查看线索  ›", 14, ui.green, true));
        ui.add(box, title, 0);
        for (DrainPeak peak : daily.peaks) {
            LinearLayout row = ui.row();
            ui.weight(row, ui.text(peakTitle(peak), 14, ui.ink, false));
            row.addView(ui.text(peak.start.level + "% → " + peak.end.level + "%", 15, ui.heat, true));
            ui.add(box, row, 12);
        }
        ui.action(box, ui.surface, 22, () -> peakDetails(daily));
    }

    private String peakTitle(DrainPeak peak) {
        return date(peak.start.time, "HH:mm") + " – " + date(peak.end.time, "HH:mm") + (peak.lit() ? "  ·  亮屏" : "  ·  息屏");
    }

    private void peakDetails(DailyReport daily) {
        ScrollView scroll = new ScrollView(ui.context);
        LinearLayout box = ui.column();
        ui.pad(box, 22, 8);
        scroll.addView(box);
        ui.add(box, ui.note("以下是整机掉电。前台应用和温度仅供核对，不能据此确定耗电原因。"), 0);
        for (DrainPeak p : daily.peaks) {
            ui.add(box, ui.text(peakTitle(p), 16, ui.ink, true), 14);
            ui.add(box, ui.text(interval(p.end.time - p.start.time) + "内下降 " + p.drop() + " 个百分点，"
                    + rate(p.rate), 14, ui.heat, true), 6);
            String prior = Double.isFinite(p.baseline) ? "前 7 天同状态 " + rate(p.baseline) : "同状态历史不足";
            ui.add(box, ui.note(prior + "，提示门槛 " + rate(p.threshold)), 4);
            if (p.start.temperature != Sample.NA && p.end.temperature != Sample.NA) {
                ui.add(box, ui.note("电池温度  " + decimal(p.start.celsius(), 1, "°C") + " → "
                        + decimal(p.end.celsius(), 1, "°C")), 4);
            }
            if (p.foreground != null) ui.add(box, ui.note("已识别的前台应用中，“" + p.foreground.label
                    + "”使用最久，共 " + time(p.foregroundTime) + "。"), 4);
            else if (p.lit()) ui.add(box, ui.note("这段时间未识别到前台应用。"), 4);
            else ui.add(box, ui.note("可核对当时的信号、热点和系统后台耗电排行。"), 4);
            ui.divider(box, 12);
        }
        ui.add(box, ui.note("连续放电至少下降两次。解锁亮屏 ≥ " + DrainPeak.LIT_MINUTES
                + " 分钟且 ≥ " + DrainPeak.LIT_RATE + "%/h，息屏 ≥ " + DrainPeak.OFF_MINUTES + " 分钟且 ≥ "
                + DrainPeak.OFF_RATE + "%/h。历史充足时还需达到前 7 天同状态的 " + DrainPeak.MULTIPLIER
                + " 倍。重叠时只取最快一段，最多列 " + DrainPeak.LIMIT + " 段。"), 12);
        new AlertDialog.Builder(ui.context).setTitle("掉电线索").setView(scroll).setPositiveButton("关闭", null).show();
    }

    void standby(LinearLayout body, StandbyReport report, Runnable editNight) {
        UsageReport night = report.nights[0];
        if (!report.hasHistory()) return;
        LinearLayout box = ui.card(body, 12);
        LinearLayout title = ui.row();
        ui.weight(title, ui.text("夜间待机", 17, ui.ink, true));
        title.addView(ui.text("近 " + report.nights.length + " 晚明细  ›", 14, ui.green, true));
        ui.add(box, title, 0);
        ui.action(box, ui.surface, 22, () -> nightHistory(report, editNight));
        if (report.status == StandbyReport.Status.NOT_STARTED) {
            ui.add(box, ui.note("今天的待机时段 " + night.range.schedule.label() + " 尚未开始。"), 8);
            return;
        }
        if (report.status == StandbyReport.Status.NO_DATA) {
            ui.add(box, ui.note("当晚暂无记录，可查看之前的夜间待机明细。"), 8);
            return;
        }
        ui.add(box, ui.note(date(night.range.from, "M/d HH:mm") + " – " + date(night.range.to, "M/d HH:mm")
                + "  ·  覆盖 " + coverage(night, StandbyReport.MIN_COVERAGE)), 8);
        LinearLayout metrics = ui.row();
        ui.metric(metrics, "未接电息屏").setText(time(night.total.offBattery));
        ui.metric(metrics, "期间掉电").setText(night.total.offBattery > 0 ? pct(night.total.offDrop) : "—");
        ui.metric(metrics, "待机掉电率").setText(rate(night.total.offRate()));
        ui.add(box, metrics, 10);
        boolean high = report.status == StandbyReport.Status.ELEVATED;
        ui.add(box, ui.text(standbyNote(report), 14, high ? ui.danger : ui.ink, high), 12);
        if (high) ui.add(box, ui.note("可对照当晚的信号、热点和系统后台耗电排行。仅凭整机掉电无法确定原因。"), 6);
    }

    private String standbyNote(StandbyReport report) {
        switch (report.status) {
            case ONGOING: return "夜间时段尚未结束，" + report.nights[0].range.schedule.end + " 后再比较。";
            case LOW_COVERAGE: return "时段覆盖不足 " + StandbyReport.MIN_COVERAGE + "%，不判断是否偏高。";
            case SHORT: return "未接电息屏不足 " + StandbyReport.MIN_HOURS + " 小时，不判断是否偏高。";
            case LEARNING: return "前 " + StandbyReport.HISTORY + " 晚有 " + report.validNights + " 晚达标，至少需要 "
                    + StandbyReport.MIN_NIGHTS + " 晚才能比较。";
            default: return (report.status == StandbyReport.Status.ELEVATED ? "待机掉电偏高。" : "待机掉电未明显升高。")
                    + "\n前 " + StandbyReport.HISTORY + " 晚中 " + report.validNights + " 晚达标，中位数 " + rate(report.baseline) + "。";
        }
    }

    private void nightHistory(StandbyReport report, Runnable editNight) {
        ScrollView scroll = new ScrollView(ui.context);
        LinearLayout box = ui.column();
        ui.pad(box, 22, 8);
        scroll.addView(box);
        ui.add(box, ui.note("按结束日期列出" + report.nights[0].range.schedule.description()
                + " 的记录。只计算未接电息屏时段。"), 0);
        for (int i = 0; i < report.nights.length; i++) {
            UsageReport night = report.nights[i];
            String state;
            if (i == 0 && report.status == StandbyReport.Status.NOT_STARTED) state = "未开始";
            else if (i == 0 && report.status == StandbyReport.Status.ONGOING) state = "进行中";
            else if (night.recordingTime() == 0) state = "无记录";
            else if (night.coverage() < StandbyReport.MIN_COVERAGE) state = "覆盖不足";
            else if (!StandbyReport.eligible(night)) state = "待机过短";
            else state = i == 0 ? "所选夜晚" : "纳入对照";
            LinearLayout row = ui.row();
            ui.weight(row, ui.text(date(night.range.to, "M/d") + "  ·  " + state, 14, ui.ink, true));
            row.addView(ui.text(rate(night.total.offRate()), 14, ui.green, true));
            ui.add(box, row, 12);
            if (night.recordingTime() > 0) ui.add(box, ui.note("覆盖 " + coverage(night, StandbyReport.MIN_COVERAGE)
                    + "  ·  待机 " + time(night.total.offBattery)
                    + (night.total.offBattery > 0 ? "  ·  掉电 " + pct(night.total.offDrop) : "")), 4);
            ui.divider(box, 10);
        }
        ui.add(box, ui.note("时段覆盖至少 " + StandbyReport.MIN_COVERAGE + "%、待机至少 " + StandbyReport.MIN_HOURS
                + " 小时才达标。前 " + StandbyReport.HISTORY + " 晚中至少要有 " + StandbyReport.MIN_NIGHTS
                + " 晚达标。与达标夜晚的掉电率中位数相比，每小时多掉至少 " + StandbyReport.MIN_INCREASE
                + " 个百分点且达到中位数的 " + StandbyReport.MIN_RATIO + " 倍，才提示偏高。"), 12);
        new AlertDialog.Builder(ui.context).setTitle("夜间待机明细").setView(scroll)
                .setNeutralButton("调整时段", (d, i) -> editNight.run()).setPositiveButton("关闭", null).show();
    }
}
