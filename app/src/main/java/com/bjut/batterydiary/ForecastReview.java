package com.bjut.batterydiary;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.bjut.batterydiary.Analysis.*;

/** 在本机重放历史，不保存预测快照，不安排未来的采样或闹钟。 */
final class ForecastReview {
    static final class Trial {
        final long start, end;
        final int level;
        final double predicted, actual;
        Trial(Sample a, Sample b, double predicted, double actual) {
            start = a.time;
            end = b.time;
            level = a.level;
            this.predicted = predicted;
            this.actual = actual;
        }
        // 对剩余电量做回测时，调整的是预计掉电量，而不是电池里已经剩下的电量。
        double error(double factor) {
            double estimate = Math.max(0, level - (level - predicted) * factor);
            return Math.abs(estimate - actual);
        }
    }
    static final class Score {
        final List<Trial> trials = new ArrayList<>();
        double meanError() {
            double sum = 0;
            for (Trial t : trials) sum += Math.abs(t.predicted - t.actual);
            return trials.isEmpty() ? Double.NaN : sum / trials.size();
        }
    }
    final Score hour = new Score(), twoHours = new Score(), full = new Score();
    final long asOf;
    final double factor;

    ForecastReview(List<Sample> rows, long asOf) {
        this.asOf = asOf;
        // 时钟回拨后用最后一批单调递增的读数，防止同一小时被拿来重复验证。
        int first = 0;
        for (int i = 1; i < rows.size(); i++) {
            if (rows.get(i).time < rows.get(i-1).time) first = i;
        }
        for (int i = first + 1; i <= rows.size(); i++) {
            if (i < rows.size()) {
                Sample a = rows.get(i-1), b = rows.get(i);
                if (adjacent(a, b) && b.source == a.source
                        && (b.plugged() ? b.level >= a.level : b.level <= a.level)) continue;
            }
            if (i - first >= 3) {
                List<Sample> run = rows.subList(first, i);
                if (run.get(0).plugged()) charge(run); else discharge(run);
            }
            first = i;
        }
        factor = calibration(hour.trials);
    }

    private void discharge(List<Sample> run) {
        int last = run.size()-1;
        // 整段都没有足够的下降时，跳过所有滑窗，尤其是夜间密集但电量不变的样本。
        if (run.get(0).level - run.get(last).level < RuntimeForecast.MIN_DROP) return;
        long next = run.get(0).time + 10 * MINUTE;
        for (int i = 1; i < last; i++) {
            Sample a = run.get(i);
            if (a.time + HOUR > run.get(last).time) break;
            if (a.time < next || a.level == 0) continue;
            // 预测输入严格截到起点。每小时最多一个起点；未达标时每五分钟再尝试，
            // 避免高频广播和长时间不掉电时反复对同一批历史做回看。
            RuntimeForecast.Evidence mixed = new RuntimeForecast(new Session(run.subList(0, i+1), true)).mixed;
            if (!mixed.sufficient()) { next = a.time + 5 * MINUTE; continue; }
            next = a.time + HOUR;
            int target = 1;
            for (int j = i+1; j <= last && target <= 2; j++) {
                Sample b = run.get(j);
                long late = b.time - a.time - target * HOUR;
                if (late < 0) continue;
                if (late <= 2 * MINUTE) {
                    double expected = Math.max(0, a.level - mixed.rate() * target);
                    (target == 1 ? hour : twoHours).trials.add(new Trial(a, b, expected, b.level));
                }
                target++;
            }
        }
    }

    private void charge(List<Sample> run) {
        int end = run.size()-1;
        if (run.get(end).level != 100) return;
        // 每个充满过程只取一次，且取首次观察到 100% 而非拔线。系统没有存储
        // 当年的预计时间或暂停状态，故只评估本地算法，不代表 Android 当时的显示值。
        while (end > 0 && run.get(end-1).level == 100) end--;
        if (end < 3 || run.get(end).time - run.get(end-1).time >= DELAYED) return;
        long next = run.get(0).time + 5 * MINUTE;
        for (int i = 2; i < end; i++) {
            Sample a = run.get(i);
            if (a.time < next) continue;
            ChargeAnalysis.Forecast f = ChargeAnalysis.forecast(new Session(run.subList(0, i+1), true), a);
            if (f.remaining > 0) {
                Sample b = run.get(end);
                full.trials.add(new Trial(a, b, f.remaining / (double) MINUTE, (b.time-a.time) / (double) MINUTE));
                return;
            }
            next = a.time + MINUTE;
        }
    }

    // 只校准近期混合用法。保持最近至少三次作为后验验证，不能用它们拟合系数。
    // 亮屏、息屏的独立场景和系统充电预估不套用混合用法的偏差。
    static double calibration(List<Trial> trials) {
        int n = trials.size();
        if (n < 8 || trials.get(n-1).start - trials.get(0).start < 2 * DAY) return 1;
        int split = n - Math.max(3, n / 3);
        double[] ratios = new double[split];
        int count = 0;
        for (int i = 0; i < split; i++) {
            Trial t = trials.get(i);
            double expected = t.level - t.predicted;
            if (expected >= 2 && t.predicted > 0 && t.end <= trials.get(split).start) {
                ratios[count++] = (t.level - t.actual) / expected;
            }
        }
        if (count < 5) return 1;
        Arrays.sort(ratios, 0, count);
        double median = (ratios[(count-1)/2] + ratios[count/2]) / 2;
        double candidate = Math.max(.85, Math.min(1.15, median));
        double raw = 0, adjusted = 0;
        for (int i = split; i < n; i++) {
            Trial t = trials.get(i);
            raw += t.error(1);
            adjusted += t.error(candidate);
        }
        return adjusted < raw * .95 ? candidate : 1;
    }
}
