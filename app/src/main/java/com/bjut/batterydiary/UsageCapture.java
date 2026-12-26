package com.bjut.batterydiary;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteDatabase;
import android.os.Process;
import java.util.ArrayList;
import java.util.List;
import static com.bjut.batterydiary.UsageReport.Span;

/** Runs on the journal worker. Keep only foreground package names and times, not raw system events. */
final class UsageCapture {
    private final Context app;
    private Sample last;
    private long since;
    private String foreground;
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
        try {
            PackageManager pm = app.getPackageManager();
            String label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().trim();
            return label.isEmpty() ? pkg : label;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) { return pkg; }
    }
    void reset() {
        last = null;
        tracking = unavailable = false;
        foreground = null;
    }
    void record(SQLiteDatabase db, Sample next) {
        if (last != null && !Analysis.adjacent(last, next)) {
            flush(db); // Preserve the final partial batch, never bridge a restart or sleep gap.
            reset();
        }
        boolean unlocked = next.screen == Sample.UNLOCKED;
        // Drop an unfinished batch as soon as access is lost, even if permission
        // is granted again before the next ten-minute checkpoint.
        if ((tracking || unlocked) && !allowed(app)) {
            reset();
            return;
        }
        if (tracking && (!unlocked || next.time - since >= 10 * Analysis.MINUTE)) flush(db, next.time);
        if (!unlocked) {
            tracking = false;
            foreground = null;
        } else if (!tracking) {
            since = next.time;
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
            since = end;
            return;
        }
        if (!spans.isEmpty()) {
            db.beginTransaction();
            try {
                for (Span span : spans) {
                    db.execSQL("INSERT INTO foreground (begin_ms,end_ms,pkg) VALUES (?,?,?)",
                            new Object[]{span.start, span.end, span.pkg});
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
        since = end;
    }
    private List<Span> read(long start, long end) {
        UsageStatsManager manager = app.getSystemService(UsageStatsManager.class);
        // A short lookback seeds an already resumed activity, but no time before start is stored.
        long queryStart = foreground == null ? Math.max(0, start - 2 * Analysis.MINUTE) : start;
        UsageEvents events = manager.queryEvents(queryStart, end);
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
            if (!resume && !(type == UsageEvents.Event.MOVE_TO_BACKGROUND && pkg.equals(foreground))) continue;
            if (resume && pkg.equals(foreground)) continue;
            if (time > pos && foreground != null) spans.add(new Span(pos, time, foreground));
            pos = Math.max(pos, time);
            foreground = resume ? pkg : null;
        }
        if (foreground != null && pos < end) spans.add(new Span(pos, end, foreground));
        return spans;
    }
}
