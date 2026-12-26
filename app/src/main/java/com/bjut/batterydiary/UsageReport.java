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
    static final class Range {
        final ZoneId zone;
        final LocalDate first, last;
        final boolean clipped, daily;
        final long from, to;
        Range(LocalDate selected, int period, long now, ZoneId zone) {
            this.zone = zone;
            daily = period == DAY;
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
            first = clipped ? oldest : start;
            last = end.isAfter(today) ? today : end;
            from = midnight(first);
            to = Math.min(now, midnight(last.plusDays(1)));
        }
        private Range(long from, long to, ZoneId zone) {
            this.zone = zone;
            this.from = from;
            this.to = to;
            first = day(from);
            last = day(Math.max(from, to-1));
            clipped = false;
            daily = false;
        }
        // Derive both windows from one snapshot so midnight or a DST shift cannot skew them.
        Range recentDays(int count) {
            return new Range(midnight(last.minusDays(count-1)), to, zone);
        }
        Range previousWeek() {
            return new Range(midnight(first.minusDays(7)), from, zone);
        }
        Range lastNight() {
            long start = last.minusDays(1).atTime(23, 0).atZone(zone).toInstant().toEpochMilli();
            long end = last.atTime(7, 0).atZone(zone).toInstant().toEpochMilli();
            return new Range(start, Math.min(to, end), zone);
        }
        LocalDate day(long time) { return Instant.ofEpochMilli(time).atZone(zone).toLocalDate(); }
        long midnight(LocalDate date) { return date.atStartOfDay(zone).toInstant().toEpochMilli(); }
    }

    static final class Span {
        final long start, end;
        final String pkg;
        Span(long start, long end, String pkg) { this.start = start; this.end = end; this.pkg = pkg; }
    }
    static class Totals {
        long covered, unlocked, charging, discharging, offBattery;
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
            return discharging >= 10 * Analysis.MINUTE ? litDrop * Analysis.HOUR / discharging : Double.NaN;
        }
        double offRate() {
            return offBattery >= Analysis.HOUR ? offDrop * Analysis.HOUR / offBattery : Double.NaN;
        }
    }
    static class Part {
        final long start;
        long end, used, plugged;
        double drop;
        Part(long start) { this.start = start; }
        void add(long from, long to, boolean charging, double loss) {
            end = to;
            used += to - from;
            if (charging) plugged += to - from;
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
        long used, plugged;
        double drop;
        final List<Group> groups = new ArrayList<>();
        App(String pkg) { this.pkg = label = pkg; }
        double share(double total) { return total > 0 ? 100 * drop / total : Double.NaN; }
        void add(long from, long to, boolean charging, double loss, long midnight, long session) {
            Group g = groups.isEmpty() ? null : groups.get(groups.size() - 1);
            if (g == null || g.start < midnight || g.start < session || from - g.end > Analysis.MINUTE) {
                g = new Group(from);
                groups.add(g);
            }
            Part p = g.parts.isEmpty() ? null : g.parts.get(g.parts.size() - 1);
            if (p == null || p.end != from || (p.plugged > 0) != charging) {
                p = new Part(from);
                g.parts.add(p);
            }
            p.add(from, to, charging, loss);
            g.add(from, to, charging, loss);
            used += to - from;
            if (charging) plugged += to - from;
            drop += loss;
        }
    }

    final Range range;
    final Totals total = new Totals();
    final Map<LocalDate, Totals> days = new LinkedHashMap<>();
    final List<App> apps = new ArrayList<>();
    long identified;
    double attributed;
    int longGaps, gapNetDrop;

    double coverage() {
        long elapsed = range.to - range.from;
        return elapsed > 0 ? 100d * total.covered / elapsed : Double.NaN;
    }

    static UsageReport summary(Range range, List<Sample> samples) {
        return new UsageReport(range, samples, Collections.emptyList());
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
        this.range = range;
        double[] rates = lossRates(samples);
        Map<String, App> byPackage = new LinkedHashMap<>();
        int cursor = 0;
        long highWater = range.from, session = range.from;
        LocalDate date = range.first;
        long midnight = range.from, tomorrow = range.midnight(date.plusDays(1));
        for (int i = 1; i < samples.size(); ++i) {
            Sample a = samples.get(i - 1), b = samples.get(i);
            if (!Analysis.adjacent(a, b) || a.screen == Sample.UNKNOWN) {
                // Endpoints tell us only net change, not what ran, whether it charged,
                // or how a gap straddling a date boundary should be divided.
                if (!b.boundary && a.screen != Sample.UNKNOWN && b.screen != Sample.UNKNOWN
                        && a.time >= highWater && b.time <= range.to && b.time - a.time > Analysis.MAX_GAP) {
                    longGaps++;
                    gapNetDrop += a.level - b.level;
                    highWater = b.time;
                }
                session = b.time;
                continue;
            }
            long start = Math.max(highWater, a.time), end = Math.min(range.to, b.time);
            if (end <= start) continue;
            if (a.boundary || a.screen != Sample.UNLOCKED) session = start;
            highWater = end;
            double rate = rates[i - 1];
            while (start < end) {
                if (start >= tomorrow) {
                    date = range.day(start);
                    midnight = range.midnight(date);
                    tomorrow = range.midnight(date.plusDays(1));
                }
                long stop = Math.min(end, tomorrow), ms = stop - start;
                total.add(a, ms, rate * ms);
                days.computeIfAbsent(date, ignored -> new Totals()).add(a, ms, rate * ms);
                if (a.screen == Sample.UNLOCKED) {
                    long pos = start;
                    while (cursor < spans.size() && pos < stop) {
                        Span s = spans.get(cursor);
                        if (s.start >= stop) break;
                        pos = Math.max(pos, s.start);
                        long until = Math.min(stop, s.end);
                        if (until > pos) {
                            double loss = rate * (until - pos);
                            byPackage.computeIfAbsent(s.pkg, App::new).add(pos, until, a.plugged(), loss, midnight, session);
                            identified += until - pos;
                            attributed += loss;
                            pos = until;
                        }
                        if (s.end <= stop) cursor++;
                    }
                }
                start = stop;
            }
        }
        apps.addAll(byPackage.values());
        apps.sort(Comparator.comparingDouble((App a) -> a.drop).thenComparingLong(a -> a.used).reversed());
    }
}
