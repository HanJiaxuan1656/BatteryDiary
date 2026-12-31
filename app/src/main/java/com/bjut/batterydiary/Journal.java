package com.bjut.batterydiary;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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
    private static final int VERSION = 5;
    static final String FIELDS = "time,level,source,temp,mv,ua,uah,boundary,screen";
    static final int MAX_EVENTS = 2048;
    private static Journal instance;
    static synchronized Journal get(Context c) {
        if (instance == null) instance = new Journal(c.getApplicationContext());
        return instance;
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final UsageCapture capture;
    private final Context applicationContext;
    private long pruneCheckedAt;
    private Integer bootCount;
    private ForecastReview review; // 仅日记线程持有，缓存汇总，不保留整周原始读数。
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
        if (from < 4 && to >= 4) {
            db.execSQL("CREATE TABLE sampling_event (time INTEGER NOT NULL, detail TEXT NOT NULL)");
        }
        if (from < 5 && to >= 5) {
            // 追加可空列，不重建表，保留 legacy_gap 引用的 rowid。旧读数来源不可推测。
            db.execSQL("ALTER TABLE reading ADD COLUMN automatic INTEGER");
            db.execSQL("ALTER TABLE reading ADD COLUMN boot INTEGER");
            db.execSQL("ALTER TABLE reading ADD COLUMN marker INTEGER");
            db.execSQL("ALTER TABLE reading ADD COLUMN sleep_ms INTEGER");
        }
    }

    private SQLiteDatabase open() {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        if (now - pruneCheckedAt >= Analysis.HOUR || now < pruneCheckedAt) {
            if (bootCount == null) bootCount = RecordingQuality.bootCount(applicationContext);
            pruneIfDue(db, now, SystemClock.elapsedRealtime(), bootCount);
            pruneCheckedAt = now;
        }
        return db;
    }

    // 清理会永久删数据。同次开机内，截止点最多随实际经过时间前进，不能跟着错误校时跳过一个月。
    // 基准跨进程保留；首次建立基准或重启后先观察，回拨时也不使用未来的日期。
    void pruneIfDue(SQLiteDatabase db, long now, long elapsed, int boot) {
        SharedPreferences clock = applicationContext.getSharedPreferences("retentionClock", Context.MODE_PRIVATE);
        long wall = clock.getLong("wall", 0), start = clock.getLong("elapsed", -1);
        if (wall <= 0 || start < 0 || elapsed < start || clock.getInt("boot", -1) != boot) {
            // 首次升级或跨开机出现大幅前跳，不能只凭一次读数判断旧日记已过期。
            long wait = wall <= 0 || now - wall > elapsed + Analysis.DAY ? Analysis.DAY : Analysis.HOUR;
            clock.edit().putLong("wall", now).putLong("elapsed", elapsed).putInt("boot", boot)
                    .putLong("readyAt", elapsed + wait).apply();
            return;
        }
        long expected = wall + (elapsed - start);
        if (elapsed < clock.getLong("readyAt", 0)) {
            // 如果建立基准时日期就偏晚，校正后不能再把那个未来日期作为删除上限。
            if (now < expected) clock.edit().putLong("wall", now).putLong("elapsed", elapsed).apply();
            return;
        }
        long safeNow = Math.min(now, expected);
        // 已建立的基准不随临时回拨后退，否则恢复正确日期后可能多年无法正常清理。
        clock.edit().putLong("wall", expected).putLong("elapsed", elapsed).apply();
        String[] month = {Long.toString(safeNow - 30 * Analysis.DAY)};
        String[] week = {Long.toString(safeNow - 7 * Analysis.DAY)};
        db.delete("reading", "time < ?", month);
        db.delete("foreground", "end_ms < ?", month);
        db.delete("legacy_gap", "end_ms < ?", week);
        try {
            db.delete("sampling_event", "time < ?", week);
        } catch (SQLiteException e) { Log.w("Journal", "Diagnostic cleanup failed", e); }
    }

    // This log is local only, excludes package names and is never included in backups.
    // Best effort: a failure here must not turn a successful reading into a write error.
    private void appendEvent(long time, String detail) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.execSQL("INSERT INTO sampling_event VALUES (?,?)", new Object[]{time, detail});
            db.execSQL("DELETE FROM sampling_event WHERE rowid <= (SELECT rowid FROM sampling_event "
                    + "ORDER BY rowid DESC LIMIT 1 OFFSET " + MAX_EVENTS + ")");
        } catch (SQLiteException e) { Log.w("Journal", "Diagnostic log unavailable", e); }
    }
    void event(String detail) {
        long time = System.currentTimeMillis();
        io.execute(() -> appendEvent(time, detail));
    }
    void diagnostics(int limit, Consumer<String> callback) {
        io.execute(() -> {
            long now = System.currentTimeMillis();
            String[] args = {Long.toString(now - 7 * Analysis.DAY), Long.toString(now), Integer.toString(limit)};
            try (Cursor c = open().rawQuery("SELECT time,detail FROM sampling_event WHERE time BETWEEN ? AND ? "
                    + "ORDER BY rowid DESC LIMIT ?", args)) {
                StringBuilder history = new StringBuilder();
                while (c.moveToNext()) {
                    if (history.length() > 0) history.append('\n');
                    history.append(Ui.date(c.getLong(0), "MM-dd HH:mm:ss")).append("  ").append(c.getString(1));
                }
                main.post(() -> callback.accept(history.toString()));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null)); }
        });
    }

    void add(Sample s) { add(s, null, null); }
    void add(Sample reading, SamplingStats stats, SamplingStats.Reading stamp) {
        write(stats, stamp, db -> {
            // 以实际写入结果分段，不能仅看服务上次读取到的状态。丢失插拔点时，即使
            // 间隔不足 15 分钟，也不能误把充电算成放电或把缺失的应用时段归给上一项。
            Sample s = stats != null && stats.needsBoundary() ? reading.asBoundary() : reading;
            RecordingQuality.Trace trace = stats == null ? null : stats.trace(stamp);
            db.execSQL("INSERT INTO reading (" + FIELDS + ",automatic,boot,marker,sleep_ms) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", new Object[]{
                    s.time, s.level, s.source, s.temperature, s.millivolts, s.microamps,
                    s.microampHours, s.boundary ? 1 : 0, s.screen, trace == null ? null : trace.automatic ? 1 : 0,
                    trace == null ? null : trace.boot, trace == null ? null : trace.marker,
                    trace == null || trace.asleep < 0 ? null : trace.asleep});
            if (stats != null) {
                String event = stats.saved(stamp, s.plugged(), System.currentTimeMillis());
                if (event != null) appendEvent(s.time, s.boundary ? event + " · v" + BuildConfig.VERSION_NAME : event);
            }
            capture.record(db, s, stats != null && stats.permissionWatched);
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
                review = null;
                db.delete("reading", null, null);
                db.delete("foreground", null, null);
                db.delete("legacy_gap", null, null);
                db.delete("sampling_event", null, null);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        });
    }

    private void write(Consumer<SQLiteDatabase> action) {
        write(null, null, action);
    }
    private void write(SamplingStats stats, SamplingStats.Reading stamp, Consumer<SQLiteDatabase> action) {
        io.execute(() -> {
            try {
                action.accept(open());
                // A burst of queued readings needs a single refresh, not one full history read per row.
                main.removeCallbacks(written);
                main.post(written);
            } catch (SQLiteException e) {
                // 失败的批次可能已经消耗了一部分系统事件，不能带着旧前台应用继续结算。
                capture.reset();
                if (stats != null) {
                    long now = System.currentTimeMillis();
                    if (stats.wasSaved(stamp)) appendEvent(now, "应用时段写入失败，电池读数已保存");
                    else if (stats.failed(now)) appendEvent(now, "电池读数写入失败");
                }
                Log.e("Journal", "Write failed", e);
                main.post(() -> {
                    error = true;
                    if (listener != null) listener.run();
                });
            }
        });
    }

    // 统计时需要窗口外的相邻读数：15 分钟用于分摊跨界掉电，再向外各取最近的时间点，
    // 才能识别横跨整天的中断。补录的 24 小时上限只限制应用事件查询，不限制缺口统计。
    // 普通趋势、CSV 和备份仍然严格按请求范围读取，不带额外端点。
    private List<Sample> reportReadings(SQLiteDatabase db, long from, long to) {
        return reportReadings(db, from, to, null);
    }
    private List<Sample> reportReadings(SQLiteDatabase db, long from, long to, List<RecordingQuality.Trace> traces) {
        long now = System.currentTimeMillis();
        String left = Long.toString(from - Analysis.MAX_GAP);
        String right = Long.toString(Math.min(now, to + Analysis.MAX_GAP));
        // 直接按时间索引各取一条。部分 SQLite 环境对双端范围的 MIN(time) 会返回空值，
        // 使跨越整个统计窗口的中断丢失右端点。外层仍按写入顺序，不能重排时钟回拨的记录。
        String sql = "SELECT " + FIELDS + (traces == null ? "" : ",automatic,boot,marker,sleep_ms")
                + ",rowid FROM reading WHERE time BETWEEN "
                + "COALESCE((SELECT time FROM reading WHERE time < ? ORDER BY time DESC LIMIT 1), ?) AND "
                + "COALESCE((SELECT time FROM reading WHERE time > ? AND time <= ? ORDER BY time LIMIT 1), ?) ORDER BY rowid";
        return readRows(db, sql, new String[]{left, left, right, Long.toString(now), right}, Integer.MAX_VALUE, traces);
    }
    private List<Sample> readings(SQLiteDatabase db, long from, long to, int limit) {
        return readRows(db, "SELECT " + FIELDS + ",rowid FROM reading WHERE time BETWEEN ? AND ? ORDER BY rowid",
                new String[]{Long.toString(from), Long.toString(to)}, limit, null);
    }
    private List<Sample> readRows(SQLiteDatabase db, String sql, String[] bounds, int limit, List<RecordingQuality.Trace> traces) {
        List<Sample> rows = new ArrayList<>();
        try (Cursor c = db.rawQuery(sql, bounds)) {
            if (c.getCount() > limit) throw new SQLiteException("Too many readings for one archive");
            int idColumn = c.getColumnCount() - 1;
            long previous = 0;
            while (c.moveToNext()) {
                // 回拨时钟后，时间筛选可能跳过中间的记录。只在查询快照中断开，原始数据保留。
                long id = c.getLong(idColumn);
                Sample s = sample(c, 0);
                rows.add(!rows.isEmpty() && id != previous + 1 ? s.asBoundary() : s);
                previous = id;
                if (traces != null) traces.add(c.isNull(9) ? null : new RecordingQuality.Trace(c.getInt(9) != 0,
                        c.getInt(10), c.getInt(11), c.isNull(12) ? -1 : c.getLong(12)));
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

    private DiaryInventory inventory(SQLiteDatabase db) {
        try (Cursor c = db.rawQuery("SELECT COUNT(*), (SELECT COUNT(*) FROM foreground), "
                + "MIN(time), MAX(time) FROM reading", null)) {
            if (!c.moveToFirst()) throw new SQLiteException("No inventory");
            return new DiaryInventory(c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3));
        }
    }
    void inventory(Consumer<DiaryInventory> callback) { query(this::inventory, callback); }

    void restore(DiaryArchive archive, DiaryInventory confirmed, Consumer<Boolean> callback) {
        if (restoring || RecorderService.running() || archive.rows.isEmpty()) { callback.accept(false); return; }
        restoring = true;
        RecorderService.stopRecording(applicationContext);
        io.execute(() -> {
            try {
                SQLiteDatabase db = getWritableDatabase();
                db.beginTransaction();
                try {
                    // 用户可能在确认框停留很久，甚至从另一个窗口开启过记录。先在同一事务
                    // 内核对预览范围和数量；若备份已全部过期，也不能先清空再让保留策略删光。
                    long now = System.currentTimeMillis();
                    if (!confirmed.matches(inventory(db)) || archive.savedAt > now
                            || DiaryInventory.of(archive).latest < now - 30 * Analysis.DAY) {
                        throw new SQLiteException("Restore preview expired");
                    }
                    review = null;
                    db.delete("reading", null, null);
                    db.delete("foreground", null, null);
                    db.delete("legacy_gap", null, null);
                    db.delete("sampling_event", null, null);
                    insertArchive(db, archive);
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                capture.reset();
                pruneCheckedAt = 0;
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
        try (SQLiteStatement insert = db.compileStatement("INSERT INTO reading (" + FIELDS + ") VALUES (?,?,?,?,?,?,?,?,?)")) {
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
    // 快速切页时，尚未执行的页面查询可以直接丢弃，避免在单线程队列里阻塞后面的采样写入。
    // 已经开始的读取仍正常结束，由界面检查请求序号。写入、备份与恢复永远不走这条取消路径。
    static final class PageRead implements Runnable {
        private volatile Runnable action;
        PageRead(Runnable action) { this.action = action; }
        void cancel() { action = null; }
        @Override public void run() {
            Runnable task = action;
            action = null;
            if (task != null) task.run();
        }
    }
    private PageRead enqueueRead(Runnable task) {
        PageRead read = new PageRead(task);
        io.execute(read);
        return read;
    }
    // 容量和日期范围来自同一次界面请求。后台执行时不再读取可变设置。
    PageRead load(long since, int design, Consumer<List<Sample>> callback) {
        long now = System.currentTimeMillis();
        return query(db -> {
            List<Sample> rows = readings(db, Math.max(now - 30 * Analysis.DAY, since - Analysis.DAY - Analysis.MAX_GAP),
                    now, Integer.MAX_VALUE);
            return windowRows(SensorUnits.resolve(rows, design), since, now);
        }, callback);
    }

    // 单位判定使用的范围大于图表范围。二次裁剪也不能跨过中间被排除的读数连线。
    private static List<Sample> windowRows(List<Sample> rows, long from, long to) {
        List<Sample> visible = new ArrayList<>();
        boolean skipped = false;
        for (Sample s : rows) {
            if (s.time < from || s.time > to) {
                skipped = !visible.isEmpty();
            } else {
                visible.add(skipped ? s.asBoundary() : s);
                skipped = false;
            }
        }
        return visible;
    }
    // 日记与健康页都要遍历近一个月的数据。与数据库读取使用同一份时间和开录快照，
    // 在工作线程完成分段和计算；不把整月的曲线复制一份，也不为日记计算容量趋势。
    static final class Diary {
        final List<Analysis.Session> sessions;
        final ChargeAnalysis.Cycle cycle;
        Diary(List<Sample> rows, boolean running, long now) {
            sessions = Analysis.sessions(rows, running, now);
            cycle = ChargeAnalysis.latestCycle(rows);
        }
    }
    PageRead diary(boolean running, int design, Consumer<Diary> callback) {
        long now = System.currentTimeMillis();
        return query(db -> new Diary(month(db, now, design), running, now), callback);
    }
    PageRead health(boolean running, int design, Consumer<Analysis.Capacity> callback) {
        long now = System.currentTimeMillis();
        return query(db -> new Analysis.Capacity(Analysis.sessions(month(db, now, design), running, now), design), callback);
    }
    private List<Sample> month(SQLiteDatabase db, long now, int design) {
        return SensorUnits.resolve(readings(db, now - 30 * Analysis.DAY, now, Integer.MAX_VALUE), design);
    }
    private <T> PageRead query(Function<SQLiteDatabase, T> analyze, Consumer<T> callback) {
        return enqueueRead(() -> {
            try {
                T result = analyze.apply(open());
                main.post(() -> callback.accept(result));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null)); }
        });
    }
    PageRead quality(UsageReport.Range day, Consumer<RecordingQuality> callback) {
        return query(db -> {
            List<RecordingQuality.Trace> traces = new ArrayList<>();
            List<Sample> rows = reportReadings(db, day.from, day.to, traces);
            return new RecordingQuality(day, rows, traces, spans(db, day, true));
        }, callback);
    }
    private ForecastReview review(SQLiteDatabase db, long now, boolean refresh) {
        if (review == null || now < review.asOf || now - review.asOf >= (refresh ? MIN_REVIEW_AGE : 6 * Analysis.HOUR)) {
            review = new ForecastReview(readings(db, now - 7 * Analysis.DAY, now, Integer.MAX_VALUE), now);
        }
        return review;
    }
    private static final long MIN_REVIEW_AGE = Analysis.MINUTE;
    PageRead review(Consumer<ForecastReview> callback) {
        return query(db -> review(db, System.currentTimeMillis(), true), callback);
    }
    static final class Overview {
        double factor = 1;
        final List<Sample> recent;
        final UsageReport today, night;
        final long lastSaved;
        Overview(List<Sample> rows, UsageReport.Range day, long window) {
            this(rows, day, window, Collections.emptyList());
        }
        Overview(List<Sample> rows, UsageReport.Range day, long window, List<UsageReport.Span> recovered) {
            today = new UsageReport(day, rows, recovered);
            night = UsageReport.summary(day.lastNight(), rows);
            // reportReadings 还带有左边界前最近的读数。即使几天没开录也能显示时间，
            // 不把它插入最近 6 小时的曲线，也不额外扫描整月历史。
            lastSaved = rows.isEmpty() ? 0 : rows.get(rows.size() - 1).time;
            recent = windowRows(rows, day.to - window, day.to);
        }
    }
    // Home only needs stored recovery times, never app names or a new system query.
    PageRead overview(long window, int design, Consumer<Overview> callback) {
        UsageReport.Range day = new UsageReport.Range(null, UsageReport.DAY, System.currentTimeMillis(),
                ZoneId.systemDefault(), NightSettings.read(applicationContext));
        boolean recording = RecorderService.running();
        // 自定义时段可能从凌晨或白天开始，不能因此少取今天零点后的读数。
        long from = Math.min(day.to - window, Math.min(day.from, day.lastNight().from));
        return query(db -> {
            // 使用与趋势和导出相同的单位证据，不受近 6 小时显示窗口截断。
            List<Sample> rows = reportReadings(db, Math.min(from, day.to - Analysis.DAY), day.to);
            rows = SensorUnits.resolve(rows, design);
            // 补录只会落在采样缺口内。正常连续记录时不必每次刷新都去读前台应用表。
            // 对相交而非完整落入当天的缺口也要查，避免跨午夜时丢掉当天的补录时长。
            List<UsageReport.Span> recovered = Collections.emptyList();
            for (int i = 1; i < rows.size(); i++) {
                Sample a = rows.get(i - 1), b = rows.get(i);
                if (a.time < day.to && b.time > day.from && Analysis.gap(a, b)) {
                    recovered = spans(db, day, true);
                    break;
                }
            }
            Overview home = new Overview(rows, day, window, recovered);
            // 只在用户打开概览时按需更新；不从记录服务启动回测或设置定时任务。
            if (recording) home.factor = review(db, day.to, false).factor;
            return home;
        }, callback);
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
            UsageReport[] reports = UsageReport.summaries(new UsageReport.Range[]{
                    today.recentDays(7), today.recentDays(30)}, rows);
            week = reports[0];
            month = reports[1];
        }
    }
    void compare(Consumer<Comparison> callback) {
        UsageReport.Range today = new UsageReport.Range(null, UsageReport.DAY, System.currentTimeMillis(), ZoneId.systemDefault());
        query(db -> new Comparison(reportReadings(db, today.recentDays(30).from, today.to), today), callback);
    }
    interface UsageCallback {
        void accept(UsageReport report, DailyReport daily, WeeklyReport weekly, boolean unavailable);
    }
    private static final class LegacyGap {
        final long id;
        final Sample before, after;
        final ForegroundActivity previous;
        LegacyGap(Cursor c) {
            id = c.getLong(0);
            before = sample(c, 1);
            after = sample(c, 10);
            previous = c.isNull(19) ? null : new ForegroundActivity(c.getString(19), null);
        }
    }
    private List<LegacyGap> legacyGaps(SQLiteDatabase db, UsageReport.Range range) {
        if (!range.daily || Build.VERSION.SDK_INT < 28) return Collections.emptyList();
        long from = Math.max(range.from, System.currentTimeMillis() - 7 * Analysis.DAY);
        List<LegacyGap> gaps = new ArrayList<>();
        // Require both original rows inside the confirmed day. Never look outside it for system events.
        try (Cursor c = db.rawQuery("SELECT g.end_id,a." + FIELDS.replace(",", ",a.")
                + ",b." + FIELDS.replace(",", ",b.") + ",(SELECT pkg FROM foreground "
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
    PageRead usage(UsageReport.Range range, UsageCallback callback) {
        return enqueueRead(() -> {
            try {
                SQLiteDatabase db = open();
                capture.flush(db);
                // One snapshot for both periods. Only query application names and spans for the selection.
                // 既要覆盖最早的对照夜，也要完整覆盖前七个自然日，不能用凌晨的起点截断日报基线。
                UsageReport.Range prior = range.weekBeforeSelection();
                long start = range.daily ? Math.min(range.night(StandbyReport.HISTORY).from, range.previousWeek().from)
                        : prior != null ? prior.from : range.from;
                List<Sample> rows = reportReadings(db, start, range.to);
                UsageReport report = new UsageReport(range, rows, spans(db, range, false));
                if (report.longGaps > 0) report.pendingGaps = legacyGaps(db, range).size();
                for (UsageReport.App entry : report.apps) entry.label = capture.label(entry.pkg);
                DailyReport daily = range.daily ? new DailyReport(report, rows) : null;
                WeeklyReport weekly = range.weekly ? new WeeklyReport(report, rows) : null;
                boolean unavailable = capture.unavailable;
                main.post(() -> callback.accept(report, daily, weekly, unavailable));
            } catch (SQLiteException e) { main.post(() -> callback.accept(null, null, null, true)); }
        });
    }
}
