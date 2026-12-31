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
    private Battery lastReading;
    Consumer<Battery> live;

    Pages(MainActivity app, Ui ui, LinearLayout body) {
        this(app, ui, body, java.util.Collections.emptyList());
    }
    Pages(MainActivity app, Ui ui, LinearLayout body, List<Sample> rows) {
        this.app = app; this.ui = ui; this.body = body; this.rows = rows;
    }
    private void chart(LinearLayout box, View plot, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(height));
        p.topMargin = ui.dp(10);
        box.addView(plot, p);
    }

    void overview(UsageReport today, UsageReport night, Runnable openToday, double factor) {
        LinearLayout hero = ui.card(body, body.getChildCount() == 0 ? 0 : 12);
        ui.pad(hero, 20, 15);
        LinearLayout first = ui.row();
        LinearLayout lead = ui.column();
        TextView status = ui.dotLabel("", LIME, 14);
        ui.add(lead, status, 0);
        TextView level = ui.number(64, WHITE);
        level.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        level.setLetterSpacing(-.045f);
        lead.addView(level, MATCH_PARENT, ui.dp(72));
        // 服务可能刚重启且第一次落库就失败了。不能把同电量的上一段当成本次续航依据。
        List<Session> historyRows = sessions(rows, running && !Journal.get(app).error, now);
        Session latest = historyRows.isEmpty() ? null : historyRows.get(0);
        ui.weight(first, lead);
        ChargeDial dial = new ChargeDial(app);
        int dialSize = Math.min(ui.dp(ui.compact ? 90 : 119), Math.round(app.getResources().getDisplayMetrics().widthPixels * .35f));
        first.addView(dial, dialSize, dialSize);
        ui.add(hero, first, 0);
        ForecastView forecast = new ForecastView(ui, hero, lead, status, latest, running, factor, app::forecastReview);
        boolean hasSummary = today.boundaryCount > 0 || today.total.hasData() || today.interruptedTime > 0;
        View divider = new View(app);
        divider.setBackgroundColor(0x32ffffff);
        LinearLayout.LayoutParams rule = new LinearLayout.LayoutParams(MATCH_PARENT, Math.max(1, ui.dp(.6f)));
        rule.topMargin = ui.dp(10);
        hero.addView(divider, rule);
        LinearLayout toggle = ui.row();
        LinearLayout metrics = ui.row();
        ui.add(hero, toggle, 9);
        ui.weight(toggle, metrics);
        TextView temp = ui.metric(metrics, "电池温度", true);
        TextView volts = ui.metric(metrics, "电压", true);
        TextView watts = ui.metric(metrics, "净功率", true);
        ImageView arrow = ui.icon(R.drawable.ic_expand, WHITE, 4);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        arrow.setBackground(ui.shape(0x22ffffff, 12));
        LinearLayout.LayoutParams arrowSlot = new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24));
        if (ui.compact) arrowSlot.setMarginStart(ui.dp(10));
        toggle.addView(arrow, arrowSlot);
        LinearLayout extra = ui.column();
        ui.pad(extra, 16, 10);
        extra.setBackground(ui.shape(ui.surface, 18));
        ui.add(hero, extra, 10);
        Runnable expand = () -> {
            extra.setVisibility(app.readingsOpen ? View.VISIBLE : View.GONE);
            arrow.setRotation(app.readingsOpen ? 180 : 0);
            arrow.setContentDescription(app.readingsOpen ? "收起实时读数" : "展开实时读数");
            if (app.readingsOpen) showReadings(extra, lastReading);
        };
        ui.action(toggle, 0, 12, () -> {
            app.readingsOpen = !app.readingsOpen;
            expand.run();
        });
        expand.run();
        View diagnostics = app.controls(body, 12);
        if (hasSummary) dailySummary(today, openToday);
        LinearLayout history = ui.card(body, 12);
        ui.pad(history, 18, 14);
        LinearLayout label = ui.row();
        ui.weight(label, ui.heading("近 6 小时", R.drawable.ic_chart));
        label.addView(ui.text("查看趋势  ›", 14, ui.green, true));
        ui.add(history, label, 0);
        ui.action(history, ui.surface, 22, () -> {
            app.metric = 0; app.window = 0; app.trendFrom = app.trendTo = 0;
            app.trendSelection = -1;
            app.navigate(1);
        });
        if (rows.size() < 2) {
            ui.empty(history, R.drawable.ic_record, rows.isEmpty() ? "还没有电量曲线" : "已记录第一个采样点",
                    running ? "再记录一会儿，就能看到电量变化。" : "打开上方的「连续记录」，开始记录电量变化。");
        } else {
            chart(history, new TrendChart(app, rows, Metric.LEVEL, now-6*HOUR, now, false), 123);
        }
        if (diagnostics != null) ui.add(body, diagnostics, 6);
        nightSummary(night, openToday);
        live = battery -> {
            lastReading = battery;
            forecast.display(battery);
            if (app.readingsOpen) showReadings(extra, battery);
            if (battery == null) {
                update(level, "—"); dial.setLevel(-1, false);
                for (TextView t : new TextView[]{temp,volts,watts}) update(t, "—");
                return;
            }
            Sample s = battery.value;
            String percent = app.getString(R.string.level_percent, s.level);
            if (!percent.contentEquals(level.getText())) {
                android.text.SpannableString styled = new android.text.SpannableString(percent);
                styled.setSpan(new android.text.style.RelativeSizeSpan(.56f), percent.length()-1,
                        percent.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                update(level, styled);
            }
            dial.setLevel(s.level, s.plugged() && battery.status == android.os.BatteryManager.BATTERY_STATUS_CHARGING);
            update(temp, decimal(s.celsius(), 1, "°C"));
            update(volts, s.millivolts == Sample.NA ? "—" : decimal(s.millivolts/1000d, 2, " V"));
            Sample checked = liveSample(s);
            update(watts, power(checked.watts(), checked.units.current(checked) == SensorUnits.Status.INFERRED));
        };
    }

    private Sample liveSample(Sample s) {
        if (rows.isEmpty() || !running || Journal.get(app).error) return s;
        Sample last = rows.get(rows.size() - 1);
        return (last.time == s.time || adjacent(last, s)) ? s.withUnits(last.units) : s;
    }

    private static String power(double watts, boolean inferred) {
        return (inferred && Double.isFinite(watts) ? "≈" : "") + decimal(watts, 2, " W");
    }

    private static String reading(int raw, SensorUnits.Status status, String unit) {
        if (status == SensorUnits.Status.MISSING) return "—";
        if (status == SensorUnits.Status.UNKNOWN) return raw + "（单位待核对）";
        double value = status.convert(raw);
        return (status == SensorUnits.Status.INFERRED ? "≈" : "")
                + decimal(value, value != 0 && Math.abs(value) < 1 ? 3 : 0, unit);
    }

    // 首次展开时才创建明细，直接使用同一次实时读数，避免点击时再向系统采样。
    private TextView current, rawCurrent, charge, source;
    private void showReadings(LinearLayout extra, Battery battery) {
        if (current == null) {
            current = ui.pair(extra, "电池电流", "");
            ui.divider(extra);
            rawCurrent = ui.pair(extra, "电流（系统原值）", "");
            ui.divider(extra);
            charge = ui.pair(extra, "剩余电荷", "");
            ui.divider(extra);
            source = ui.pair(extra, "电源类型", "");
            ui.add(extra, ui.note("净功率为电池端估算值。≈ 表示单位经历史记录推测。单位待核对时仅显示原值，可在健康页填写设计容量。"), 6);
        }
        Sample s = battery == null ? null : liveSample(battery.value);
        update(current, s == null ? "—" : s.units.current(s) == SensorUnits.Status.UNKNOWN
                ? "单位待核对" : reading(s.microamps, s.units.current(s), " mA"));
        update(rawCurrent, s == null || s.microamps == Sample.NA ? "—" : Integer.toString(s.microamps));
        update(charge, s == null ? "—" : reading(s.microampHours, s.units.charge(s), " mAh"));
        update(source, s == null ? "—" : Battery.sourceName(s.source));
    }

    private void dailySummary(UsageReport today, Runnable openToday) {
        LinearLayout card = ui.card(body, 12);
        ui.pad(card, 18, 14);
        LinearLayout label = ui.row();
        ui.weight(label, ui.heading("今日用电", R.drawable.ic_usage));
        label.addView(ui.text("详细分析  ›", 14, ui.green, true));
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
        if (today.recordingTime() > 0 || today.boundaryCount > 0) {
            ui.divider(card, 12);
            card.setPadding(card.getPaddingLeft(), card.getPaddingTop(), card.getPaddingRight(), ui.dp(4));
            LinearLayout quality = ui.compact ? ui.column() : ui.row();
            quality.setMinimumHeight(ui.dp(44));
            TextView note = ui.note("已记录 " + time(t.covered) + "  ·  今日覆盖 " + coverage(today));
            if (ui.compact) { ui.pad(quality, 0, 8); ui.add(quality, note, 0); }
            else ui.weight(quality, note);
            quality.addView(ui.text("记录质量  ›", 13, ui.green, true));
            ui.action(quality, 0, 12, () -> app.quality(null));
            ui.add(card, quality, 0);
            if (today.boundaryCount > 0) {
                qualityLink(card, "记录段之间空白 " + today.boundaryCount
                        + " 次，共 " + time(today.boundaryTime));
            }
            if (today.interruptedTime > 0) qualityLink(card, "今日采样中断 " + time(today.interruptedTime));
        }
    }

    private void nightSummary(UsageReport night, Runnable openToday) {
        if (night.total.offBattery == 0 && night.interruptedTime == 0) return;
        LinearLayout card = ui.card(body, 12);
        ui.action(card, ui.surface, 22, openToday);
        String period = date(night.range.from, "HH:mm") + " – " + date(night.range.to, "HH:mm");
        LinearLayout nightTitle = ui.compact ? ui.column() : ui.row();
        String caption = night.range.schedule.overnight() ? "昨夜待机" : "时段待机";
        TextView title = ui.text(caption + "  ·  " + period, 14, ui.ink, true);
        if (ui.compact) ui.add(nightTitle, title, 0); else ui.weight(nightTitle, title);
        nightTitle.addView(ui.text("时段覆盖 " + coverage(night, StandbyReport.MIN_COVERAGE), 12, ui.muted, false));
        ui.add(card, nightTitle, 0);
        if (night.total.offBattery > 0) {
            ui.add(card, ui.note("未接电息屏 " + time(night.total.offBattery)
                    + "，期间掉电 " + pct(night.total.offDrop)), 4);
        }
        if (night.longGaps > 0) ui.add(card, ui.note(gapNote(night)), 4);
        if (night.interruptedTime > night.gapDuration) ui.add(card, ui.note("含跨时段缺口，时段内共中断 "
                + time(night.interruptedTime) + "。"), 4);
    }

    private void qualityLink(LinearLayout card, String message) {
        TextView link = ui.text(message + "  ·  查看详情  ›", 13, ui.heat, true);
        link.setMinimumHeight(ui.dp(44));
        link.setGravity(Gravity.CENTER_VERTICAL);
        ui.action(link, 0, 10, () -> app.quality(null));
        ui.add(card, link, 0);
    }

    void trends() {
        ui.add(body, ui.segment(new String[]{"6 小时", "24 小时", "7 天"}, app.window,
                i -> {
                    app.window = i;
                    app.trendFrom = app.trendTo = 0;
                    app.trendSelection = -1;
                    app.reload(true);
                }), 0);
        LinearLayout section = ui.column();
        ui.add(body, section, 14);
        renderTrend(section, new TrendWindow(rows, now - MainActivity.WINDOWS[app.window], now,
                app.trendFrom, app.trendTo));
    }

    private void renderTrend(LinearLayout section, TrendWindow window) {
        // 全图随采样向前滚动，放大后记住绝对时间。各指标共享这个窗口和同一批原始读数。
        app.trendFrom = window.full() ? 0 : window.from;
        app.trendTo = window.full() ? 0 : window.to;
        section.removeAllViews();
        LinearLayout box = ui.card(section, 0);
        ui.pad(box, 18, 12);
        ui.add(box, ui.metricSelector(new String[]{"电量", "温度", "净功率"}, app.metric,
                i -> { app.metric = i; renderTrend(section, window); }), 0);
        ui.divider(box);
        Metric metric = Metric.values()[app.metric];
        if (rows.isEmpty()) {
            app.trendSelection = -1;
            ui.empty(box, "这个时段没有记录", running ? "可切换时间范围查看其他记录。" : "开启连续记录后，电量变化会显示在这里。");
            if (!running) startButton(box);
            return;
        }
        TrendChart plot = new TrendChart(app, rows, metric, window);
        plot.bindSelection(app.trendSelection, time -> app.trendSelection = time);
        trendReadout(box, section, window, plot);
        chart(box, plot, 224);
        LinearLayout legend = ui.row();
        legend.addView(ui.dotLabel("未接电    ", ui.blue, 13));
        legend.addView(ui.dotLabel("接电", ui.green, 13));
        TextView span = ui.note("图示 " + time(window.to - window.from));
        span.setGravity(Gravity.END);
        ui.weight(legend, span);
        ui.add(box, legend, 14);
        if (!window.full()) {
            LinearLayout tools = ui.row();
            tools.setBackground(ui.shape(app.getColor(R.color.segment), 14));
            trendButton(tools, "‹", "向前移动半屏", window.from > window.start, () -> renderTrend(section, window.move(-1)));
            trendButton(tools, "缩小", "缩小", true,
                    () -> renderTrend(section, window.zoom(false, plot.zoomFocus())));
            trendButton(tools, "还原", "还原全部时段", true, () -> {
                app.trendSelection = -1;
                renderTrend(section, window.reset());
            });
            trendButton(tools, "放大", "放大", window.to - window.from > TrendWindow.MIN_SPAN,
                    () -> renderTrend(section, window.zoom(true, plot.zoomFocus())));
            trendButton(tools, "›", "向后移动半屏", window.to < window.end, () -> renderTrend(section, window.move(1)));
            ui.add(box, tools, 14);
        }
        ui.divider(box, 16);
        LinearLayout stats = ui.column();
        ui.pad(stats, 0, 4);
        ui.add(box, stats, 10);
        LinearLayout metrics = ui.row();
        ui.metric(metrics, "最低" + metric.name).setText(metric.format(plot.min));
        ui.metric(metrics, "最高" + metric.name).setText(metric.format(plot.max));
        ui.metric(metrics, "有效采样").setText(String.valueOf(plot.count));
        ui.add(stats, metrics, 0);
        if (plot.inferredPower) ui.add(stats, ui.note("部分电流单位由充电记录推测，功率仅供参考。"), 6);
        if (plot.unknownPower) ui.add(stats, ui.note("电流单位待核对的采样已留空，可在健康页填写设计容量。"), 6);
        ui.explanation(section, "如何看趋势图？", "横滑选点后可围绕该点放大，放大后可用左右箭头移动半屏。电量曲线和其他指标下方的色条用绿色表示接电（含暂停、已充满），蓝色表示未接电。插拔间隔和采样中断处留空。净功率显示绝对值。");
    }

    private void trendReadout(LinearLayout box, LinearLayout section, TrendWindow window, TrendChart plot) {
        LinearLayout header = ui.row();
        boolean stacked = ui.compact || app.metric != Metric.LEVEL.ordinal();
        LinearLayout reading = stacked ? ui.column() : ui.row();
        TextView value = ui.text("—", ui.compact ? 23 : 33, ui.ink, true);
        value.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        value.setLetterSpacing(-.035f);
        TextView stamp = ui.note("");
        if (stacked) {
            ui.add(reading, value, 0);
            if (!ui.compact) ui.add(reading, stamp, 3);
        } else {
            reading.addView(value);
            ui.pad(stamp, 9, 0);
            ui.weight(reading, stamp);
        }
        // 取图内同一个有效点，不能拿最新电量代替其他指标或缩放区间的值。
        plot.bindReadout((number, when) -> {
            if (!android.text.TextUtils.equals(number, value.getText())) value.setText(number);
            if (!android.text.TextUtils.equals(when, stamp.getText())) stamp.setText(when);
        });
        ui.weight(header, reading);
        if (window.full() && rows.size() > 1 && window.to - window.from > TrendWindow.MIN_SPAN) {
            TextView zoom = ui.text("放大", 14, ui.green, true);
            zoom.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_plus, 0, 0, 0);
            zoom.setCompoundDrawablePadding(ui.dp(5));
            ui.pad(zoom, 12, 8);
            zoom.setGravity(Gravity.CENTER);
            zoom.setMinHeight(ui.dp(44));
            ui.action(zoom, ui.mint, 14, () -> renderTrend(section, window.zoom(true, plot.zoomFocus())));
            header.addView(zoom);
        }
        ui.add(box, header, 14);
        if (ui.compact && plot.count > 0) ui.add(box, stamp, 3);
    }

    private void trendButton(LinearLayout row, String text, String description, boolean enabled, Runnable action) {
        TextView button = ui.text(text, text.length() == 1 ? 23 : 14, enabled ? ui.green : ui.muted, true);
        button.setContentDescription(description);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(ui.dp(48));
        if (enabled) ui.action(button, 0, 12, action);
        else { button.setEnabled(false); button.setAlpha(.55f); }
        ui.weight(row, button);
    }

    private void cycleSummary(ChargeAnalysis.Cycle cycle, boolean hasHistory) {
        if (cycle == null) {
            if (hasHistory) ui.add(body, ui.note("记录到充电和拔线后，这里会显示本轮用电。"), 12);
            return;
        }
        LinearLayout card = ui.card(body, 12);
        ui.add(card, ui.heading(cycle.fromFull ? "上次充满后" : "最近一次充电后", R.drawable.ic_charge), 0);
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

    // 同一份快照只做一次分段，切换筛选无需重读近 30 天的采样。新记录到达时再更新快照。
    void renderDiary(List<Session> history, ChargeAnalysis.Cycle cycle) {
        ui.add(body, ui.segment(new String[]{"全部", "充电", "放电"}, app.filter,
                i -> {
                    app.filter = i;
                    app.limit = 30;
                    body.removeAllViews();
                    renderDiary(history, cycle);
                }), 0);
        if (app.filter != 1) cycleSummary(cycle, !history.isEmpty());
        LinearLayout list = ui.column();
        ui.add(body, list, 0);
        appendSessions(list, history, 0, app.limit, "", null);
        ui.explanation(body, "日记如何分段？", "近 30 天的记录按插拔电源分段。充电时长包含暂停和充满后未拔线的时间。采样中断时另起一段。全部列表中，两秒内电量不变的短暂切换可点开查看原始记录。时间线只连接同一天连续的相邻片段。");
    }
    private void appendSessions(LinearLayout list, List<Session> history, int start, int size, String previous, Sample newer) {
        int count = 0;
        for (int index = start; index < history.size(); index++) {
            Session s = history.get(index);
            boolean plugged = s.first.plugged();
            if (app.filter == 1 && !plugged || app.filter == 2 && plugged) {
                newer = null; // Never report a gap across a hidden session.
                continue;
            }
            if (++count > size) {
                int next = index;
                String dayBefore = previous;
                Sample adjacent = newer;
                TextView more = ui.text("显示更多记录", 14, ui.green, true);
                more.setGravity(Gravity.CENTER); ui.pad(more, 0, 15);
                ui.action(more, ui.mint, 14, () -> {
                    list.removeView(more);
                    app.limit += 30;
                    appendSessions(list, history, next, 30, dayBefore, adjacent);
                });
                ui.add(list, more, 12);
                break;
            }
            if (newer != null && gap(s.last, newer)) {
                ui.add(list, ui.note("采样中断 " + time(newer.time - s.last.time) + "  ·  "
                        + s.last.level + "% → " + newer.level + "%，" + netChange(s.last.level - newer.level)), 10);
            }
            String day = date(s.first.time, "M 月 d 日   E");
            boolean up = newer != null && day.equals(previous) && adjacent(s.last, newer);
            Session older = index+1 < history.size() ? history.get(index+1) : null;
            boolean down = app.filter == 0 && older != null && adjacent(older.last, s.first)
                    && day.equals(date(older.first.time, "M 月 d 日   E"));
            newer = s.first;
            if (!day.equals(previous)) ui.add(list, ui.text(day, 15, ui.ink, true), 18);
            previous = day;
            int brief = app.filter == 0 ? briefSwitches(history, index) : 0;
            if (brief > 0 && date(history.get(index - 1).first.time, "yyyyMMdd")
                    .equals(date(history.get(index + brief - 1).first.time, "yyyyMMdd"))) {
                List<Session> events = history.subList(index, index + brief);
                TextView group = ui.text("短暂电源切换  ·  " + date(s.first.time, "HH:mm:ss")
                        + "  ·  " + brief + " 条  ›", 14, ui.green, true);
                ui.pad(group, 16, 15);
                ui.action(group, ui.surface, 16, () -> showSwitches(events));
                ui.add(list, group, 8);
                newer = null;
                index += brief - 1;
                continue;
            }
            LinearLayout tile = ui.row();
            ui.pad(tile, ui.compact ? 10 : 14, 14);
            LinearLayout label = ui.column();
            ui.pad(label, 4, 0);
            String mode = plugged ? "充电" : "放电";
            TextView levels = ui.text(mode + "  " + s.first.level + "% → " + s.last.level + "%", 17, ui.ink, true);
            levels.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            ui.add(label, levels, 0);
            String end = s.running ? "现在" : date(s.last.time, day.equals(date(s.last.time, "M 月 d 日   E")) ? "HH:mm" : "M/d HH:mm");
            String stamps = date(s.first.time, "HH:mm") + " – " + end;
            ui.add(label, ui.note(stamps + (ui.compact ? "\n" : "   ·   ") + duration(s.duration())), 6);
            ui.weight(tile, label);
            if (!ui.compact && s.change() != 0) {
                boolean gain = s.change() > 0;
                TextView change = ui.text((gain ? "+" : "−") + Math.abs(s.change()) + "%", 13,
                        gain ? ui.green : ui.blue, true);
                change.setBackground(ui.shape(gain ? ui.mint : ui.blueTint, 10));
                ui.pad(change, 8, 5);
                tile.addView(change);
            }
            tile.addView(ui.text("  ›", 20, ui.muted, false));
            ui.action(tile, ui.surface, 19, () -> details(s));
            LinearLayout entry = ui.row();
            entry.addView(new DiaryRail(ui, up, down, plugged ? ui.green : app.getColor(R.color.blue)), ui.dp(24), MATCH_PARENT);
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
            slot.topMargin = slot.bottomMargin = ui.dp(4);
            entry.addView(tile, slot);
            ui.add(list, entry, 0);
        }
        if (count == 0) {
            LinearLayout empty = ui.card(list, 14);
            ui.empty(empty, R.drawable.ic_journal, "暂无符合条件的日记",
                    running ? "充电和放电会分别记录。" : "开启连续记录后，电源状态变化会自动分段。");
            if (!running) startButton(empty);
        }
    }

    private void startButton(LinearLayout card) {
        TextView start = ui.text("开启连续记录", 15, ui.onGreen, true);
        start.setGravity(Gravity.CENTER);
        start.setMinimumHeight(ui.dp(48));
        ui.action(start, ui.green, 15, app::startTracking);
        ui.add(card, start, 8);
    }

    private void showSwitches(List<Session> events) {
        String[] items = new String[events.size()];
        for (int i = 0; i < items.length; i++) {
            Sample s = events.get(items.length-1-i).first;
            items[i] = date(s.time, "HH:mm:ss.SSS") + "  " + Battery.sourceName(s.source) + "  " + s.level + "%";
        }
        new AlertDialog.Builder(app).setTitle("短暂电源切换")
                .setItems(items, (dialog, i) -> details(events.get(items.length-1-i)))
                .setPositiveButton("关闭", null).show();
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
        boolean inferred = false, unknown = false;
        for (Sample p : s.samples) {
            if (Double.isFinite(p.celsius())) peakTemp = Math.max(peakTemp, p.celsius());
            if (Double.isFinite(p.watts()) && p.watts() > peakPower) {
                peakPower = p.watts();
                inferred = p.units.current(p) == SensorUnits.Status.INFERRED;
            }
            unknown |= p.units.current(p) == SensorUnits.Status.UNKNOWN;
        }
        ui.pair(box, "最高温度", decimal(peakTemp, 1, "°C"));
        ui.pair(box, "峰值净功率", power(peakPower, inferred));
        if (inferred) ui.add(box, ui.note("峰值使用推测的电流单位。"), 4);
        if (unknown) ui.add(box, ui.note("电流单位待核对的读数未计入峰值。"), 4);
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
        ui.weight(header, ui.heading("充电记录", R.drawable.ic_charge));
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

    void health(Capacity capacity, int design) {
        LinearLayout hero = ui.card(body, 0);
        hero.setBackground(ui.hero());
        ui.add(hero, ui.dotLabel("容量健康度估算", LIME, 14), 0);
        boolean ready = capacity.count >= MIN_SESSIONS;
        TextView health = ui.text("", ready && design > 0 ? 40 : 26, WHITE, true);
        health.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        ui.add(hero, health, 10);
        TextView help = ui.text("", 13, 0xffd0e6dd, false);
        help.setLineSpacing(ui.dp(3), 1);
        LinearLayout progress = ui.row();
        for (int i = 0; i < MIN_SESSIONS; i++) {
            View piece = new View(app);
            piece.setBackground(ui.shape(i < capacity.count ? LIME : 0x35ffffff, 3));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ui.dp(6), 1);
            if (i > 0) p.leftMargin = ui.dp(6);
            progress.addView(piece, p);
        }
        ui.add(hero, progress, 14);
        String progressLabel = ready ? "按最近 " + capacity.count + " 段达标记录估算"
                : "容量样本 " + capacity.count + " / " + MIN_SESSIONS + " 段达标，还差 " + (MIN_SESSIONS - capacity.count) + " 段";
        ui.add(hero, ui.text(progressLabel, 14, WHITE, true), 9);
        ui.add(hero, help, 6);
        if (ready) {
            TextView evidence = ui.text("估算依据 · " + confidenceLabel(capacity) + "  ›", 14, LIME, true);
            ui.pad(evidence, 0, 8);
            evidence.setMinimumHeight(ui.dp(44));
            evidence.setGravity(Gravity.CENTER_VERTICAL);
            ui.action(evidence, 0, 10, () -> capacityDetails(capacity));
            ui.add(hero, evidence, 2);
        }
        if (capacity.needsDesign || (ready && design == 0)) {
            String action = capacity.needsDesign ? "填写设计容量，核对电荷单位  ›" : "填写设计容量  ›";
            TextView check = ui.text(action, 15, PINE, true);
            check.setGravity(Gravity.CENTER);
            check.setMinimumHeight(ui.dp(46));
            ui.pad(check, 10, 8);
            ui.action(check, LIME, 14, app::askDesign);
            ui.add(hero, check, 8);
        }
        if (ready) {
            LinearLayout history = ui.card(body, 12);
            ui.add(history, ui.heading(design > 0 ? "健康度趋势" : "满充容量趋势", R.drawable.ic_chart), 0);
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
        ui.add(info, ui.heading("电池容量", R.drawable.ic_record), 0);
        LinearLayout edit = ui.row();
        ui.pad(edit, 0, 15);
        ui.weight(edit, ui.text("设计容量", 14, ui.muted, false));
        edit.addView(ui.text(design > 0 ? design + " mAh  ›" : "填写容量  ›", 15, ui.green, true));
        ui.action(edit, 0, 10, app::askDesign);
        ui.add(info, edit, 3);
        ui.divider(info);
        ui.pair(info, "估算满充容量", decimal(capacity.mah, 0, " mAh"));
        ui.explanation(info, "哪些充电记录能用于估算？", "每段充电至少 " + CHARGE_MINUTES + " 分钟、电量增加至少 " + CHARGE_GAIN
                + " 个百分点，且首尾电荷读数有效。结束后按电荷增量与电量变化估算，取最近最多 " + Capacity.WINDOW + " 段的中位数。");
        if (capacity.inferred) ui.add(info, ui.note("部分记录的电荷单位疑似为 mAh，已结合设计容量和多个电量点核对。估算仅供参考。"), 8);
        LinearLayout system = ui.card(body, 12);
        ui.add(system, ui.heading("系统报告", R.drawable.ic_health), 0);
        TextView state = ui.pair(system, "电池状态", "");
        ui.divider(system);
        TextView cycles = ui.pair(system, "循环次数", "");
        ui.divider(system);
        TextView type = ui.pair(system, "电池类型", "");
        ui.add(system, ui.note("系统状态反映故障或温度异常，不代表容量百分比。未提供的项目取决于手机型号和系统版本。"), 5);
        live = battery -> {
            String healthLabel, hint;
            if (ready) {
                healthLabel = design == 0 ? decimal(capacity.mah, 0, " mAh") : decimal(capacity.percent(design), 1, "%");
                hint = design == 0 ? "这是估算满充容量，填写设计容量后可查看健康度。" : "估算满充容量 ÷ 设计容量。读数可能超过 100%，仅作趋势参考。";
            } else if (capacity.needsDesign) {
                healthLabel = "待核对电荷单位";
                hint = "充电记录已保存。系统返回的电荷数值偏小，需先核对单位。";
            } else if (battery != null && battery.value.microampHours == Sample.NA) {
                healthLabel = "缺少电荷读数";
                hint = "手机当前未提供剩余电荷，仍可记录充电时间和电量变化。";
            } else if (!capacity.charges.isEmpty()) {
                healthLabel = "已记录 " + capacity.charges.size() + " 段充电";
                hint = "每段至少充电 " + CHARGE_MINUTES + " 分钟，电量增加至少 " + CHARGE_GAIN + " 个百分点，且首尾电荷读数有效。";
            } else {
                healthLabel = running ? "正在积累样本" : "等待连续记录";
                hint = running ? "正常使用和充电即可，无需刻意耗尽电池。" : "在概览开启连续记录，充电时即可查看进度。";
            }
            update(health, healthLabel); update(help, hint);
            update(state, battery == null ? "未提供" : battery.healthName());
            update(cycles, battery == null || battery.cycles < 0 ? "未提供" : battery.cycles + " 次");
            update(type, battery == null || battery.technology == null || battery.technology.isEmpty() ? "未提供" : battery.technology);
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
