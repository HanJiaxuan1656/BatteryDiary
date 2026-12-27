package com.bjut.batterydiary;

import java.time.LocalTime;

/** 按本地钟点而不是固定毫秒数保存，换时区、跨夏令时都以当地时间为准。 */
final class NightWindow {
    static final NightWindow DEFAULT = new NightWindow(23 * 60, 7 * 60);
    static final int MIN_HOURS = StandbyReport.MIN_HOURS, MAX_HOURS = 12;
    final LocalTime start, end;

    private NightWindow(int from, int to) {
        start = LocalTime.ofSecondOfDay(from * 60L);
        end = LocalTime.ofSecondOfDay(to * 60L);
    }

    static NightWindow ofMinutes(int from, int to) {
        if (from < 0 || from >= 1440 || to < 0 || to >= 1440) return null;
        int minutes = (to - from + 1440) % 1440;
        return minutes >= MIN_HOURS * 60 && minutes <= MAX_HOURS * 60 ? new NightWindow(from, to) : null;
    }

    boolean overnight() { return start.isAfter(end); }
    String label() { return start + " – " + end; }
    String description() { return (overnight() ? "前一天 " : "当天 ") + start + " 至当天 " + end; }
}
