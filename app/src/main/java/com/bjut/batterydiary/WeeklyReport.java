package com.bjut.batterydiary;

import java.time.LocalDate;
import java.util.List;

import static com.bjut.batterydiary.UsageReport.*;

/** 周报的读数与按日明细共用同一份实际采样。比较时不用补录时长推算掉电。 */
final class WeeklyReport {
    static final int MIN_COVERAGE = 70, MIN_DAYS = 3;
    final UsageReport current, previous;
    final int sampledDays, previousDays;
    final boolean comparable;
    final PairedRates lit, off;

    // 表内是整周读数。趋势另存配对后的两组速率，方便在「对比依据」中核对差值。
    static final class PairedRates {
        final int days;
        final double current, previous;

        PairedRates(int days, double current, double previous) {
            this.days = days;
            this.current = current;
            this.previous = previous;
        }

        double change() { return current - previous; }
    }

    WeeklyReport(UsageReport current, List<Sample> rows) {
        this.current = current;
        Range prior = current.range.weekBeforeSelection();
        previous = prior == null ? null : UsageReport.summary(prior, rows);
        sampledDays = sampledDays(current);
        previousDays = previous == null ? 0 : sampledDays(previous);
        // 本周刚开始、记录稀疏或上一周已超出保留期时，仍可查数值，但不下趋势结论。
        comparable = previous != null && current.coverage() >= MIN_COVERAGE && previous.coverage() >= MIN_COVERAGE
                && sampledDays >= MIN_DAYS && previousDays >= MIN_DAYS;
        lit = pairedRates(true);
        off = pairedRates(false);
    }

    private static int sampledDays(UsageReport report) {
        int days = 0;
        for (Totals t : report.days.values()) if (t.covered > 0) days++;
        return days;
    }

    // 两周同一星期几都达到该状态的最小时长，才视为一个可对照日。
    private PairedRates pairedRates(boolean lit) {
        if (previous == null) return new PairedRates(0, Double.NaN, Double.NaN);
        int paired = 0;
        long aTime = 0, bTime = 0;
        double aDrop = 0, bDrop = 0;
        for (LocalDate date : current.days.keySet()) {
            Totals a = current.days.get(date), b = previous.days.get(date.minusWeeks(1));
            if (b != null && Double.isFinite(lit ? a.litRate() : a.offRate())
                    && Double.isFinite(lit ? b.litRate() : b.offRate())) {
                paired++;
                aTime += lit ? a.discharging : a.offBattery;
                bTime += lit ? b.discharging : b.offBattery;
                aDrop += lit ? a.litDrop : a.offDrop;
                bDrop += lit ? b.litDrop : b.offDrop;
            }
        }
        if (!comparable || paired < MIN_DAYS) return new PairedRates(paired, Double.NaN, Double.NaN);
        return new PairedRates(paired, aDrop * Analysis.HOUR / aTime, bDrop * Analysis.HOUR / bTime);
    }
}
