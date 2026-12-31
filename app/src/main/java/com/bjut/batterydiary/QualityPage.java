package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalDate;

import static com.bjut.batterydiary.RecordingQuality.*;
import static com.bjut.batterydiary.Ui.*;

/** 质量和回测都使用已保存的快照，浏览历史不触发新的电池或应用采样。 */
final class QualityPage {
    private final MainActivity app;
    private final Ui ui;
    QualityPage(MainActivity app, Ui ui) { this.app = app; this.ui = ui; }

    private TextView button(String text, Runnable click) {
        TextView v = ui.text(text, 15, ui.green, true);
        v.setGravity(Gravity.CENTER);
        v.setMinimumHeight(ui.dp(46));
        ui.action(v, ui.mint, 14, click);
        return v;
    }
    // 使用绝对时刻而不是像素或列表下标，刷新后仍从最新快照解释所选时段。
    static final class Position {
        static final int PAGE_SIZE = 8;
        long dayStart = -1, time = -1;
        int limit = PAGE_SIZE;
        void reset() { dayStart = time = -1; limit = PAGE_SIZE; }
        void save(android.os.Bundle out) {
            out.putLong("qualityStart", dayStart);
            out.putLong("qualityTime", time);
            out.putInt("qualityLimit", limit);
        }
        void restore(android.os.Bundle state) {
            dayStart = state.getLong("qualityStart", -1);
            time = state.getLong("qualityTime", -1);
            limit = state.getInt("qualityLimit", PAGE_SIZE);
        }
    }
    TextView render(LinearLayout body, RecordingQuality data, Position position) {
        UsageReport r = data.report;
        if (position.dayStart != r.range.from) {
            position.reset();
            position.dayStart = r.range.from;
        }
        LocalDate day = r.range.first, today = LocalDate.now();
        LinearLayout dates = ui.row();
        TextView prev = button("‹", () -> app.quality(day.minusDays(1)));
        prev.setContentDescription("前一天");
        if (!day.isAfter(today.minusDays(29))) prev.setVisibility(android.view.View.INVISIBLE);
        dates.addView(prev, ui.dp(48), ui.dp(48));
        TextView label = ui.text((day.equals(today) ? "今天  ·  " : "") + date(r.range.from, "M月d日"), 16, ui.ink, true);
        label.setGravity(Gravity.CENTER);
        ui.weight(dates, label);
        TextView next = button("›", () -> app.quality(day.plusDays(1)));
        next.setContentDescription("后一天");
        if (!day.isBefore(today)) next.setVisibility(android.view.View.INVISIBLE);
        dates.addView(next, ui.dp(48), ui.dp(48));
        ui.add(body, dates, 0);
        LinearLayout card = ui.card(body, 12);
        String title = r.recordingTime() == 0 ? "暂无连续记录" : r.interruptions > 0 ? "存在采样中断"
                : r.boundaryCount > 0 ? "记录段之间有空白" : r.delays > 0 ? "有采样延迟" : "已记录时段内采样间隔正常";
        ui.add(card, ui.text(title, 19, r.interruptions > 0 ? ui.danger : ui.ink, true), 0);
        ui.add(card, ui.note("开录覆盖率 " + recordingCoverage(r) + (ui.compact ? "\n" : "   ·   ")
                + "时段覆盖率 " + coverage(r)), 6);
        TextView selected = ui.note("点按或拖动色条查看时段。" + (day.equals(today) ? "浅底为未来时间。" : ""));
        selected.setMinLines(2);
        QualityTimeline timeline = new QualityTimeline(ui, data, position, selected::setText);
        card.addView(timeline, LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(152));
        LinearLayout legend = ui.row();
        for (State state : State.values()) {
            TextView item = ui.text(name(state), 12, ui.ink, false);
            android.graphics.drawable.GradientDrawable dot = ui.shape(QualityTimeline.color(ui, state), 4);
            dot.setSize(ui.dp(8), ui.dp(8));
            item.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
            item.setCompoundDrawablePadding(ui.dp(4));
            ui.weight(legend, item);
        }
        ui.add(card, legend, 4);
        ui.add(card, selected, 10);
        ui.divider(card, 8);
        ui.pair(card, "有效记录", time(r.total.covered));
        ui.pair(card, "已保存读数", data.saved + " 条");
        ui.pair(card, "自动采样", data.unknown > 0 && data.unknown == data.saved ? "—" : data.automatic + " 次");
        if (data.unknown > 0) ui.add(card, ui.note(data.unknown + " 条旧版或导入读数来源未知，不计入自动次数。"), 0);
        ui.pair(card, "平均采样间隔", data.intervals == 0 ? "—" : interval(data.intervalSum / data.intervals));
        ui.pair(card, "最长采样间隔", r.longestFrom == null ? "—" : interval(r.longestTo.time - r.longestFrom.time));
        ui.pair(card, "采样延迟", r.delays + " 次 · " + time(r.delayedTime));
        ui.pair(card, "采样中断", r.interruptions + " 次 · " + time(r.interruptedTime));
        ui.pair(card, "段间空白", r.boundaryCount + " 次 · " + time(r.boundaryTime));
        if (data.beforeFirst > 0) ui.pair(card, "首条记录前", time(data.beforeFirst));
        if (data.afterLast > 0) ui.pair(card, "末条记录后", time(data.afterLast));
        ui.pair(card, "系统补录时长", time(r.total.recovered));
        app.actionRow(card, "如何读这张图？", ui.green, () -> explain("记录质量说明",
                "每行从左到右，四行合计一天。正常不足 3 分钟，延迟为 3–15 分钟，超过 15 分钟为中断。灰色表示没有连续记录。段间空白只计相邻记录段之间的时间，不含首条前、末条后或旧版缺少屏幕状态的时间。\n\n开录覆盖率不含灰色时段；时段覆盖率以当天已过去的时间为分母。只有正常和延迟计入有效时间。补录只计时长，不增加覆盖率或掉电。\n\n平均和最长间隔统计与当天相交的完整采样间隔，包含现场保存和中断，不跨记录分段。自动次数不含界面切换、开停或设置触发的读数。"));
        if (r.recordingTime() == 0) {
            ui.empty(ui.card(body, 12), "还没有可分析的间隔", "需要同一次记录中的两条有效读数，可切换日期查看。");
        }
        if (!data.incidents.isEmpty()) {
            LinearLayout list = ui.card(body, 12);
            ui.add(list, ui.text("延迟、中断与记录空白", 17, ui.ink, true), 0);
            incidents(list, data, data.incidents.size(), position.limit, position);
        }
        LinearLayout system = ui.card(body, 12);
        ui.add(system, ui.text("当前设备状态", 17, ui.ink, true), 0);
        TextView status = ui.pair(system, "连续记录", "");
        ui.pair(system, "电池优化", new BackgroundGuide(app, ui).optimization());
        ui.pair(system, "应用统计权限", UsageCapture.allowed(app) ? "已授权" : "未获授权");
        app.actionRow(system, "后台记录设置", ui.green, app::backgroundSettings);
        app.actionRow(system, "后台采样诊断", ui.green, app::samplingDiagnostics);
        ui.add(body, button("续航回测", app::forecastReview), 12);
        return status;
    }

    private void incidents(LinearLayout box, RecordingQuality data, int end, int count, Position position) {
        int start = Math.max(0, end - count);
        for (int i = end-1; i >= start; i--) {
            ui.add(box, ui.note(describe(data.incidents.get(i))), 12);
        }
        if (start > 0) {
            TextView more = button("更早的时段", () -> {
                box.removeViewAt(box.getChildCount()-1);
                position.limit += Position.PAGE_SIZE;
                incidents(box, data, start, Position.PAGE_SIZE, position);
            });
            ui.add(box, more, 12);
        }
    }
    private static String name(State state) {
        switch (state) {
            case NORMAL: return "正常";
            case DELAY: return "延迟";
            case GAP: return "中断";
            default: return "空白";
        }
    }
    static String describe(Span s) {
        String times = date(s.start, "HH:mm:ss") + " – " + date(s.end, "HH:mm:ss") + "  ·  " + name(s.state);
        switch (s.evidence) {
            case MANUAL_STOP: return times + "\n手动停止记录";
            case SERVICE_END: return times + "\n服务已结束，具体原因未知";
            case SERVICE_RESTART: return times + "\n系统重建记录服务，停止原因未知";
            case RESUMED: return times + "\n上次记录中断后重新开启，停止原因未知";
            case REBOOT: return times + "\n两次采样之间手机曾重启";
            case WRITE_FAILED: return times + "\n读数写入失败，恢复后已另起一段";
            case SLEEP: return times + "\n完整间隔内深度休眠约 " + interval(s.asleep);
            default: return times + (s.state == State.NORMAL ? "" : s.state == State.BLANK
                    ? "\n没有连续记录，原因未知" : "\n原因未知");
        }
    }
    private void explain(String title, String message) {
        new AlertDialog.Builder(app).setTitle(title).setMessage(message).setPositiveButton("关闭", null).show();
    }

    void review(LinearLayout body, ForecastReview review) {
        LinearLayout head = ui.card(body, 0);
        head.setBackground(ui.hero());
        ui.add(head, ui.text("近 7 天  ·  截至 " + date(review.asOf, "M/d HH:mm"), 14, LIME, true), 0);
        ui.add(head, ui.text(review.factor == 1 ? "沿用原始预估" : "近期用法已校准", 23, WHITE, true), 10);
        ui.add(head, ui.text(review.factor == 1 ? "样本不足或校准未通过验证时，不改动掉电率。"
                : "混合掉电率 × " + decimal(review.factor, 3, "") + "，不影响持续亮屏、息屏和充电。", 14, WHITE, false), 8);
        ui.add(body, ui.note("用当时已有的读数重算，再与后来的实测值对照。以下误差来自校准前的本地算法，不是当时屏幕显示的预估。"), 12);
        score(body, "1 小时后剩余电量", review.hour, false);
        score(body, "2 小时后剩余电量", review.twoHours, false);
        score(body, "充满所需时间", review.full, true);
        app.actionRow(body, "回测和校准规则", ui.green, () -> explain("回测和校准规则",
                "放电按近期混合用法估算。每小时最多选一个起点，取目标时刻起 2 分钟内的首条读数。充电只评估本地算法，取同一电源首次可估算至首次采到 100% 的时长，终点间隔须小于 3 分钟。\n\n不跨停录、电源切换、中断或电量反向变化。不会为了回测额外唤醒手机。\n\n至少 8 组一小时对照且起点跨度满 48 小时，才尝试用较早样本的实际与预计掉电比值中位数校准，最多上下调整 15%。用最后约三分之一（至少 3 组）独立验证，平均绝对误差降低超过 5% 才采用。历史改善不保证未来准确。"));
    }
    private void score(LinearLayout body, String title, ForecastReview.Score score, boolean charge) {
        LinearLayout box = ui.card(body, 12);
        ui.add(box, ui.text(title, 17, ui.ink, true), 0);
        int n = score.trials.size();
        if (n == 0) {
            ui.add(box, ui.note(charge ? "暂无可对照的充满记录，不必特意充到 100%。" : "还没有足够长的连续放电记录。"), 8);
            return;
        }
        ui.add(box, ui.note(n + " 组  ·  平均绝对误差 " + decimal(score.meanError(), 1, charge ? " 分钟" : " 个百分点")), 8);
        ui.compareRow(box, "", "预计", "实测");
        String unit = charge ? " 分" : "%";
        for (int i = n-1; i >= Math.max(0, n-3); i--) {
            ForecastReview.Trial t = score.trials.get(i);
            ui.compareRow(box, date(t.start, "M/d HH:mm"), decimal(t.predicted, 1, unit), decimal(t.actual, 1, unit));
        }
        ui.add(box, ui.note("按起点时间列出最近 " + Math.min(3,n) + " 组"), 8);
    }
}
