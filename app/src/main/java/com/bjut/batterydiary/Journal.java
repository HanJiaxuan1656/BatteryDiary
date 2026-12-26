package com.bjut.batterydiary;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

/** Single FIFO for reads and writes; record callbacks always run on the main thread. */
final class Journal extends SQLiteOpenHelper {
    private static final int VERSION = 3;
    private static Journal instance;
    static synchronized Journal get(Context c) {
        if (instance == null) instance = new Journal(c.getApplicationContext());
        return instance;
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final UsageCapture capture;
    private final Context applicationContext;
    private long prunedAt;
    Runnable listener;
    boolean error;
    private final Runnable written = () -> {
        error = false;
        if (listener != null) listener.run();
    };
    // Main-thread gate shared by recreated activities and pending service starts.
    private boolean restoring;
    boolean restoring() { return restoring; }

    private Journal(Context c) {
        super(c, "journal.db", null, VERSION);
        applicationContext = c.getApplicationContext();
        capture = new UsageCapture(c);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE reading (time INTEGER, level INTEGER, source INTEGER, "
                + "temp INTEGER, mv INTEGER, ua INTEGER, uah INTEGER, boundary INTEGER)");
        db.execSQL("CREATE INDEX reading_time ON reading(time)");
        onUpgrade(db, 1, VERSION);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (from < 2) {
            db.execSQL("ALTER TABLE reading ADD COLUMN screen INTEGER NOT NULL DEFAULT -1");
            db.execSQL("CREATE TABLE foreground (begin_ms INTEGER, end_ms INTEGER, pkg TEXT)");
            db.execSQL("CREATE INDEX foreground_time ON foreground(end_ms)");
        }
        if (from < 3 && to >= 3) {
            db.execSQL("ALTER TABLE foreground ADD COLUMN recovered INTEGER NOT NULL DEFAULT 0");
            // Only existing local v2 gaps are candidates for a user-confirmed history query.
            // Never add newly recorded (possibly permission-denied) or imported gaps here.
            db.execSQL("CREATE TABLE legacy_gap (end_id INTEGER PRIMARY KEY, end_ms INTEGER)");
            if (from == 2) db.execSQL("INSERT INTO legacy_gap SELECT b.rowid,b.time FROM reading a "
                    + "JOIN reading b ON b.rowid=a.rowid+1 WHERE b.boundary=0 AND a.screen>=0 AND b.screen>=0 "
                    + "AND b.time-a.time > ? AND b.time-a.time <= ? AND a.time >= ?",
                    new Object[]{Analysis.MAX_GAP, GapRecovery.LIMIT, System.currentTimeMillis() - 7 * Analysis.DAY});
        }
    }

    private SQLiteDatabase open() {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        if (now - prunedAt >= Analysis.HOUR || now < prunedAt) {
            db.delete("reading", "time < ?", new String[]{Long.toString(now - 30 * Analysis.DAY)});
            db.delete("foreground", "end_ms < ?", new String[]{Long.toString(now - 30 * Analysis.DAY)});
            db.delete("legacy_gap", "end_ms < ?", new String[]{Long.toString(now - 7 * Analysis.DAY)});
            prunedAt = now;
        }
        return db;
    }

    void add(Sample s) { add(s, null); }
    void add(Sample reading, SamplingStats stats) {
        write(stats, db -> {
            // If the first insert failed, the first row that actually survives must still
            // separate this recording from data saved before the user stopped or restarted.
            Sample s = stats != null && stats.savedAt == 0 && !reading.boundary
                    ? new Sample(reading.time, reading.level, reading.source, reading.temperature,
                            reading.millivolts, reading.microamps, reading.microampHours, true, reading.screen)
                    : reading;
            db.execSQL("INSERT INTO reading VALUES (?,?,?,?,?,?,?,?,?)", new Object[]{
                    s.time, s.level, s.source, s.temperature, s.millivolts, s.microamps,
                    s.microampHours, s.boundary ? 1 : 0, s.screen});
            if (stats != null) stats.savedAt = System.currentTimeMillis();
            capture.record(db, s);
        });
    }

    void usagePermissionChanged() {
        io.execute(capture::reset);
    }
    void finishUsage() {
        write(db -> {
            capture.flush(db);
            capture.reset();
        });
    }
    void clear() {
        write(db -> {
            capture.reset();
            db.beginTransaction();
            try {
                db.delete("reading", null, null);
                db.delete("foreground", null, null);
                db.delete("legacy_gap", null, null);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        });
    }

    private void write(Consumer<SQLiteDatabase> action) {
        write(null, action);
    }
    private void write(SamplingStats stats, Consumer<SQLiteDatabase> action) {
        io.execute(() -> {
            try {
                action.accept(open());
                // A burst of queued readings needs a single refresh, not one full history read per row.
                main.removeCallbacks(written);
                main.post(written);
            } catch (SQLiteException e) {
                if (stats != null) stats.failedAt = System.currentTimeMillis();
                Log.e("Journal", "Write failed", e);
                main.post(() -> {
                    error = true;
                    if (listener != null) listener.run();
                });
            }
        });
    }

    private List<Sample> readings(SQLiteDatabase db, long from, long to) {
        return readings(db, from, to, Integer.MAX_VALUE);
    }
    private List<Sample> readings(SQLiteDatabase db, long from, long to, int limit) {
        List<Sample> rows = new ArrayList<>();
        String[] bounds = {Long.toString(from), Long.toString(to)};
        try (Cursor c = db.rawQuery("SELECT * FROM reading WHERE time BETWEEN ? AND ? ORDER BY rowid", bounds)) {
            if (c.getCount() > limit) throw new SQLiteException("Too many readings for one archive");
            while (c.moveToNext()) {
                rows.add(sample(c, 0));
            }
        }
        return rows;
    }
    private static Sample sample(Cursor c, int i) {
        return new Sample(c.getLong(i), c.getInt(i+1), c.getInt(i+2), c.getInt(i+3),
                c.getInt(i+4), c.getInt(i+5), c.getInt(i+6), c.getInt(i+7) != 0, c.getInt(i+8));
    }
    // Snapshot on the journal FIFO, but keep slow document providers off this worker.
    void snapshot(boolean includeApps, Consumer<DiaryArchive> callback) {
        io.execute(() -> {
            try {
                SQLiteDatabase db = open();
                if (includeApps) capture.flush(db);
                long now = System.currentTimeMillis(), cutoff = now - 30 * Analysis.DAY;
                List<Sample> rows = readings(db, cutoff, now, DiaryArchive.MAX_READINGS);
                List<UsageReport.Span> spans = new ArrayList<>();
                if (includeApps) {
                    String[] bounds = {Long.toString(cutoff), Long.toString(now)};
                    try (Cursor c = db.rawQuery("SELECT begin_ms,end_ms,pkg,recovered FROM foreground "
                            + "WHERE end_ms > ? AND end_ms <= ? ORDER BY rowid", bounds)) {
                        if (c.getCount() > DiaryArchive.MAX_SPANS) throw new SQLiteException("Too many spans");
                        while (c.moveToNext()) spans.add(new UsageReport.Span(
                                Math.max(cutoff, c.getLong(0)), c.getLong(1), c.getString(2), c.getInt(3) != 0));
                    }
                }
                DiaryArchive archive = new DiaryArchive(now, rows, spans);
                main.post(() -> callback.accept(archive));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null)); }
        });
    }

    void restore(DiaryArchive archive, Consumer<Boolean> callback) {
        if (restoring || RecorderService.running() || archive.rows.isEmpty()) { callback.accept(false); return; }
        restoring = true;
        RecorderService.stopRecording(applicationContext);
        io.execute(() -> {
            try {
                SQLiteDatabase db = getWritableDatabase();
                db.beginTransaction();
                try {
                    db.delete("reading", null, null);
                    db.delete("foreground", null, null);
                    db.delete("legacy_gap", null, null);
                    insertArchive(db, archive);
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                capture.reset();
                prunedAt = 0;
            } catch (SQLiteException e) {
                main.post(() -> {
                    restoring = false;
                    callback.accept(false);
                });
                return;
            }
            main.post(() -> {
                restoring = false;
                error = false;
                if (listener != null) listener.run();
                callback.accept(true);
            });
        });
    }
    private static void insertArchive(SQLiteDatabase db, DiaryArchive archive) {
        try (SQLiteStatement insert = db.compileStatement("INSERT INTO reading VALUES (?,?,?,?,?,?,?,?,?)")) {
            for (Sample s : archive.rows) {
                insert.bindLong(1, s.time); insert.bindLong(2, s.level); insert.bindLong(3, s.source);
                insert.bindLong(4, s.temperature); insert.bindLong(5, s.millivolts); insert.bindLong(6, s.microamps);
                insert.bindLong(7, s.microampHours); insert.bindLong(8, s.boundary ? 1 : 0); insert.bindLong(9, s.screen);
                insert.executeInsert();
            }
        }
        insertSpans(db, archive.spans);
    }
    static void insertSpans(SQLiteDatabase db, List<UsageReport.Span> spans) {
        try (SQLiteStatement insert = db.compileStatement("INSERT INTO foreground (begin_ms,end_ms,pkg,recovered) VALUES (?,?,?,?)")) {
            for (UsageReport.Span s : spans) {
                insert.bindLong(1, s.start); insert.bindLong(2, s.end); insert.bindString(3, s.pkg);
                insert.bindLong(4, s.recovered ? 1 : 0);
                insert.executeInsert();
            }
        }
    }
    void load(long since, Consumer<List<Sample>> callback) {
        query(since, System.currentTimeMillis(), Function.identity(), callback);
    }
    private <T> void query(long from, long to, Function<List<Sample>, T> analyze, Consumer<T> callback) {
        io.execute(() -> {
            try {
                T result = analyze.apply(readings(open(), from, to));
                main.post(() -> callback.accept(result));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null)); }
        });
    }
    static final class Overview {
        final List<Sample> recent;
        final UsageReport today, night;
        Overview(List<Sample> rows, UsageReport.Range day, long window) {
            this(rows, day, window, Collections.emptyList());
        }
        Overview(List<Sample> rows, UsageReport.Range day, long window, List<UsageReport.Span> recovered) {
            today = new UsageReport(day, rows, recovered);
            night = UsageReport.summary(day.lastNight(), rows);
            recent = new ArrayList<>();
            for (Sample s : rows) if (s.time >= day.to - window) recent.add(s);
        }
    }
    // Home only needs stored recovery times, never app names or a new system query.
    void overview(long window, Consumer<Overview> callback) {
        UsageReport.Range day = new UsageReport.Range(null, UsageReport.DAY, System.currentTimeMillis(), ZoneId.systemDefault());
        long from = Math.min(day.to - window, day.from - GapRecovery.LIMIT);
        io.execute(() -> {
            try {
                SQLiteDatabase db = open();
                Overview overview = new Overview(readings(db, from, day.to), day, window, spans(db, day, true));
                main.post(() -> callback.accept(overview));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null)); }
        });
    }
    private List<UsageReport.Span> spans(SQLiteDatabase db, UsageReport.Range range, boolean onlyRecovered) {
        List<UsageReport.Span> result = new ArrayList<>();
        String[] args = {Long.toString(range.from), Long.toString(range.to)};
        String projection = onlyRecovered ? "''" : "pkg";
        try (Cursor c = db.rawQuery("SELECT begin_ms,end_ms," + projection + ",recovered FROM foreground "
                + "WHERE end_ms > ? AND begin_ms < ? " + (onlyRecovered ? "AND recovered=1 " : "")
                + "ORDER BY begin_ms", args)) {
            while (c.moveToNext()) result.add(new UsageReport.Span(c.getLong(0), c.getLong(1), c.getString(2), c.getInt(3) != 0));
        }
        return result;
    }
    static final class Comparison {
        final UsageReport week, month;
        Comparison(List<Sample> rows, UsageReport.Range today) {
            week = UsageReport.summary(today.recentDays(7), rows);
            month = UsageReport.summary(today.recentDays(30), rows);
        }
    }
    void compare(Consumer<Comparison> callback) {
        UsageReport.Range today = new UsageReport.Range(null, UsageReport.DAY, System.currentTimeMillis(), ZoneId.systemDefault());
        query(today.recentDays(30).from - Analysis.MAX_GAP, today.to, rows -> new Comparison(rows, today), callback);
    }
    interface UsageCallback {
        void accept(UsageReport report, DailyReport daily, boolean unavailable);
    }
    private static final class LegacyGap {
        final long id;
        final Sample before, after;
        final String previous;
        LegacyGap(Cursor c) {
            id = c.getLong(0);
            before = sample(c, 1);
            after = sample(c, 10);
            previous = c.getString(19);
        }
    }
    private List<LegacyGap> legacyGaps(SQLiteDatabase db, UsageReport.Range range) {
        if (!range.daily || Build.VERSION.SDK_INT < 28) return Collections.emptyList();
        long from = Math.max(range.from, System.currentTimeMillis() - 7 * Analysis.DAY);
        List<LegacyGap> gaps = new ArrayList<>();
        // Require both original rows inside the confirmed day. Never look outside it for system events.
        try (Cursor c = db.rawQuery("SELECT g.end_id,a.*,b.*,(SELECT pkg FROM foreground "
                + "WHERE end_ms=a.time AND recovered=0 AND a.boundary=0 LIMIT 1) FROM legacy_gap g "
                + "JOIN reading a ON a.rowid=g.end_id-1 JOIN reading b ON b.rowid=g.end_id "
                + "WHERE b.time=g.end_ms AND a.time>=? AND b.time<=? ORDER BY g.end_id",
                new String[]{Long.toString(from), Long.toString(range.to)})) {
            while (c.moveToNext()) gaps.add(new LegacyGap(c));
        }
        return gaps;
    }
    void recoverLegacy(UsageReport.Range range, Consumer<Long> callback) {
        io.execute(() -> {
            try {
                SQLiteDatabase db = open();
                List<UsageReport.Span> spans = new ArrayList<>();
                List<Long> completed = new ArrayList<>();
                for (LegacyGap gap : legacyGaps(db, range)) {
                    GapRecovery result = capture.recover(gap.before, gap.after, gap.previous);
                    if (result == null) { main.post(() -> callback.accept(null)); return; }
                    if (result.spans.isEmpty()) continue;
                    spans.addAll(result.spans);
                    completed.add(gap.id);
                }
                // Never hold a database transaction over calls into Android. Commit the entire
                // confirmed day and retire its successful candidates together, or do neither.
                if (!spans.isEmpty()) {
                    if (!UsageCapture.allowed(applicationContext)) { main.post(() -> callback.accept(null)); return; }
                    db.beginTransaction();
                    try {
                        insertSpans(db, spans);
                        for (long id : completed) db.delete("legacy_gap", "end_id=?", new String[]{Long.toString(id)});
                        db.setTransactionSuccessful();
                    } finally { db.endTransaction(); }
                }
                long saved = spans.stream().mapToLong(s -> s.end - s.start).sum();
                main.post(() -> callback.accept(saved));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null)); }
        });
    }
    void usage(UsageReport.Range range, UsageCallback callback) {
        io.execute(() -> {
            try {
                SQLiteDatabase db = open();
                capture.flush(db);
                // One snapshot for both periods. Only query application names and spans for the selection.
                long start = range.daily ? range.previousWeek().from : range.from;
                List<Sample> rows = readings(db, start - GapRecovery.LIMIT,
                        Math.min(System.currentTimeMillis(), range.to + GapRecovery.LIMIT));
                UsageReport report = new UsageReport(range, rows, spans(db, range, false));
                if (report.longGaps > 0) report.pendingGaps = legacyGaps(db, range).size();
                for (UsageReport.App entry : report.apps) entry.label = capture.label(entry.pkg);
                DailyReport daily = range.daily ? new DailyReport(report, rows) : null;
                boolean unavailable = capture.unavailable;
                main.post(() -> callback.accept(report, daily, unavailable));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null, null, true)); }
        });
    }
}
