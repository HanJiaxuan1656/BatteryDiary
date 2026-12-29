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
    long beforeFirst, afterLast;
    long intervalSum;

    RecordingQuality(UsageReport.Range day, List<Sample> rows, List<Trace> traces, List<UsageReport.Span> recovered) {
        report = new UsageReport(day, rows, recovered);
        long through = day.from;
        if (!rows.isEmpty()) {
            beforeFirst = Math.max(0, Math.min(day.to, rows.get(0).time) - day.from);
            afterLast = Math.max(0, day.to - Math.max(day.from, rows.get(rows.size()-1).time));
        }
        for (int i = 0; i < rows.size(); i++) {
            Sample b = rows.get(i);
            Trace current = traces.get(i);
            if (day.containsSample(b.time)) {
                saved++;
                if (current == null) unknown++;
                else if (current.automatic) automatic++;
            }
            if (i == 0) continue;
            Sample a = rows.get(i-1);
            long start = Math.max(through, a.time), end = Math.min(day.to, b.time);
            if (start >= end) continue;
            boolean gap = gap(a, b);
            if (!b.boundary && !gap && (!adjacent(a, b) || a.screen == Sample.UNKNOWN)) continue;
            add(through, start, State.BLANK, Evidence.UNKNOWN, -1);
            // 记录边界即使只有几毫秒或没有停录证据，也要单独显示，不计入自动采样中断。
            if (b.boundary) {
                add(start, end, State.BLANK, reason(traces.get(i-1), current), -1, true);
                through = end;
                continue;
            }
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
        int last = rows.size()-1;
        if (last >= 0 && rows.get(last).time < day.to) {
            long since = Math.max(through, rows.get(last).time);
            add(through, since, State.BLANK, Evidence.UNKNOWN, -1);
            add(since, day.to, State.BLANK, reason(traces.get(last), null), -1);
        } else add(through, day.to, State.BLANK, Evidence.UNKNOWN, -1);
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
        add(start, end, state, reason, sleep, false);
    }

    private void add(long start, long end, State state, Evidence reason, long sleep, boolean boundary) {
        if (end <= start) return;
        Span last = spans.isEmpty() ? null : spans.get(spans.size()-1);
        if (last != null && state == State.NORMAL && last.state == state && last.end == start) {
            last.end = end;
            return;
        }
        Span span = new Span(start, end, state, reason, sleep);
        spans.add(span);
        if (boundary || state == State.DELAY || state == State.GAP || reason != Evidence.UNKNOWN) incidents.add(span);
    }
}
