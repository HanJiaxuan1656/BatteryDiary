package com.bjut.batterydiary;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Half-open local calendar ranges. Loss is measured in percentage points of a full battery. */
final class UsageReport {
    static final int DAY = 0, WEEK = 1, MONTH = 2;
    static final int MERGE_MINUTES = 2;
    static final class Range {
        final NightWindow schedule;
        final ZoneId zone;
        final LocalDate first, last;
        final boolean clipped, daily, weekly;
        private final boolean previousWeekAvailable;
        final long from, to;
        Range(LocalDate selected, int period, long now, ZoneId zone) {
            this(selected, period, now, zone, NightWindow.DEFAULT);
        }
        Range(LocalDate selected, int period, long now, ZoneId zone, NightWindow schedule) {
            this.schedule = schedule;
            this.zone = zone;
            daily = period == DAY;
            weekly = period == WEEK;
            LocalDate today = day(now), oldest = today.minusDays(29);
            if (selected == null || selected.isAfter(today)) selected = today;
            if (selected.isBefore(oldest)) selected = oldest;
            LocalDate start = selected, end = selected;
            if (period == WEEK) {
                start = selected.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                end = start.plusDays(6);
            } else if (period == MONTH) {
                start = selected.withDayOfMonth(1);
                end = selected.with(TemporalAdjusters.lastDayOfMonth());
            }
            clipped = start.isBefore(oldest);
            previousWeekAvailable = weekly && !start.minusWeeks(1).isBefore(oldest);
            first = clipped ? oldest : start;
            last = end.isAfter(today) ? today : end;
            from = midnight(first);
            to = Math.min(now, midnight(last.plusDays(1)));
        }
        private Range(long from, long to, Range parent) {
            zone = parent.zone;
            schedule = parent.schedule;
            this.from = from;
            this.to = to;
            first = day(from);
            last = day(Math.max(from, to-1));
            clipped = false;
            daily = weekly = previousWeekAvailable = false;
        }
        // Derive both windows from one snapshot so midnight or a DST shift cannot skew them.
        Range recentDays(int count) {
            return new Range(midnight(last.minusDays(count-1)), to, this);
        }
        Range previousWeek() {
            return new Range(midnight(first.minusDays(7)), from, this);
        }
        // 不能减固定的 168 小时：跨夏令时时上周的同一钟点可能相差 167 或 169 小时。
        // 正在进行的一周只和上周相同星期、相同时刻之前的记录比，不补齐未来几天。
        Range weekBeforeSelection() {
            if (!previousWeekAvailable) return null;
            long end = Instant.ofEpochMilli(to).atZone(zone).minusWeeks(1).toInstant().toEpochMilli();
            return new Range(midnight(first.minusWeeks(1)), end, this);
        }
        Range lastNight() { return night(0); }
        long nightStart(int daysAgo) {
            // 以结束日归档：02:00–08:00 从当天开始，23:00–07:00 才需要向前取一天。
            LocalDate date = last.minusDays(daysAgo + (schedule.overnight() ? 1 : 0));
            return date.atTime(schedule.start).atZone(zone).toInstant().toEpochMilli();
        }
        long nightEnd(int daysAgo) {
            return last.minusDays(daysAgo).atTime(schedule.end).atZone(zone).toInstant().toEpochMilli();
        }
        Range night(int daysAgo) {
            // 今天的时段可能还没开始，此时返回空区间，不读取未来样本。
            long end = Math.min(to, nightEnd(daysAgo));
            return new Range(Math.min(end, nightStart(daysAgo)), end, this);
        }
        LocalDate day(long time) { return Instant.ofEpochMilli(time).atZone(zone).toLocalDate(); }
        boolean containsSample(long time) {
            return time >= from && time <= to && (time != to || time < midnight(last.plusDays(1)));
        }
        long midnight(LocalDate date) { return date.atStartOfDay(zone).toInstant().toEpochMilli(); }
    }

    static final class Span {
        final long start, end;
        final String pkg;
        final boolean recovered;
        Span(long start, long end, String pkg) { this(start, end, pkg, false); }
        Span(long start, long end, String pkg, boolean recovered) {
            this.start = start; this.end = end; this.pkg = pkg; this.recovered = recovered;
        }
    }
    static class Totals {
        static final int MIN_LIT_MINUTES = 10, MIN_OFF_HOURS = 1;
        long covered, unlocked, charging, discharging, offBattery, recovered;
        boolean hasData() { return covered > 0 || recovered > 0; }
        void recover(long ms) {
            unlocked += ms;
            recovered += ms;
        }
        double drop, litDrop, offDrop, lockedDrop;
        void add(Sample a, long ms, double loss) {
            covered += ms;
            drop += loss;
            if (a.screen == Sample.UNLOCKED) {
                unlocked += ms;
                if (a.plugged()) charging += ms;
                else discharging += ms;
                litDrop += loss;
            } else if (a.screen == Sample.OFF) {
                if (!a.plugged()) offBattery += ms;
                offDrop += loss;
            } else lockedDrop += loss;
        }
        double litRate() {
            return discharging >= MIN_LIT_MINUTES * Analysis.MINUTE ? litDrop * Analysis.HOUR / discharging : Double.NaN;
        }
        double offRate() {
            return offBattery >= MIN_OFF_HOURS * Analysis.HOUR ? offDrop * Analysis.HOUR / offBattery : Double.NaN;
        }
    }
    static class Part {
        final long start;
        long end, used, plugged, recovered;
        double drop;
        Part(long start) { this.start = start; }
        void add(long from, long to, boolean charging, double loss, boolean timeOnly) {
            end = to;
            used += to - from;
            if (charging) plugged += to - from;
            if (timeOnly) recovered += to - from;
            drop += loss;
        }
    }
    static final class Group extends Part {
        final List<Part> parts = new ArrayList<>();
        Group(long start) { super(start); }
    }
    static final class App {
        final String pkg;
        String label;
        long used, plugged, recovered;
        double drop;
        final List<Group> groups = new ArrayList<>();
        App(String pkg) { this.pkg = label = pkg; }
        double share(double total) { return total > 0 ? 100 * drop / total : Double.NaN; }
        long measuredDischarge() { return used - plugged - recovered; }
        // 排行与亮屏报告使用相同的最低时长。接电、补录和短暂切出的时间不能稀释掉电率。
        double dischargeRate() {
            long measured = measuredDischarge();
            return measured >= Totals.MIN_LIT_MINUTES * Analysis.MINUTE ? drop * Analysis.HOUR / measured : Double.NaN;
        }
        void add(long from, long to, boolean charging, double loss, long midnight, long session, boolean timeOnly) {
            Group g = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            // 同一应用短暂切出只合并展示。时长和掉电仍逐段累加，不能算上中间的其他应用。
            if (g == null || g.start < midnight || g.start < session || from - g.end > MERGE_MINUTES * Analysis.MINUTE
                    || (g.recovered > 0) != timeOnly) {
                g = new Group(from);
                groups.add(g);
            }
            Part p = g.parts.isEmpty() ? null : g.parts.get(g.parts.size() - 1);
            if (p == null || p.end != from || (p.plugged > 0) != charging) {
                p = new Part(from);
                g.parts.add(p);
            }
            p.add(from, to, charging, loss, timeOnly);
            g.add(from, to, charging, loss, timeOnly);
            used += to - from;
            if (charging) plugged += to - from;
            if (timeOnly) recovered += to - from;
            drop += loss;
        }
    }

    enum Ranking { DROP, TIME, RATE }

    List<App> ranked(Ranking ranking) {
        // 原表按掉电量、时长降序，日报用它确定掉电最多的应用。稳定排序只改变副本的顺序，
        // 并列时保留原顺序；零掉电是有效测量，必须排在无法计算速度的应用之前。
        List<App> result = new ArrayList<>(apps);
        if (ranking == Ranking.TIME) result.sort(Comparator.comparingLong((App a) -> a.used).reversed());
        if (ranking == Ranking.RATE) result.sort(Comparator.comparingDouble((App a) -> {
            double rate = a.dischargeRate();
            return Double.isFinite(rate) ? rate : -1;
        }).reversed());
        return result;
    }

    final Range range;
    final Totals total = new Totals();
    final Map<LocalDate, Totals> days = new LinkedHashMap<>();
    final List<App> apps = new ArrayList<>();
    long identified;
    double attributed;
    int longGaps, gapNetDrop, pendingGaps;
    int lastGapFromLevel, lastGapToLevel;
    long gapDuration, lastGapStart, lastGapEnd, lastSample;
    // Durations, not counts: a burst of duplicate readings cannot dilute a long delay.
    long delayedTime, interruptedTime;
    // 包括与范围部分重叠的间隔。longGaps 只用于首尾都在范围内的电量变化。
    int delays, offBatteryDelays, interruptions, boundaryCount;
    long boundaryTime;
    Sample longestFrom, longestTo;

    double coverage() {
        long elapsed = range.to - range.from;
        return elapsed > 0 ? 100d * total.covered / elapsed : Double.NaN;
    }

    long recordingTime() { return total.covered + interruptedTime; }
    double recordingCoverage() {
        return recordingTime() == 0 ? Double.NaN : 100d * total.covered / recordingTime();
    }

    static UsageReport summary(Range range, List<Sample> samples) {
        return new UsageReport(range, samples, Collections.emptyList());
    }

    // 多晚对照来自同一批采样，只分摊一次掉电。各窗口仍走原来的跨界裁剪和缺口判定。
    static UsageReport[] summaries(Range[] ranges, List<Sample> samples) {
        double[] rates = lossRates(samples);
        UsageReport[] result = new UsageReport[ranges.length];
        // 数据按写入顺序排列。时钟回拨时不能排序，否则会破坏会话边界，沿用完整遍历。
        boolean ordered = true;
        for (int i = 1; i < samples.size(); i++) {
            if (samples.get(i).time < samples.get(i-1).time) { ordered = false; break; }
        }
        for (int i = 0; i < ranges.length; i++) {
            Range r = ranges[i];
            // 每晚只遍历窗口和两端的相邻读数。首尾都在窗口外的长中断也要能被看到。
            int from = ordered ? Math.max(0, lowerBound(samples, r.from) - 1) : 0;
            int to = ordered ? Math.min(samples.size(), lowerBound(samples, r.to) + 1) : samples.size();
            result[i] = new UsageReport(r, samples, Collections.emptyList(), rates, from, to);
        }
        return result;
    }

    private static int lowerBound(List<Sample> rows, long time) {
        int lo = 0, hi = rows.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (rows.get(mid).time < time) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    /** Android typically quantizes battery level to integers. Spread a drop over the
     * preceding plateau, not just the sample where the meter finally changed.
     * Never cross a power, screen or recording boundary, or look back beyond MAX_GAP. */
    private static double[] lossRates(List<Sample> samples) {
        double[] rates = new double[samples.size()];
        for (int i = 1; i < samples.size(); ++i) {
            Sample a = samples.get(i - 1), b = samples.get(i);
            if (a.plugged() || a.screen == Sample.UNKNOWN || a.level <= b.level || !Analysis.adjacent(a, b)) continue;
            int first = i - 1;
            while (first > 0) {
                Sample prev = samples.get(first - 1);
                if (prev.level != a.level || prev.screen != a.screen || prev.plugged()
                        || b.time - prev.time > Analysis.MAX_GAP || !Analysis.adjacent(prev, samples.get(first))) break;
                first--;
            }
            Arrays.fill(rates, first, i, (a.level - b.level) / (double) (b.time - samples.get(first).time));
        }
        return rates;
    }

    /** Both streams are ordered. Split each sample interval at midnight and foreground transitions. */
    UsageReport(Range range, List<Sample> samples, List<Span> spans) {
        this(range, samples, spans, lossRates(samples), 0, samples.size());
    }

    private UsageReport(Range range, List<Sample> samples, List<Span> spans, double[] rates, int fromIndex, int toIndex) {
        this.range = range;
        for (int i = toIndex - 1; i >= fromIndex; i--) {
            long time = samples.get(i).time;
            if (range.containsSample(time)) { lastSample = time; break; }
        }
        Map<String, App> byPackage = new LinkedHashMap<>();
        // Independent cursors prevent a normal span crossing a gap from hiding a recovered one.
        int measuredCursor = 0, recoveredCursor = 0;
        long highWater = range.from, session = range.from;
        LocalDate date = range.first;
        long midnight = range.from, tomorrow = range.midnight(date.plusDays(1));
        for (int i = fromIndex + 1; i < toIndex; ++i) {
            Sample a = samples.get(i - 1), b = samples.get(i);
            long start = Math.max(highWater, a.time), end = Math.min(range.to, b.time);
            if (b.boundary) {
                if (end > start) {
                    boundaryCount++;
                    boundaryTime += end - start;
                    highWater = end;
                }
                session = b.time;
                continue;
            }
            boolean gap = Analysis.gap(a, b);
            if (!gap && (!Analysis.adjacent(a, b) || a.screen == Sample.UNKNOWN)) {
                session = b.time;
                continue;
            }
            if (end <= start) continue;
            // Count only the overlap with this day/night. Classify by the original spacing,
            // even if midnight splits a long interruption into two short pieces.
            if (gap) {
                interruptions++;
                interruptedTime += end - start;
            } else if (b.time - a.time >= Analysis.DELAYED) {
                delays++;
                if (a.screen == Sample.OFF && !a.plugged()) offBatteryDelays++;
                delayedTime += end - start;
            }
            if (longestFrom == null || b.time - a.time > longestTo.time - longestFrom.time) {
                longestFrom = a;
                longestTo = b;
            }
            // Never spread a net meter change across a gap, even when app events survived.
            if (gap && start == a.time && end == b.time) {
                longGaps++;
                gapNetDrop += a.level - b.level;
                gapDuration += end - start;
                lastGapStart = start;
                lastGapEnd = end;
                lastGapFromLevel = a.level;
                lastGapToLevel = b.level;
            }
            if (gap || a.boundary || a.screen != Sample.UNLOCKED) session = start;
            highWater = end;
            double rate = rates[i - 1];
            while (start < end) {
                if (start >= tomorrow) {
                    date = range.day(start);
                    midnight = range.midnight(date);
                    tomorrow = range.midnight(date.plusDays(1));
                }
                long stop = Math.min(end, tomorrow), ms = stop - start;
                if (!gap) {
                    total.add(a, ms, rate * ms);
                    days.computeIfAbsent(date, ignored -> new Totals()).add(a, ms, rate * ms);
                }
                if (gap ? GapRecovery.eligible(a, b) : a.screen == Sample.UNLOCKED) {
                    int cursor = gap ? recoveredCursor : measuredCursor;
                    long pos = start;
                    while (cursor < spans.size() && pos < stop) {
                        Span s = spans.get(cursor);
                        if (s.start >= stop) break;
                        if (s.end <= pos || s.recovered != gap) { cursor++; continue; }
                        pos = Math.max(pos, s.start);
                        long until = Math.min(stop, s.end);
                        if (until > pos) {
                            double loss = gap ? 0 : rate * (until - pos);
                            if (gap) {
                                total.recover(until - pos);
                                days.computeIfAbsent(date, ignored -> new Totals()).recover(until - pos);
                            }
                            byPackage.computeIfAbsent(s.pkg, App::new).add(pos, until, !gap && a.plugged(),
                                    loss, midnight, session, gap);
                            identified += until - pos;
                            attributed += loss;
                            pos = until;
                        }
                        if (s.end <= stop) cursor++;
                    }
                    if (gap) recoveredCursor = cursor;
                    else measuredCursor = cursor;
                }
                start = stop;
            }
        }
        apps.addAll(byPackage.values());
        apps.sort(Comparator.comparingDouble((App a) -> a.drop).thenComparingLong(a -> a.used).reversed());
    }
}
