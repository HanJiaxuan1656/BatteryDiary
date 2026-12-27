package com.bjut.batterydiary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static com.bjut.batterydiary.Analysis.*;
import static com.bjut.batterydiary.UsageReport.*;

/** 日报中的掉电线索：取真实采样端点，不虚构整点电量，不向应用分配额外掉电。 */
final class DrainPeak {
    static final int LIT_MINUTES = 15, OFF_MINUTES = 30, LIMIT = 3;
    static final int LIT_RATE = 16, OFF_RATE = 4;
    static final double MULTIPLIER = 1.5;
    final Sample start, end;
    final double rate, baseline, threshold;
    App foreground;
    long foregroundTime;

    private DrainPeak(Sample a, Sample b, double rate, double baseline, double threshold) {
        start = a;
        end = b;
        this.rate = rate;
        this.baseline = baseline;
        this.threshold = threshold;
    }

    boolean lit() { return start.screen == Sample.UNLOCKED; }
    int drop() { return start.level - end.level; }

    static List<DrainPeak> find(UsageReport day, List<Sample> rows, double previousLit, double previousOff) {
        List<DrainPeak> peaks = new ArrayList<>();
        long highWater = day.range.from, clusterEnd = Long.MIN_VALUE;
        int first = 0, changes = 0;
        for (int i = 1; i < rows.size(); i++) {
            Sample a = rows.get(i-1), b = rows.get(i);
            boolean lit = a.screen == Sample.UNLOCKED;
            // 每段必须完全落在所选日期。回拨后的重复区间不能再次参与；停录、充电、回升都重置。
            boolean valid = a.time >= highWater && b.time <= day.range.to && adjacent(a, b)
                    && !a.plugged() && !b.plugged() && a.level >= b.level && (lit || a.screen == Sample.OFF);
            highWater = Math.max(highWater, Math.max(a.time, b.time));
            if (!valid || rows.get(first).screen != a.screen) {
                first = valid ? i-1 : i;
                changes = 0;
                clusterEnd = Long.MIN_VALUE;
                if (!valid) continue;
            }
            if (a.level > b.level) changes++;
            // 滑动到仍满足最小时长和两次下降的最近采样点。稀疏时最多放宽到两倍时长，
            // 否则每 15 分钟一条的连续读数只能留下一次下降，永远无法识别亮屏高耗电。
            long minimum = (lit ? LIT_MINUTES : OFF_MINUTES) * MINUTE;
            while (first < i-1 && b.time - rows.get(first+1).time >= minimum) {
                if (rows.get(first).level > rows.get(first+1).level) {
                    if (changes <= 2 && b.time - rows.get(first).time <= 2*minimum) break;
                    changes--;
                }
                first++;
            }
            Sample start = rows.get(first);
            long elapsed = b.time - start.time;
            if (changes < 2 || elapsed < minimum) continue;
            double baseline = lit ? previousLit : previousOff;
            double threshold = lit ? LIT_RATE : OFF_RATE;
            if (Double.isFinite(baseline)) threshold = Math.max(threshold, baseline * MULTIPLIER);
            double rate = (start.level - b.level) * (double) HOUR / elapsed;
            if (rate + 1e-9 < threshold) continue;

            // 一个连续的高耗电过程可能命中几十个相交窗口，只保留其中最快的实际窗口。
            // clusterEnd 是最近命中的终点，不是峰值终点，避免把同一过程拆成多条提示。
            if (start.time > clusterEnd) peaks.add(new DrainPeak(start, b, rate, baseline, threshold));
            else if (rate > peaks.get(peaks.size()-1).rate) {
                peaks.set(peaks.size()-1, new DrainPeak(start, b, rate, baseline, threshold));
            }
            clusterEnd = b.time;
        }
        peaks.sort(Comparator.comparingDouble((DrainPeak p) -> p.rate / p.threshold).reversed());
        if (peaks.size() > LIMIT) peaks.subList(LIMIT, peaks.size()).clear();
        for (DrainPeak peak : peaks) if (peak.lit()) peak.identify(day.apps);
        return peaks;
    }

    private void identify(List<App> apps) {
        // 应用短暂切出可能已合并展示。只取原始前台小段与本窗口的交集，不把切出时间算进去。
        for (App app : apps) {
            long overlap = 0;
            for (Group group : app.groups) {
                if (group.end <= start.time || group.start >= end.time || group.recovered > 0) continue;
                for (Part p : group.parts) if (p.plugged == 0) {
                    overlap += Math.max(0, Math.min(end.time, p.end) - Math.max(start.time, p.start));
                }
            }
            if (overlap > foregroundTime) {
                foreground = app;
                foregroundTime = overlap;
            }
        }
    }
}
