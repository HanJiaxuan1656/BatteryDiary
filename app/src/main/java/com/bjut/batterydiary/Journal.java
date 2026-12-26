package com.bjut.batterydiary;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** Single FIFO for reads and writes; record callbacks always run on the main thread. */
final class Journal extends SQLiteOpenHelper {
    private static Journal instance;
    static synchronized Journal get(Context c) {
        if (instance == null) instance = new Journal(c.getApplicationContext());
        return instance;
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final UsageCapture capture;
    private long prunedAt;
    Runnable listener;
    boolean error;

    private Journal(Context c) {
        super(c, "journal.db", null, 2);
        capture = new UsageCapture(c);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE reading (time INTEGER, level INTEGER, source INTEGER, "
                + "temp INTEGER, mv INTEGER, ua INTEGER, uah INTEGER, boundary INTEGER)");
        db.execSQL("CREATE INDEX reading_time ON reading(time)");
        onUpgrade(db, 1, 2);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (from < 2) {
            db.execSQL("ALTER TABLE reading ADD COLUMN screen INTEGER NOT NULL DEFAULT -1");
            db.execSQL("CREATE TABLE foreground (begin_ms INTEGER, end_ms INTEGER, pkg TEXT)");
            db.execSQL("CREATE INDEX foreground_time ON foreground(end_ms)");
        }
    }

    private SQLiteDatabase open() {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        if (now - prunedAt >= Analysis.HOUR || now < prunedAt) {
            db.delete("reading", "time < ?", new String[]{Long.toString(now - 30 * Analysis.DAY)});
            db.delete("foreground", "end_ms < ?", new String[]{Long.toString(now - 30 * Analysis.DAY)});
            prunedAt = now;
        }
        return db;
    }

    void add(Sample s) {
        write(db -> {
            db.execSQL("INSERT INTO reading VALUES (?,?,?,?,?,?,?,?,?)", new Object[]{
                    s.time, s.level, s.source, s.temperature, s.millivolts, s.microamps,
                    s.microampHours, s.boundary ? 1 : 0, s.screen});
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
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        });
    }

    private void write(Consumer<SQLiteDatabase> action) {
        io.execute(() -> {
            try {
                action.accept(open());
                main.post(() -> {
                    error = false;
                    if (listener != null) listener.run();
                });
            } catch (SQLiteException e) {
                Log.e("Journal", "Write failed", e);
                main.post(() -> {
                    error = true;
                    if (listener != null) listener.run();
                });
            }
        });
    }

    private List<Sample> readings(SQLiteDatabase db, long from, long to) {
        List<Sample> rows = new ArrayList<>();
        String[] bounds = {Long.toString(from), Long.toString(to)};
        try (Cursor c = db.rawQuery("SELECT * FROM reading WHERE time BETWEEN ? AND ? ORDER BY rowid", bounds)) {
            while (c.moveToNext()) {
                rows.add(new Sample(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3),
                        c.getInt(4), c.getInt(5), c.getInt(6), c.getInt(7) != 0, c.getInt(8)));
            }
        }
        return rows;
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
            today = UsageReport.summary(day, rows);
            night = UsageReport.summary(day.lastNight(), rows);
            recent = new ArrayList<>();
            for (Sample s : rows) if (s.time >= day.to - window) recent.add(s);
        }
    }
    // Summaries need neither foreground app access nor an extra usage-event flush.
    void overview(long window, Consumer<Overview> callback) {
        UsageReport.Range day = new UsageReport.Range(null, UsageReport.DAY, System.currentTimeMillis(), ZoneId.systemDefault());
        long from = Math.min(day.to - window, day.lastNight().from - Analysis.MAX_GAP);
        query(from, day.to, rows -> new Overview(rows, day, window), callback);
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
    void usage(UsageReport.Range range, BiConsumer<UsageReport, Boolean> callback) {
        io.execute(() -> {
            try {
                SQLiteDatabase db = open();
                capture.flush(db);
                List<Sample> rows = readings(db, range.from - Analysis.MAX_GAP, range.to + Analysis.MAX_GAP);
                List<UsageReport.Span> spans = new ArrayList<>();
                String[] args = {Long.toString(range.from), Long.toString(range.to)};
                try (Cursor c = db.rawQuery("SELECT begin_ms,end_ms,pkg FROM foreground "
                        + "WHERE end_ms > ? AND begin_ms < ? ORDER BY begin_ms", args)) {
                    while (c.moveToNext()) spans.add(new UsageReport.Span(c.getLong(0), c.getLong(1), c.getString(2)));
                }
                UsageReport report = new UsageReport(range, rows, spans);
                for (UsageReport.App entry : report.apps) entry.label = capture.label(entry.pkg);
                boolean unavailable = capture.unavailable;
                main.post(() -> callback.accept(report, unavailable));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null, true)); }
        });
    }
}
