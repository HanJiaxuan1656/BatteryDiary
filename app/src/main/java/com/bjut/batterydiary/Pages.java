package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;
import java.util.function.Consumer;

import static android.view.ViewGroup.LayoutParams.*;
import static com.bjut.batterydiary.Analysis.*;
import static com.bjut.batterydiary.TrendChart.Metric;
import static com.bjut.batterydiary.Ui.*;

/** A snapshot of the current page. Live values refresh separately from historical data. */
final class Pages {
    private final MainActivity app;
    private final Ui ui;
    private final LinearLayout body;
    private final List<Sample> rows;
    private final long now = System.currentTimeMillis();
    private final boolean running = RecorderService.running();
    Consumer<Battery> live;

    Pages(MainActivity app, Ui ui, LinearLayout body, List<Sample> rows) {
        this.app = app; this.ui = ui; this.body = body; this.rows = rows;
    }
    private void heading(LinearLayout box, String title) {
        ui.add(box, ui.text(title, 17, ui.ink, true), 0);
    }
    private void empty(LinearLayout box, String title, String hint) {
        LinearLayout message = ui.column();
        message.setGravity(Gravity.CENTER);
        ui.pad(message, 4, 15);
        ImageView icon = ui.icon(R.drawable.ic_chart, ui.green, 10);
        icon.setBackground(ui.shape(ui.mint, 21));
        message.addView(icon, ui.dp(42), ui.dp(42));
        TextView t = ui.text(title, 15, ui.ink, true);
        t.setGravity(Gravity.CENTER);
        ui.add(message, t, 10);
        TextView desc = ui.note(hint);
        desc.setGravity(Gravity.CENTER);
        ui.add(message, desc, 5);
        ui.add(box, message, 0);
    }
    private void chart(LinearLayout box, View plot, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(height));
        p.topMargin = ui.dp(10);
        box.addView(plot, p);
    }

    void overview(UsageReport today, UsageReport night, Runnable openToday) {
        LinearLayout hero = ui.card(body, 0);
        hero.setBackground(ui.shape(PINE, 26));
        ui.pad(hero, 20, 20);
        LinearLayout first = ui.row();
        LinearLayout lead = ui.column();
        TextView status = ui.text("", 14, LIME, true);
        ui.add(lead, status, 0);
        TextView level = ui.number(60, WHITE);
        level.setLetterSpacing(-.045f);
        lead.addView(level, MATCH_PARENT, ui.dp(80));
        TextView estimate = ui.text("", 13, 0xffd0e6dd, false);
        ui.add(lead, estimate, 2);
        ui.weight(first, lead);
        ChargeDial dial = new ChargeDial(app);
        int dialSize = Math.min(ui.dp(134), Math.round(app.getResources().getDisplayMetrics().widthPixels * .33f));
        first.addView(dial, dialSize, dialSize);
        ui.add(hero, first, 0);
        LinearLayout metrics = ui.row();
        LinearLayout stats = ui.card(body, 12);
        ui.pad(stats, 6, 14);
        ui.add(stats, metrics, 0);
        TextView temp = ui.metric(metrics, "电池温度");
        TextView volts = ui.metric(metrics, "电压");
        TextView watts = ui.metric(metrics, "净功率");
        app.controls(body, 12);
        if (today.total.hasData() || today.interruptedTime > 0 || night.total.offBattery > 0 || night.interruptedTime > 0) {
            dailySummary(today, night, openToday);
        }
        LinearLayout history = ui.card(body, 12);
        LinearLayout label = ui.row();
        ui.weight(label, ui.text("近 6 小时", 17, ui.ink, true));
        label.addView(ui.text("查看趋势  ›", 14, ui.green, true));
        ui.add(history, label, 0);
        ui.action(history, ui.surface, 22, () -> { app.metric = 0; app.window = 0; app.navigate(1); });
        if (rows.size() < 2) {
            empty(history, rows.isEmpty() ? "还没有电量曲线" : "已记录第一个采样点",
                    running ? "再记录一会儿，就能看到电量变化。" : "开启连续记录，从现在开始积累数据。");
        } else {
            chart(history, new TrendChart(app, rows, Metric.LEVEL, now-6*HOUR, now, false), 142);
        }
        LinearLayout extra = ui.card(body, 12);
        heading(extra, "实时读数");
        TextView current = ui.pair(extra, "电流（系统原值）", "");
        ui.divider(extra);
        TextView charge = ui.pair(extra, "剩余电荷", "");
        ui.divider(extra);
        TextView source = ui.pair(extra, "电源类型", "");
        ui.add(extra, ui.note("净功率由电池电压与电流估算，不代表充电器输出功率。"), 6);
        List<Session> historyRows = sessions(rows, running, now);
        Session latest = historyRows.isEmpty() ? null : historyRows.get(0);
        live = battery -> {
            if (battery == null) {
                status.setText("暂时无法读取电池"); level.setText("—"); dial.setLevel(-1);
                estimate.setText("请稍后再试");
                for (TextView t : new TextView[]{temp,volts,watts,current,charge,source}) t.setText("—");
                return;
            }
            Sample s = battery.value;
            status.setText(battery.state());
            level.setText(app.getString(R.string.level_percent, s.level));
            dial.setLevel(s.level);
            long left = remainingTime(latest, s);
            if (s.plugged()) estimate.setText(battery.chargingHint(app, latest));
            else if (left >= 0) estimate.setText(app.getString(R.string.remaining_time, duration(left)));
            else estimate.setText(running ? "正在收集续航数据" : "尚未开启连续记录");
            temp.setText(decimal(s.celsius(), 1, "°C"));
            volts.setText(s.millivolts == Sample.NA ? "—" : decimal(s.millivolts/1000d, 2, " V"));
            watts.setText(decimal(s.watts(), 2, " W"));
            current.setText(s.microamps == Sample.NA ? "—" : decimal(s.microamps/1000d, 0, " mA"));
            charge.setText(s.microampHours == Sample.NA ? "—" : decimal(s.microampHours/1000d, 0, " mAh"));
            source.setText(Battery.sourceName(s.source));
        };
    }

    private void dailySummary(UsageReport today, UsageReport night, Runnable openToday) {
        LinearLayout card = ui.card(body, 12);
        LinearLayout label = ui.row();
        ui.weight(label, ui.text("今日用电", 17, ui.ink, true));
        label.addView(ui.text("查看分析  ›", 14, ui.green, true));
        ui.add(card, label, 0);
        ui.action(card, ui.surface, 22, openToday);
        UsageReport.Totals t = today.total;
        if (t.hasData()) {
            LinearLayout stats = ui.row();
            ui.metric(stats, "解锁亮屏").setText(time(t.unlocked));
            ui.metric(stats, "累计掉电").setText(t.covered == 0 ? "—" : pct(t.drop));
            ui.metric(stats, "亮屏掉电率").setText(rate(t.litRate()));
            ui.add(card, stats, 12);
            if (t.recovered > 0) ui.add(card, ui.note(recoveryNote(t)), 4);
        } else if (today.recordingTime() == 0) ui.add(card, ui.note("今天还没有连续采样。"), 8);
        if (today.recordingTime() > 0) {
            ui.add(card, ui.note("有效记录 " + time(t.covered) + "  ·  开录覆盖率 " + recordingCoverage(today)), 10);
            if (today.interruptedTime > 0) ui.add(card, ui.note("今日采样中断 " + time(today.interruptedTime)
                    + "，点此查看详情。"), 6);
        }
        if (night.total.offBattery == 0 && night.interruptedTime == 0) return;
        ui.divider(card, 10);
        String period = date(night.range.from, "HH:mm") + " – " + date(night.range.to, "HH:mm");
        LinearLayout nightTitle = ui.row();
        ui.weight(nightTitle, ui.text("昨夜待机  ·  " + period, 14, ui.ink, true));
        nightTitle.addView(ui.text("时段覆盖 " + coverage(night, StandbyReport.MIN_COVERAGE), 12, ui.muted, false));
        ui.add(card, nightTitle, 10);
        if (night.total.offBattery > 0) {
            ui.add(card, ui.note("未接电息屏 " + time(night.total.offBattery)
                    + "，期间掉电 " + pct(night.total.offDrop)), 4);
        }
        if (night.longGaps > 0) ui.add(card, ui.note(gapNote(night)), 4);
        if (night.interruptedTime > night.gapDuration) ui.add(card, ui.note("含跨时段缺口，昨夜共中断 "
                + time(night.interruptedTime) + "。"), 4);
    }

    void trends() {
        ui.add(body, ui.segment(new String[]{"6 小时", "24 小时", "7 天"}, app.window,
                i -> { app.window = i; app.reload(true); }), 0);
        LinearLayout box = ui.card(body, 14);
        ui.add(box, ui.segment(new String[]{"电量", "温度", "净功率"}, app.metric,
                i -> { app.metric = i; app.reload(true); }), 0);
        Metric metric = Metric.values()[app.metric];
        if (rows.isEmpty()) {
            empty(box, "这个时段没有记录", running ? "可切换时间范围查看其他记录。" : "到概览开启连续记录，或选择其他时段。");
            return;
        }
        TrendChart plot = new TrendChart(app, rows, metric, now-MainActivity.WINDOWS[app.window], now, true);
        chart(box, plot, 236);
        if (plot.count == 0) return;
        ui.add(box, ui.note("横轴按记录时间缩放。点按或拖动查看读数，断线处缺少连续采样。"), 14);
        LinearLayout stats = ui.card(body, 14);
        LinearLayout metrics = ui.row();
        ui.metric(metrics, "最低" + metric.name).setText(metric.format(plot.min));
        ui.metric(metrics, "最高" + metric.name).setText(metric.format(plot.max));
        ui.metric(metrics, "有效采样").setText(String.valueOf(plot.count));
        ui.add(stats, metrics, 0);
        if (metric == Metric.POWER) ui.add(body, ui.note("功率取电池端净功率的绝对值，充电和放电均显示为正数。"), 12);
    }

    private void cycleSummary() {
        ChargeAnalysis.Cycle cycle = ChargeAnalysis.latestCycle(rows);
        if (cycle == null) {
            if (!rows.isEmpty()) ui.add(body, ui.note("记录到充电和拔线后，这里会显示本轮用电。"), 12);
            return;
        }
        LinearLayout card = ui.card(body, 12);
        heading(card, cycle.fromFull ? "上次充满后" : "最近一次充电后");
        ui.add(card, ui.note(date(cycle.start.time, "M/d HH:mm") + " 拔线 " + cycle.start.level + "%  ·  截至 "
                + date(cycle.end.time, "M/d HH:mm")), 5);
        LinearLayout metrics = ui.row();
        ui.metric(metrics, "放电时长").setText(time(cycle.onBattery));
        ui.metric(metrics, "解锁亮屏").setText(cycle.unknownScreen > 0 ? "—" : time(cycle.unlocked));
        ui.metric(metrics, "累计掉电").setText(cycle.onBattery > 0 ? pct(cycle.drop) : "—");
        ui.add(card, metrics, 10);
        if (cycle.plugged > 0) {
            ui.add(card, ui.note("仅统计放电时段。期间充电 " + time(cycle.plugged) + "，补电不抵扣掉电。"), 8);
        }
        if (cycle.missing > 0) ui.add(card, ui.note("停录或采样中断 " + time(cycle.missing) + "，仅统计有记录的时段。"), 6);
        if (cycle.unknownScreen > 0) ui.add(card, ui.note("部分记录缺少屏幕状态，无法统计亮屏时长。"), 6);
    }

    void diary() {
        ui.add(body, ui.segment(new String[]{"全部", "充电", "放电"}, app.filter,
                i -> { app.filter = i; app.limit = 30; app.reload(true); }), 0);
        if (app.filter != 1) cycleSummary();
        List<Session> history = sessions(rows, running, now);
        int count = 0;
        String previous = "";
        Sample newer = null;
        for (Session s : history) {
            boolean plugged = s.first.plugged();
            if (app.filter == 1 && !plugged || app.filter == 2 && plugged) {
                newer = null; // Never report a gap across a hidden session.
                continue;
            }
            if (++count > app.limit) {
                TextView more = ui.text("显示更多记录", 14, ui.green, true);
                more.setGravity(Gravity.CENTER); ui.pad(more, 0, 15);
                ui.action(more, ui.mint, 14, () -> { app.limit += 30; app.reload(false); });
                ui.add(body, more, 12);
                break;
            }
            if (newer != null && gap(s.last, newer)) {
                ui.add(body, ui.note("采样中断 " + time(newer.time - s.last.time) + "  ·  "
                        + s.last.level + "% → " + newer.level + "%，" + netChange(s.last.level - newer.level)), 10);
            }
            newer = s.first;
            String day = date(s.first.time, "M 月 d 日   E");
            if (!day.equals(previous)) ui.add(body, ui.text(day, 14, ui.muted, true), 20);
            previous = day;
            LinearLayout tile = ui.row();
            ui.pad(tile, 16, 17);
            ImageView icon = ui.icon(plugged ? R.drawable.ic_charge : R.drawable.ic_discharge,
                    plugged ? ui.green : app.getColor(R.color.blue), 10);
            icon.setBackground(ui.shape(plugged ? ui.mint : app.getColor(R.color.blue_tint), 15));
            tile.addView(icon, ui.dp(42), ui.dp(42));
            LinearLayout label = ui.column();
            ui.pad(label, 12, 0);
            String mode = plugged ? "充电" : "放电";
            ui.add(label, ui.text(mode + "  " + s.first.level + "% → " + s.last.level + "%", 16, ui.ink, true), 0);
            String end = s.running ? "现在" : date(s.last.time, day.equals(date(s.last.time, "M 月 d 日   E")) ? "HH:mm" : "M/d HH:mm");
            ui.add(label, ui.note(date(s.first.time,"HH:mm") + " – " + end + "   ·   " + duration(s.duration())), 5);
            ui.weight(tile, label);
            tile.addView(ui.text("›", 22, ui.muted, false));
            ui.action(tile, ui.surface, 19, () -> details(s));
            ui.add(body, tile, 10);
        }
        if (count == 0) empty(ui.card(body, 14), "暂无符合条件的日记",
                running ? "充电和放电会分别记录。" : "开启连续记录后，电源状态变化会自动分段。");
        ui.add(body, ui.note("近 30 天的记录按插拔电源分段。充电时长包含暂停和充满后未拔线的时间。采样中断时另起一段。"), 16);
    }

    private void details(Session s) {
        LinearLayout box = ui.column();
        ui.pad(box, 22, 8);
        ScrollView scroll = new ScrollView(app);
        scroll.addView(box);
        ui.add(box, ui.note(date(s.first.time, "M/d HH:mm") + " – " + date(s.last.time, "M/d HH:mm")
                + (s.running ? "   ·   记录中" : "")), 4);
        ui.pair(box, "记录时长", duration(s.duration()));
        ui.pair(box, "电量变化", s.first.level + "% → " + s.last.level + "%");
        if (s.first.plugged()) {
            ui.pair(box, "起始电源", Battery.sourceName(s.first.source));
            double average = ChargeAnalysis.average(s);
            if (Double.isFinite(average)) ui.pair(box, "平均净增速", Metric.SPEED.format(average));
            ChargeRecord charge = new ChargeRecord(s, app.design());
            if (Double.isFinite(charge.mah)) ui.pair(box, "本段估算满充容量", decimal(charge.mah, 0, " mAh"));
            if (charge.status == ChargeRecord.Status.INFERRED_MAH) {
                ui.add(box, ui.note("系统电荷读数疑似以 mAh 返回。本段按 mAh 估算，原始读数未修改。"), 4);
            } else if (!Double.isFinite(charge.mah)) {
                ui.add(box, ui.note(chargeNote(charge)), 4);
            }
        } else {
            ui.pair(box, "每小时平均耗电", decimal(s.dischargeRate(), 1, "%"));
        }
        if (s.samples.size() >= 2) {
            chart(box, new TrendChart(app, s.samples, Metric.LEVEL, s.first.time, s.last.time, true), 174);
            if (s.first.plugged()) {
                TrendChart speed = new TrendChart(app, s.samples, Metric.SPEED, s.first.time, s.last.time, true);
                if (speed.count > 0) {
                    ui.add(box, ui.text("充电速度", 16, ui.ink, true), 14);
                    chart(box, speed, 164);
                    ui.add(box, ui.note("按同一电源近 3–5 分钟的电量变化计算。负值表示连着电源仍在掉电。拖动曲线查看各时刻的净增速。"), 6);
                } else ui.add(box, ui.note("同一电源下需有相隔 3–5 分钟的采样，才能显示充电速度。"), 10);
            }
        } else ui.add(box, ui.note("本段只有一次采样，暂时无法绘制曲线。"), 8);
        double peakTemp = Double.NEGATIVE_INFINITY, peakPower = Double.NEGATIVE_INFINITY;
        for (Sample p : s.samples) {
            if (Double.isFinite(p.celsius())) peakTemp = Math.max(peakTemp, p.celsius());
            if (Double.isFinite(p.watts())) peakPower = Math.max(peakPower, p.watts());
        }
        ui.pair(box, "最高温度", decimal(peakTemp, 1, "°C"));
        ui.pair(box, "峰值净功率", decimal(peakPower, 2, " W"));
        new AlertDialog.Builder(app).setTitle(s.first.plugged() ? "充电详情" : "放电详情")
                .setView(scroll).setPositiveButton("关闭", null).show();
    }

    private String chargeNote(ChargeRecord charge) {
        switch (charge.status) {
            case ACTIVE: return "记录中，结束后再评估容量";
            case TOO_SHORT: return "未计入容量估算：不足 " + CHARGE_MINUTES + " 分钟";
            case LOW_GAIN: return "未计入容量估算：电量增加不足 " + CHARGE_GAIN + " 个百分点";
            case NO_COUNTER: return "未计入容量估算：缺少首尾电荷读数";
            case FLAT_COUNTER: return "未计入容量估算：电荷读数未上升";
            case OUTLIER: return "未计入容量估算：电荷读数异常";
            case NEED_DESIGN: return "待核对：请在健康页填写设计容量";
            case DESIGN_MISMATCH: return "未计入：电荷读数与设计容量不符";
            case INFERRED_MAH: return "达标 · 约 " + decimal(charge.mah, 0, " mAh") + "（单位推测为 mAh）";
            case STANDARD: return "达标 · 估算满充容量 " + decimal(charge.mah, 0, " mAh");
            default: throw new AssertionError(charge.status);
        }
    }

    private void recentCharges(List<ChargeRecord> charges) {
        LinearLayout card = ui.card(body, 12);
        LinearLayout header = ui.row();
        ui.weight(header, ui.text("充电记录", 17, ui.ink, true));
        if (!charges.isEmpty()) {
            header.addView(ui.text("全部 " + charges.size() + " 段  ›", 14, ui.green, true));
            ui.action(header, 0, 12, () -> {
                app.filter = 1;
                app.limit = 30;
                app.navigate(2);
            });
        }
        ui.add(card, header, 0);
        if (charges.isEmpty()) {
            ui.add(card, ui.note(running ? "近 30 天暂无充电记录，连接电源后会自动记录。"
                    : "在概览开启连续记录后，充电过程会显示在这里。"), 8);
            return;
        }
        // 首屏只创建最近三行；完整列表沿用日记的充电筛选、分页和详情。
        for (int i = 0; i < Math.min(3, charges.size()); i++) {
            ChargeRecord charge = charges.get(i);
            Session s = charge.session;
            if (i > 0) ui.divider(card);
            LinearLayout row = ui.row();
            ui.pad(row, 0, 12);
            LinearLayout copy = ui.column();
            LinearLayout title = ui.row();
            ui.weight(title, ui.text(s.first.level + "% → " + s.last.level + "%", 16, ui.ink, true));
            title.addView(ui.text(s.samples.size() == 1 ? "1 次采样" : time(s.duration()), 14, ui.ink, false));
            ui.add(copy, title, 0);
            boolean sameDay = date(s.first.time, "M/d").equals(date(s.last.time, "M/d"));
            String end = date(s.last.time, sameDay ? "HH:mm" : "M/d HH:mm");
            ui.add(copy, ui.note(date(s.first.time, "M/d HH:mm") + " – " + end), 4);
            TextView note = ui.note(chargeNote(charge));
            if (Double.isFinite(charge.mah) || s.running) note.setTextColor(ui.green);
            ui.add(copy, note, 4);
            ui.weight(row, copy);
            row.addView(ui.text("   ›", 18, ui.muted, false));
            ui.action(row, 0, 12, () -> details(s));
            ui.add(card, row, 0);
        }
    }

    void health() {
        int design = app.design();
        Capacity capacity = new Capacity(sessions(rows, running, now), design);
        LinearLayout hero = ui.card(body, 0);
        hero.setBackground(ui.shape(PINE, 24));
        ui.add(hero, ui.text("容量健康度估算", 15, LIME, true), 0);
        boolean ready = capacity.count >= MIN_SESSIONS;
        TextView health = ui.text("", 29, WHITE, true);
        ui.add(hero, health, 14);
        TextView help = ui.text("", 13, 0xffd0e6dd, false);
        help.setLineSpacing(ui.dp(3), 1);
        ui.add(hero, help, 10);
        LinearLayout progress = ui.row();
        for (int i = 0; i < MIN_SESSIONS; i++) {
            View piece = new View(app);
            piece.setBackground(ui.shape(i < capacity.count ? LIME : 0x35ffffff, 3));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ui.dp(6), 1);
            if (i > 0) p.leftMargin = ui.dp(6);
            progress.addView(piece, p);
        }
        ui.add(hero, progress, 18);
        String progressLabel = ready ? "按最近 " + capacity.count + " 段达标记录估算"
                : "容量样本 " + capacity.count + " / " + MIN_SESSIONS + " 段达标";
        ui.add(hero, ui.text(progressLabel, 12, WHITE, false), 8);
        if (ready) {
            TextView evidence = ui.text("估算依据 · " + confidenceLabel(capacity) + "  ›", 14, LIME, true);
            ui.pad(evidence, 0, 8);
            evidence.setMinimumHeight(ui.dp(44));
            evidence.setGravity(Gravity.CENTER_VERTICAL);
            ui.action(evidence, 0, 10, () -> capacityDetails(capacity));
            ui.add(hero, evidence, 2);
        }
        if (capacity.needsDesign) {
            TextView check = ui.text("填写设计容量，核对电荷单位  ›", 14, LIME, true);
            ui.pad(check, 0, 10);
            ui.action(check, 0, 10, app::askDesign);
            ui.add(hero, check, 4);
        }
        if (ready) {
            LinearLayout history = ui.card(body, 12);
            heading(history, design > 0 ? "健康度趋势" : "满充容量趋势");
            if (capacity.estimates.size() == 1) {
                ui.add(history, ui.note("已得到首个估算值。再积累一段有效充电记录即可查看曲线。"), 8);
            } else {
                chart(history, new HealthChart(ui, capacity.estimates, design), 164);
                ui.add(history, ui.note("近 30 天 · 按充电结束顺序排列，拖动查看每次估算。"
                        + (design > 0 ? "按当前设计容量换算。" : "填写设计容量后可查看健康度。")), 8);
            }
        }
        recentCharges(capacity.charges);
        LinearLayout info = ui.card(body, 12);
        heading(info, "电池容量");
        LinearLayout edit = ui.row();
        ui.pad(edit, 0, 15);
        ui.weight(edit, ui.text("设计容量", 14, ui.muted, false));
        edit.addView(ui.text(design > 0 ? design + " mAh  ›" : "填写容量  ›", 15, ui.green, true));
        ui.action(edit, 0, 10, app::askDesign);
        ui.add(info, edit, 3);
        ui.divider(info);
        ui.pair(info, "估算满充容量", decimal(capacity.mah, 0, " mAh"));
        ui.add(info, ui.note("每段充电至少 " + CHARGE_MINUTES + " 分钟、电量增加至少 " + CHARGE_GAIN
                + " 个百分点，且首尾电荷读数有效。结束后按电荷增量与电量变化估算，取最近最多 " + Capacity.WINDOW + " 段的中位数。"), 3);
        if (capacity.inferred) ui.add(info, ui.note("部分记录的电荷单位疑似为 mAh，已结合设计容量和多个电量点核对。估算仅供参考。"), 8);
        LinearLayout system = ui.card(body, 12);
        heading(system, "系统报告");
        TextView state = ui.pair(system, "电池状态", "");
        ui.divider(system);
        TextView cycles = ui.pair(system, "循环次数", "");
        ui.divider(system);
        TextView type = ui.pair(system, "电池类型", "");
        ui.add(system, ui.note("系统状态反映故障或温度异常，不代表容量百分比。未提供的项目取决于手机型号和系统版本。"), 5);
        live = battery -> {
            String healthLabel, hint;
            if (ready) {
                healthLabel = design == 0 ? "待填写设计容量" : decimal(capacity.percent(design), 1, "%");
                hint = design == 0 ? "填写后即可计算容量比例。" : "估算满充容量 ÷ 设计容量。读数可能超过 100%，仅作趋势参考。";
            } else if (capacity.needsDesign) {
                healthLabel = "待核对电荷单位";
                hint = "充电记录已保存。系统返回的电荷数值偏小，需先核对单位。";
            } else if (battery != null && battery.value.microampHours == Sample.NA) {
                healthLabel = "缺少电荷读数";
                hint = "手机当前未提供剩余电荷，仍可记录充电时间和电量变化。";
            } else if (!capacity.charges.isEmpty()) {
                healthLabel = "已记录 " + capacity.charges.size() + " 段充电";
                hint = "近 30 天的充电记录均可查看。只有达标的片段才用于估算容量。";
            } else {
                healthLabel = running ? "正在积累样本" : "等待连续记录";
                hint = running ? "正常使用和充电即可，无需刻意耗尽电池。" : "在概览开启连续记录，充电时即可查看进度。";
            }
            health.setText(healthLabel); help.setText(hint);
            state.setText(battery == null ? "未提供" : battery.healthName());
            cycles.setText(battery == null || battery.cycles < 0 ? "未提供" : battery.cycles + " 次");
            type.setText(battery == null || battery.technology == null || battery.technology.isEmpty() ? "未提供" : battery.technology);
        };
    }

    private String confidenceLabel(Capacity capacity) {
        switch (capacity.confidence) {
            case CHECK_DESIGN: return "请核对设计容量";
            case VARIABLE: return "样本波动较大";
            case INFERRED: return "含推测单位";
            case PRELIMINARY: return "初步估算";
            case CONSISTENT: return "样本较稳定";
            default: return "样本不足";
        }
    }

    private void capacityDetails(Capacity capacity) {
        String message = "最近 " + capacity.count + " 段达标充电记录\n单段估算范围："
                + decimal(capacity.low, 0, "") + " – " + decimal(capacity.high, 0, " mAh")
                + "\n中位数：" + decimal(capacity.mah, 0, " mAh")
                + "\n相对差距：" + (capacity.spread > Capacity.MAX_SPREAD && capacity.spread < Capacity.MAX_SPREAD + .05
                        ? ">" + Capacity.MAX_SPREAD + "%" : pct(capacity.spread))
                + "（最大值与最小值之差 ÷ 中位数）";
        if (capacity.inferredCount > 0) message += "\n\n其中 " + capacity.inferredCount
                + " 段的电荷单位推测为 mAh，结果依赖所填设计容量。";
        if (capacity.confidence == Capacity.Confidence.CHECK_DESIGN) {
            message += "\n\n估算与设计容量差异较大，请核对手机官方规格和录入值。";
        }
        message += "\n\n至少有 " + Capacity.STABLE_COUNT + " 段达标记录，相对差距不超过 " + Capacity.MAX_SPREAD
                + "%，且没有推测单位或设计容量异常提示时，标为“样本较稳定”。\n\n读数接近不代表测量准确，也不能据此判定电池故障。";
        new AlertDialog.Builder(app).setTitle("估算依据 · " + confidenceLabel(capacity)).setMessage(message)
                .setPositiveButton("关闭", null).show();
    }
}
