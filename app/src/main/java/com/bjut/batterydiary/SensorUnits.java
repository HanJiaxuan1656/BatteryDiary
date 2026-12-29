package com.bjut.batterydiary;

import java.util.ArrayList;
import java.util.List;

import static com.bjut.batterydiary.Analysis.*;

/** 只给查询快照附加单位证据，不改库中的整数，也不把推测单位写回备份。 */
final class SensorUnits {
    enum Status {
        STANDARD, INFERRED, UNKNOWN, MISSING;
        double convert(int raw) {
            return this == STANDARD ? raw / 1000d : this == INFERRED ? raw : Double.NaN;
        }
    }

    static final SensorUnits NONE = new SensorUnits(0, 0, 0, 0, 0);
    private final int inferredCounters, standardCounters, milliVotes, microVotes;

    private final double capacitySum;

    private SensorUnits(int milli, int micro, int ma, int ua, double capacitySum) {
        this.capacitySum = capacitySum;
        inferredCounters = milli;
        standardCounters = micro;
        milliVotes = ma;
        microVotes = ua;
    }

    // 低电量时标准电荷也可能很小。只在有足够电量时检查明显低于容量下限的读数。
    private static boolean small(Sample s) {
        return s.microampHours > 0 && s.level >= 5
                && s.microampHours * 100L < 500_000L * (s.level - 4);
    }

    static boolean mixedCounters(Session session) {
        boolean tiny = false, large = false;
        for (Sample s : session.samples) {
            if (s.microampHours <= 0) continue;
            tiny |= small(s);
            large |= s.microampHours > 30_000 && !small(s);
        }
        return tiny && large;
    }

    Status charge(Sample s) {
        if (s.microampHours <= 0) return Status.MISSING;
        if (inferredCounters > 0 && s.microampHours <= 30_000) {
            // 逐点核对，避免把同一段中的异常小值或计量跳变也按 mAh 显示。
            double level = 100d * s.microampHours * inferredCounters / capacitySum;
            if (standardCounters > 0 || Math.abs(level - s.level) > 5) return Status.UNKNOWN;
            return Status.INFERRED;
        }
        return small(s) ? Status.UNKNOWN : Status.STANDARD;
    }

    Status current(Sample s) {
        if (s.microamps == Sample.NA) return Status.MISSING;
        if (Math.abs((long) s.microamps) > 30_000) return Status.STANDARD;
        if (milliVotes > 0) {
            if (microVotes > 0 || milliVotes < 2) return Status.UNKNOWN;
            return Status.INFERRED;
        }
        if (microVotes == 0 && (small(s) || inferredCounters > 0)) return Status.UNKNOWN;
        return Status.STANDARD;
    }

    // 电流和电荷可能只错一项。用多次接电的有符号积分核对量级，不能用单个小电流推断。
    private static int currentVote(Session s, double gainMah) {
        if (s.samples.size() < 3) return 0;
        double sum = 0;
        boolean large = false;
        Sample prev = s.first;
        for (Sample p : s.samples) {
            if (p.microamps == Sample.NA || p.time - prev.time > 5 * MINUTE) return 0;
            large |= Math.abs((long) p.microamps) > 30_000;
            sum += (prev.microamps + (double) p.microamps) * .5 * (p.time - prev.time) / HOUR;
            prev = p;
        }
        double ratio = sum / gainMah;
        if (!large && ratio >= .5 && ratio <= 2) return 1;
        if (ratio >= 500 && ratio <= 2000) return -1;
        return 0;
    }

    private static final class Evidence {
        final long first, last;
        final boolean milli;
        final double capacity;
        final int vote;
        Evidence(ChargeRecord charge) {
            Session s = charge.session;
            capacity = charge.mah;
            first = s.first.time;
            last = s.last.time;
            milli = charge.status == ChargeRecord.Status.INFERRED_MAH;
            vote = currentVote(s, charge.mah * s.change() / 100);
        }
    }

    // 两侧各取一天内完整的充电段。先在后台判断，最后再裁剪到用户选择的趋势窗口。
    static List<Sample> resolve(List<Sample> raw, int design) {
        List<Sample> out = new ArrayList<>(raw.size());
        for (int first = 0; first < raw.size();) {
            int end = first + 1;
            while (end < raw.size() && adjacent(raw.get(end-1), raw.get(end))) end++;
            resolveBlock(raw.subList(first, end), design, out);
            first = end;
        }
        return out;
    }

    private static void resolveBlock(List<Sample> rows, int design, List<Sample> out) {
        List<Evidence> evidence = new ArrayList<>();
        for (int i = 0; i < rows.size();) {
            if (!rows.get(i).plugged()) { i++; continue; }
            int start = i++;
            while (i < rows.size() && rows.get(i).plugged()) i++;
            // 未观察到拔线时不把正在进行的片段当作已核实的单位证据。
            if (i == rows.size()) break;
            ChargeRecord c = new ChargeRecord(new Session(rows.subList(start, i), false), design);
            if (Double.isFinite(c.mah)) evidence.add(new Evidence(c));
        }
        int left = 0, right = 0;
        SensorUnits units = NONE;
        for (Sample s : rows) {
            while (right < evidence.size() && evidence.get(right).last <= s.time + DAY)
                units = units.adjust(evidence.get(right++), 1);
            while (left < right && evidence.get(left).first < s.time - DAY)
                units = units.adjust(evidence.get(left++), -1);
            out.add(s.withUnits(units));
        }
    }

    private SensorUnits adjust(Evidence e, int delta) {
        return new SensorUnits(inferredCounters + (e.milli ? delta : 0),
                standardCounters + (e.milli ? 0 : delta),
                milliVotes + (e.vote == 1 ? delta : 0), microVotes + (e.vote == -1 ? delta : 0),
                capacitySum + (e.milli ? delta * e.capacity : 0));
    }
}
