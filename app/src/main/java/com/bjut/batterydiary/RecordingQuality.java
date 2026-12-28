package com.bjut.batterydiary;

import android.provider.Settings;
import android.content.Context;
import java.util.ArrayList;
import java.util.List;

import static com.bjut.batterydiary.Analysis.*;

/** 单日记录质量。按保存顺序而非时间排序，和 UsageReport 使用相同的区间裁剪规则。 */
final class RecordingQuality {
    // 存在 reading 同一行，不需要第二次写库。旧日记和 BDJ 备份没有这些证据，用 null 表示未知。
    static final int NONE = 0, MANUAL = 1, FINISHED = 2, RESTART = 3, RESUME = 4, WRITE_ERROR = 5;
    static final class Trace {
        final boolean automatic;
        final int boot, marker;
        final long asleep;
        Trace(boolean automatic, int boot, int marker, long asleep) {
            this.automatic = automatic;
            this.boot = boot;
            this.marker = marker;
            this.asleep = asleep;
        }
    }

    static int bootCount(Context app) {
        try { return Settings.Global.getInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, -1); }
        catch (RuntimeException unavailable) { return -1; }
    }

    enum State { NORMAL, DELAY, GAP, BLANK }
    enum Evidence { UNKNOWN, MANUAL_STOP, SERVICE_END, SERVICE_RESTART, RESUMED, REBOOT, WRITE_FAILED, SLEEP }
    static final class Span {
        final long start, asleep;
        long end;
        final State state;
        final Evidence evidence;
        Span(long start, long end, State state, Evidence evidence, long asleep) {
            this.start = start;
            this.end = end;
            this.state = state;
            this.evidence = evidence;
            this.asleep = asleep;
        }
    }
    final UsageReport report;
    final List<Span> spans = new ArrayList<>();
    final List<Span> incidents = new ArrayList<>();
    int saved, automatic, unknown, intervals;
    long intervalSum;

    RecordingQuality(UsageReport.Range day, List<Sample> rows, List<Trace> traces, List<UsageReport.Span> recovered) {
        report = new UsageReport(day, rows, recovered);
        long through = day.from;
        long midnight = day.midnight(day.first.plusDays(1));
        for (int i = 0; i < rows.size(); i++) {
            Sample b = rows.get(i);
            Trace current = traces.get(i);
            if (b.time >= day.from && b.time <= day.to && b.time < midnight) {
                saved++;
                if (current == null) unknown++;
                else if (current.automatic) automatic++;
            }
            if (i == 0) continue;
            Sample a = rows.get(i-1);
            long start = Math.max(through, a.time), end = Math.min(day.to, b.time);
            if (start >= end) continue;
            boolean gap = gap(a, b);
            if (!gap && (!adjacent(a, b) || a.screen == Sample.UNKNOWN)) continue;
            blank(through, start, rows, traces, i-1);
            long ms = b.time - a.time;
            State state = gap ? State.GAP : ms >= DELAYED ? State.DELAY : State.NORMAL;
            // 平均间隔用与本日相交的完整间隔。跨午夜的长间隔不能拆成两次正常采样。
            intervals++;
            intervalSum += ms;
            long sleep = current == null ? -1 : current.asleep;
            boolean slept = state != State.NORMAL && sleep >= MINUTE && sleep <= ms && sleep >= ms / 2;
            add(start, end, state, slept ? Evidence.SLEEP : Evidence.UNKNOWN, sleep);
            through = end;
        }
        blank(through, day.to, rows, traces, rows.size());
    }

    // 停录/重开、旧版本缺状态、首尾没有配对读数的区域都留灰。检查空白内部的分段，
    // 即使连续几次开录都只有一条读数，也不把它们之间的时间算成自动采样中断。
    private int cursor;
    private void blank(long from, long to, List<Sample> rows, List<Trace> traces, int limit) {
        if (to <= from) return;
        for (; cursor < limit; cursor++) {
            Sample a = rows.get(cursor);
            if (a.time >= to) break;
            if (cursor + 1 >= rows.size()) {
                Trace last = traces.get(cursor);
                if (last != null && (last.marker == MANUAL || last.marker == FINISHED)) {
                    add(from, Math.max(from, a.time), State.BLANK, Evidence.UNKNOWN, -1);
                    add(Math.max(from, a.time), to, State.BLANK, reason(last, null), -1);
                    return;
                }
                break;
            }
            Sample b = rows.get(cursor + 1);
            if (b.time <= from || !b.boundary) continue;
            long begin = Math.max(from, a.time), end = Math.min(to, b.time);
            if (begin >= end) continue;
            add(from, begin, State.BLANK, Evidence.UNKNOWN, -1);
            add(begin, end, State.BLANK, reason(traces.get(cursor), traces.get(cursor+1)), -1);
            from = end;
        }
        add(from, to, State.BLANK, Evidence.UNKNOWN, -1);
    }

    private static Evidence reason(Trace left, Trace right) {
        if (left != null && left.marker == MANUAL) return Evidence.MANUAL_STOP;
        if (right != null) {
            if (right.marker == WRITE_ERROR) return Evidence.WRITE_FAILED;
            if (left != null && left.boot >= 0 && right.boot > left.boot) return Evidence.REBOOT;
            if (right.marker == RESTART) return Evidence.SERVICE_RESTART;
            if (right.marker == RESUME) return Evidence.RESUMED;
        }
        if (left != null && left.marker == FINISHED) return Evidence.SERVICE_END;
        return Evidence.UNKNOWN;
    }

    private void add(long start, long end, State state, Evidence reason, long sleep) {
        if (end <= start) return;
        Span last = spans.isEmpty() ? null : spans.get(spans.size()-1);
        if (last != null && state == State.NORMAL && last.state == state && last.end == start) {
            last.end = end;
            return;
        }
        Span span = new Span(start, end, state, reason, sleep);
        spans.add(span);
        if (state == State.DELAY || state == State.GAP || reason != Evidence.UNKNOWN) incidents.add(span);
    }
}
