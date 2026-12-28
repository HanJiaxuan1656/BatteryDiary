package com.bjut.batterydiary;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.util.LruCache;
import java.util.ArrayList;
import java.util.List;
import static com.bjut.batterydiary.UsageReport.Span;

/** Runs on the journal worker. Keep only foreground package names and times, not raw system events. */
final class UsageCapture {
    private final Context app;
    private final LruCache<String, String> labels = new LruCache<>(128);
    private long labelsUntil;
    private Sample last;
    private long since, queryFrom;
    private ForegroundActivity foreground;
    private boolean tracking;
    boolean unavailable;

    UsageCapture(Context app) { this.app = app.getApplicationContext(); }
    static boolean allowed(Context app) {
        try {
            AppOpsManager ops = app.getSystemService(AppOpsManager.class);
            return ops != null && ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), app.getPackageName()) == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException unsupported) { return false; }
    }
    String label(String pkg) {
        // 切换日、周、月时常遇到同一批应用。只短暂缓存成功读取的名称，不缓存授权状态。
        long now = SystemClock.elapsedRealtime();
        if (now >= labelsUntil) {
            labels.evictAll();
            labelsUntil = now + 2 * Analysis.MINUTE;
        }
        String cached = labels.get(pkg);
        if (cached != null) return cached;
        try {
            PackageManager pm = app.getPackageManager();
            String label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().trim();
            if (!label.isEmpty()) labels.put(pkg, label);
            return label.isEmpty() ? pkg : label;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) { return pkg; }
    }
    void reset() {
        labels.evictAll();
        last = null;
        tracking = unavailable = false;
        foreground = null;
    }
    void record(SQLiteDatabase db, Sample next, boolean permissionWatched) {
        // A permission change or a recorder restart must break the recovery window too.
        // 连续息屏且在正常采样时，没有待结算时段，也不必每分钟跨进程查应用权限。
        // 保留最后一个已知端点；缺口、解锁和权限回调仍走原有的授权检查或重置。
        if (permissionWatched && !tracking && last != null && next.screen == Sample.OFF && last.screen == Sample.OFF
                && Analysis.adjacent(last, next)) {
            last = next;
            return;
        }
        if ((!tracking && next.screen == Sample.UNKNOWN) || !allowed(app)) { reset(); return; }
        if (last != null && !Analysis.adjacent(last, next)) {
            Sample before = last;
            flush(db);
            if (last == null) return; // Permission was lost during the flush.
            ForegroundActivity previous = foreground;
            reset();
            if (GapRecovery.eligible(before, next)) {
                GapRecovery recovered = recover(before, next, previous);
                if (recovered != null) {
                    save(db, recovered.spans);
                    foreground = recovered.ongoing;
                } else if (!allowed(app)) return;
            }
        }
        boolean unlocked = next.screen == Sample.UNLOCKED;
        if (tracking && (!unlocked || next.time - since >= 10 * Analysis.MINUTE)) {
            flush(db, next.time);
            if (last == null) return;
        }
        if (!unlocked) {
            tracking = false;
            foreground = null;
        } else if (!tracking) {
            since = next.time;
            // 系统有时先上报应用恢复，再通知解锁。只在开始跟踪时回看，且不越过
            // 最近的锁屏采样。撤权、补录或查询失败后不能用旧事件重新激活原应用。
            long lookback = Math.max(0, since - 2 * Analysis.MINUTE);
            queryFrom = last != null ? Math.max(last.time, lookback) : next.boundary ? lookback : since;
            tracking = true;
        }
        last = next;
    }
    void flush(SQLiteDatabase db) {
        if (last != null && tracking) {
            if (allowed(app)) flush(db, last.time);
            else reset();
        }
    }
    private void flush(SQLiteDatabase db, long end) {
        if (end <= since) return;
        List<Span> spans;
        try {
            spans = read(since, end);
            unavailable = false;
        } catch (RuntimeException e) {
            // Do not guess the app across an inaccessible / locked user profile.
            unavailable = true;
            foreground = null;
            since = queryFrom = end;
            return;
        }
        if (!allowed(app)) { reset(); return; }
        save(db, spans);
        since = queryFrom = end;
    }
    GapRecovery recover(Sample a, Sample b, ForegroundActivity previous) {
        if (Build.VERSION.SDK_INT < 28 || !GapRecovery.eligible(a, b) || !allowed(app)) return null;
        try {
            UsageStatsManager manager = app.getSystemService(UsageStatsManager.class);
            UsageEvents events = manager.queryEvents(a.time, b.time + 1);
            if (events == null) throw new IllegalStateException("Usage events unavailable");
            GapRecovery result = GapRecovery.replay(a, b, previous, events);
            return allowed(app) ? result : null;
        } catch (RuntimeException e) {
            unavailable = true;
            return null;
        }
    }
    private static void save(SQLiteDatabase db, List<Span> spans) {
        if (!spans.isEmpty()) {
            db.beginTransaction();
            try {
                Journal.insertSpans(db, spans);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
    }
    private List<Span> read(long start, long end) {
        UsageStatsManager manager = app.getSystemService(UsageStatsManager.class);
        UsageEvents events = manager.queryEvents(queryFrom, end);
        if (events == null) throw new IllegalStateException("Usage events unavailable");
        List<Span> spans = new ArrayList<>();
        long pos = start;
        UsageEvents.Event e = new UsageEvents.Event();
        while (events.hasNextEvent() && events.getNextEvent(e)) {
            long time = e.getTimeStamp();
            if (time >= end) break;
            String pkg = e.getPackageName();
            if (pkg == null || pkg.isEmpty()) continue;
            int type = e.getEventType();
            // MOVE_* are the API 26 names for ACTIVITY_RESUMED / ACTIVITY_PAUSED.
            boolean resume = type == UsageEvents.Event.MOVE_TO_FOREGROUND;
            if (!resume && (foreground == null || !foreground.endedBy(e))) continue;
            if (resume && foreground != null && pkg.equals(foreground.pkg)) {
                foreground = new ForegroundActivity(pkg, e.getClassName());
                continue; // The screen changed, not the package or start of this span.
            }
            if (time > pos && foreground != null) spans.add(new Span(pos, time, foreground.pkg));
            pos = Math.max(pos, time);
            foreground = resume ? new ForegroundActivity(pkg, e.getClassName()) : null;
        }
        if (foreground != null && pos < end) spans.add(new Span(pos, end, foreground.pkg));
        return spans;
    }
}
