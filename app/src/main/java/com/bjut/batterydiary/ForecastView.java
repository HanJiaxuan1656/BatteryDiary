package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static com.bjut.batterydiary.RuntimeForecast.Evidence;
import static com.bjut.batterydiary.Ui.*;

/** 概览的预估及其依据共享同一份读数。打开明细不再访问传感器、系统估计或日记。 */
final class ForecastView {
    private final Ui ui;
    private final Runnable review;
    private final TextView status, estimate;
    private final LinearLayout hero;
    private final Analysis.Session latest;
    private final RuntimeForecast runtime;
    private final boolean running;
    private Battery reading;
    private ChargeAnalysis.Forecast charge;

    ForecastView(Ui ui, LinearLayout hero, LinearLayout lead, TextView status, Analysis.Session latest, boolean running, double factor, Runnable review) {
        this.review = review;
        this.ui = ui;
        this.hero = hero;
        this.status = status;
        this.latest = latest;
        this.running = running;
        runtime = new RuntimeForecast(latest, factor);
        estimate = ui.text("", 16, WHITE, true);
        // 窄屏把较长的时间预估放在电量与表盘下方，保留整行空间。
        LinearLayout description = ui.compact ? hero : lead;
        ui.add(description, estimate, 2);
        ui.heroAction(hero, this::details);
    }

    void display(Battery battery) {
        reading = battery;
        boolean explain = battery != null && (battery.value.plugged() || running);
        estimate.setContentDescription(null);
        hero.setClickable(explain);
        hero.setFocusable(explain);
        if (battery == null) {
            update(status, "暂时无法读取电池");
            update(estimate, "请稍后再试");
            return;
        }
        Sample s = battery.value;
        if (s.plugged()) {
            charge = battery.chargingForecast(ui.context, latest);
            update(status, battery.state());
            explain(battery.chargingHint(charge));
            return;
        }
        Evidence primary = runtime.primary(s);
        if (primary == null) {
            update(status, battery.state());
            if (running) explain("正在收集续航数据"); else update(estimate, "连续记录未开启");
        } else {
            String mode = primary == runtime.mixed && primary.mostlyIdle() ? "近期多为息屏" : scenario(primary);
            update(status, battery.state() + " · " + mode);
            explain(ui.context.getString(R.string.remaining_time, duration(primary.remaining(s.level))));
        }
    }

    private void explain(String text) {
        update(estimate, text + "  ›");
        estimate.setContentDescription(text + "，查看预估依据");
    }

    private String scenario(Evidence item) {
        if (item == runtime.lit) return "持续亮屏";
        if (item == runtime.off) return "持续息屏";
        return "近期用法";
    }

    private void details() {
        if (reading == null) return;
        Sample s = reading.value;
        ScrollView scroll = new ScrollView(ui.context);
        LinearLayout box = ui.column();
        ui.pad(box, 22, 8);
        scroll.addView(box);
        ui.add(box, ui.note(date(s.time, "HH:mm") + "  ·  剩余电量 " + s.level + "%  ·  " + reading.state()), 0);
        if (s.plugged()) charging(box);
        else discharge(box, s);
        new AlertDialog.Builder(ui.context).setTitle(s.plugged() ? "充满时间预估" : "续航预估依据")
                .setView(scroll).setNeutralButton("续航回测", (d, i) -> review.run()).setPositiveButton("关闭", null).show();
    }

    private void charging(LinearLayout box) {
        ui.add(box, ui.text(reading.chargingHint(charge), 17, ui.green, true), 12);
        String reason;
        if (charge.system()) reason = "来自 Android 系统，未使用日记推算。";
        else if (charge.remaining > 0) reason = "系统未提供可用时间。最近 " + interval(charge.observed)
                + " 充入 " + charge.gain + " 个百分点，按同一电源的净增速估算。";
        else if (reading.value.level >= 100 || reading.status != android.os.BatteryManager.BATTERY_STATUS_CHARGING) {
            reason = "已充满、暂停充电或系统未确认正在充电时，不估算充满时间。";
        } else reason = "系统未提供可用时间。开启连续记录后，同一电源近 15 分钟内需至少 3 次采样、持续 5 分钟、"
                + "上升至少 2 个百分点，且最近 5 分钟仍有上升。";
        ui.add(box, ui.text(reason, 14, ui.ink, false), 12);
        ui.add(box, ui.note("临近满电时可能降速。充电保护、温度或边充边用也会改变实际时间。"), 12);
    }

    private void discharge(LinearLayout box, Sample s) {
        if (!runtime.matches(s)) {
            ui.add(box, ui.note(s.level == 0 ? "当前电量为 0%，暂不估算续航。"
                    : "当前电量与最近的放电记录尚未同步，或最近 3 分钟内没有新样本。暂不沿用上一次的预估。"), 12);
            return;
        }
        Evidence primary = runtime.primary(s);
        for (Evidence item : new Evidence[]{runtime.lit, runtime.off, runtime.mixed}) {
            boolean selected = item == primary;
            ui.divider(box, 12);
            LinearLayout row = ui.compact ? ui.column() : ui.row();
            TextView name = ui.text(scenario(item) + (selected ? " · 当前" : ""), 15, ui.ink, true);
            if (ui.compact) ui.add(row, name, 0); else ui.weight(row, name);
            row.addView(ui.text(item.sufficient() ? "约 " + duration(item.remaining(s.level)) : "—", 15, ui.green, true));
            ui.add(box, row, 12);
            String basis = time(item.duration) + "  ·  下降 " + item.drop + " 个百分点";
            if (item.sufficient()) basis += "  ·  " + rate(item.rate());
            else basis += "\n需至少 " + time(item.minimum()) + "，下降至少 " + RuntimeForecast.MIN_DROP + " 个百分点。";
            if (item.sufficient() && item.factor != 1) basis += "\n已按近 7 天回测校准掉电率 × " + decimal(item.factor, 3, "");
            if (item == runtime.mixed && item.mostlyIdle()) {
                basis += "\n其中息屏 " + time(item.idle) + "，持续亮屏使用时续航可能更短。";
            }
            ui.add(box, ui.note(basis), 5);
        }
        if (primary != null) {
            // 用一个百分点的敏感性解释整数电量的影响，不把演示误说成统计置信区间。
            long scaled = Math.round(s.level * primary.duration / primary.factor);
            String sensitivity = duration(scaled / (primary.drop + 1)) + " 至 " + duration(scaled / (primary.drop - 1));
            String amount = primary.substantial() ? "样本较多" : "样本较少";
            ui.add(box, ui.text("当前预估 · " + amount + "，观察到 " + primary.changes + " 次掉电", 15, ui.ink, true), 16);
            ui.add(box, ui.note("电量按整数上报。同样时长内，若多掉或少掉 1 个百分点，预估会变为 " + sensitivity
                    + "。这只是计算示例，实际续航可能超出该范围。"), 6);
        }
        ui.add(box, ui.note("剩余电量 ÷ 各场景掉电率 = 预计可用时间。亮屏只算解锁使用，近期用法包含待机和锁屏。"
                + "这两项优先用近 1 小时的记录。样本不足时及计算息屏续航时，最多回看本次放电的近 3 小时。"), 12);
    }
}
