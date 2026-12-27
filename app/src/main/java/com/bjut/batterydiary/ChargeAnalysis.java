package com.bjut.batterydiary;

import java.util.Arrays;
import java.util.List;

import static com.bjut.batterydiary.Analysis.*;

/** 从已有电量百分比计算，不依赖厂商的电流符号、电荷单位，也不增加采样。 */
final class ChargeAnalysis {
    private static final long SPEED_WINDOW = 5 * MINUTE;

    /** 上次观察到满电拔线之后的整机用电；没有满电记录时，可单独展示一次普通充电后的数据。 */
    static final class Cycle {
        final Sample start, end;
        final boolean fromFull;
        long onBattery, unlocked, plugged, missing, unknownScreen;
        int drop;

        private Cycle(List<Sample> rows, int first, boolean fromFull) {
            this.fromFull = fromFull;
            start = rows.get(first);
            end = rows.get(rows.size()-1);
            for (int i = first + 1; i < rows.size(); i++) {
                Sample a = rows.get(i-1), b = rows.get(i);
                long ms = b.time - a.time;
                // 停录和长缺口都保留为空白，不能把首尾电量差当成实际掉电。
                if (!adjacent(a, b)) { missing += ms; continue; }
                if (a.plugged()) { plugged += ms; continue; }
                onBattery += ms;
                if (a.screen == Sample.UNLOCKED) unlocked += ms;
                if (a.screen == Sample.UNKNOWN) unknownScreen += ms;
                drop += Math.max(0, a.level - b.level);
            }
        }
    }

    static Cycle latestCycle(List<Sample> rows) {
        int unplug = -1, partial = -1;
        for (int i = rows.size()-1; i >= 0; i--) {
            Sample a = rows.get(i);
            if (i + 1 < rows.size()) {
                Sample b = rows.get(i+1);
                if (b.time < a.time) break; // 时钟回拨，不能将两侧时段重复累计。
                if (!a.plugged() || !adjacent(a, b)) unplug = -1;
                else if (!b.plugged()) unplug = i + 1;
            }
            if (!a.plugged()) continue;
            // 充满后仍插着电源，电量可能先回落到 99%。只要到拔线一直有连续的接电记录，
            // 就从实际拔线时开始统计。若满电后尚未拔线或中途断采，不沿用更早的周期。
            if (a.level == 100) {
                if (unplug > 0) return new Cycle(rows, unplug, true);
                break;
            }
            // 使用充电保护、长期只充到 80% 的手机也能看数据。必须观测到接电期间电量
            // 确实上升，避免把充电协议协商时几毫秒的 USB 插拔当作一轮充电。
            if (partial < 0 && unplug > 0 && a.level < rows.get(unplug-1).level) {
                partial = unplug;
            }
        }
        return partial < 0 ? null : new Cycle(rows, partial, false);
    }

    private static boolean sameSource(Sample a, Sample b) {
        return b.plugged() && a.source == b.source && adjacent(a, b);
    }

    /** 接电净增速，单位为百分点/分钟。每个结果对应原始采样点，NaN 表示曲线断开。 */
    static double[] speeds(List<Sample> rows) {
        double[] values = new double[rows.size()];
        Arrays.fill(values, Double.NaN);
        // 滑动时间窗，避免电量整数跳变、插拔瞬间的密集广播产生虚高的瞬时速度。
        int first = 0;
        for (int i = 1; i < rows.size(); i++) {
            Sample b = rows.get(i);
            if (!sameSource(rows.get(i-1), b)) { first = i; continue; }
            while (first < i && b.time - rows.get(first).time > SPEED_WINDOW) first++;
            Sample a = rows.get(first);
            long ms = b.time - a.time;
            if (ms >= 3 * MINUTE) values[i] = (b.level - a.level) * (double) MINUTE / ms;
        }
        return values;
    }

    static double average(Session s) {
        return s.first.plugged() && s.duration() >= 3 * MINUTE
                ? s.change() * (double) MINUTE / s.duration() : Double.NaN;
    }

    /** 系统只返回时间；本地估算额外保留实际观察时长和涨幅，供概览解释同一个结果。 */
    static final class Forecast {
        static final Forecast UNAVAILABLE = new Forecast(-1, 0, 0);
        final long remaining, observed;
        final int gain;
        Forecast(long remaining, long observed, int gain) {
            this.remaining = remaining;
            this.observed = observed;
            this.gain = gain;
        }
        boolean system() { return remaining > 0 && observed == 0; }
    }

    /** 仅在系统未给出剩余时间时使用。调用方还需确认此刻系统报告正在充电。 */
    static Forecast forecast(Session s, Sample live) {
        if (s == null || !s.running || !live.plugged() || live.level >= 100
                || live.source != s.last.source || live.level != s.last.level
                || live.time < s.last.time || live.time - s.last.time >= DELAYED) return Forecast.UNAVAILABLE;
        int last = s.samples.size() - 1, first = last;
        long lastGain = -1;
        // 最多使用当前电源最近 15 分钟。降电、长间隔或换电源后重新积累证据。
        while (first > 0) {
            Sample a = s.samples.get(first-1), b = s.samples.get(first);
            if (!sameSource(a, b) || live.time - a.time > MAX_GAP || b.level < a.level) break;
            if (lastGain < 0 && b.level > a.level) lastGain = b.time;
            first--;
        }
        Sample start = s.samples.get(first);
        long ms = s.last.time - start.time;
        int gain = s.last.level - start.level;
        if (last-first < 2 || ms < 5 * MINUTE || gain < 2 || live.time - lastGain >= 5 * MINUTE) return Forecast.UNAVAILABLE;
        long estimate = Math.round(ms * (100d - live.level) / gain);
        return estimate > 0 && estimate <= DAY ? new Forecast(estimate, ms, gain) : Forecast.UNAVAILABLE;
    }
}
