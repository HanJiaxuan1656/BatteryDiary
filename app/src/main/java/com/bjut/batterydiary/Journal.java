package com.bjut.batterydiary;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Single FIFO for reads and writes; record callbacks always run on the main thread. */
final class Journal extends SQLiteOpenHelper {
    private static Journal instance;
    static synchronized Journal get(Context c) {
        if (instance == null) instance = new Journal(c.getApplicationContext());
        return instance;
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private long prunedAt;
    Runnable listener;
    boolean error;

    private Journal(Context c) { super(c, "journal.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE reading (time INTEGER, level INTEGER, source INTEGER, "
                + "temp INTEGER, mv INTEGER, ua INTEGER, uah INTEGER, boundary INTEGER)");
        db.execSQL("CREATE INDEX reading_time ON reading(time)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) { }

    private SQLiteDatabase open() {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        if (now - prunedAt >= Analysis.HOUR || now < prunedAt) {
            db.delete("reading", "time < ?", new String[]{Long.toString(now - 30 * Analysis.DAY)});
            prunedAt = now;
        }
        return db;
    }

    void add(Sample s) {
        write(db -> db.execSQL("INSERT INTO reading VALUES (?,?,?,?,?,?,?,?)", new Object[]{
                s.time, s.level, s.source, s.temperature, s.millivolts, s.microamps,
                s.microampHours, s.boundary ? 1 : 0}));
    }

    void clear() { write(db -> db.delete("reading", null, null)); }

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

    void load(long since, Consumer<List<Sample>> callback) {
        io.execute(() -> {
            List<Sample> rows = new ArrayList<>();
            String[] bounds = {Long.toString(since), Long.toString(System.currentTimeMillis())};
            try (Cursor c = open().rawQuery("SELECT * FROM reading WHERE time BETWEEN ? AND ? "
                    + "ORDER BY rowid", bounds)) {
                while (c.moveToNext()) {
                    rows.add(new Sample(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3),
                            c.getInt(4), c.getInt(5), c.getInt(6), c.getInt(7) != 0));
                }
                main.post(() -> callback.accept(rows));
            } catch (SQLiteException e) {
                Log.e("Journal", "Read failed", e);
                main.post(() -> callback.accept(null));
            }
        });
    }
}
