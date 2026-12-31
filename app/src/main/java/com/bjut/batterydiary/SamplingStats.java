package com.bjut.batterydiary;

import static com.bjut.batterydiary.Ui.date;
import static com.bjut.batterydiary.Ui.time;

/** One service lifetime, in memory only. A UI checkpoint must not hide a delayed background tick. */
final class SamplingStats {
    static final class Reading {
        final long time, elapsed, uptime;
        final String source;
        final boolean automatic;
        int marker;
        Reading(long time, long elapsed, long uptime, String source, boolean automatic) {
            this.time = time;
            this.elapsed = elapsed;
            this.uptime = uptime;
            this.source = source;
            this.automatic = automatic;
        }
    }
    // 服务启动时只读一次开机计数。比较同一本机日记里的两次启动，不能靠墙钟推断重启。
    int boot = -1;
    int startMarker;
    boolean permissionWatched;
    synchronized RecordingQuality.Trace trace(Reading r) {
        int marker = writeError ? RecordingQuality.WRITE_ERROR
                : r.marker != RecordingQuality.NONE ? r.marker : previousSaved == null ? startMarker : RecordingQuality.NONE;
        long sleep = -1;
        if (previousSaved != null && !writeError) {
            long elapsed = r.elapsed - previousSaved.elapsed;
            // 改过系统时间或时钟不同步时，不把墙钟跳变解释成深度休眠。
            if (elapsed >= Analysis.DELAYED && Math.abs(elapsed - (r.time - previousSaved.time)) < 2000) {
                sleep = Math.max(0, Math.min(elapsed, elapsed - (r.uptime - previousSaved.uptime)));
            }
        }
        return new RecordingQuality.Trace(r.automatic, boot, marker, sleep);
    }
    private Reading first, last, lastAutoRead, lastAutoSaved, previousSaved;
    private String latestDelay;
    private int invalid;
    private boolean invalidNow, writeError, plugged;
    private long savedAt, failedAt, lastHeartbeat;

    synchronized boolean invalidReading() {
        invalid++;
        boolean firstFailure = !invalidNow;
        invalidNow = true;
        return firstFailure;
    }

    synchronized boolean failed(long now) {
        failedAt = now;
        boolean firstFailure = !writeError;
        writeError = true;
        return firstFailure;
    }

    // 由日记队列在真正写入前判断。写入失败期间可能发生插拔、锁屏，不能跨过失败点计算。
    synchronized boolean needsBoundary() { return previousSaved == null || writeError; }
    synchronized boolean wasSaved(Reading r) { return previousSaved == r; }

    synchronized boolean due(long realtime) {
        // 启动读数只作为第一次定时检查的基准。之后的界面读数不重置这个计时器。
        Reading baseline = lastAutoRead == null ? first : lastAutoRead;
        return baseline == null || realtime - baseline.elapsed >= Analysis.MINUTE;
    }

    // 用与定时采样相同的单调时钟判断两秒窗口。系统校时不应改变去重时长；
    // 读取无效或写入失败后，要让下一条有效读数立即参与保存。
    synchronized boolean canMergeCheckpoint(long realtime) {
        if (last == null || invalidNow || needsBoundary() || due(realtime)) return false;
        long age = realtime - last.elapsed;
        return age >= 0 && age < 2000;
    }

    synchronized Reading record(long now, long realtime, long awake, String source, boolean checkpoint) {
        last = new Reading(now, realtime, awake, source, !checkpoint);
        if (first == null) first = last;
        if (last.automatic) lastAutoRead = last;
        invalidNow = false;
        return last;
    }

    // Called in journal FIFO order only after the reading INSERT succeeds. Never use the
    // completion time to make an old, backlogged sample look fresh.
    synchronized String saved(Reading r, boolean connected, long now) {
        Reading before = previousSaved;
        previousSaved = r;
        savedAt = now;
        String event = null;
        if (before == null || writeError || connected != plugged) {
            event = (before == null ? "首次保存" : "已保存") + " · " + r.source + (connected ? " · 接电" : " · 未接电");
        }
        if (writeError) event += " · 写入恢复，已另起一段";
        writeError = false;
        plugged = connected;
        if (r.automatic) {
            if (lastAutoSaved == null || r.elapsed - lastHeartbeat >= Analysis.HOUR) {
                if (event == null) event = "自动采样已保存 · " + r.source;
                lastHeartbeat = r.elapsed;
            }
            lastAutoSaved = r;
        }
        if (before != null && r.elapsed - before.elapsed >= Analysis.DELAYED) {
            long delta = r.elapsed - before.elapsed;
            long asleep = Math.max(0, Math.min(delta, delta - (r.uptime - before.uptime)));
            latestDelay = stamp(before.time) + " – " + stamp(r.time) + "（" + r.source + "）\n间隔 "
                    + Ui.interval(delta) + "，其中系统深度休眠约 " + Ui.interval(asleep);
            event = (event == null ? "" : event + " · ") + (delta > Analysis.MAX_GAP ? "中断" : "延迟")
                    + (r.automatic ? "后自动保存 · " : "后保存现场读数 · ") + latestDelay.replace('\n', ' ');
        }
        return event;
    }

    private long automaticAge(long now) {
        return Math.max(0, now - (lastAutoSaved == null ? first.elapsed : lastAutoSaved.elapsed));
    }
    synchronized boolean needsAttention(long now) {
        return writeError || invalidNow || (first != null && automaticAge(now) >= Analysis.DELAYED);
    }

    synchronized String status(long now) {
        if (writeError) return "写入失败 · 请检查可用空间";
        if (invalidNow) return "暂时无法读取电池";
        if (first == null) return "正在读取电池";
        long age = automaticAge(now);
        if (age > Analysis.MAX_GAP) return "采样中断 · " + time(age) + "未自动保存";
        if (age >= Analysis.DELAYED) return "采样延迟 · " + time(age) + "未自动保存";
        if (lastAutoSaved == null) return "等待首次自动采样";
        return "记录正常 · " + (age < 1000 ? "刚刚" : time(age) + "前") + "自动保存";
    }

    private String stamp(long when) { return when == 0 ? "暂无" : date(when, "M/d HH:mm:ss"); }

    synchronized String summary() {
        String result = "本次首次采样：" + (first == null ? "暂无" : stamp(first.time) + " · " + first.source)
                + "\n最近自动采样（已保存）：" + (lastAutoSaved == null ? "暂无" : stamp(lastAutoSaved.time) + " · " + lastAutoSaved.source)
                + "\n最近读取：" + (last == null ? "暂无" : stamp(last.time)) + "\n最近写入：" + stamp(savedAt);
        if (invalid != 0) result += "\n未取得有效读数：" + invalid + " 次";
        if (failedAt != 0) result += "\n最近写入失败：" + stamp(failedAt);
        if (latestDelay != null) result += "\n最近一次间隔 ≥ 3 分钟：" + latestDelay;
        return result;
    }
}
