package com.bjut.batterydiary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Analytics only use observations; never interpolate across sleep or a recording stop. */
final class Analysis {
    static final long MINUTE = 60_000L, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
    static final long MAX_GAP = 15 * MINUTE;
    static final int MIN_SESSIONS = 3;

    static boolean adjacent(Sample a, Sample b) {
        return !b.boundary && b.time > a.time && b.time - a.time <= MAX_GAP;
    }

    static boolean shouldRecord(Sample last, Sample next) {
        return last == null || last.source != next.source || last.level != next.level
                || last.screen != next.screen
                || next.time - last.time >= MINUTE || next.time < last.time;
    }

    static final class Session {
        final List<Sample> samples;
        final Sample first, last;
        final boolean running;

        Session(List<Sample> samples, boolean running) {
            this.samples = samples;
            this.first = samples.get(0);
            this.last = samples.get(samples.size() - 1);
            this.running = running;
        }

        long duration() { return last.time - first.time; }
        int change() { return last.level - first.level; }

        double dischargeRate() {
            if (first.plugged() || duration() < 10 * MINUTE || change() > -2) return Double.NaN;
            return (double) -change() * HOUR / duration();
        }

        // CHARGE_COUNTER is remaining charge, not the full battery capacity.
        double fullCapacity() {
            if (running || !first.plugged() || change() < 20 || duration() < 5 * MINUTE
                    || first.microampHours <= 0 || last.microampHours <= first.microampHours) {
                return Double.NaN;
            }
            double estimate = (last.microampHours - first.microampHours) / (10d * change());
            return estimate >= 500 && estimate <= 30000 ? estimate : Double.NaN;
        }
    }

    /** Newest first, for both the diary and capacity window. Input is ordered by recording. */
    static List<Session> sessions(List<Sample> samples, boolean recording, long now) {
        List<Session> result = new ArrayList<>();
        int end = samples.size();
        for (int i = end - 1; i >= 0; --i) {
            if (i != 0 && adjacent(samples.get(i - 1), samples.get(i))
                    && samples.get(i - 1).plugged() == samples.get(i).plugged()) continue;
            long age = now - samples.get(end - 1).time;
            boolean live = recording && end == samples.size() && age >= 0 && age <= MAX_GAP;
            result.add(new Session(samples.subList(i, end), live));
            end = i;
        }
        return result;
    }

    static final class Capacity {
        final int count;
        final double mah;

        Capacity(List<Session> history) {
            List<Double> values = new ArrayList<>();
            for (Session s : history) {
                double value = s.fullCapacity();
                if (Double.isFinite(value)) values.add(value);
                if (values.size() == 10) break;
            }
            count = values.size();
            Collections.sort(values);
            mah = count < MIN_SESSIONS ? Double.NaN
                    : (values.get((count - 1) / 2) + values.get(count / 2)) / 2;
        }

        double percent(int designMah) {
            return designMah > 0 ? mah * 100 / designMah : Double.NaN;
        }
    }

    static long remainingTime(Session latest, Sample live) {
        if (latest == null || !latest.running || live.plugged() || latest.first.plugged()) return -1;
        // Bound the estimate to recent use instead of averaging in yesterday's idle time.
        int start = 0;
        while (start < latest.samples.size() - 1
                && latest.samples.get(start).time < latest.last.time - 3 * HOUR) start++;
        Session recent = new Session(latest.samples.subList(start, latest.samples.size()), true);
        double rate = recent.dischargeRate();
        return Double.isFinite(rate) ? Math.round(live.level * HOUR / rate) : -1;
    }

    /** Once per plug-in, even if the level drops or the user edits the target. */
    static final class Alert {
        private boolean sent;
        boolean update(Sample s, boolean enabled, int target) {
            if (!s.plugged()) sent = false;
            if (!enabled || sent || !s.plugged() || s.level < target) return false;
            sent = true;
            return true;
        }
    }
}
