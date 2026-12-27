package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.LocalTime;

/** 只修改报告的筛选时段，不设置闹钟，不改采样或历史记录。 */
final class NightSettings {
    private static final String FROM = "nightStartMinute", TO = "nightEndMinute";
    private final Ui ui;
    private LocalTime from, to;
    private TextView start, end, hint;
    private AlertDialog dialog;

    static NightWindow read(Context context) {
        SharedPreferences prefs = RecorderService.prefs(context);
        NightWindow value = NightWindow.ofMinutes(prefs.getInt(FROM, -1), prefs.getInt(TO, -1));
        return value == null ? NightWindow.DEFAULT : value;
    }

    NightSettings(Ui ui) { this.ui = ui; }

    void show(Runnable saved) {
        ScrollView scroll = new ScrollView(ui.context);
        LinearLayout box = ui.column();
        scroll.addView(box);
        ui.pad(box, 22, 8);
        start = field(box, "开始时间", true);
        ui.divider(box);
        end = field(box, "结束时间", false);
        hint = ui.note("");
        ui.add(box, hint, 8);
        ui.add(box, ui.note("按结束日期归档。保存后，概览和历史报告会按新时段重新统计，不改变原始记录。"), 8);
        dialog = new AlertDialog.Builder(ui.context).setTitle("夜间待机时段").setView(scroll)
                .setNeutralButton("恢复默认", null).setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, which) -> {
                    RecorderService.prefs(ui.context).edit().putInt(FROM, from.toSecondOfDay()/60)
                            .putInt(TO, to.toSecondOfDay()/60).apply();
                    saved.run();
                }).show();
        // 两个钟点和恢复默认都先留在弹窗里，点保存后再一起生效。
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> fill(NightWindow.DEFAULT));
        fill(read(ui.context));
    }

    private TextView field(LinearLayout box, String title, boolean isStart) {
        LinearLayout row = ui.row();
        ui.pad(row, 0, 16);
        ui.weight(row, ui.text(title, 16, ui.ink, true));
        TextView value = ui.text("", 16, ui.green, true);
        row.addView(value);
        ui.action(row, 0, 10, () -> {
            LocalTime current = isStart ? from : to;
            new TimePickerDialog(ui.context, (picker, hour, minute) -> {
                if (isStart) from = LocalTime.of(hour, minute);
                else to = LocalTime.of(hour, minute);
                refresh();
            }, current.getHour(), current.getMinute(), true).show();
        });
        ui.add(box, row, 0);
        return value;
    }

    private void fill(NightWindow window) {
        from = window.start;
        to = window.end;
        refresh();
    }

    private void refresh() {
        start.setText(ui.context.getString(R.string.clock_action, from));
        end.setText(ui.context.getString(R.string.clock_action, to));
        NightWindow window = NightWindow.ofMinutes(from.toSecondOfDay()/60, to.toSecondOfDay()/60);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(window != null);
        hint.setTextColor(window == null ? ui.danger : ui.green);
        hint.setText(window == null ? "请选择 " + NightWindow.MIN_HOURS + "–" + NightWindow.MAX_HOURS + " 小时的时段。"
                : window.description() + "，只统计未接电的息屏时间和掉电。");
    }
}
