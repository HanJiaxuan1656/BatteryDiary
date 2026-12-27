package com.bjut.batterydiary;

import java.util.Arrays;
import java.util.List;

import static com.bjut.batterydiary.UsageReport.Range;

/** 以时段结束日期归属每一晚。所有对照晚都按同一套本地钟点重算。 */
final class StandbyReport {
    static final int HISTORY = 7, MIN_NIGHTS = 3, MIN_HOURS = 3, MIN_COVERAGE = 80;
    static final double MIN_INCREASE = .5, MIN_RATIO = 1.5;
    enum Status { NOT_STARTED, NO_DATA, ONGOING, LOW_COVERAGE, SHORT, LEARNING, USUAL, ELEVATED }

    final UsageReport[] nights; // 第 0 个是所选夜晚，随后按时间倒序。
    final int validNights;
    final double baseline;
    final Status status;

    StandbyReport(Range day, List<Sample> samples) {
        Range[] windows = new Range[HISTORY + 1];
        for (int i = 0; i < windows.length; i++) windows[i] = day.night(i);
        nights = UsageReport.summaries(windows, samples);
        double[] rates = new double[HISTORY];
        int count = 0;
        for (int i = 1; i < nights.length; i++) {
            if (eligible(nights[i])) rates[count++] = nights[i].total.offRate();
        }
        validNights = count;
        Arrays.sort(rates, 0, count);
        // 不把待判断的这一晚计入基线；少数极端夜晚不应抬高整周的参照值。
        baseline = count < MIN_NIGHTS ? Double.NaN : (rates[(count-1)/2] + rates[count/2]) / 2;
        UsageReport current = nights[0];
        double rate = current.total.offRate();
        if (day.to < day.nightStart(0)) status = Status.NOT_STARTED;
        else if (current.recordingTime() == 0) status = Status.NO_DATA;
        else if (day.to < day.nightEnd(0)) status = Status.ONGOING;
        else if (current.coverage() < MIN_COVERAGE) status = Status.LOW_COVERAGE;
        else if (!eligible(current)) status = Status.SHORT;
        else if (count < MIN_NIGHTS) status = Status.LEARNING;
        // 电量以整数上报，不能仅凭相对涨幅把接近零的微小变化说成异常。
        // 分摊到多个采样区间再求和会产生浮点尾差，恰好达到门槛也应算达标。
        else if (rate + 1e-9 >= Math.max(baseline + MIN_INCREASE, baseline * MIN_RATIO)) status = Status.ELEVATED;
        else status = Status.USUAL;
    }

    // 所选夜晚没有记录时，仍可回看此前的记录。首次安装时不展示空白卡片。
    boolean hasHistory() {
        for (UsageReport night : nights) if (night.recordingTime() > 0) return true;
        return false;
    }

    static boolean eligible(UsageReport night) {
        return night.coverage() >= MIN_COVERAGE && night.total.offBattery >= MIN_HOURS * Analysis.HOUR;
    }
}
