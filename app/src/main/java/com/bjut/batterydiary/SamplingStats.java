package com.bjut.batterydiary;

import static com.bjut.batterydiary.Ui.date;
import static com.bjut.batterydiary.Ui.time;

/** One service lifetime, in memory only. A UI checkpoint must not hide a delayed background tick. */
final class SamplingStats {
    private long first, last, elapsed, uptime, automatic, delayStart, delayEnd, interval, asleep;
    private String startedBy, trigger, resumedBy;
    volatile int invalid;
    // The journal worker reports the reading insert separately from the later usage processing.
    volatile long savedAt, failedAt;

    synchronized boolean due(long realtime) {
        return last == 0 || realtime - elapsed >= Analysis.MINUTE;
    }

    synchronized void record(long now, long realtime, long awake, String source, boolean checkpoint) {
        if (first == 0) {
            first = now;
            startedBy = source;
        }
        long delta = realtime - elapsed;
        if (last != 0 && delta >= 3 * Analysis.MINUTE) {
            delayStart = last;
            delayEnd = now;
            interval = delta;
            asleep = Math.max(0, Math.min(delta, delta - (awake - uptime)));
            resumedBy = source;
        }
        last = now;
        elapsed = realtime;
        uptime = awake;
        if (!checkpoint) {
            automatic = now;
            trigger = source;
        }
    }

    private String stamp(long when) { return when == 0 ? "暂无" : date(when, "M/d HH:mm:ss"); }

    synchronized String summary() {
        String result = "本次首次采样：" + stamp(first) + (startedBy == null ? "" : " · " + startedBy)
                + "\n最近自动采样：" + stamp(automatic) + (trigger == null ? "" : " · " + trigger)
                + "\n最近读取：" + stamp(last) + "\n最近写入：" + stamp(savedAt);
        if (invalid != 0) result += "\n未取得有效读数：" + invalid + " 次";
        if (failedAt != 0) result += "\n最近写入失败：" + stamp(failedAt);
        if (delayStart != 0) {
            result += "\n最近一次间隔 ≥ 3 分钟：" + stamp(delayStart) + " – " + stamp(delayEnd)
                    + "（" + resumedBy + "）\n间隔 " + time(interval) + "，其中系统深度休眠约 " + time(asleep);
        }
        return result;
    }
}
