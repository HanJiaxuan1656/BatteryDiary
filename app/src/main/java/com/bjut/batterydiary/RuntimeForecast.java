package com.bjut.batterydiary;

import static com.bjut.batterydiary.Analysis.*;

/** 概览使用的场景外推。每次收到新的日记快照才扫描一次，实时刷新只选择已有结果。 */
final class RuntimeForecast {
    static final int MIN_DROP = 2;
    static final long MAX_WINDOW = 3 * HOUR;

    static final class Evidence {
        long duration, idle;
        int drop, changes;
        private final boolean standby;
        double factor = 1;
        private Evidence(boolean standby) { this.standby = standby; }

        private void add(Sample a, Sample b) {
            duration += b.time - a.time;
            if (a.screen == Sample.OFF) idle += b.time - a.time;
            drop += a.level - b.level;
            if (a.level != b.level) changes++;
        }

        long minimum() {
            // 刚解锁时「近期用法」可能全部是息屏，不能借混合场景绕过待机的最小时长。
            return standby || (duration > 0 && idle == duration) ? UsageReport.Totals.MIN_OFF_HOURS * HOUR
                    : UsageReport.Totals.MIN_LIT_MINUTES * MINUTE;
        }
        boolean sufficient() { return duration >= minimum() && drop >= MIN_DROP; }
        boolean mostlyIdle() { return duration > 0 && idle * 5 >= duration * 4; }
        // 描述证据量，不宣称预测有某个准确率。一次跳变即使掉了很多电，也只算一次。
        boolean substantial() { return duration >= 30 * MINUTE && drop >= 5 && changes >= 3; }
        double rate() { return sufficient() ? drop * (double) HOUR / duration * factor : Double.NaN; }
        long remaining(int level) { return sufficient() ? Math.round(level * (double) duration / drop / factor) : -1; }
    }

    final Evidence lit, off, mixed;
    private final Sample last;

    RuntimeForecast(Session latest) { this(latest, 1); }

    RuntimeForecast(Session latest, double factor) {
        Evidence allLit = new Evidence(false), all = new Evidence(false);
        Evidence recentLit = new Evidence(false), recent = new Evidence(false);
        off = new Evidence(true);
        last = latest != null && latest.running && !latest.last.plugged() ? latest.last : null;
        if (last != null) {
            for (int i = latest.samples.size() - 1; i > 0; i--) {
                Sample a = latest.samples.get(i-1), b = latest.samples.get(i);
                // 只取刚结束的连续放电。电量回升可能是系统校准，不能把回升前的下降重复算入。
                if (!adjacent(a, b) || a.plugged() || b.level > a.level || last.time - a.time > MAX_WINDOW) break;
                boolean inHour = last.time - a.time <= HOUR;
                all.add(a, b);
                if (inHour) recent.add(a, b);
                // 与日报一致，屏幕切换对应新区间的开始；锁屏亮屏只算在混合使用里。
                if (a.screen == Sample.UNLOCKED) {
                    allLit.add(a, b);
                    if (inHour) recentLit.add(a, b);
                } else if (a.screen == Sample.OFF) off.add(a, b);
            }
        }
        // 短窗口达标就优先反映最近的负载；息屏变化慢，始终累计最多三小时。
        lit = recentLit.sufficient() ? recentLit : allLit;
        mixed = recent.sufficient() ? recent : all;
        mixed.factor = factor;
    }

    boolean matches(Sample live) {
        return last != null && !live.plugged() && live.level > 0 && live.level == last.level
                && live.time >= last.time && live.time - last.time < DELAYED;
    }

    Evidence primary(Sample live) {
        if (!matches(live)) return null;
        if (live.screen == Sample.UNLOCKED && lit.sufficient()) return lit;
        if (live.screen == Sample.OFF && off.sufficient()) return off;
        return mixed.sufficient() ? mixed : null;
    }
}
