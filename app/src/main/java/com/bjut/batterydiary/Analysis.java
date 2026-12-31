package com.bjut.batterydiary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Analytics only use observations; never interpolate across sleep or a recording stop. */
final class Analysis {
    static final long MINUTE = 60_000L, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
    static final long DELAYED = 3 * MINUTE, MAX_GAP = 15 * MINUTE;
    static final int MIN_SESSIONS = 3;
    static final int CHARGE_MINUTES = 5, CHARGE_GAIN = 20;

    static boolean adjacent(Sample a, Sample b) {
        return !b.boundary && b.time > a.time && b.time - a.time <= MAX_GAP;
    }

    static boolean gap(Sample a, Sample b) {
        return !b.boundary && a.screen != Sample.UNKNOWN && b.screen != Sample.UNKNOWN
                && b.time - a.time > MAX_GAP;
    }

    static boolean shouldRecord(Sample last, Sample next) {
        return shouldRecord(last, next.time, next.level, next.source, next.screen);
    }

    static boolean shouldRecord(Sample last, long time, int level, int source, int screen) {
        return last == null || last.source != source || last.level != level || last.screen != screen
                || time - last.time >= MINUTE || time < last.time;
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

        // 没有设计容量可核对时，只接受 Android 规定的 µAh 单位。
        double fullCapacity() { return new ChargeRecord(this, 0).mah; }
    }

    // 仅用于核对已填写的设计容量和电荷量级，并不是判断电池是否损坏的标准。
    private static boolean matchesDesign(double mah, int design) {
        return mah >= design * .5 && mah <= design * 1.2;
    }

    /** 有充电记录不等于能估算满充容量。健康页和日记详情共用同一套判定。 */
    static final class ChargeRecord {
        enum Status { ACTIVE, TOO_SHORT, LOW_GAIN, NO_COUNTER, FLAT_COUNTER, OUTLIER,
            NEED_DESIGN, DESIGN_MISMATCH, STANDARD, INFERRED_MAH }

        final Session session;
        final Status status;
        final double mah;

        ChargeRecord(Session s, int design) {
            session = s;
            int start = s.first.microampHours, end = s.last.microampHours;
            double value = Double.NaN;
            if (s.running) status = Status.ACTIVE;
            else if (!s.first.plugged() || s.duration() < CHARGE_MINUTES * MINUTE) status = Status.TOO_SHORT;
            else if (s.change() < CHARGE_GAIN) status = Status.LOW_GAIN;
            else if (start <= 0 || end <= 0) status = Status.NO_COUNTER;
            else if (end <= start) status = Status.FLAT_COUNTER;
            else {
                // CHARGE_COUNTER 是剩余电荷。按百分比增量外推满充电荷，标准 µAh 要除以 1000。
                double raw = (end - start) * 100d / s.change();
                if (inRange(raw / 1000) && !SensorUnits.mixedCounters(s)) {
                    value = raw / 1000;
                    status = Status.STANDARD;
                } else if (!inRange(raw) || !tracksLevel(s, raw)) status = Status.OUTLIER;
                else if (design <= 0) status = Status.NEED_DESIGN;
                // 个别系统疑似直接返回 mAh。设计容量仅用于排除不可信的量级，不能当作实测值。
                else if (!matchesDesign(raw, design)) status = Status.DESIGN_MISMATCH;
                else {
                    value = raw;
                    status = Status.INFERRED_MAH;
                }
            }
            mah = value;
        }

        private static boolean inRange(double mah) { return mah >= 500 && mah <= 30000; }

        private static boolean tracksLevel(Session s, double capacity) {
            // 仅有首尾两点无法验证单位。要求至少一个远离两端的中间电量，且整段电荷
            // 反推的电量与系统百分比相差不超过 5 个百分点。缺读数、混合单位均不换算。
            boolean middle = false;
            for (Sample p : s.samples) {
                if (p.microampHours <= 0 || Math.abs(p.microampHours * 100d / capacity - p.level) > 5) return false;
                if (p.level >= s.first.level + 5 && p.level <= s.last.level - 5) middle = true;
            }
            return middle;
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

    // 日记按新到旧排列。只归组被前后采样夹住的单点，保留真实插拔和原始分段。
    static int briefSwitches(List<Session> history, int index) {
        if (index == 0 || index + 1 >= history.size()) return 0;
        Sample next = history.get(index-1).first;
        Sample newest = next;
        int i = index;
        while (i + 1 < history.size()) {
            Session item = history.get(i);
            Sample point = item.first;
            if (item.samples.size() != 1 || item.running || newest.time - point.time > 2_000
                    || !adjacent(point, next) || point.level != next.level || point.plugged() == next.plugged()) break;
            next = point;
            i++;
        }
        Sample before = history.get(i).last;
        return adjacent(before, next) && before.level == next.level && before.plugged() != next.plugged() ? i - index : 0;
    }

    static final class Estimate {
        final long time;
        final double mah;
        Estimate(long time, double mah) { this.time = time; this.mah = mah; }
        double value(int design) { return design > 0 ? mah * 100 / design : mah; }
    }

    static final class Capacity {
        enum Confidence { INSUFFICIENT, CHECK_DESIGN, VARIABLE, INFERRED, PRELIMINARY, CONSISTENT }
        static final int WINDOW = 10, STABLE_COUNT = 5, MAX_SPREAD = 10;
        final int count, inferredCount;
        final double mah, low, high, spread;
        final Confidence confidence;
        final List<Estimate> estimates = new ArrayList<>();
        final List<ChargeRecord> charges = new ArrayList<>();
        boolean needsDesign, inferred;

        Capacity(List<Session> history) { this(history, 0); }

        Capacity(List<Session> history, int design) {
            // 列表保留所有充电片段，包括正在充电、短时补电以及缺少传感器的片段。
            int valid = 0, inferredInWindow = 0;
            for (Session s : history) {
                if (!s.first.plugged()) continue;
                ChargeRecord charge = new ChargeRecord(s, design);
                charges.add(charge);
                needsDesign |= charge.status == ChargeRecord.Status.NEED_DESIGN;
                inferred |= charge.status == ChargeRecord.Status.INFERRED_MAH;
                // 倒序只检查最近的达标记录，避免把历史上用过的推测单位误算进当前窗口。
                if (valid < WINDOW && Double.isFinite(charge.mah)) {
                    valid++;
                    if (charge.status == ChargeRecord.Status.INFERRED_MAH) inferredInWindow++;
                }
            }
            // Oldest first. Each point uses only the valid sessions known at that time.
            List<Double> window = new ArrayList<>(WINDOW);
            for (int i = charges.size()-1; i >= 0; i--) {
                ChargeRecord charge = charges.get(i);
                double value = charge.mah;
                if (!Double.isFinite(value)) continue;
                if (window.size() == WINDOW) window.remove(0);
                window.add(value);
                int size = window.size();
                if (size < MIN_SESSIONS) continue;
                List<Double> sorted = new ArrayList<>(window);
                Collections.sort(sorted);
                double median = (sorted.get((size-1)/2) + sorted.get(size/2)) / 2;
                estimates.add(new Estimate(charge.session.last.time, median));
            }
            count = window.size();
            mah = estimates.isEmpty() ? Double.NaN : estimates.get(estimates.size()-1).mah;
            inferredCount = inferredInWindow;
            low = count == 0 ? Double.NaN : Collections.min(window);
            high = count == 0 ? Double.NaN : Collections.max(window);
            spread = (high - low) * 100 / mah;
            // 不给出虚构的概率。稳定只代表多次读数接近，不代表系统传感器准确。
            if (count < MIN_SESSIONS) confidence = Confidence.INSUFFICIENT;
            else if (design > 0 && !matchesDesign(mah, design)) confidence = Confidence.CHECK_DESIGN;
            else if (spread > MAX_SPREAD) confidence = Confidence.VARIABLE;
            else if (inferredCount > 0) confidence = Confidence.INFERRED;
            else if (count < STABLE_COUNT) confidence = Confidence.PRELIMINARY;
            else confidence = Confidence.CONSISTENT;
        }

        double percent(int designMah) {
            return designMah > 0 ? mah * 100 / designMah : Double.NaN;
        }
    }

    /** Once per plug-in, even if the level drops or the user edits the target. */
    static final class Alert {
        private boolean sent;
        Alert() { this(false); }
        Alert(boolean sent) { this.sent = sent; }
        void unplug() { sent = false; }
        boolean pending(Sample s, int target) {
            return !sent && s.plugged() && s.level >= target;
        }
        boolean update(Sample s, boolean enabled, int target) {
            if (!s.plugged()) unplug();
            if (!enabled || !pending(s, target)) return false;
            sent = true;
            return true;
        }
    }
}
