package com.bjut.batterydiary;

import java.util.List;

/** Compare like-for-like unplugged time, not a partial day's loss against seven full days. */
final class DailyReport {
    static final int MIN_DAYS = 3;
    final double previousLit, previousOff;
    final UsageReport.App leadingApp;
    final StandbyReport standby;
    final List<DrainPeak> peaks;

    DailyReport(UsageReport day, List<Sample> samples) {
        standby = new StandbyReport(day.range, samples);
        UsageReport previous = UsageReport.summary(day.range.previousWeek(), samples);
        int litDays = 0, offDays = 0;
        long litTime = 0, offTime = 0;
        double litDrop = 0, offDrop = 0;
        // Each state has its own minimum duration. Weight qualifying days by observed time.
        for (UsageReport.Totals t : previous.days.values()) {
            if (Double.isFinite(t.litRate())) {
                litDays++;
                litTime += t.discharging;
                litDrop += t.litDrop;
            }
            if (Double.isFinite(t.offRate())) {
                offDays++;
                offTime += t.offBattery;
                offDrop += t.offDrop;
            }
        }
        previousLit = litDays >= MIN_DAYS ? litDrop * Analysis.HOUR / litTime : Double.NaN;
        previousOff = offDays >= MIN_DAYS ? offDrop * Analysis.HOUR / offTime : Double.NaN;
        peaks = DrainPeak.find(day, samples, previousLit, previousOff);
        UsageReport.App top = day.apps.isEmpty() ? null : day.apps.get(0);
        leadingApp = top != null && top.drop > 0 ? top : null;
    }
}
