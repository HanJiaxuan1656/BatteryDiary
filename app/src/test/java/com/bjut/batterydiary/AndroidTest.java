package com.bjut.batterydiary;

import android.app.Application;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.AlarmManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.appwidget.AppWidgetManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.database.sqlite.SQLiteDatabase;
import android.os.PowerManager;
import android.provider.Settings;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowBuild;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.shadows.ShadowAlarmManager.ScheduledAlarm;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowUsageStatsManager.EventBuilder;
import java.time.LocalDate;
import java.time.ZoneId;
import android.app.NotificationManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.os.BatteryManager;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.NumberPicker;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static android.os.BatteryManager.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "zh-rCN-w390dp-h844dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AndroidTest {
    private Application app;
    private ActivityController<MainActivity> screen;
    private Journal journal;

    @Before public void init() throws Exception {
        app = RuntimeEnvironment.getApplication();
        journal = Journal.get(app);
        journal.clear();
        RecorderService.prefs(app).edit().clear().commit();
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CURRENT_NOW, -1200000L);
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CHARGE_COUNTER, 3520000L);
        app.sendStickyBroadcast(reading(74, 0));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(read().isEmpty());
    }
    @After public void finish() throws Exception {
        if (screen != null) screen.pause().stop().destroy();
        read(); // Drain queued service writes before Robolectric resets the SQLite connections.
        journal.close();
    }
    private Intent reading(int level, int plug) {
        return new Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(EXTRA_LEVEL, level)
                .putExtra(EXTRA_PLUGGED, plug).putExtra(EXTRA_SCALE, 100)
                .putExtra(EXTRA_TEMPERATURE, 312).putExtra(EXTRA_VOLTAGE, 3930)
                .putExtra(EXTRA_TECHNOLOGY, "Li-ion").putExtra(EXTRA_CYCLE_COUNT, 86)
                .putExtra(EXTRA_HEALTH, BATTERY_HEALTH_GOOD)
                .putExtra(EXTRA_STATUS, plug == 0 ? BATTERY_STATUS_DISCHARGING : BATTERY_STATUS_CHARGING);
    }
    private void await(BooleanSupplier done) throws Exception {
        await(done, 500);
    }
    private void await(BooleanSupplier done, int attempts) throws Exception {
        for (int attempt=0; attempt<attempts; ++attempt) {
            shadowOf(Looper.getMainLooper()).idle();
            if (done.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("Timed out waiting for UI or journal");
    }
    private List<Sample> read() throws Exception {
        AtomicReference<List<Sample>> result = new AtomicReference<>();
        journal.load(0, RecorderService.prefs(app).getInt(RecorderService.DESIGN_KEY,0), result::set);
        await(() -> result.get() != null);
        return result.get();
    }
    private DiaryInventory inventory() throws Exception {
        AtomicReference<DiaryInventory> result = new AtomicReference<>();
        journal.inventory(result::set);
        await(() -> result.get() != null);
        return result.get();
    }
    private String history() throws Exception {
        AtomicReference<String> result = new AtomicReference<>();
        journal.diagnostics(Journal.MAX_EVENTS, result::set);
        await(() -> result.get() != null);
        return result.get();
    }
    private View find(View v, String target) { return find(v, target, false); }
    private View find(View v, String target, boolean exact) {
        if (v instanceof TextView) {
            String value = ((TextView) v).getText().toString();
            if (exact ? value.equals(target) : value.contains(target)) return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i=0; i<group.getChildCount(); i++) {
                View child = find(group.getChildAt(i), target, exact);
                if (child != null) return child;
            }
        }
        return null;
    }
    private View content() { return screen.get().findViewById(android.R.id.content); }
    private void shows(String target) throws Exception { await(() -> find(content(), target) != null); }
    private void click(String text) {
        View v = find(content(), text, true);
        assertNotNull(text, v);
        while (!v.isClickable()) v = (View) v.getParent();
        assertTrue(v.performClick());
    }
    private void draw(String file) throws Exception {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60));
        draw(file, content());
    }
    private void settleLayout() {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
    }
    private void touchChart(TrendChart chart, int type, float x) {
        MotionEvent e = MotionEvent.obtain(0,1,type,x,50,0);
        try { assertTrue(chart.onTouchEvent(e)); } finally { e.recycle(); }
    }
    private TrendChart trend() {
        ViewGroup box = (ViewGroup)find(content(),"净功率",true).getParent().getParent();
        for (int i = 0; i < box.getChildCount(); i++) {
            if (box.getChildAt(i) instanceof TrendChart) return (TrendChart) box.getChildAt(i);
        }
        throw new AssertionError("Missing trend chart");
    }
    @Test public void samePlugStickyServiceRestart() throws Exception {
        RecorderService.prefs(app).edit().putBoolean(RecorderService.ALERT_KEY,true).commit();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(true);
        app.sendStickyBroadcast(reading(82,1));
        RecorderService s1 = Robolectric.buildService(RecorderService.class).create().get();
        try {
            s1.onStartCommand(new Intent(),0,1);
            read();
            assertNotNull(shadowOf(nm).getNotification(2));
            nm.cancel(2);  // dismiss the first notification, don't unplug
            assertNull(shadowOf(nm).getNotification(2));
        } finally { s1.onDestroy(); }
        assertTrue(RecorderService.needsResume(app));
        RecorderService s2 = Robolectric.buildService(RecorderService.class).create().get();
        try {
            assertEquals(android.app.Service.START_STICKY, s2.onStartCommand(null,0,2));
            read();
            assertNull(shadowOf(nm).getNotification(2));
            app.sendStickyBroadcast(reading(81,0));
            app.sendStickyBroadcast(reading(83,1));
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(shadowOf(nm).getNotification(2));
        } finally { s2.onDestroy(); }
    }

    @Test public void rebootAndManualStopDoNotCarryOverAnOldReminder() throws Exception {
        RecorderService.prefs(app).edit().putBoolean(RecorderService.ALERT_KEY, true).commit();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(true);
        app.sendStickyBroadcast(reading(86, 1));
        for (int boot : new int[]{5, 6, 6}) {
            Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, boot);
            RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
            try {
                service.onStartCommand(new Intent(), 0, 1);
                read();
                assertNotNull(shadowOf(nm).getNotification(2));
                nm.cancel(2);
                if (boot == 6) RecorderService.stopRecording(app);
            } finally { service.onDestroy(); }
        }
    }

    @Test public void wallClockForwardDoesNotDeleteHistoryAndNormalExpiryResumes() {
        long now = System.currentTimeMillis(), elapsed = Analysis.DAY;
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("INSERT INTO reading (time,level) VALUES (?,80),(?,79)", new Object[]{now-min,now});
        db.execSQL("INSERT INTO foreground (begin_ms,end_ms,pkg) VALUES (?,?,?)",new Object[]{now-min,now,"example.test"});
        db.execSQL("INSERT INTO sampling_event VALUES(?, 'keep')", new Object[]{now});
        db.execSQL("INSERT INTO legacy_gap VALUES(1,?)",new Object[]{now});
        journal.pruneIfDue(db,now,elapsed,42);
        journal.pruneIfDue(db,now+Analysis.DAY,elapsed+Analysis.DAY,42);
        journal.pruneIfDue(db,now+32*Analysis.DAY,elapsed+Analysis.DAY+min,42);
        journal.pruneIfDue(db,now+Analysis.DAY+2*min,elapsed+Analysis.DAY+2*min,42);
        for (String table : new String[]{"reading","foreground","legacy_gap","sampling_event"}) {
            assertEquals(table,table.equals("reading") ? 2 : 1,android.database.DatabaseUtils.queryNumEntries(db,table));
        }
        // 临时回拨后再校回正确日期，旧数据仍应按真实经过的时间过期。
        journal.pruneIfDue(db, now - 365 * Analysis.DAY, elapsed + 2 * Analysis.DAY, 42);
        journal.pruneIfDue(db, now + 32 * Analysis.DAY, elapsed + 32 * Analysis.DAY, 42);
        for (String table : new String[]{"reading","foreground","legacy_gap","sampling_event"}) {
            assertEquals(table,0,android.database.DatabaseUtils.queryNumEntries(db,table));
        }
    }

    @Test public void rebootWithFutureClockWaitsForCorrectionBeforePruning() {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("INSERT INTO reading (time,level) VALUES (?,80)", new Object[]{now});
        journal.pruneIfDue(db, now, min, 71);
        journal.pruneIfDue(db, now + 40 * Analysis.DAY, min, 72);
        journal.pruneIfDue(db, now + 40 * Analysis.DAY + Analysis.HOUR, min + Analysis.HOUR, 72);
        assertEquals(1, android.database.DatabaseUtils.queryNumEntries(db, "reading"));
        journal.pruneIfDue(db, now + 2 * Analysis.HOUR, min + 2 * Analysis.HOUR, 72);
        journal.pruneIfDue(db, now + 42 * Analysis.DAY, min + 2 * Analysis.DAY, 72);
        assertEquals(1, android.database.DatabaseUtils.queryNumEntries(db, "reading"));
        journal.pruneIfDue(db, now + 31 * Analysis.DAY, min + 31 * Analysis.DAY, 72);
        assertEquals(0, android.database.DatabaseUtils.queryNumEntries(db, "reading"));
    }

    @Test public void oldQualityPageReload() throws Exception {
        LocalDate previous=LocalDate.now().minusDays(1);
        long origin=previous.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()+6*Analysis.HOUR;
        for (int i=0;i<12;i++) journal.add(videoSample(origin+i*4*min,92-i,i==0));
        read();
        screen=Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().quality(previous); shows("更早的时段");
        String first=Ui.date(origin, "HH:mm:ss") + " – " + Ui.date(origin+4*min, "HH:mm:ss");
        assertNull(find(content(),first));
        click("更早的时段"); shows(first); assertNull(find(content(),"更早的时段"));
        ViewGroup card = (ViewGroup)find(content(),"有采样延迟").getParent();
        settleLayout();
        QualityTimeline timeline=(QualityTimeline)card.getChildAt(2);
        MotionEvent event=MotionEvent.obtain(0,0,MotionEvent.ACTION_DOWN,timeline.getWidth()*.32f,timeline.getHeight()*.38f,0);
        try { assertTrue(timeline.onTouchEvent(event)); } finally { event.recycle(); }
        assertNull(find(content(),"点按或拖动色条"));
        String selected = ((TextView) card.getChildAt(4)).getText().toString();
        journal.add(videoSample(System.currentTimeMillis(),74,true));
        read(); settleLayout(); shows(first); shows(selected);
        assertNull(find(content(),"更早的时段"));
        screen.recreate(); shows(first); shows(selected);
        click("›"); shows("点按或拖动色条");
        assertNull(find(content(), first));
    }

    @Test public void blockedNotificationPreferenceCanStillBeDisabled() throws Exception {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        RecorderService.prefs(app).edit().putBoolean(RecorderService.ALERT_KEY,true).commit();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(false);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("通知已关闭");
        assertTrue(toggle("充到 80% 提醒").isChecked());
        draw("alert-blocked");
        click("充到 80% 提醒");
        assertFalse(RecorderService.prefs(app).getBoolean(RecorderService.ALERT_KEY,true));
        assertNull(shadowOf(screen.get()).getNextStartedActivity());
        screen.pause().stop(); shadowOf(nm).setNotificationsEnabled(true);
        screen.restart().start().resume().visible();
        assertFalse(toggle("充到 80% 提醒").isChecked());
        screen.get().navigate(4);
        assertFalse(toggle("充到 80% 提醒").isChecked());
    }

    @Test public void cancelledChartGestureRestoresCommittedSelection() throws Exception {
        long t = System.currentTimeMillis();
        for (int i = 0; i < 30; i++) journal.add(videoSample(t - (30-i)*min, 96-i, i == 0));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("趋势"); shows("有效采样"); settleLayout();
        TrendChart chart = trend();
        TextView readout = (TextView) find(content(), "67%", true);
        touchChart(chart, MotionEvent.ACTION_DOWN, chart.getWidth());
        touchChart(chart, MotionEvent.ACTION_UP, chart.getWidth());
        long old = screen.get().trendSelection;
        assertTrue(old > 0);
        String committed = chart.getContentDescription().toString();
        assertTrue(committed.endsWith("67%"));
        // 第二次手势改为纵向滚动，父容器会取消图表触摸。
        touchChart(chart, MotionEvent.ACTION_DOWN, 0);
        assertTrue(chart.getContentDescription().toString().endsWith("96%"));
        assertEquals("96%", readout.getText().toString());
        assertEquals(old, screen.get().trendSelection);
        touchChart(chart, MotionEvent.ACTION_CANCEL, 0);
        assertEquals(committed, chart.getContentDescription().toString());
        assertEquals("67%", readout.getText().toString());
        assertEquals(old,screen.get().trendSelection);
        assertEquals(old,chart.zoomFocus());
        click("温度"); assertEquals(old,trend().zoomFocus());
    }

    @Test public void zoomTracksSelectionMovesAndResetsAcrossMetricsAndRecreation() throws Exception {
        long end = System.currentTimeMillis() - min;
        for (int i=0;i<=240;i++) {
            int level = i<60 ? 40+i/2 : 70-(i-60)/10;
            journal.add(new Sample(end-(240-i)*min,level,i<60 ? 1 : 0,300+i/8,4000,
                    i<60 ? 2000000 : -1000000,0,i==0,Sample.UNLOCKED));
        }
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("趋势"); shows("有效采样"); settleLayout();
        assertEquals(241,trend().count);
        assertNull(find(content(),"还原",true));
        assertNull(find(content(),"缩小",true));
        touchChart(trend(),MotionEvent.ACTION_DOWN,0);
        touchChart(trend(),MotionEvent.ACTION_UP,0);
        assertTrue(trend().getContentDescription().toString().contains("接电    40%"));
        assertNotNull(find(content(), "40%", true));
        click("放大"); settleLayout();
        assertTrue(trend().count > 100 && trend().count < 140);
        assertEquals(40,trend().min,0);
        assertFalse(find(content(),"‹",true).isEnabled());
        click("放大");
        assertTrue(trend().getContentDescription().toString().contains("接电    40%"));
        assertEquals(40,trend().min,0);
        click("缩小");
        click("›"); click("放大"); settleLayout();
        long from = screen.get().trendFrom, to = screen.get().trendTo;
        int count = trend().count;
        assertTrue(count < 70 && count > 50);
        draw("trend-zoom");
        click("温度"); assertEquals(count,trend().count);
        click("净功率"); assertEquals(4,trend().min,0);
        assertNotNull(find(content(), "4.00W", true));
        screen.recreate(); shows("有效采样"); settleLayout();
        assertEquals(from,screen.get().trendFrom);
        assertEquals(to,screen.get().trendTo);
        assertEquals(count,trend().count);
        click("概览"); shows("电池温度"); click("趋势"); shows("有效采样");
        assertEquals(count,trend().count);
        click("缩小"); assertTrue(trend().count > count);
        click("还原"); assertEquals(241,trend().count);
        click("放大"); click("7 天"); shows("有效采样");
        assertEquals(0,screen.get().trendFrom); assertEquals(241,trend().count);
        click("放大"); click("概览"); shows("查看趋势"); click("查看趋势  ›"); shows("有效采样");
        assertEquals(0,screen.get().trendTo); assertEquals(241,trend().count);
        assertTrue(find(content(),"6 小时",true).isSelected());
    }

    @Test public void selectionFollowsTheSameReadingAcrossMetricsAndRefreshes() throws Exception {
        long start = System.currentTimeMillis() - 34*min;
        for (int i = 0; i <= 30; i++) journal.add(new Sample(start+i*min,90-i,0,290+i,
                4000, i == 0 ? Sample.NA : -1000000,4000000,i==0,Sample.UNLOCKED));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("趋势"); shows("有效采样"); settleLayout();
        touchChart(trend(),MotionEvent.ACTION_DOWN,0);
        touchChart(trend(),MotionEvent.ACTION_UP,0);
        assertEquals(start,trend().zoomFocus());
        click("温度");
        assertEquals(start,trend().zoomFocus());
        assertTrue(trend().getContentDescription().toString().endsWith("29.0°C"));
        assertNotNull(find(content(), "29.0°C", true));
        journal.add(videoSample(start+31*min,59,false));
        await(() -> find(content(),"有效采样") != null && trend().count == 32);
        assertEquals(start,trend().zoomFocus());
        screen.recreate(); shows("有效采样");
        assertEquals(start,trend().zoomFocus());
        click("净功率");
        assertFalse(trend().getContentDescription().toString().contains("选中"));
        click("6 小时"); shows("有效采样");
        assertFalse(trend().getContentDescription().toString().contains("选中"));
    }

    @Test public void chartPowerStripBreaksAtGapsAndRestartsEvenWithoutSensorReadings() {
        List<Sample> rows = java.util.Arrays.asList(
                new Sample(0,60,1,Sample.NA,3900,0,0,true),
                new Sample(10*min,70,1,Sample.NA,3900,0,0,false),
                new Sample(30*min,80,1,Sample.NA,3900,0,0,false),
                new Sample(40*min,80,1,Sample.NA,3900,0,0,true),
                new Sample(50*min,80,0,Sample.NA,3900,0,0,false),
                new Sample(60*min,78,0,Sample.NA,3900,0,0,false));
        TrendWindow all = new TrendWindow(rows,0,60*min,0,0);
        TrendChart plot = new TrendChart(app,rows,TrendChart.Metric.TEMPERATURE,all);
        assertEquals(0,plot.count);
        assertFalse(plot.isClickable());
        assertEquals("设备未提供这项数据",plot.getContentDescription());
        plot.layout(0,0,900,600);
        Bitmap image = Bitmap.createBitmap(900,600,Bitmap.Config.ARGB_8888);
        plot.draw(new Canvas(image));
        Ui ui = new Ui(app);
        int y = 600-ui.dp(27), left = ui.dp(38), width = 900-ui.dp(6)-left;
        assertEquals(ui.green,image.getPixel(left+width/12,y));
        for (int t : new int[]{20,35,45}) assertEquals(0,image.getPixel(left+width*t/60,y));
        assertEquals(app.getColor(R.color.blue),image.getPixel(left+width*11/12,y));
        image.recycle();
        TrendWindow gap = new TrendWindow(rows,0,60*min,12*min,27*min);
        TrendChart empty = new TrendChart(app,rows,TrendChart.Metric.LEVEL,gap);
        assertEquals("此时段没有记录",empty.getContentDescription());
        assertEquals(0,empty.count); assertTrue(Double.isNaN(empty.min));
        TrendChart single = new TrendChart(app,rows,TrendChart.Metric.LEVEL,gap.move(-1));
        assertEquals(1,single.count); assertEquals(70,single.min,0);
    }
    @Test public void levelCurveMarksOnlyObservedPowerStates() {
        List<Sample> rows = java.util.Arrays.asList(
                new Sample(0, 75, 1, 300, 4000, 0, 0, true),
                new Sample(10*min, 75, 1, 300, 4000, 0, 0, false),
                videoSample(20*min, 75, false), videoSample(30*min, 75, false));
        TrendChart plot = new TrendChart(app, rows, TrendChart.Metric.LEVEL, new TrendWindow(rows, 0, 30*min, 0, 0));
        plot.layout(0, 0, 900, 600);
        Bitmap image = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888);
        plot.draw(new Canvas(image));
        Ui ui = new Ui(app);
        int left = ui.dp(38), width = 900 - ui.dp(8) - left;
        int y = ui.dp(32) + (600 - ui.dp(32 + 27)) / 4;
        assertEquals(ui.green, image.getPixel(left + width / 6, y));
        assertEquals(0, image.getPixel(left + width / 2, y));
        assertEquals(ui.blue, image.getPixel(left + width * 5 / 6, y));
        image.recycle();
    }

    @Test public void chartDoesNotShadeInterruptionsOrRecorderBoundaries() {
        List<Sample> rows = java.util.Arrays.asList(
                videoSample(0,82,true), videoSample(10*min,80,false),
                videoSample(30*min,77,false), videoSample(40*min,75,true), videoSample(50*min,72,false));
        TrendChart plot = new TrendChart(app,rows,TrendChart.Metric.LEVEL,0,50*min,false);
        plot.layout(0,0,900,600);
        Bitmap image = Bitmap.createBitmap(900,600,Bitmap.Config.ARGB_8888);
        plot.draw(new Canvas(image));
        Ui ui = new Ui(app);
        int left = ui.dp(38), width = 900-ui.dp(6)-left;
        for (int t : new int[]{5,45}) assertNotEquals(0,image.getPixel(left+width*t/50,360));
        for (int t : new int[]{20,35}) assertEquals(0,image.getPixel(left+width*t/50,360));
        image.recycle();
    }

    @Test public void chartDragDoesNotRescanAWeekOfReadingsOnEveryFrame() {
        // 用访问次数而非机器耗时做回归门槛：每分钟一条，包含七天首尾。
        int[] reads = {0};
        List<Sample> rows = new java.util.AbstractList<Sample>() {
            @Override public int size() { return 7*24*60+1; }
            @Override public Sample get(int i) {
                reads[0]++;
                return videoSample(i*min,90-i%70,i==0);
            }
        };
        TrendChart chart = new TrendChart(app,rows,TrendChart.Metric.LEVEL,new TrendWindow(rows,0,7*Analysis.DAY,0,0));
        chart.layout(0,0,1080,640);
        Bitmap image = Bitmap.createBitmap(1080,640,Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        reads[0]=0;
        for (int x=0; x<1081; x+=54) {
            touchChart(chart,x==0?MotionEvent.ACTION_DOWN:MotionEvent.ACTION_MOVE,x);
            chart.draw(canvas);
        }
        assertTrue("touch and redraw read " + reads[0] + " samples", reads[0]<21*30);
        assertTrue(chart.getContentDescription().toString().endsWith("90%"));
        touchChart(chart,MotionEvent.ACTION_CANCEL,0);
        assertFalse(chart.getContentDescription().toString().contains("选中"));
        image.recycle();
    }
    @Test public void chartSkipsMissingValuesAndHandlesClockRollbackAndResize() {
        List<Sample> rows = java.util.Arrays.asList(
                new Sample(0,81,0,280,3900,0,0,true),
                new Sample(2*min,80,0,Sample.NA,3900,0,0,false),
                new Sample(5*min,78,0,310,3900,0,0,false),
                new Sample(4*min,79,0,300,3900,0,0,true));
        TrendChart chart = new TrendChart(app,rows,TrendChart.Metric.TEMPERATURE,0,5*min,true);
        assertEquals(3,chart.count);
        for (int width : new int[]{860,1200}) {
            chart.layout(0,0,width,600);
            touchChart(chart,MotionEvent.ACTION_DOWN,0);
            assertTrue(chart.getContentDescription().toString().endsWith("28.0°C"));
            touchChart(chart,MotionEvent.ACTION_MOVE,width*.82f);
            assertTrue(chart.getContentDescription().toString().endsWith("30.0°C"));
            touchChart(chart,MotionEvent.ACTION_UP,width);
            assertTrue(chart.getContentDescription().toString().endsWith("31.0°C"));
        }
    }
    private void draw(String file, View v) throws Exception {
        int w = v.getWidth(), h = v.getHeight();
        assertTrue(w > 0 && h > 0);
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(bitmap));
        String dir = System.getProperty("diary.screenshots");
        if (dir != null) {
            try (FileOutputStream out = new FileOutputStream(new File(dir,file+".png"))) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        }
        bitmap.recycle();
    }

    @Test public void qualityShowsSavedSourcesAndLocalReviewWithoutChangingHistory() throws Exception {
        UsageReport.Range day = yesterday();
        long base = day.from;
        SamplingStats stats = new SamplingStats();
        stats.boot = 5;
        for (int i = 0; i <= 22*60; i++) {
            // 留下延迟和真正的缺口，再充满一次；全部为合成的本机读数。
            if (i > 60 && i < 71 || i > 181 && i < 195 || i > 515 && i < 559 || i > 1160 && i < 1190) continue;
            long t = base + i*min;
            int level = i < 600 ? 92-i/12 : i <= 660 ? Math.min(100,42+i-600) : 100-(i-660)/14;
            int source = i >= 600 && i <= 660 ? 1 : 0;
            long asleep = i >= 71 ? 10*min : 0;
            journal.add(new Sample(t,level,source,310,3900,0,0,i==0,Sample.UNLOCKED),stats,
                    stats.record(t,i*min,i*min-asleep,i==0 ? "开启记录" : "定时采样",i==0));
        }
        int saved = read().size();
        AtomicReference<RecordingQuality> result = new AtomicReference<>();
        journal.quality(day,result::set);
        await(() -> result.get()!=null);
        assertEquals(saved-1,result.get().automatic);
        assertEquals(2,result.get().report.interruptions);
        assertEquals(RecordingQuality.Evidence.SLEEP,result.get().incidents.get(0).evidence);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹"); shows("查看当天记录质量"); click("查看当天记录质量  ›");
        shows("存在采样中断"); shows("深度休眠约 10 分钟"); shows("自动采样");
        settleLayout(); draw("quality120");
        ViewGroup card = (ViewGroup)find(content(),"存在采样中断").getParent();
        QualityTimeline timeline = (QualityTimeline)card.getChildAt(2);
        MotionEvent press = MotionEvent.obtain(0,0,MotionEvent.ACTION_DOWN,timeline.getWidth()*.52f,5,0);
        try { assertTrue(timeline.onTouchEvent(press)); } finally { press.recycle(); }
        assertNull(find(content(),"点按或拖动色条"));
        click("续航回测"); shows("平均绝对误差"); shows("充满所需时间"); settleLayout(); draw("backtest120");
        click("回测和校准规则");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(dialog).getMessage().toString().contains("至少 8 组"));
        dialog.dismiss();
        screen.recreate(); shows("平均绝对误差");
        screen.get().onBackPressed(); shows("存在采样中断");
        click("后台记录设置"); shows("电池优化"); screen.get().onBackPressed(); shows("存在采样中断");
        click("›"); shows("还没有可分析的间隔");
        screen.get().onBackPressed(); shows("按日"); shows("中断 2 次");
        assertEquals(saved,read().size());
        assertFalse(RecorderService.running());
        journal.clear(); read();
        AtomicReference<ForecastReview> cleared = new AtomicReference<>();
        journal.review(cleared::set);
        await(() -> cleared.get()!=null);
        assertTrue(cleared.get().hour.trials.isEmpty());
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-night-xhdpi")
    public void qualityOnCompactDeviceKeepsOldReadingsUnknownAndReturnsToSettings() throws Exception {
        RuntimeEnvironment.setFontScale(1.5f);
        long t = yesterday().from+5*Analysis.HOUR;
        journal.add(videoSample(t,80,true)); journal.add(videoSample(t+min,79,false));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4); click("记录质量"); shows("自动采样"); click("‹");
        shows("2 条旧版或导入读数来源未知"); shows("采样间隔正常");
        settleLayout(); draw("quality-dark120");
        click("如何读这张图？"); ShadowAlertDialog.getLatestAlertDialog().dismiss();
        screen.get().onBackPressed(); shows("本机数据"); click("续航回测"); shows("暂无可对照的充满记录");
        screen.get().onBackPressed(); shows("本机数据"); screen.get().onBackPressed(); shows("电池温度");
    }

    @Test public void quickReadingHistoryAndServiceStopsHaveDifferentSources() throws Exception {
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            long started = read().get(0).time;
            // 模拟计时只推进 Android 运行时间。落库还要求墙钟时间戳严格递增。
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));
            await(() -> System.currentTimeMillis() > started);
            RecorderService.checkpoint();
            List<Sample> saved = read();
            assertEquals(2, saved.size());
            await(() -> System.currentTimeMillis() > saved.get(1).time);
            RecorderService.stopRecording(app);
            assertEquals(3, read().size());
            SQLiteDatabase db = journal.getReadableDatabase();
            assertEquals(0, db.compileStatement("SELECT SUM(automatic) FROM reading").simpleQueryForLong());
            assertEquals(RecordingQuality.MANUAL, db.compileStatement("SELECT marker FROM reading ORDER BY rowid DESC LIMIT 1").simpleQueryForLong());
        } finally { service.onDestroy(); }
    }

    @Test public void duplicateUiChecksDoNotCreateAutoSamplesOrMaskAPowerChange() throws Exception {
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            List<Sample> started = read();
            assertEquals(1, started.size());
            // 即使下一条读数有新时间戳，也要被去重，而不是碰巧被同毫秒判重挡住。
            await(() -> System.currentTimeMillis() > started.get(0).time);
            for (int i=0;i<8;i++) RecorderService.checkpoint();
            assertEquals(1,read().size());
            app.sendStickyBroadcast(reading(74,1));
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(read().get(1).plugged());
            assertEquals(1,journal.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM reading WHERE automatic=1").simpleQueryForLong());
        } finally { service.onDestroy(); }
    }

    @Test public void missingDeviceAndScaledReadings() {
        assertNull(Battery.from(app, null, true));
        assertNull(Battery.from(app, reading(120, 0), true));
        assertNull(Battery.from(app, reading(10, 0).putExtra(EXTRA_PRESENT, false), true));
        Battery b = Battery.from(app, reading(140, 1).putExtra(EXTRA_SCALE, 200), true);
        assertEquals(70, b.value.level);
        assertEquals(4.716, b.value.watts(), .001);
        assertEquals(86, b.cycles);
        assertEquals("充电中", b.state());
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CURRENT_NOW, Long.MIN_VALUE);
        assertTrue(Double.isNaN(Battery.from(app, reading(50,0), false).value.watts()));
    }
    @Test public void duplicateBroadcastReusesOnlyAnUnchangedReadingAndKeepsNewChargeStatus() {
        Sample first = Battery.onChange(app,reading(55,1),null).value;
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CURRENT_NOW,450000);
        for (int i=0;i<50;i++) {
            Battery duplicate = Battery.onChange(app,reading(55,1).putExtra(EXTRA_TEMPERATURE,310+i),first);
            assertSame(first,duplicate.value);
        }
        Battery pause = Battery.onChange(app,reading(55,1).putExtra(EXTRA_STATUS,BATTERY_STATUS_NOT_CHARGING),first);
        assertSame(first,pause.value);
        assertTrue(pause.state().contains("暂停充电"));
        assertEquals(450000,Battery.from(app,reading(55,1),false).value.microamps);
        assertEquals(450000,Battery.onChange(app,reading(56,1),first).value.microamps);
        assertEquals(450000,Battery.onChange(app,reading(55,0),first).value.microamps);
        shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(first.screen==Sample.OFF);
        assertEquals(450000,Battery.onChange(app,reading(55,1),first).value.microamps);
        shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(first.screen!=Sample.OFF);
        Sample old = new Sample(first.time-min,55,1,300,3900,first.microamps,0,true,first.screen);
        assertEquals(450000,Battery.onChange(app,reading(55,1),old).value.microamps);
    }

    @Test public void duplicateBroadcastStillUpdatesPausedNotificationAndRetriesBlockedReminder() throws Exception {
        RecorderService.prefs(app).edit().putBoolean(RecorderService.ALERT_KEY,true)
                .putBoolean(RecorderService.CHARGE_GUARD_KEY,true).commit();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(false);
        app.sendStickyBroadcast(reading(82,1));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            assertEquals(1,read().size());
            assertNull(shadowOf(nm).getNotification(2));
            assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP,guard().getType());
            shadowOf(nm).setNotificationsEnabled(true);
            app.sendStickyBroadcast(reading(82,1));
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(shadowOf(nm).getNotification(2));
            nm.cancel(2);
            app.sendStickyBroadcast(reading(82,1).putExtra(EXTRA_STATUS,BATTERY_STATUS_NOT_CHARGING));
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shadowOf(nm).getNotification(1).extras.getCharSequence(android.app.Notification.EXTRA_TEXT)
                    .toString().contains("暂停充电"));
            assertEquals(AlarmManager.ELAPSED_REALTIME,guard().getType());
            assertEquals(1,read().size());
            assertNull(shadowOf(nm).getNotification(2));
            app.sendStickyBroadcast(reading(82,0)); shadowOf(Looper.getMainLooper()).idle();
            app.sendStickyBroadcast(reading(82,1)); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(3,read().size());
            assertNotNull(shadowOf(nm).getNotification(2));
        } finally { service.onDestroy(); }
    }
    @Test public void chargingHintPrefersSystemAndNeverPredictsWhenPausedOrFull() throws Exception {
        BatteryManager bm = app.getSystemService(BatteryManager.class);
        Intent plugged = reading(35, 1);
        Battery current = Battery.from(app, plugged, false);
        long end = current.value.time;
        Analysis.Session recent = new Analysis.Session(java.util.Arrays.asList(
                new Sample(end-5*min,30,1,300,3900,0,0,true),
                new Sample(end-3*min,32,1,300,3900,0,0,false),current.value),true);
        shadowOf(bm).setChargeTimeRemaining(-1);
        assertTrue(current.chargingHint(current.chargingForecast(app,recent)).contains("1 小时 5 分"));
        assertEquals("交流电源",current.chargingHint(current.chargingForecast(app,null)));
        shadowOf(bm).setChargeTimeRemaining(23*min);
        assertTrue(current.chargingHint(current.chargingForecast(app,recent)).contains("系统预计 23 分钟"));
        for (Intent state : new Intent[]{reading(35,1).putExtra(EXTRA_STATUS,BATTERY_STATUS_NOT_CHARGING),
                reading(35,1).putExtra(EXTRA_STATUS,BATTERY_STATUS_FULL),reading(100,1)}) {
            Battery paused = Battery.from(app,state,false);
            assertEquals("交流电源",paused.chargingHint(paused.chargingForecast(app,recent)));
        }
        app.sendStickyBroadcast(plugged);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("系统预计 23 分钟后充满");
        draw("charging-estimate");
        shadowOf(bm).setChargeTimeRemaining(45*min);
        click("系统预计 23 分钟后充满  ›");
        AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(details.getWindow().getDecorView(),"来自 Android 系统"));
        assertNotNull(find(details.getWindow().getDecorView(),"23 分钟"));
        details.dismiss();
        assertTrue(read().isEmpty());
    }

    @Test public void forecastOverviewUsesScreenScenarioAndExplainsTheSameSnapshot() throws Exception {
        usageAccess(false);
        shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            read();
            journal.clear();
            long now = System.currentTimeMillis();
            for (int i=0;i<=120;i++) {
                int level = i < 90 ? 82-i/45 : 80-(i-90)/5;
                journal.add(new Sample(now-(120-i)*min,level,0,310,3900,0,0,i==0,i<90 ? Sample.OFF : Sample.UNLOCKED));
            }
            read();
            screen = Robolectric.buildActivity(MainActivity.class).setup();
            shows("持续亮屏"); shows("约可用 6 小时 10 分");
            draw("forecast");
            click("约可用 6 小时 10 分  ›");
            AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
            View v = details.getWindow().getDecorView();
            assertNotNull(find(v,"持续亮屏 · 当前"));
            assertNotNull(find(v,"12.0%/h"));
            assertNotNull(find(v,"约 55 小时 30 分"));
            assertNotNull(find(v,"样本较多"));
            assertNotNull(find(v,"计算示例"));
            settleLayout(); draw("forecast-details",v);
            details.dismiss();
            app.sendStickyBroadcast(reading(74,1).putExtra(EXTRA_STATUS,BATTERY_STATUS_NOT_CHARGING));
            shows("暂停充电");
            assertNull(find(content(),"约可用"));
            click("交流电源  ›");
            details = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(details.getWindow().getDecorView(),"不估算充满时间"));
            details.dismiss();
        } finally { service.onDestroy(); }
    }

    private void setClock(AlertDialog editor, String name, int hour, int minute) {
        View label = find(editor.getWindow().getDecorView(),name,true);
        assertTrue(((View)label.getParent()).performClick());
        TimePickerDialog clock = (TimePickerDialog) ShadowAlertDialog.getLatestAlertDialog();
        clock.updateTime(hour,minute);
        clock.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settleLayout();
    }

    @Test public void customNightSavesBothClocksAndRecalculatesReportsWithoutTouchingReadings() throws Exception {
        usageAccess(false);
        long day = yesterday().from;
        for (int i=7;i>=1;i-=3) {
            long first = day-i*Analysis.DAY;
            journal.add(videoSample(first,86,true));
            journal.add(videoSample(first+15*min,83,false));
        }
        for (int i=0;i<=32;i++) journal.add(new Sample(day+i*15*min,95-i/4,0,310,3900,0,0,i==0,Sample.OFF));
        int count = read().size();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4);
        shows("23:00 – 07:00"); click("夜间待机时段");
        AlertDialog editor = ShadowAlertDialog.getLatestAlertDialog();
        setClock(editor,"开始时间",6,0);
        assertFalse(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        setClock(editor,"开始时间",2,0);
        setClock(editor,"结束时间",8,0);
        assertEquals("23:00 – 07:00",NightSettings.read(app).label());
        assertTrue(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        draw("night-editor",editor.getWindow().getDecorView());
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shows("02:00 – 08:00");
        screen.recreate(); shows("02:00 – 08:00");
        screen.get().onBackPressed();
        click("分析"); shows("按日"); click("‹"); shows("02:00 – ");
        shows("08:00  ·  覆盖 100.0%");
        assertNotNull(find(content(),"6 小时",true));
        assertNotNull(find(content(),"12.0%/h",true)); // 最早那个对照日零点的样本也应计入。
        click("近 8 晚明细  ›");
        AlertDialog history = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(history.getWindow().getDecorView(),"当天 02:00 至当天 08:00"));
        history.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        settleLayout();
        editor = ShadowAlertDialog.getLatestAlertDialog();
        editor.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        assertNotNull(find(editor.getWindow().getDecorView(),"前一天 23:00"));
        editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        assertEquals("02:00 – 08:00",NightSettings.read(app).label());
        AtomicReference<Journal.Overview> home = new AtomicReference<>();
        journal.overview(6*Analysis.HOUR,0,home::set);
        await(() -> home.get()!=null);
        assertEquals("02:00 – 08:00",home.get().night.range.schedule.label());
        assertEquals(count,read().size());
        screen.get().navigate(4); click("夜间待机时段");
        editor = ShadowAlertDialog.getLatestAlertDialog();
        editor.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shows("23:00 – 07:00");
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-night-xhdpi")
    public void drainEvidenceSmallScreenLinksMeasuredAppAndKeepsStandbySeparate() throws Exception {
        usageAccess(false);
        fakeApp("test.reader","阅读器");
        long start = yesterday().from+9*Analysis.HOUR;
        for (int i=0;i<=9;i++) journal.add(new Sample(start+i*5*min,90-Math.min(i,3)*2-Math.max(0,i-3)/3,
                0,310+i*5,3900,0,0,i==0,i<3 ? Sample.UNLOCKED : Sample.OFF));
        read();
        journal.getWritableDatabase().execSQL("INSERT INTO foreground VALUES(?,?,?,0)",new Object[]{start,start+14*min,"test.reader"});
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹"); shows("掉电较快的时段");
        shows("90% → 84%"); shows("84% → 82%");
        click("查看线索  ›");
        AlertDialog evidence = ShadowAlertDialog.getLatestAlertDialog();
        View v = evidence.getWindow().getDecorView();
        assertNotNull(find(v,"24.0%/h"));
        assertNotNull(find(v,"4.0%/h"));
        assertNotNull(find(v,"31.0°C → 32.5°C"));
        assertNotNull(find(v,"“阅读器”使用最久，共 14 分钟"));
        assertNotNull(find(v,"不能据此确定耗电原因"));
        settleLayout(); draw("peak-details",v);
        evidence.dismiss();
        click("按周"); shows("按周");
        assertNull(find(content(),"掉电较快的时段"));
    }
    @Test public void diaryShowsFullCycleAndInteractiveSpeedChartWithoutChargeCounter() throws Exception {
        long t = yesterday().from + 10*Analysis.HOUR;
        for (int n = 0; n <= 20; n++) {
            int level = n < 10 ? 70 + 2*n : 90 + n-10;
            journal.add(new Sample(t+n*min,level,1,310,3980,Sample.NA,Sample.NA,n==0,Sample.OFF));
        }
        journal.add(videoSample(t+21*min,100,false));
        journal.add(videoSample(t+32*min,97,false));
        assertEquals(23,read().size());
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("日记"); shows("上次充满后"); shows("3.0%"); shows("11 分钟");
        draw("cycle-summary");
        assertNull(find(content(), "接电", true));
        assertNull(find(content(), "接电  "));
        click("充电"); await(() -> find(content(), "上次充满后") == null);
        click("充电  70% → 100%");
        AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
        View dialog = details.getWindow().getDecorView();
        assertNotNull(find(dialog, "充电详情", true));
        assertNotNull(find(dialog, "1.50%/分"));
        View title = find(dialog, "充电速度", true);
        assertNotNull(title);
        LinearLayout body = (LinearLayout) title.getParent();
        TrendChart speed = (TrendChart) body.getChildAt(body.indexOfChild(title)+1);
        assertEquals(18,speed.count);
        assertEquals(1,speed.min,.001);
        assertEquals(2,speed.max,.001);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        assertTrue(speed.onTouchEvent(MotionEvent.obtain(0,0,MotionEvent.ACTION_DOWN,0,10,0)));
        assertTrue(speed.onTouchEvent(MotionEvent.obtain(0,1,MotionEvent.ACTION_UP,speed.getWidth(),10,0)));
        draw("charge-details",dialog);
        details.dismiss();
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-night-xhdpi")
    public void protectedChargeCycleShowsPartialLabelAndExcludesUnknownTime() throws Exception {
        long t = yesterday().from + 10*Analysis.HOUR;
        journal.add(new Sample(t,70,1,310,3980,0,0,true,Sample.OFF));
        journal.add(new Sample(t+8*min,80,1,310,3980,0,0,false,Sample.OFF));
        journal.add(videoSample(t+9*min,80,false));
        journal.add(videoSample(t+15*min,79,false));
        journal.add(videoSample(t+45*min,72,false));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("日记"); shows("最近一次充电后"); shows("拔线 80%"); shows("1.0%");
        shows("停录或采样中断 30 分钟");
        assertNull(find(content(),"上次充满后"));
        draw("cycle-compact");
        click("充电  70% → 80%");
        AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
        View dialog = details.getWindow().getDecorView();
        assertNotNull(find(dialog,"1.25%/分"));
        assertNotNull(find(dialog,"相隔 3–5 分钟"));
        assertNull(find(dialog,"充电速度",true));
        details.dismiss();
    }
    @Test public void widgetUpdatesWithoutRecordingAndOpensOverview() throws Exception {
        org.robolectric.shadows.ShadowAppWidgetManager widgets = shadowOf(AppWidgetManager.getInstance(app));
        int id = widgets.createWidget(BatteryWidget.class, R.layout.battery_widget);
        View host = widgets.getViewFor(id);
        assertNotNull(find(host, "74%  ·  31.2°C"));
        assertNotNull(find(host, "放电中"));
        int dp = (int)app.getResources().getDisplayMetrics().density;
        host.measure(View.MeasureSpec.makeMeasureSpec(180*dp, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(74*dp, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 180*dp, 74*dp);
        draw("widget", host);
        Intent now = reading(89, 1);
        now.removeExtra(EXTRA_TEMPERATURE);
        app.sendStickyBroadcast(now);
        assertTrue(host.findViewById(R.id.widget_refresh).performClick());
        await(() -> find(widgets.getViewFor(id), "89%", true) != null);
        assertNotNull(find(widgets.getViewFor(id), "充电中"));
        assertTrue(widgets.getViewFor(id).findViewById(R.id.widget_open).performClick());
        Intent open = shadowOf(app).getNextStartedActivity();
        assertEquals(BatteryWidget.OPEN, open.getAction());
        assertEquals(MainActivity.class.getName(), open.getComponent().getClassName());
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("健康"); shows("电池容量");
        screen.get().onNewIntent(open);
        shows("89%");
        assertFalse(RecorderService.running());
        assertTrue(read().isEmpty());
    }
    @Test public void unavailableWidgetClearsStaleReadings() {
        View view = BatteryWidget.views(app, Battery.read(app, false)).apply(app, new LinearLayout(app));
        assertNotNull(find(view, "放电中"));
        BatteryWidget.views(app, null).reapply(app, view);
        assertNotNull(find(view, "读数暂不可用"));
        assertNull(find(view, "放电中"));
        assertNotNull(find(view, app.getString(R.string.widget_hint)));
    }
    @Test public void localDataSurvivesReopenAndClears() throws Exception {
        journal.add(Battery.from(app, reading(52, 1), true).value);
        assertEquals(1, read().size());
        journal.close();
        Sample saved = read().get(0);
        assertEquals(52, saved.level);
        assertTrue(saved.boundary);
        assertEquals(3520000, saved.microampHours);
        journal.clear();
        assertTrue(read().isEmpty());
    }
    @Test public void failedRestoreRollsBackBothTablesThenValidRestoreReplacesThem() throws Exception {
        long now = System.currentTimeMillis();
        journal.event("恢复前的诊断");
        journal.add(new Sample(now-120000, 81, 0, 310, 3900, 30, 3000000, true, Sample.UNLOCKED));
        assertEquals(1, read().size());
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("INSERT INTO foreground (begin_ms,end_ms,pkg,recovered) VALUES(?,?,?,1)", new Object[]{now-120000, now-60000, "example.old"});
        AtomicReference<DiaryArchive> saved = new AtomicReference<>();
        journal.snapshot(true, saved::set);
        await(() -> saved.get() != null);
        assertEquals("example.old", saved.get().spans.get(0).pkg);
        db.execSQL("UPDATE reading SET level=45");
        db.execSQL("UPDATE foreground SET pkg='example.current'");
        db.execSQL("CREATE TRIGGER fail BEFORE INSERT ON foreground BEGIN SELECT RAISE(ABORT, 'test'); END");
        AtomicReference<Boolean> result = new AtomicReference<>();
        journal.restore(saved.get(), inventory(), result::set);
        await(() -> result.get() != null);
        assertFalse(result.get());
        assertFalse(journal.restoring());
        assertTrue(history().contains("恢复前的诊断"));
        assertEquals(45, read().get(0).level);
        assertEquals("example.current", db.compileStatement("SELECT pkg FROM foreground").simpleQueryForString());
        db.execSQL("DROP TRIGGER fail");
        result.set(null);
        journal.restore(saved.get(), inventory(), result::set);
        await(() -> result.get() != null);
        assertTrue(result.get());
        assertEquals(81, read().get(0).level);
        assertEquals("example.old", db.compileStatement("SELECT pkg FROM foreground").simpleQueryForString());
        assertEquals(1, db.compileStatement("SELECT recovered FROM foreground").simpleQueryForLong());
        assertTrue(history().isEmpty());
    }
    private void oldReadingTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE old_reading AS SELECT " + Journal.FIELDS + " FROM reading");
        db.execSQL("DROP TABLE reading");
        db.execSQL("ALTER TABLE old_reading RENAME TO reading");
        db.execSQL("CREATE INDEX reading_time ON reading(time)");
    }
    @Test public void versionThreeKeepsBatteryAndAppTimeAndAddsBoundedLocalHistory() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now - min, 78, true));
        assertEquals(1, read().size());
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("INSERT INTO foreground VALUES(?,?,?,0)", new Object[]{now-min, now, "example.keep"});
        db.execSQL("DROP TABLE sampling_event");
        oldReadingTable(db);
        db.setVersion(3);
        journal.close();
        assertEquals(78, read().get(0).level);
        assertTrue(history().isEmpty());
        db = journal.getWritableDatabase();
        assertEquals(5, db.getVersion());
        assertEquals("example.keep", db.compileStatement("SELECT pkg FROM foreground").simpleQueryForString());
        db.execSQL("INSERT INTO sampling_event VALUES(?, 'expired')", new Object[]{now - 8*Analysis.DAY});
        journal.event("retained");
        assertFalse(history().contains("expired"));
        assertTrue(history().contains("retained"));
        db.beginTransaction();
        try {
            for (int i=0; i<Journal.MAX_EVENTS; ++i) {
                db.execSQL("INSERT INTO sampling_event VALUES(?, 'test')", new Object[]{now});
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        journal.event("latest");
        String[] entries = history().split("\n");
        assertEquals(Journal.MAX_EVENTS, entries.length);
        assertTrue(entries[0].endsWith("latest"));
        assertEquals(Journal.MAX_EVENTS, db.compileStatement("SELECT count(*) FROM sampling_event").simpleQueryForLong());
    }
    @Test public void diagnosticFailuresDoNotBlockSampling() throws Exception {
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_log BEFORE INSERT ON sampling_event BEGIN SELECT RAISE(ABORT, 'test'); END");
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertEquals(1, read().size());
            assertTrue(history().isEmpty());
            assertFalse(journal.error);
            assertFalse(RecorderService.diagnostics().contains("写入失败"));
        } finally {
            service.onDestroy();
            db.execSQL("DROP TRIGGER reject_log");
        }
    }
    @Test public void stoppedRecorderExportsOnlyDiagnosticsThroughDocumentPicker() throws Exception {
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            RecorderService.stopRecording(app);
        } finally { service.onDestroy(); }
        read();
        journal.close();
        assertTrue(history().contains("手动停止记录"));
        long now = System.currentTimeMillis();
        journal.getWritableDatabase().execSQL("INSERT INTO foreground VALUES(?,?,?,0)",
                new Object[]{now-min, now, "example.private"});
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4);
        click("后台采样诊断");
        AlertDialog diagnosis = ShadowAlertDialog.getLatestAlertDialog();
        await(() -> shadowOf(diagnosis).getMessage().toString().contains("手动停止记录"));
        diagnosis.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog explain = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(explain).getMessage().toString().contains("不含应用包名"));
        explain.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Intent create = shadowOf(app).getNextStartedActivity();
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, create.getAction());
        assertEquals("text/plain", create.getType());
        assertTrue(create.getStringExtra(Intent.EXTRA_TITLE).endsWith("-diagnostics.txt"));
        android.net.Uri uri = android.net.Uri.parse("content://documents/diagnostics");
        java.io.ByteArrayOutputStream txt = new java.io.ByteArrayOutputStream();
        shadowOf(app.getContentResolver()).registerOutputStream(uri, txt);
        screen.get().onActivityResult(DiaryFiles.DIAGNOSTICS, -1, new Intent().setData(uri));
        await(() -> !ShadowAlertDialog.getLatestAlertDialog().isShowing());
        String exported = txt.toString("UTF-8");
        assertTrue(exported.contains(BuildConfig.VERSION_NAME));
        assertTrue(exported.contains("连续记录未运行"));
        assertTrue(exported.contains("电池优化"));
        assertTrue(exported.indexOf("手动停止记录") < exported.indexOf("首次保存"));
        assertTrue(exported.substring(exported.indexOf("首次保存")).contains("v" + BuildConfig.VERSION_NAME));
        assertTrue(exported.contains("手动停止记录"));
        assertFalse(exported.contains("example.private"));
        assertFalse(exported.contains(app.getPackageName()));
        assertFalse(RecorderService.running());
        RecorderService.clearHistory(app);
        assertTrue(history().isEmpty());
    }
    @Test public void restoreAndRecorderAreMutuallyExclusive() throws Exception {
        Sample row = Battery.from(app, reading(56, 0), true).value;
        DiaryArchive archive = new DiaryArchive(row.time, java.util.Collections.singletonList(row),
                java.util.Collections.emptyList());
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            AtomicReference<Boolean> result = new AtomicReference<>();
            DiaryInventory before = inventory();
            journal.restore(archive, before, result::set);
            assertTrue(journal.restoring());
            AtomicReference<Boolean> duplicate = new AtomicReference<>();
            journal.restore(archive, before, duplicate::set);
            assertEquals(Boolean.FALSE, duplicate.get());
            service.onStartCommand(new Intent(), 0, 1);
            assertFalse(RecorderService.running());
            await(() -> result.get() != null);
            assertTrue(result.get());
            assertFalse(journal.restoring());
            assertEquals(56, read().get(0).level);
            service.onStartCommand(new Intent(), 0, 2);
            assertTrue(RecorderService.running());
            journal.restore(archive, before, result::set);
            assertEquals(Boolean.FALSE, result.get());
        } finally { service.onDestroy(); }
        read();
    }
    @Test public void filePickerAndCancelledValidationDoNotReplaceHistory() throws Exception {
        Sample s = Battery.from(app, reading(67, 0), true).value;
        journal.add(s);
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4); click("导出与备份");
        shadowOf(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(0);
        AlertDialog explain = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(explain).getMessage().toString().contains("不含应用包名"));
        explain.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Intent create = shadowOf(app).getNextStartedActivity();
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, create.getAction());
        assertEquals("text/csv", create.getType());
        assertTrue(create.getStringExtra(Intent.EXTRA_TITLE).endsWith(".csv"));
        android.net.Uri uri = android.net.Uri.parse("content://documents/history");
        Intent picked = new Intent().setData(uri);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        new DiaryArchive(s.time, java.util.Collections.singletonList(s), java.util.Collections.emptyList()).write(bytes);
        shadowOf(app.getContentResolver()).registerInputStream(uri, new java.io.ByteArrayInputStream(bytes.toByteArray()));
        screen.get().onActivityResult(DiaryFiles.RESTORE, -1, picked);
        AlertDialog check = ShadowAlertDialog.getLatestAlertDialog();
        check.cancel();
        java.io.ByteArrayOutputStream csv = new java.io.ByteArrayOutputStream();
        shadowOf(app.getContentResolver()).registerOutputStream(uri, csv);
        screen.get().onActivityResult(DiaryFiles.CSV, -1, picked);
        await(() -> !ShadowAlertDialog.getLatestAlertDialog().isShowing());
        assertTrue(csv.toString("UTF-8").contains("Z,67,0,31.2,"));
        assertEquals(67, read().get(0).level);
    }
    @Test public void backupRequiresExplicitConfirmationAndRestoresOnlyValidatedBytes() throws Exception {
        journal.add(Battery.from(app, reading(64, 0), true).value);
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4); click("导出与备份");
        AlertDialog menu = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(menu.isShowing());
        menu.dismiss();
        android.net.Uri uri = android.net.Uri.parse("content://documents/diary.bdj");
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        shadowOf(app.getContentResolver()).registerOutputStream(uri, bytes);
        Intent picked = new Intent().setData(uri);
        screen.get().onActivityResult(DiaryFiles.BACKUP, -1, picked);
        await(() -> !ShadowAlertDialog.getLatestAlertDialog().isShowing());
        assertTrue(bytes.size() > 0);
        journal.clear();
        journal.add(Battery.from(app, reading(32, 0), true).value);
        read();
        for (int choice : new int[]{AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE}) {
            shadowOf(app.getContentResolver()).registerInputStream(uri, new java.io.ByteArrayInputStream(bytes.toByteArray()));
            screen.get().onActivityResult(DiaryFiles.RESTORE, -1, picked);
            await(() -> "替换当前日记？".contentEquals(shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getTitle()));
            assertEquals(32, read().get(0).level);
            AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(80));
            draw("restore", confirm.getWindow().getDecorView());
            confirm.getButton(choice).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(choice == AlertDialog.BUTTON_POSITIVE ? 64 : 32, read().get(0).level);
        }
    }
    @Test public void batteryOnlyBackupOmitsAppsAndWarnsBeforeReplacingNewerData() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now - 10 * min, 80, true));
        journal.add(videoSample(now - 8 * min, 79, false));
        read();
        journal.getWritableDatabase().execSQL("INSERT INTO foreground VALUES(?,?,?,0)",
                new Object[]{now - 10 * min, now - 8 * min, "example.private"});
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4);
        click("导出与备份");
        AlertDialog menu = ShadowAlertDialog.getLatestAlertDialog();
        settleLayout();
        draw("backup-menu", menu.getWindow().getDecorView());
        shadowOf(menu).clickOnItem(2);
        AlertDialog explain = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(explain).getMessage().toString().contains("不含应用包名"));
        explain.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Intent create = shadowOf(app).getNextStartedActivity();
        assertTrue(create.getStringExtra(Intent.EXTRA_TITLE).endsWith("-battery.bdj"));
        android.net.Uri uri = android.net.Uri.parse("content://documents/battery.bdj");
        Intent picked = new Intent().setData(uri);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        shadowOf(app.getContentResolver()).registerOutputStream(uri, out);
        screen.get().onActivityResult(DiaryFiles.BATTERY_ONLY, -1, picked);
        await(() -> !ShadowAlertDialog.getLatestAlertDialog().isShowing());
        DiaryArchive archive = DiaryArchive.read(new java.io.ByteArrayInputStream(out.toByteArray()), System.currentTimeMillis());
        assertEquals(2, archive.rows.size());
        assertTrue(archive.spans.isEmpty());
        assertFalse(out.toString("ISO-8859-1").contains("example.private"));
        journal.add(videoSample(now - min, 77, false));
        shadowOf(app.getContentResolver()).registerInputStream(uri, new java.io.ByteArrayInputStream(out.toByteArray()));
        screen.get().onActivityResult(DiaryFiles.RESTORE, -1, picked);
        await(() -> "替换当前日记？".contentEquals(shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getTitle()));
        AlertDialog preview = ShadowAlertDialog.getLatestAlertDialog();
        String message = shadowOf(preview).getMessage().toString();
        assertTrue(message.contains("3 条采样、1 段应用记录"));
        assertTrue(message.contains("2 条采样、0 段应用记录"));
        assertTrue(message.contains("本机有更新的采样"));
        assertTrue(message.contains("应用记录会清空"));
        settleLayout();
        draw("backup-compare", preview.getWindow().getDecorView());
        preview.cancel();
        assertEquals(3, read().size());
        assertEquals(1, inventory().spans);
    }

    @Test public void restoreRechecksCurrentInventoryBeforeDeletingAnything() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now - min, 79, true));
        journal.event("原诊断");
        DiaryInventory preview = inventory();
        DiaryArchive archive = new DiaryArchive(now, java.util.Arrays.asList(
                videoSample(now - 3 * min, 52, true), videoSample(now - 5 * min, 51, false)),
                java.util.Collections.emptyList());
        assertEquals(now - 3 * min, DiaryInventory.of(archive).latest);
        assertEquals(now - 5 * min, DiaryInventory.of(archive).earliest);
        journal.add(videoSample(now, 78, false));
        AtomicReference<Boolean> result = new AtomicReference<>();
        journal.restore(archive, preview, result::set);
        await(() -> result.get() != null);
        assertFalse(result.get());
        assertFalse(journal.restoring());
        assertEquals(78, read().get(1).level);
        assertTrue(history().contains("原诊断"));
    }

    @Test public void archiveExpiringDuringConfirmationCannotEraseLocalDiary() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now - min, 67, true));
        DiaryInventory preview = inventory();
        DiaryArchive file = new DiaryArchive(now - 29 * Analysis.DAY,
                java.util.Collections.singletonList(videoSample(now - 30 * Analysis.DAY - min, 55, true)),
                java.util.Collections.emptyList());
        // 两分钟前预览尚未到期，现在确认时已超出 30 天。直接传入文件解析的预览时刻，
        // 不把 Android 的运行计时器当作 System.currentTimeMillis() 的墙上时钟。
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        file.write(bytes);
        DiaryArchive old = DiaryArchive.read(new java.io.ByteArrayInputStream(bytes.toByteArray()), now - 2 * min);
        assertEquals(1, old.rows.size());
        AtomicReference<Boolean> result = new AtomicReference<>();
        journal.restore(old, preview, result::set);
        await(() -> result.get() != null);
        assertFalse(result.get());
        assertEquals(67, read().get(0).level);
    }

    @Test public void serviceRecordsTransitionsAndAlerts() throws Exception {
        RecorderService.prefs(app).edit().putBoolean(RecorderService.ALERT_KEY, true).commit();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(true);
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertTrue(RecorderService.running());
            assertEquals(1, read().size());
            app.sendStickyBroadcast(reading(80, 1));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2, read().size());
            assertNotNull(shadowOf(nm).getNotification(2));
            app.sendStickyBroadcast(reading(81, 0));
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(nm).getNotification(2));
        } finally { service.onDestroy(); }
        assertFalse(RecorderService.running());
    }
    @Test public void unplugCancelsReminderBeforeStickyStateCatchesUpAndRearmsOnReconnect() throws Exception {
        RecorderService.prefs(app).edit().putBoolean(RecorderService.ALERT_KEY,true).commit();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(true);
        app.sendStickyBroadcast(reading(82,1));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(shadowOf(nm).getNotification(2));
            app.sendBroadcast(new Intent(Intent.ACTION_POWER_DISCONNECTED));
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(nm).getNotification(2));
            app.sendStickyBroadcast(reading(83,1));
            RecorderService.checkpoint();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(nm).getNotification(2));
            app.sendBroadcast(new Intent(Intent.ACTION_POWER_CONNECTED));
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(shadowOf(nm).getNotification(2));
            List<Sample> rows = read();
            assertTrue(rows.size() >= 2 && rows.get(rows.size()-1).boundary);
        } finally { service.onDestroy(); }
    }

    @Test public void missingReconnectSignalCannotBlockFutureSampling() throws Exception {
        app.sendStickyBroadcast(reading(73,1));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            int before = read().size();
            app.sendBroadcast(new Intent(Intent.ACTION_POWER_DISCONNECTED));
            shadowOf(Looper.getMainLooper()).idle();
            RecorderService.checkpoint();
            assertEquals(before,read().size());
            ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofMinutes(1));
            app.sendBroadcast(new Intent(Intent.ACTION_TIME_TICK));
            shadowOf(Looper.getMainLooper()).idle();
            List<Sample> rows = read();
            assertEquals(before+1,rows.size());
            assertTrue(rows.get(before).boundary);
            assertTrue(rows.get(before).plugged());
        } finally { service.onDestroy(); }
    }

    @Test public void pausedChargingRefreshesWidgetWithoutSavingDuplicateReading() throws Exception {
        org.robolectric.shadows.ShadowAppWidgetManager widgets = shadowOf(AppWidgetManager.getInstance(app));
        int id = widgets.createWidget(BatteryWidget.class,R.layout.battery_widget);
        app.sendStickyBroadcast(reading(73,1));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(find(widgets.getViewFor(id),"充电中"));
            int before = read().size();
            app.sendStickyBroadcast(reading(73,1).putExtra(EXTRA_STATUS,BATTERY_STATUS_NOT_CHARGING));
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(find(widgets.getViewFor(id),"暂停充电"));
            assertEquals(before, read().size());
        } finally { service.onDestroy(); }
    }

    private boolean guardReplaced(ScheduledAlarm fired) {
        // 后台线程触发时会撤下旧任务再登记新任务。每轮只读取一次，避免两次查询之间
        // 正好清掉旧监听器，导致测试解引用空值；仍须确认唯一的新任务已经重新安排。
        ScheduledAlarm current = guard();
        return current != null && current.onAlarmListener != fired.onAlarmListener;
    }
    private ScheduledAlarm guard() {
        ScheduledAlarm found = null;
        for (ScheduledAlarm alarm : shadowOf(app.getSystemService(AlarmManager.class)).getScheduledAlarms()) {
            if (SamplingGuard.TAG.equals(alarm.getTag())) {
                assertNull("only one sample alarm may be pending", found);
                found = alarm;
            }
        }
        return found;
    }
    @Test public void guardOnlyWakesWhileChargingWithExplicitOptIn() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4);
        assertFalse(toggle("充电时加强采样").isChecked());
        app.sendStickyBroadcast(reading(29, 1));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            ScheduledAlarm normal = guard();
            assertEquals(AlarmManager.ELAPSED_REALTIME, normal.getType());
            assertTrue(normal.getWindowLengthMs() >= 10*min);
            assertFalse(normal.isAllowWhileIdle());
            gesture(toggle("充电时加强采样"), true, false);
            assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, guard().getType());
            normal.onAlarmListener.onAlarm(); // Late delivery of the cancelled timer.
            assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, guard().getType());
            app.sendBroadcast(new Intent(Intent.ACTION_POWER_DISCONNECTED));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(AlarmManager.ELAPSED_REALTIME, guard().getType());
            RecorderService.checkpoint(); // Sticky battery state still says charging.
            assertEquals(AlarmManager.ELAPSED_REALTIME, guard().getType());
            app.sendBroadcast(new Intent(Intent.ACTION_POWER_CONNECTED));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, guard().getType());
            for (Intent state : new Intent[]{reading(29, 1).putExtra(EXTRA_STATUS, BATTERY_STATUS_NOT_CHARGING),
                    reading(95, 1).putExtra(EXTRA_STATUS, BATTERY_STATUS_FULL), reading(100, 1), reading(52, 0)}) {
                app.sendStickyBroadcast(state);
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(AlarmManager.ELAPSED_REALTIME, guard().getType());
                app.sendStickyBroadcast(reading(52, 1));
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, guard().getType());
            }
            click("充电时加强采样");
            assertEquals(AlarmManager.ELAPSED_REALTIME, guard().getType());
            click("后台采样诊断");
            AlertDialog diagnosis = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(shadowOf(diagnosis).getMessage().toString().contains("不唤醒处理器"));
            diagnosis.dismiss();
            RecorderService.stopRecording(app);
            assertNull(guard());
        } finally { service.onDestroy(); }
    }
    @Test public void guardRearmsAfterSleepAndNeverResumesAfterClear() throws Exception {
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertEquals(1, read().size());
            ScheduledAlarm first = guard();
            assertEquals(SystemClock.elapsedRealtime() + 3*min, first.getTriggerAtMs());
            ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofMillis(2*min));
            app.sendStickyBroadcast(reading(74, 0));
            shadowOf(Looper.getMainLooper()).idle();
            assertSame(first.onAlarmListener, guard().onAlarmListener);
            ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofMillis(15*min));
            shadowOf(app.getSystemService(KeyguardManager.class)).setKeyguardLocked(true);
            shadowOf(app.getSystemService(AlarmManager.class)).fireAlarm(first);
            await(() -> guardReplaced(first));
            assertEquals(2, read().size());
            assertTrue(RecorderService.diagnostics().contains("（系统兜底）"));
            assertTrue(RecorderService.diagnostics().contains("深度休眠约 17 分钟"));
            ScheduledAlarm next = guard();
            RecorderService.clearHistory(app);
            assertNull(guard());
            next.onAlarmListener.onAlarm();
            app.sendStickyBroadcast(reading(56, 1));
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(guard());
            assertTrue(read().isEmpty());
        } finally { service.onDestroy(); }
        assertNull(guard());
    }
    @Test public void guardRetriesInvalidBatteryAndMinuteSignalCanSampleWithoutActivity() throws Exception {
        app.sendStickyBroadcast(reading(120, 0));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertTrue(read().isEmpty());
            ScheduledAlarm old = guard();
            shadowOf(app.getSystemService(AlarmManager.class)).fireAlarm(old);
            await(() -> guardReplaced(old));
            assertTrue(RecorderService.diagnostics().contains("未取得有效读数"));
            app.sendStickyBroadcast(reading(74, 0));
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(read().get(0).boundary);
            shadowOf(app.getSystemService(KeyguardManager.class)).setKeyguardLocked(true);
            app.sendBroadcast(new Intent(Intent.ACTION_TIME_TICK));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, read().size());
            ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofMillis(min));
            app.sendBroadcast(new Intent(Intent.ACTION_TIME_TICK));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(Sample.LOCKED, read().get(1).screen);
            assertTrue(RecorderService.diagnostics().contains("系统分钟广播"));
        } finally { service.onDestroy(); }
        assertNull(guard());
    }
    @Test public void timerSamplesWithoutPumpingTheMainThread() throws Exception {
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertEquals(1, read().size());
            shadowOf(app.getSystemService(KeyguardManager.class)).setKeyguardLocked(true);
            ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(1));
            for (int i=0; i<500 && !RecorderService.diagnostics().contains("定时采样"); ++i) Thread.sleep(10);
            assertTrue(RecorderService.diagnostics().contains("定时采样"));
            assertEquals(Sample.LOCKED, read().get(1).screen);
        } finally { service.onDestroy(); }
    }
    @Test public void openingAppDoesNotHideMissedTicksOrPostponeNextAutomaticSave() throws Exception {
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            List<Sample> started = read();
            assertEquals(1, started.size());
            assertTrue(RecorderService.recordingStatus().contains("等待首次自动采样"));
            // 模拟深度休眠只推进运行时钟；另外保证墙钟跨过上一条读数的毫秒。
            await(() -> System.currentTimeMillis() > started.get(0).time);
            ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofMinutes(4));
            RecorderService.checkpoint();
            List<Sample> saved = read();
            assertEquals(2, saved.size());
            assertTrue(RecorderService.diagnostics(), RecorderService.recordingStatus().contains("采样延迟"));
            assertTrue(RecorderService.diagnostics().contains("最近自动采样（已保存）：暂无"));
            assertTrue(history().contains("延迟后保存现场读数"));
            // 与上一次界面读数相隔不到一分钟，但后台的分钟广播已到期。
            await(() -> System.currentTimeMillis() > saved.get(1).time);
            ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofSeconds(1));
            app.sendBroadcast(new Intent(Intent.ACTION_TIME_TICK));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(3, read().size());
            assertTrue(RecorderService.diagnostics().contains("系统分钟广播"));
            screen = Robolectric.buildActivity(MainActivity.class).setup();
            shows("记录正常");
            draw("sampling-ok");
            assertTrue(find(content(), "记录正常").performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(shadowOf(dialog).getMessage().toString().contains("记录正常"));
            dialog.dismiss();
        } finally { service.onDestroy(); }
    }
    @Test public void failedInsertRemainsVisibleAfterNextSuccessAndClearsWithSession() throws Exception {
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_reading BEFORE INSERT ON reading BEGIN SELECT RAISE(ABORT, 'test'); END");
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertTrue(read().isEmpty());
            assertTrue(RecorderService.diagnostics().contains("最近写入失败"));
            assertTrue(RecorderService.recordingStatus().contains("写入失败"));
            db.execSQL("DROP TRIGGER reject_reading");
            app.sendStickyBroadcast(reading(73, 0));
            shadowOf(Looper.getMainLooper()).idle();
            List<Sample> stored = read();
            assertEquals(1, stored.size());
            assertTrue(stored.get(0).boundary);
            assertFalse(RecorderService.diagnostics().contains("最近写入：暂无"));
            assertTrue(RecorderService.diagnostics().contains("最近写入失败"));
            assertTrue(history().contains("电池读数写入失败"));
            assertTrue(history().contains("写入恢复"));
            RecorderService.clearHistory(app);
            assertFalse(RecorderService.diagnostics().contains("最近写入失败"));
            assertTrue(history().isEmpty());
        } finally {
            db.execSQL("DROP TRIGGER IF EXISTS reject_reading");
            service.onDestroy();
        }
    }
    @Test public void failedRestartCannotUseAnEarlierSessionsForecast() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now - 13 * min, 80, true));
        journal.add(videoSample(now - min, 74, false));
        read();
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_reading BEFORE INSERT ON reading BEGIN SELECT RAISE(ABORT, 'test'); END");
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertEquals(2, read().size());
            screen = Robolectric.buildActivity(MainActivity.class).setup();
            shows("本地记录读写失败"); shows("正在收集续航数据");
            assertNull(find(content(), "约可用"));
        } finally {
            db.execSQL("DROP TRIGGER reject_reading");
            service.onDestroy();
        }
    }

    @Test public void failedPowerTransitionBreaksHistoryAndForecastEvenAcrossAShortGap() throws Exception {
        long now = System.currentTimeMillis();
        SQLiteDatabase db = journal.getWritableDatabase();
        SamplingStats stats = new SamplingStats();
        Sample start = videoSample(now - 12 * min, 80, true);
        journal.add(start, stats, stats.record(start.time, 0, 0, "开启记录", true));
        assertEquals(1, read().size());
        db.execSQL("CREATE TRIGGER reject_power BEFORE INSERT ON reading WHEN NEW.source=1 "
                + "BEGIN SELECT RAISE(ABORT, 'test'); END");
        try {
            Sample power = new Sample(now - 6 * min, 75, 1, 310, 3900, 2000, 3000000, false, Sample.OFF);
            journal.add(power, stats, stats.record(power.time, 6 * min, 6 * min, "接入电源", false));
            journal.add(videoSample(now - min, 73, false), stats, stats.record(now - min, 11 * min, 11 * min, "断开电源", false));
            journal.add(videoSample(now, 72, false), stats, stats.record(now, 12 * min, 12 * min, "定时采样", false));
            List<Sample> rows = read();
            assertEquals(3, rows.size());
            assertTrue(rows.get(1).boundary);
            assertFalse(rows.get(2).boundary);
            List<Analysis.Session> sessions = Analysis.sessions(rows, true, now);
            assertEquals(2, sessions.size());
            assertNull(new RuntimeForecast(sessions.get(0)).primary(rows.get(2)));
            assertTrue(history().contains("写入恢复，已另起一段"));
            assertEquals(RecordingQuality.WRITE_ERROR,db.compileStatement("SELECT marker FROM reading ORDER BY rowid LIMIT 1 OFFSET 1").simpleQueryForLong());
        } finally { db.execSQL("DROP TRIGGER reject_power"); }
    }

    @Test public void interruptedChargeOnlyShowsObservedEndpoints() throws Exception {
        UsageReport.Range day = yesterday();
        long t = day.from + 20*Analysis.HOUR + 33*min;
        journal.add(new Sample(t-min, 27, 1, 300, 3900, 500000, 1350000, true, Sample.OFF));
        journal.add(new Sample(t, 29, 1, 300, 3900, 500000, 1450000, false, Sample.OFF));
        journal.add(new Sample(t+17*min, 52, 1, 300, 3900, 500000, 2600000, false, Sample.OFF));
        UsageReport r = report(day);
        assertEquals(17*min, r.gapDuration);
        assertEquals(-23, r.gapNetDrop);
        assertEquals(min, r.total.covered);
        assertEquals(0, r.total.drop, 0);
        List<Sample> rows = read();
        assertEquals(3, rows.size());
        assertEquals(0, new Analysis.Capacity(Analysis.sessions(rows, false, day.to)).count);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("日记"); shows("采样中断 17 分钟"); shows("29% → 52%，净升 23 个百分点");
        draw("charging-gap");
        click("分析"); shows("按日"); click("‹"); shows("20:33 – 20:50，29% → 52%");
        click("如何减少采样中断？");
        shows("后台记录设置");
        click("后台采样诊断");
        AlertDialog info = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(info).getMessage().toString().contains("连续记录未运行"));
        info.dismiss();
        screen.get().onBackPressed();
        shows("20:33 – 20:50，29% → 52%");
    }
    @Test public void backgroundGuideOpensPublicSettingsAndRefreshesAfterReturn() throws Exception {
        ShadowBuild.setBrand("Redmi");
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = screen.get();
        PowerManager power = activity.getSystemService(PowerManager.class);
        ActivityManager manager = activity.getSystemService(ActivityManager.class);
        shadowOf(manager).setBackgroundRestricted(true);
        shadowOf(power).setIsPowerSaveMode(true);
        activity.navigate(1);
        activity.navigate(4);
        click("后台记录设置");
        shows("后台受限"); shows("未豁免"); shows("已开启  ›"); shows("应用智能省电");
        shows("放宽限制可能增加耗电"); shows("最近任务支持加锁");
        draw("background-guide");
        assertNull(shadowOf(activity).getNextStartedActivity());
        click("应用信息");
        Intent details = shadowOf(activity).getNextStartedActivity();
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, details.getAction());
        assertEquals("package:" + app.getPackageName(), details.getDataString());
        click("电池优化");
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                shadowOf(activity).getNextStartedActivity().getAction());
        click("省电模式");
        assertEquals(Settings.ACTION_BATTERY_SAVER_SETTINGS, shadowOf(activity).getNextStartedActivity().getAction());
        screen.pause();
        shadowOf(manager).setBackgroundRestricted(false);
        shadowOf(power).setIsPowerSaveMode(false);
        shadowOf(power).setIgnoringBatteryOptimizations(app.getPackageName(), true);
        screen.resume();
        shows("未报告后台限制"); shows("已豁免"); shows("已关闭  ›");
        activity.onBackPressed(); shows("系统通知设置");
        activity.onBackPressed(); shows("用电趋势");
        assertFalse(RecorderService.running());
        assertNull(shadowOf(app).getNextStartedService());
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-night-xhdpi")
    public void missingSystemScreensLeaveManualInstructionsOnCompactPhone() throws Exception {
        ShadowBuild.setBrand("generic");
        ShadowBuild.setManufacturer("unknown");
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        screen.get().navigate(4);
        click("后台采样诊断");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shows("长按应用图标"); shows("允许后台活动");
        draw("background-compact");
        shadowOf(app).checkActivities(true);
        try {
            click("电池优化");
            assertTrue(ShadowToast.getTextOfLatestToast().contains("手机设置中搜索"));
            assertNull(shadowOf(screen.get()).getNextStartedActivity());
            shows("长按应用图标");
            Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + app.getPackageName()));
            android.content.pm.ResolveInfo handler = new android.content.pm.ResolveInfo();
            handler.activityInfo = shadowOf(app.getPackageManager()).addActivityIfNotPresent(
                    new android.content.ComponentName("example.settings", "example.settings.Details"));
            shadowOf(app.getPackageManager()).addResolveInfoForIntent(details, handler);
            click("电池优化");
            assertTrue(details.filterEquals(shadowOf(screen.get()).getNextStartedActivity()));
            screen.get().navigate(4);
            click("系统通知设置");
            assertTrue(details.filterEquals(shadowOf(screen.get()).getNextStartedActivity()));
            assertTrue(ShadowToast.getTextOfLatestToast().contains("通知选项"));
        } finally { shadowOf(app).checkActivities(false); }
    }
    @Test public void runningRecorderShowsNonBlockingBackgroundHintOnHome() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("连续记录");
        assertNull(find(content(), "检查后台设置"));
        shadowOf(screen.get().getSystemService(PowerManager.class)).setIsPowerSaveMode(true);
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            shows("省电模式可能延迟采样");
            assertNull(shadowOf(screen.get()).getNextStartedActivity());
            click("检查后台设置  ›"); shows("电池优化");
            screen.get().onBackPressed(); shows("连续记录");
            assertTrue(RecorderService.running());
        } finally { service.onDestroy(); }
    }
    @Test public void freshInstallAndNavigation() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("74%"); shows("还没有电量曲线");
        draw("overview");
        click("趋势"); shows("这个时段没有记录");
        click("日记"); shows("暂无符合条件的日记");
        click("健康"); shows("填写容量"); shows("86 次");
        draw("health");
        screen.get().navigate(4); shows("系统通知设置");
        if (MainActivity.PREVIEW) {
            shows("离线体验版");
            assertNull(find(content(), "检查更新"));
        } else {
            shows("手动检查更新"); shows("自动检查更新");
        }
        shows(BuildConfig.VERSION_NAME);
        assertFalse(UpdateJob.enabled(app));
        draw("settings");
        View body = (View)find(content(),"本机数据",true).getParent();
        ((View)body.getParent()).scrollTo(0,body.getHeight());
        draw("settings-about");
    }
    @Test public void emptyPageShortcutsStartRecordingOnlyOnRequest() throws Exception {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        for (String page : new String[]{"趋势","日记"}) {
            click(page); shows("开启连续记录");
            assertNull(shadowOf(app).getNextStartedService());
            click("开启连续记录");
            assertEquals(RecorderService.class.getName(),shadowOf(app).getNextStartedService().getComponent().getClassName());
        }
        View start = find(content(),"开启连续记录");
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            start.performClick();
            assertTrue(RecorderService.running());
            assertNull(shadowOf(app).getNextStartedService());
        } finally { service.onDestroy(); }
    }

    @Test public void calendarChangeRefreshesAnIdlePageWithoutStartingRecorder() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日");
        View original = find(content(),"按日",true);
        app.sendBroadcast(new Intent(Intent.ACTION_DATE_CHANGED));
        await(() -> find(content(),"按日",true) != null && find(content(),"按日",true) != original);
        assertNull(shadowOf(app).getNextStartedService());
        assertTrue(read().isEmpty());
    }

    @Test public void previewIsIsolatedAndHasNoInternetOrInstallerPermission() throws Exception {
        PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(),
                android.content.pm.PackageManager.GET_PERMISSIONS);
        List<String> permissions = java.util.Arrays.asList(info.requestedPermissions);
        for (String name : new String[]{android.Manifest.permission.MANAGE_EXTERNAL_STORAGE,
                android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                android.Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.Manifest.permission.SCHEDULE_EXACT_ALARM, android.Manifest.permission.WAKE_LOCK,
                android.Manifest.permission.QUERY_ALL_PACKAGES}) assertFalse(permissions.contains(name));
        assertEquals(!MainActivity.PREVIEW, app.getResources().getBoolean(R.bool.updates_enabled));
        assertEquals(MainActivity.PREVIEW, app.getPackageName().endsWith(".preview"));
        for (String name : new String[]{android.Manifest.permission.INTERNET,
                android.Manifest.permission.ACCESS_NETWORK_STATE, android.Manifest.permission.REQUEST_INSTALL_PACKAGES}) {
            assertEquals(name, !MainActivity.PREVIEW, permissions.contains(name));
        }
    }
    @Test public void targetPickerPersistsWithoutOptingInAndServiceUsesTarget() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("充到 80% 提醒");
        screen.get().navigate(4);
        click("充电提醒阈值");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        ViewGroup custom = dialog.findViewById(android.R.id.custom);
        NumberPicker picker = (NumberPicker)((ViewGroup)custom.getChildAt(0)).getChildAt(0);
        assertEquals(80, picker.getValue());
        picker.setValue(92);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shows("充到 92% 提醒");
        assertEquals(92, RecorderService.alertTarget(app));
        assertFalse(RecorderService.prefs(app).getBoolean(RecorderService.ALERT_KEY, false));
        RecorderService.prefs(app).edit().putBoolean(RecorderService.ALERT_KEY, true).commit();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(true);
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            app.sendStickyBroadcast(reading(91, 1));
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(nm).getNotification(2));
            app.sendStickyBroadcast(reading(92, 1));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("电量已达到 92%", shadowOf(nm).getNotification(2).extras
                    .getCharSequence(android.app.Notification.EXTRA_TITLE).toString());
        } finally { service.onDestroy(); }
    }
    private void summaryScreen(String file) throws Exception {
        usageAccess(false);
        long now = System.currentTimeMillis();
        long midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        for (int i=0; i<=6; i++) {
            journal.add(new Sample(midnight - (60-i*10)*Analysis.MINUTE, 97-i/4, 0,
                    310, 3900, -50000, 3500000, i==0, Sample.OFF));
        }
        long start = Math.max(midnight+1, now-128*Analysis.MINUTE);
        for (int i=0; i<=128; i++) {
            journal.add(new Sample(start+(now-start)*i/128, 96-i*22/128, 0,
                    310, 3900, -1200000, 3500000, i==0, Sample.UNLOCKED));
        }
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("今日用电"); shows("昨夜待机"); shows("未接电息屏 1 小时，期间掉电 1.0%");
        draw(file);
        click("分析"); shows("按日"); click("按月"); shows("每日明细");
        click("概览"); shows("今日用电"); click("今日用电"); shows("按日");
        assertTrue(find(content(), "按日").isSelected());
        shows("记录覆盖率"); shows("授权应用统计"); draw(file+"-analysis");
    }
    @Test public void overviewSummarizesWithoutUsagePermissionAndLinksToToday() throws Exception {
        summaryScreen("today");
    }
    @Test public void overviewDetailsFollowLiveValuesAndSurviveARefreshAndRotation() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("电池温度");
        assertNull(find(content(),"剩余电荷"));
        click("电池温度"); shows("3520 mAh"); shows("-1200 mA");
        draw("readings");
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CHARGE_COUNTER,3100000);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5));
        shows("3100 mAh");
        journal.add(videoSample(System.currentTimeMillis()-min,74,true));
        shows("已记录第一个采样点");
        assertTrue(find(content(),"剩余电荷").isShown());
        screen.recreate(); shows("3100 mAh");
        assertTrue(find(content(),"剩余电荷").isShown());
        click("净功率"); assertFalse(find(content(),"剩余电荷").isShown());
        click("健康"); shows("电池健康"); click("概览"); shows("电池温度");
        assertNull(find(content(),"剩余电荷"));
    }
    @Test public void sharedReportBoundsCountLongInterruptionsWithoutExtendingTrends() throws Exception {
        UsageReport.Range today = new UsageReport.Range(null, UsageReport.DAY, System.currentTimeMillis(), ZoneId.systemDefault());
        long first = today.from - 12*Analysis.DAY, last = today.to;
        journal.add(videoSample(first, 87, true));
        journal.add(videoSample(last, 60, false));
        UsageReport.Range old = new UsageReport.Range(today.first.minusDays(2), UsageReport.DAY, today.to, today.zone);
        UsageReport r = report(old);
        assertEquals(old.to - old.from, r.interruptedTime);
        assertEquals(0, r.longGaps);
        assertEquals(0, r.total.covered);
        assertEquals(0, r.total.drop, 0);
        assertEquals(0, r.recordingCoverage(), 0);
        AtomicReference<Journal.Overview> home = new AtomicReference<>();
        AtomicReference<Journal.Comparison> compare = new AtomicReference<>();
        journal.overview(6*Analysis.HOUR,0, home::set);
        journal.compare(compare::set);
        await(() -> home.get() != null && compare.get() != null);
        assertEquals(1, home.get().recent.size());
        assertEquals(last - today.from, home.get().today.interruptedTime);
        assertEquals(home.get().today.interruptedTime, report(today).interruptedTime);
        assertEquals(last - today.recentDays(7).from, compare.get().week.interruptedTime);
        assertEquals(last - first, compare.get().month.interruptedTime);
    }
    @Test public void overviewInterruptionOpensQualityAndReturnsToOverview() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now-2*Analysis.HOUR,90,true));
        journal.add(videoSample(now,75,false));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("今日采样中断");
        assertTrue(find(content(),"今日采样中断").performClick());
        shows("存在采样中断");
        screen.get().onBackPressed(); shows("今日用电");
        click("今日用电"); shows("按日");
    }

    @Test public void clockRollbackCannotConnectSamplesAcrossAnExcludedReading() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now-8*min,80,true));
        journal.add(videoSample(now+Analysis.HOUR,70,false));
        journal.add(videoSample(now-4*min,65,false));
        List<Sample> data = read();
        assertEquals(2,data.size());
        assertTrue(data.get(1).boundary);
        assertEquals(2,Analysis.sessions(data,false,now).size());
        AtomicReference<DiaryArchive> snapshot = new AtomicReference<>();
        journal.snapshot(false,snapshot::set);
        await(() -> snapshot.get() != null);
        assertTrue(snapshot.get().rows.get(1).boundary);
        journal.add(videoSample(now-7*Analysis.HOUR,76,true));
        journal.add(videoSample(now-min,64,false));
        AtomicReference<Journal.Overview> home = new AtomicReference<>();
        journal.overview(6*Analysis.HOUR,0,home::set);
        await(() -> home.get() != null);
        assertTrue(home.get().recent.get(2).boundary);
        AtomicReference<List<Sample>> shortView = new AtomicReference<>();
        journal.load(now-6*Analysis.HOUR,0,shortView::set);
        await(() -> shortView.get() != null);
        assertTrue(shortView.get().get(2).boundary);
    }

    @Test public void delayedScreenOffSamplesKeepFullCoverageAndShowLongestInterval() throws Exception {
        long t = yesterday().from + 3*Analysis.HOUR;
        long[] offsets = {0, min, 6*min + 53000, 10*min};
        for (long offset : offsets) journal.add(new Sample(t+offset, 72, 0, 300, 3800, 0, 0, offset==0, Sample.OFF));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹"); shows("开录覆盖率 100.0%");
        shows("延迟 2 次  ·  中断 0 次");
        assertTrue(find(content(), "采样详情").performClick());
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        String detail = shadowOf(dialog).getMessage().toString();
        assertTrue(detail.contains("最长间隔：5 分 53 秒"));
        assertTrue(detail.contains("起点状态：息屏 · 未接电"));
        assertTrue(detail.contains("其中 2 次开始时未接电且息屏"));
        assertTrue(detail.contains("2 次，共 9 分钟"));
        dialog.dismiss();
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-xhdpi")
    public void overnightSleepGapDoesNotBecomeStandbyOrAppLoss() throws Exception {
        UsageReport.Range night = new UsageReport.Range(null, UsageReport.DAY,
                System.currentTimeMillis(), ZoneId.systemDefault()).lastNight();
        journal.add(new Sample(night.from, 80, 0, 300, 3900, 0, 3400000, true, Sample.OFF));
        journal.add(new Sample(night.to, 72, 0, 300, 3900, 0, 3000000, false, Sample.UNLOCKED));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("昨夜待机"); shows("净降 8 个百分点"); shows("覆盖 0.0%");
        assertNull(find(content(), "期间掉电"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60));
        View summary = find(content(), "净降 8 个百分点");
        summary.requestRectangleOnScreen(new android.graphics.Rect(0,0, 1, summary.getHeight()), true);
        draw("overnight-gap");
    }
    @Test @Config(qualifiers = "zh-rCN-w390dp-h844dp-night-xxhdpi")
    public void darkModeUsesNightResources() throws Exception {
        summaryScreen("night");
        Ui palette = new Ui(screen.get());
        assertTrue(android.graphics.Color.luminance(palette.surface) < .1);
        assertTrue(android.graphics.Color.luminance(palette.ink) > .6);
        click("趋势"); shows("有效采样"); draw("night-chart");
        click("日记"); shows("放电  "); draw("night-diary");
        screen.get().navigate(4); draw("night-settings");
    }
    @Test public void interruptedServiceOffersExplicitResumeAndKeepsTheLastKnownTime() throws Exception {
        long old = System.currentTimeMillis() - 4 * Analysis.DAY;
        journal.add(videoSample(old, 50, true));
        RecorderService.prefs(app).edit().putBoolean("resumableRecording", true).commit();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("连续记录已中断");
        shows("最近保存：" + Ui.date(old, "M/d HH:mm:ss"));
        shows("还没有电量曲线");
        assertNull(shadowOf(app).getNextStartedService());
        draw("resume-recording");
        click("继续记录");
        Intent start = shadowOf(app).getNextStartedService();
        assertEquals(RecorderService.class.getName(), start.getComponent().getClassName());
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(start, 0, 1);
            shows("等待首次自动采样");
            assertNull(find(content(), "连续记录已中断"));
            assertTrue(read().get(1).boundary);
            RecorderService.stopRecording(app);
        } finally { service.onDestroy(); }
        assertFalse(RecorderService.needsResume(app));
    }

    @Test public void remainingStoppedDismissesHintAndBlocksStickyRestart() throws Exception {
        RecorderService.prefs(app).edit().putBoolean("resumableRecording", true).commit();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("连续记录已中断");
        click("保持关闭");
        await(() -> find(content(), "继续记录") == null);
        screen.recreate();
        shows("连续记录");
        assertNull(find(content(), "保持关闭"));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try { assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1)); }
        finally { service.onDestroy(); }
        assertTrue(read().isEmpty());
    }

    @Test @Config(sdk = 26) @GraphicsMode(GraphicsMode.Mode.LEGACY)
    public void androidEightReopensVersionFourDiaryAndRecordsWithoutNewPermissions() throws Exception {
        long now = System.currentTimeMillis();
        journal.add(videoSample(now - 5 * min, 75, true));
        journal.add(videoSample(now - 2 * min, 74, false));
        read();
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("INSERT INTO foreground VALUES(?,?,?,0)", new Object[]{now - 5 * min, now - 2 * min, "example.keep"});
        oldReadingTable(db);
        db.setVersion(4);
        journal.close();
        RecorderService.prefs(app).edit().putInt("design", 4800).putInt("alertTarget", 85)
                .putBoolean("chargeSamplingGuard", true).commit();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("74%");
        assertEquals(5, journal.getReadableDatabase().getVersion());
        assertEquals(4800, screen.get().design());
        assertEquals(85, RecorderService.alertTarget(app));
        assertEquals(1, inventory().spans);
        click("健康"); shows("4800 mAh"); shows("未提供");
        click("概览"); shows("连续记录"); click("连续记录");
        Intent request = shadowOf(app).getNextStartedService();
        assertNotNull(request);
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            assertEquals(android.app.Service.START_STICKY, service.onStartCommand(request, 0, 1));
            assertTrue(read().get(2).boundary);
            app.sendStickyBroadcast(reading(76, BATTERY_PLUGGED_AC));
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(read().get(3).plugged());
            assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, guard().getType());
            RecorderService.stopRecording(app);
        } finally { service.onDestroy(); }
        assertEquals(75, read().get(0).level);
        assertEquals(1, inventory().spans);
        assertNull(guard());
    }

    @Test public void fullMonthOfMinuteSamplesKeepsChargingRecordsAndPartialCycles() throws Exception {
        long now = System.currentTimeMillis();
        List<Sample> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 30 * 1440; i++) {
            int minute = i % 1440;
            boolean charging = minute < 60;
            int level = charging ? 20 + minute : 79 - (minute - 60) / 24;
            rows.add(new Sample(now - (30 * 1440L - i) * min + min / 2, level, charging ? 1 : 0,
                    310, 3900, 2000, level * 50000, i == 0, Sample.OFF));
        }
        AtomicReference<Boolean> done = new AtomicReference<>();
        journal.restore(new DiaryArchive(now, rows, java.util.Collections.emptyList()), inventory(), done::set);
        await(() -> done.get() != null, 3000);
        assertTrue(done.get());
        AtomicReference<Journal.Diary> diary = new AtomicReference<>();
        AtomicReference<Analysis.Capacity> capacity = new AtomicReference<>();
        journal.diary(false, 0, diary::set);
        journal.health(false, 5000, capacity::set);
        await(() -> diary.get() != null && capacity.get() != null, 3000);
        assertEquals(60, diary.get().sessions.size());
        assertFalse(diary.get().cycle.fromFull);
        assertEquals(1379 * min, diary.get().cycle.onBattery);
        assertEquals(30, capacity.get().charges.size());
        assertEquals(10, capacity.get().count);
        assertEquals(5000, capacity.get().mah, .01);
    }

    @Test public void recordingControlStartsServiceFromHome() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("连续记录");
        click("连续记录");
        Intent started = shadowOf(app).getNextStartedService();
        assertNotNull(started);
        assertEquals(RecorderService.class.getName(), started.getComponent().getClassName());
    }
    @Test public void ordinarySamplesDoNotRebuildSettingsAndOverviewResumesLiveReadings() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("74%");
        screen.get().navigate(4);
        View original = find(content(), "后台记录设置",true);
        assertNotNull(original);
        journal.add(videoSample(System.currentTimeMillis()-min,73,true));
        read(); settleLayout();
        assertSame(original,find(content(),"后台记录设置",true));
        click("读数说明");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(dialog).getMessage().toString().contains("续航估算"));
        dialog.dismiss();
        screen.get().onBackPressed(); shows("74%");
        app.sendStickyBroadcast(reading(63,0));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6));
        shows("63%");
        screen.pause().stop();
        app.sendStickyBroadcast(reading(61,0));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6));
        assertNull(find(content(),"61%",true));
        screen.restart().start().resume(); shows("61%");
    }
    @Test public void diaryAppendsWithoutRebuildingOrLosingTheGapAtPageBoundary() throws Exception {
        long start = yesterday().from + 6*Analysis.HOUR;
        for (int i=0; i<35; i++) {
            long t = start + (i + (i>=5 ? 20 : 0))*min;
            journal.add(new Sample(t,92-i,i%2,310,3900,0,0,i==0,Sample.OFF));
        }
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("日记"); shows("显示更多记录");
        View newest = find(content(),"放电  58%",false);
        assertNotNull(newest);
        assertNull(find(content(),"放电  92%"));
        click("显示更多记录");
        assertNotNull(find(content(),"放电  92%"));
        assertSame(newest,find(content(),"放电  58%"));
        assertNotNull(find(content(),"采样中断 21 分钟"));
        assertNull(find(content(),"显示更多记录"));
        click("充电");
        assertNull(find(content(),"放电  58%"));
        assertNull(find(content(),"采样中断 21 分钟"));
        assertNotNull(find(content(),"充电  91%"));
    }
    private Switch toggle(String title) throws Exception {
        shows(title);
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60));
        View row = find(content(), title, true);
        while (!row.isClickable()) row = (View) row.getParent();
        ViewGroup group = (ViewGroup) row;
        return (Switch) group.getChildAt(group.getChildCount()-1);
    }
    // Use real touch events: performClick alone misses Switch's thumb-drag path.
    private void gesture(Switch sw, boolean drag, boolean cancel) {
        long down = SystemClock.uptimeMillis();
        boolean checked = sw.isChecked();
        float[] path = drag ? new float[]{.21f,.49f,.83f,.95f,.95f} : new float[]{.21f,.21f};
        for (int i=0; i<path.length; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i < path.length-1 ? MotionEvent.ACTION_MOVE
                    : cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP;
            float x = sw.getWidth() * (checked ? 1-path[i] : path[i]);
            MotionEvent e = MotionEvent.obtain(down, down+i*40L, action, x, sw.getHeight()/2f, 0);
            try { assertTrue(sw.dispatchTouchEvent(e)); } finally { e.recycle(); }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40));
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250));
    }
    @Test @Config(qualifiers = "zh-rCN-w360dp-h740dp-xhdpi")
    public void narrowRecordingControlsStackInsteadOfSplittingTheReminder() throws Exception {
        RecorderService.prefs(app).edit().putInt(RecorderService.TARGET_KEY, 100).commit();
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            screen = Robolectric.buildActivity(MainActivity.class).setup();
            assertTrue(toggle("连续记录").isChecked());
            assertFalse(toggle("充到 100% 提醒").isChecked());
            assertEquals(1, ((TextView)find(content(), "充到 100% 提醒", true)).getLineCount());
            draw("compact-recording");
        } finally { service.onDestroy(); }
    }

    @Test public void pairedControlsKeepLongestReminderAndIndependentTouchTargets() throws Exception {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
        RecorderService.prefs(app).edit().putInt(RecorderService.TARGET_KEY, 100).commit();
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            read();
            screen = Robolectric.buildActivity(MainActivity.class).setup();
            Switch reminder = toggle("100% 提醒");
            assertEquals(1, ((TextView)find(content(), "100% 提醒", true)).getLineCount());
            assertTrue(toggle("连续记录").isChecked());
            gesture(reminder, true, false);
            assertTrue(toggle("100% 提醒").isChecked());
            assertTrue(RecorderService.running());
            draw("dashboard");
            gesture(toggle("连续记录"), false, false);
            assertFalse(RecorderService.running());
            assertTrue(toggle("充到 100% 提醒").isChecked());
        } finally { service.onDestroy(); }
    }

    @Test public void tapAndDragEachRequestRecordingOnceAndCancelDoesNothing() throws Exception {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        Switch sw = toggle("连续记录");
        gesture(sw, true, true);
        assertNull(shadowOf(app).getNextStartedService());
        for (boolean drag : new boolean[]{true, false}) {
            gesture(sw, drag, false);
            Intent started = shadowOf(app).getNextStartedService();
            assertNotNull(started);
            assertEquals(RecorderService.class.getName(), started.getComponent().getClassName());
            assertNull(shadowOf(app).getNextStartedService());
            assertFalse(sw.isChecked()); // No service callback yet.
        }
    }
    @Test public void draggingReminderAndUpdateSwitchesChangesPreferences() throws Exception {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        gesture(toggle("充到 80% 提醒"), true, false);
        assertTrue(RecorderService.prefs(app).getBoolean(RecorderService.ALERT_KEY, false));
        if (MainActivity.PREVIEW) return; // No update service or controls in the offline build.
        UpdateJob.configure(app, true);
        screen.get().navigate(4);
        gesture(toggle("自动检查更新"), true, false);
        assertFalse(UpdateJob.enabled(app));
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-xhdpi")
    public void compactPhoneWithoutChargeCounter() throws Exception {
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CHARGE_COUNTER, Long.MIN_VALUE);
        app.sendStickyBroadcast(reading(100, BATTERY_PLUGGED_USB).putExtra(EXTRA_STATUS, BATTERY_STATUS_FULL));
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("100%"); shows("已充满"); draw("small");
        click("健康"); shows("缺少电荷读数");
        assertNull(find(content(), "100.0%"));
        usageAccess(false);
        click("分析"); shows("解锁亮屏时间"); draw("usage-compact");
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-night-xhdpi")
    public void largeTextKeepsCompleteReadingsAndClickableWeekRows() throws Exception {
        RuntimeEnvironment.setFontScale(1.5f);
        // 固定用昨天的记录验证周报入口，周一凌晨执行时今天可能还没有有效采样。
        long noon = yesterday().from + 12 * Analysis.HOUR;
        journal.add(videoSample(noon, 80, true));
        journal.add(videoSample(noon + 12 * min, 78, false));
        long now = System.currentTimeMillis();
        journal.add(videoSample(now - 3 * min, 75, true));
        journal.add(videoSample(now - min, 74, false));
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("电池温度");
        draw("large-home");
        click("电池温度");
        shows("电流（系统原值）");
        TextView temperature = (TextView) find(content(), "31.2°C", true);
        assertNotNull(temperature);
        assertTrue(temperature.getMaxLines() != 1);
        click("趋势"); shows("有效采样"); click("净功率"); draw("large-power");
        assertEquals(1, ((TextView)find(content(), "1.95W", true)).getLineCount());
        assertEquals(1, ((TextView)find(content(), "·  未接电")).getLineCount());
        click("分析"); shows("累计掉电"); draw("large-report");
        click("‹"); shows("每日电池报告");
        click("按周"); shows("每周用电报告");
        String label = "周一  ";
        View day = find(content(), label);
        assertNotNull(day);
        settleLayout();
        assertTrue(((View) day.getParent()).getHeight() >= new Ui(app).dp(48));
        assertTrue(((View) day.getParent()).performClick());
        shows("返回周报");
        screen.get().onBackPressed(); shows("每周用电报告");
    }
    @Test public void sampleHistoryAndHealth() throws Exception {
        long now = System.currentTimeMillis();
        // Synthetic charge counters for tests only. Three independent days of observations.
        for (int n=2; n>=0; --n) {
            int start = 29 + n * 4;
            for (int i=0; i<=300; ++i) {
                boolean plug = i < 60;
                int level = plug ? start + Math.round((88-start)*(1-(float)Math.pow(1-i/59f, 1.4)))
                        : 88 - (i-60)/24 - Math.min(4, Math.max(0, (i-115)/9));
                journal.add(new Sample(now - n*Analysis.DAY - (301-i)*Analysis.MINUTE, level,
                        plug ? 1 : 0, 310 + (int)(30*Math.sin(i/18.0)), 3930,
                        plug ? 2000000 : -1000000, level*48000, i==0));
            }
        }
        RecorderService.prefs(app).edit().putInt(RecorderService.DESIGN_KEY, 5000).commit();
        assertEquals(903, read().size()); // Finish seeding all three days before launching the UI.
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("74%"); draw("recorded");
        click("趋势"); shows("有效采样"); click("6 小时"); shows("301"); assertTrue(find(content(), "6 小时").isSelected()); draw("chart");
        touchChart(trend(),MotionEvent.ACTION_DOWN,trend().getWidth()*.7f);
        draw("cursor120");
        click("日记"); shows("放电  88%"); draw("diary");
        click("充电"); await(() -> find(content(), "放电  88%") == null);
        click("健康"); shows("96.0%"); shows("4800 mAh"); shows("已得到首个估算值"); draw("capacity");
    }

    @Test public void healthShowsChargingHistoryEvenWhenNoCapacitySamplesQualify() throws Exception {
        long start = yesterday().from + 9*Analysis.HOUR;
        for (int i = 0; i < 4; i++) {
            long t = start + i*Analysis.HOUR;
            int level = 20 + 10*i, gain = i == 3 ? 15 : 25;
            journal.add(new Sample(t,level,1,310,3900,0,Sample.NA,true,Sample.OFF));
            journal.add(new Sample(t+4*min,level+10,1,310,3900,0,Sample.NA,false,Sample.OFF));
            if (i != 1) journal.add(new Sample(t+8*min,level+gain,1,310,3900,0,Sample.NA,false,Sample.OFF));
            journal.add(videoSample(t+9*min,level+gain,false));
        }
        assertEquals(15,read().size());
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("健康"); shows("已记录 4 段充电"); shows("容量样本 0 / 3 段达标，还差 3 段");
        shows("电量增加不足 20 个百分点"); shows("缺少首尾电荷读数"); shows("不足 5 分钟");
        assertNull(find(content(),"20% → 45%"));
        draw("health-charges");
        click("50% → 65%");
        AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
        View dialog = details.getWindow().getDecorView();
        assertNotNull(find(dialog,"充电详情",true));
        assertNotNull(find(dialog,"充电速度",true));
        assertNotNull(find(dialog,"电量增加不足 20 个百分点"));
        details.dismiss();
        click("全部 4 段  ›"); shows("充电  20% → 45%");
        assertTrue(find(content(),"充电",true).isSelected());
        assertNull(find(content(),"放电  "));
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-night-xhdpi")
    public void healthRechecksSuspectedMilliampHistoryWhenDesignIsSet() throws Exception {
        long start = yesterday().from + 9*Analysis.HOUR;
        for (int i = 0; i < 3; i++) {
            long t = start + i*Analysis.HOUR;
            for (int j = 0; j <= 10; j++) {
                int level = 30 + j*3;
                journal.add(new Sample(t+j*min,level,1,310,3900,0,level*48,j==0,Sample.OFF));
            }
        }
        assertEquals(33,read().size());
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("健康"); shows("待核对电荷单位"); shows("全部 3 段");
        draw("health-check-units");
        click("填写设计容量，核对电荷单位  ›");
        AlertDialog edit = ShadowAlertDialog.getLatestAlertDialog();
        ViewGroup custom = edit.findViewById(android.R.id.custom);
        ((android.widget.EditText)((ViewGroup)custom.getChildAt(0)).getChildAt(0)).setText("5000");
        edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shows("96.0%"); shows("单位推测为 mAh"); shows("按最近 3 段达标记录估算");
        click("估算依据 · 含推测单位  ›");
        AlertDialog check = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(check).getMessage().toString().contains("其中 3 段的电荷单位推测为 mAh"));
        check.dismiss();
        click("30% → 60%");
        AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(details.getWindow().getDecorView(),"系统电荷读数疑似以 mAh 返回"));
        details.dismiss();
        assertEquals(1440,read().get(0).microampHours);
    }

    @Test public void activeChargeAppearsImmediatelyWithoutACompleteSamplePair() throws Exception {
        app.sendStickyBroadcast(reading(42, BATTERY_PLUGGED_AC));
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(),0,1);
            assertTrue(read().get(0).plugged());
            screen = Robolectric.buildActivity(MainActivity.class).setup();
            click("健康"); shows("42% → 42%"); shows("记录中，结束后再评估容量");
            shows("容量样本 0 / 3");
        } finally { service.onDestroy(); }
    }

    @Test public void healthChartReadsHistoricalPointsWithAndWithoutDesign() throws Exception {
        long now = System.currentTimeMillis();
        int[] values = {4830, 4810, 4850, 4770, 4750, 4780, 4800, 4740, 4770, 4750, 4710, 4730};
        for (int i=0; i<values.length; ++i) {
            long start = now - (values.length-i)*Analysis.DAY;
            journal.add(new Sample(start, 25, 1, 310, 3900, 2000000, 1000000, true));
            journal.add(new Sample(start+15*Analysis.MINUTE, 55, 1, 320, 4000, 2000000, 1000000+300*values[i], false));
        }
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("健康"); shows("满充容量趋势");
        draw("capacity-history");
        click("填写设计容量  ›");
        AlertDialog design = ShadowAlertDialog.getLatestAlertDialog();
        ViewGroup custom = design.findViewById(android.R.id.custom);
        ((android.widget.EditText)((ViewGroup)custom.getChildAt(0)).getChildAt(0)).setText("5000");
        design.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        assertEquals(5000, screen.get().design());
        shows("健康度趋势"); draw("health-history");
        click("估算依据 · 样本较稳定  ›");
        AlertDialog evidence = ShadowAlertDialog.getLatestAlertDialog();
        String evidenceText = shadowOf(evidence).getMessage().toString();
        assertTrue(evidenceText.contains("4710 – 4850 mAh"));
        assertTrue(evidenceText.contains("中位数：4760 mAh"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        draw("capacity-evidence",evidence.getWindow().getDecorView());
        evidence.dismiss();
        ViewGroup card = (ViewGroup) find(content(), "健康度趋势").getParent();
        HealthChart chart = (HealthChart) card.getChildAt(1);
        assertTrue(chart.getContentDescription().toString().contains("4760 mAh"));
        chart.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 0, 10, 0));
        assertTrue(chart.getContentDescription().toString().contains("96.6%"));
        chart.onTouchEvent(MotionEvent.obtain(0, 1, MotionEvent.ACTION_UP, chart.getWidth(), 10, 0));
        assertTrue(chart.getContentDescription().toString().contains("95.2%"));
    }

    private void usageAccess(boolean grant) {
        shadowOf(app.getSystemService(AppOpsManager.class)).setMode(AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), app.getPackageName(), grant ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED);
        assertEquals(grant, UsageCapture.allowed(app));
    }
    private UsageReport report() throws Exception {
        UsageReport.Range r = new UsageReport.Range(null, UsageReport.MONTH,
                System.currentTimeMillis(), ZoneId.systemDefault());
        return report(r);
    }
    private UsageReport report(UsageReport.Range r) throws Exception {
        AtomicReference<UsageReport> result = new AtomicReference<>();
        journal.usage(r, (data, daily, weekly, unavailable) -> result.set(data));
        await(() -> result.get() != null);
        return result.get();
    }
    private void fakeApp(String pkg, String name) {
        PackageInfo info = new PackageInfo();
        info.packageName = pkg;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = pkg;
        info.applicationInfo.nonLocalizedLabel = name;
        shadowOf(app.getPackageManager()).installPackage(info);
    }
    @Test public void appNamesExpireAndMissingPackagesAreNotCached() {
        UsageCapture capture = new UsageCapture(app);
        String pkg = "test.reader";
        assertEquals(pkg,capture.label(pkg));
        fakeApp(pkg,"阅读器");
        assertEquals("阅读器",capture.label(pkg));
        fakeApp(pkg,"新名称");
        assertEquals("阅读器",capture.label(pkg));
        ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(2));
        assertEquals("新名称",capture.label(pkg));
        fakeApp(pkg,"再次改名");
        capture.reset();
        assertEquals("再次改名",capture.label(pkg));
    }
    private void dailyScreen(String filename) throws Exception {
        usageAccess(true);
        fakeApp("example.reader", "阅读器");
        shadowOf(app.getPackageManager()).setApplicationIcon("example.reader", app.getDrawable(R.mipmap.ic_launcher));
        long yesterday = 0;
        for (int days=5; days>=1; days--) {
            yesterday = LocalDate.now().minusDays(days).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
            int level = 99;
            for (int i=0; i<=92; i++) {
                boolean lit = i>=32 && i<40 || i>=48 && i<56;
                journal.add(new Sample(yesterday+i*15*Analysis.MINUTE, level, 0, 310, 3900, -1000000,
                        3500000, i==0, lit ? Sample.UNLOCKED : Sample.OFF));
                level -= lit ? (days==1 ? 3 : 2) : (i%8==0 ? 1 : 0);
            }
        }
        read();
        SQLiteDatabase db = journal.getWritableDatabase();
        db.execSQL("INSERT INTO foreground (begin_ms,end_ms,pkg) VALUES(?,?,?)", new Object[]{yesterday+8*Analysis.HOUR,
                yesterday+10*Analysis.HOUR, "example.reader"});
        db.execSQL("INSERT INTO foreground (begin_ms,end_ms,pkg) VALUES(?,?,?)", new Object[]{yesterday+12*Analysis.HOUR,
                yesterday+13*Analysis.HOUR, "missing.app"});
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹");
        shows("每日电池报告"); shows("阅读器”在前台时整机掉电最多"); shows("多掉 4.0 个百分点");
        shows("8.0%/h"); shows("12.0%/h"); shows("前 7 天");
        View name = find(content(), "阅读器", true);
        ViewGroup row = (ViewGroup) name.getParent().getParent();
        TextView icon = (TextView) row.getChildAt(0);
        await(() -> icon.getBackground() instanceof BitmapDrawable);
        Bitmap image = ((BitmapDrawable)icon.getBackground()).getBitmap();
        assertEquals(new Ui(app).dp(38), image.getWidth());
        assertEquals("", icon.getText().toString());
        View missing = find(content(), "missing.app", true);
        TextView fallback = (TextView) ((ViewGroup)missing.getParent().getParent()).getChildAt(0);
        assertEquals("m", fallback.getText().toString());
        draw(filename);
        View body = (View) find(content(), "前台期间掉电排行").getParent();
        ((View)body.getParent()).scrollTo(0, body.getHeight());
        draw(filename+"-icons");
        click("按周"); shows("每日明细");
        shows("每周用电报告"); shows("上周同期");
        assertNull(find(content(), "每日电池报告"));
        assertNull(find(content(), "夜间待机",true));
        draw(filename+"-weekly");
        View week = (View)find(content(),"每周用电报告",true).getParent().getParent();
        week.requestRectangleOnScreen(new android.graphics.Rect(0,0,week.getWidth(),week.getHeight()),true);
        draw(filename+"-table");
        click("对比依据  ›");
        AlertDialog basis = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(basis).getMessage().toString().contains("暂不比较"));
        basis.dismiss();
    }
    private View rankingRow(String name) {
        return (View)find(content(),name,true).getParent().getParent();
    }
    private void firstInRanking(String name) {
        View row = rankingRow(name);
        assertSame(row,((ViewGroup)row.getParent()).getChildAt(0));
    }
    @Test public void rankingResortsWithinThePageWithoutChangingTheReportOrAppDetail() throws Exception {
        usageAccess(true);
        long start = yesterday().from + 9*Analysis.HOUR;
        // 阅读和相机合计超过 15 分钟，末尾的掉电不向前分摊到阅读时段。
        int[] offsets = {0,10,20,30,40,50,60,71,76}, levels = {85,83,82,80,85,90,95,95,94};
        for (int i=0;i<offsets.length;i++) {
            journal.add(new Sample(start+offsets[i]*min,levels[i],i>=3 && i<6 ? 1 : 0,310,3900,
                    1000000,3300000,i==0,Sample.UNLOCKED));
        }
        read();
        SQLiteDatabase db = journal.getWritableDatabase();
        String[] apps = {"视频","游戏","导航","阅读","相机"};
        int[] edges = {0,20,30,60,71,76};
        for (int i=0;i<apps.length;i++) {
            fakeApp("test.app"+i,apps[i]);
            db.execSQL("INSERT INTO foreground (begin_ms,end_ms,pkg) VALUES (?,?,?)",
                    new Object[]{start+edges[i]*min,start+edges[i+1]*min,"test.app"+i});
        }
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹"); shows("前台期间掉电排行"); settleLayout();
        View daily = find(content(),"视频”在前台时整机掉电最多");
        assertNotNull(daily);
        firstInRanking("视频");
        click("应用排行  ↓"); draw("rank-drop");
        click("使用时长"); settleLayout();
        firstInRanking("导航");
        assertNotNull(find(rankingRow("导航"),"30 分钟"));
        draw("rank-time");
        click("掉电速度"); settleLayout();
        firstInRanking("游戏");
        assertNotNull(find(rankingRow("游戏"),"12.0%/h"));
        assertNotNull(find(rankingRow("阅读"),"0.0%/h"));
        assertTrue(rankingRow("阅读").getTop()<rankingRow("相机").getTop());
        assertNotNull(find(rankingRow("相机"),"—"));
        assertSame(daily,find(content(),"视频”在前台时整机掉电最多"));
        draw("rank-rate");
        click("游戏");
        AlertDialog detail = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(detail.getWindow().getDecorView(),"12.0%/h"));
        assertNotNull(find(detail.getWindow().getDecorView(),"09:20 – 09:30"));
        detail.dismiss();
        screen.recreate(); shows("掉电速度"); settleLayout();
        assertTrue(find(content(),"掉电速度",true).isSelected());
        firstInRanking("游戏");
        click("掉电量"); settleLayout(); firstInRanking("视频");
    }

    @Test public void rankingJumpPaginationAndTabPositionsSurviveRecreation() throws Exception {
        usageAccess(true);
        long start = yesterday().from + 10*Analysis.HOUR;
        for (int i=0; i<=26; i++) journal.add(videoSample(start+i*min,90-i,i==0));
        read();
        SQLiteDatabase db = journal.getWritableDatabase();
        for (int i=0; i<26; i++) {
            db.execSQL("INSERT INTO foreground (begin_ms,end_ms,pkg) VALUES (?,?,?)",
                    new Object[]{start+i*min,start+(i+1)*min,"sample.app"+i});
        }
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹"); shows("查看更多应用"); settleLayout();
        assertEquals(0,screen.get().readingPosition());
        click("应用排行  ↓");
        int offset = screen.get().readingPosition();
        assertTrue(offset>0);
        View first = find(content(),"sample.app0",true);
        assertNotNull(first);
        assertNull(find(content(),"sample.app12",true));
        click("查看更多应用");
        assertNotNull(find(content(),"sample.app12",true));
        assertNull(find(content(),"sample.app25",true));
        click("查看更多应用");
        assertNotNull(find(content(),"sample.app25",true));
        assertSame(first,find(content(),"sample.app0",true));
        assertNull(find(content(),"查看更多应用",true));
        click("日记"); shows("放电  90%"); settleLayout();
        click("分析"); shows("sample.app25"); settleLayout();
        assertEquals(offset,screen.get().readingPosition());
        screen.recreate(); shows("sample.app25"); settleLayout();
        assertEquals(offset,screen.get().readingPosition());
        click("掉电速度");
        assertNull(find(content(),"sample.app12",true));
        click("查看更多应用");
        assertNotNull(find(content(),"sample.app12",true));
        assertNotNull(find(rankingRow("sample.app12"),"—"));
        click("分析"); assertEquals(0,screen.get().readingPosition());
        click("今天"); shows("今天  ·  ");
        assertNull(find(content(),"sample.app0",true));
        assertNull(find(content(),"应用排行  ↓",true));
    }
    @Test public void nightHistoryStillOpensWhenOnlyAnEarlierNightHasData() throws Exception {
        usageAccess(false);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日");
        assertNull(find(content(),"夜间待机",true));
        long start = LocalDate.now().minusDays(1).atTime(2,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        for (int i=0; i<=4; i++) {
            journal.add(new Sample(start+i*15*min,90,0,310,3900,0,0,i==0,Sample.OFF));
        }
        read();
        screen.get().reload(true);
        shows("当晚暂无记录");
        assertNull(find(content(),"待机掉电率",true));
        click("近 8 晚明细  ›");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        View details = dialog.getWindow().getDecorView();
        assertNotNull(find(details,"覆盖不足"));
        assertNotNull(find(details,"无记录"));
        assertNotNull(find(details,"0.0%/h")); // 有连续记录且电量没变，区别于当晚的无记录。
        dialog.dismiss();
    }
    @Test public void weeklyReportOpensTheSelectedNightWithoutAppUsagePermission() throws Exception {
        usageAccess(false);
        LocalDate monday = LocalDate.now().with(java.time.DayOfWeek.MONDAY).minusWeeks(1);
        SQLiteDatabase db = journal.getWritableDatabase();
        // 两个完整自然周，最后一晚的待机额外掉电。每天的重开边界不能被当作掉电。
        db.beginTransaction();
        try {
            for (int d = -7; d < 7; d++) {
                long start = monday.plusDays(d).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
                int level = 95;
                for (int i = 0; i < 96; i++) {
                    boolean lit = i >= 32 && i < 40 + (d+7)%5;
                    db.execSQL("INSERT INTO reading (" + Journal.FIELDS + ") VALUES (?,?,?,?,?,?,?,?,?)", new Object[]{
                            start + i*15*min,level,0,310,3900,0,0,i==0 ? 1 : 0,lit ? Sample.UNLOCKED : Sample.OFF});
                    if (lit) level -= d < 0 ? 2 : 3;
                    else if (i%8 == 0 || d==6 && i<28 && i%2==0) level--;
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按周"); click("按周");
        shows("按周"); assertTrue(find(content(),"按周",true).isSelected());
        click("‹"); shows("每周用电报告"); shows("亮屏每小时比上周多掉 4.0 个百分点");
        draw("historical-week");
        shows("上周同期"); shows("7 天"); shows("周日");
        assertNull(find(content(),"每日电池报告"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        View title = find(content(),"每周用电报告");
        View box = (View)title.getParent().getParent();
        box.requestRectangleOnScreen(new android.graphics.Rect(0,0,box.getWidth(),box.getHeight()),true);
        draw("weekly-comparison");
        int weeklyOffset = screen.get().readingPosition();
        assertTrue(weeklyOffset > 0);
        click("对比依据  ›");
        AlertDialog basis = ShadowAlertDialog.getLatestAlertDialog();
        String explanation = shadowOf(basis).getMessage().toString();
        assertTrue(explanation.contains("达标 7 对"));
        assertTrue(explanation.contains("所选周 12.0%/h  ·  上周 8.0%/h"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        draw("weekly-basis",basis.getWindow().getDecorView());
        basis.dismiss();
        click("周日"); shows("夜间待机"); shows("待机掉电偏高"); shows("7 晚达标");
        assertTrue(find(content(),"按日",true).isSelected());
        assertNull(find(content(),"每周用电报告"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        View night = (View)find(content(),"夜间待机",true).getParent().getParent();
        night.requestRectangleOnScreen(new android.graphics.Rect(0,0,night.getWidth(),night.getHeight()),true);
        draw("standby-elevated");
        click("近 8 晚明细  ›");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        View details = dialog.getWindow().getDecorView();
        assertNotNull(find(details,"所选夜晚"));
        assertNotNull(find(details,"纳入对照"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        draw("standby-history",details);
        dialog.dismiss();
        click("返回周报"); shows("每周用电报告"); settleLayout();
        assertEquals(weeklyOffset,screen.get().readingPosition());
        assertNotNull(find(content(),"本周",true));
        click("周日"); shows("夜间待机");
        click("按月"); shows("每日明细");
        assertNull(find(content(),"夜间待机",true));
        assertNull(find(content(),"每周用电报告"));
        assertNull(find(content(),"返回周报",true));
        assertFalse(find(content(),"按日",true).isSelected());
        LocalDate sunday = monday.plusDays(6);
        click(sunday.getMonthValue()+"月"+sunday.getDayOfMonth()+"日"); shows("返回月报"); shows("按日");
        screen.recreate(); shows("返回月报"); shows("按日");
        screen.get().onBackPressed(); shows("每日明细");
        assertTrue(find(content(),"按月",true).isSelected());
    }
    @Test public void weeklyBarsSeparateZeroMissingAndFutureDays() {
        LocalDate monday = LocalDate.of(2026,12,28);
        ZoneId zone = ZoneId.systemDefault();
        long start = monday.atStartOfDay(zone).toInstant().toEpochMilli();
        UsageReport.Range week = new UsageReport.Range(null,UsageReport.WEEK,start+36*Analysis.HOUR,zone);
        List<Sample> rows = java.util.Arrays.asList(
                new Sample(start,82,0,310,3900,0,0,true,Sample.OFF),
                new Sample(start+min,82,0,310,3900,0,0,false,Sample.OFF));
        WeeklyReport report = new WeeklyReport(UsageReport.summary(week,rows),rows);
        Ui ui = new Ui(app);
        LinearLayout card = ui.column();
        AtomicReference<LocalDate> selected = new AtomicReference<>();
        new ReportCards(ui).weekly(card,report,selected::set);
        View mondayBar = (View)find(card,"周一",true).getParent();
        View tuesdayBar = (View)find(card,"周二",true).getParent();
        View wednesdayBar = (View)find(card,"周三",true).getParent();
        assertNotNull(find(mondayBar,"0.0",true));
        assertNotNull(find(tuesdayBar,"—",true));
        assertTrue(tuesdayBar.performClick());
        assertEquals(monday.plusDays(1),selected.get());
        assertFalse(wednesdayBar.isClickable());
        assertNull(find(wednesdayBar,"—",true));
        assertEquals("<0.1",Ui.percentagePoints(.01));
    }
    @Test public void dailyReportAndAppIconFallback() throws Exception {
        dailyScreen("daily");
    }
    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-night-xhdpi")
    public void compactDailyReportInDarkMode() throws Exception {
        dailyScreen("daily-small-dark");
    }
    @Test public void screenStateAndPermissionAreIndependent() throws Exception {
        usageAccess(false);
        PowerManager power = app.getSystemService(PowerManager.class);
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        shadowOf(power).setIsScreenOn(false);
        assertEquals(Sample.OFF, Battery.read(app, false).value.screen);
        shadowOf(power).setIsScreenOn(true);
        shadowOf(keyguard).setKeyguardLocked(true);
        Sample locked = Battery.read(app, false).value;
        assertEquals(Sample.LOCKED, locked.screen);
        shadowOf(keyguard).setKeyguardLocked(false);
        Sample unlocked = Battery.read(app, false).value;
        assertEquals(Sample.UNLOCKED, unlocked.screen);
        assertTrue(Analysis.shouldRecord(locked, unlocked));
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("授权应用统计"); shows("开启连续记录"); draw("usage-empty");
        click("授权应用统计");
        AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(prompt.isShowing());
        assertTrue(shadowOf(prompt).getMessage().toString().contains("“" + app.getString(R.string.app_name) + "”"));
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS,
                shadowOf(screen.get()).getNextStartedActivity().getAction());
    }
    @Test public void oldJournalUpgradeKeepsReadingsWithoutInventingScreenState() throws Exception {
        SQLiteDatabase db = journal.getWritableDatabase();
        try {
            db.execSQL("DROP TABLE IF EXISTS reading");
            db.execSQL("DROP TABLE IF EXISTS foreground");
            db.execSQL("DROP TABLE IF EXISTS legacy_gap");
            db.execSQL("DROP TABLE IF EXISTS sampling_event");
            db.execSQL("CREATE TABLE reading(time INTEGER,level INTEGER,source INTEGER,temp INTEGER,mv INTEGER,ua INTEGER,uah INTEGER,boundary INTEGER)");
            db.execSQL("INSERT INTO reading VALUES(?,76,0,320,3900,10,3300000,1)", new Object[]{System.currentTimeMillis()-1000});
            db.setVersion(1);
        } finally { journal.close(); }
        Sample old = read().get(0);
        assertEquals(76, old.level);
        assertEquals(Sample.UNKNOWN, old.screen);
        assertEquals(0, report().total.covered);
    }
    private final long min = Analysis.MINUTE;
    private UsageReport.Range yesterday() {
        return new UsageReport.Range(LocalDate.now().minusDays(1), UsageReport.DAY,
                System.currentTimeMillis(), ZoneId.systemDefault());
    }
    private Sample videoSample(long time, int level, boolean first) {
        return new Sample(time, level, 0, 300, 3900, -500000, 3200000, first, Sample.UNLOCKED);
    }
    private void event(String pkg, long time, int type) {
        shadowOf(app.getSystemService(UsageStatsManager.class)).addEvent(pkg, time, type);
    }
    @Test public void recoverVideoWithMatchingPauseAndNoExtraLossOnRepeatedReports() throws Exception {
        usageAccess(true);
        UsageReport.Range day = yesterday();
        long t = day.from + 9*Analysis.HOUR;
        event("example.video", t, UsageEvents.Event.ACTIVITY_RESUMED);
        event("example.video", t+30*min, UsageEvents.Event.ACTIVITY_PAUSED);
        journal.add(videoSample(t, 80, true));
        journal.add(videoSample(t+5*min, 79, false));
        journal.add(videoSample(t+30*min, 72, false));
        for (int i = 0; i < 2; ++i) {
            UsageReport r = report(day);
            assertEquals(30*min, r.total.unlocked);
            assertEquals(30*min, r.apps.get(0).used);
            assertEquals(25*min, r.total.recovered);
            assertEquals(5*min, r.total.covered);
            assertEquals(1, r.total.drop, 0.001);
            assertEquals(1, r.apps.get(0).drop, 0.001);
            assertEquals(0, r.pendingGaps);
            assertTrue(Double.isNaN(r.total.litRate()));
        }
        assertEquals(2, journal.getReadableDatabase().compileStatement("SELECT count(*) FROM foreground").simpleQueryForLong());
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹"); shows("25 分钟 来自系统补录");
        shows("30 分钟"); shows("最近采样"); shows("含补录 25 分钟");
        shows("前台共 30 分钟，其中 5 分钟 未接电且有采样");
        draw("recovery-mixed");
        click("example.video");
        AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(details.getWindow().getDecorView(), "参与掉电估算"));
        assertNotNull(find(details.getWindow().getDecorView(), "系统补录，仅计时长"));
        details.dismiss();
    }
    @Test public void recoverSwitchesLockAndUnlockThenCarryActiveAppIntoRegularSamples() throws Exception {
        usageAccess(true);
        UsageReport.Range day = yesterday();
        long t = day.from + 9*Analysis.HOUR;
        event("example.video", t+min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("example.chat", t+6*min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("example.video", t+6*min+30, UsageEvents.Event.ACTIVITY_PAUSED);
        event("android", t+8*min, UsageEvents.Event.KEYGUARD_SHOWN);
        event("android", t+9*min, UsageEvents.Event.SCREEN_NON_INTERACTIVE);
        event("android", t+14*min, UsageEvents.Event.SCREEN_INTERACTIVE);
        event("example.video", t+15*min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("android", t+18*min, UsageEvents.Event.KEYGUARD_HIDDEN);
        journal.add(videoSample(t, 80, true));
        journal.add(videoSample(t+30*min, 76, false));
        journal.add(videoSample(t+31*min, 75, false));
        UsageReport r = report(day);
        assertEquals(19*min, r.total.recovered);
        assertEquals(20*min, r.identified);
        assertEquals(18*min, r.apps.get(0).used);
        assertEquals(min, r.apps.get(0).measuredDischarge());
        assertEquals(2*min, r.apps.get(1).recovered);
        assertEquals(1, r.attributed, .001);
    }
    @Test public void recoveredTimesPersistOnHomeAndAnalysisWithoutNeedingAnotherSystemQuery() throws Exception {
        usageAccess(true);
        long end = System.currentTimeMillis(), start = end - 30*min;
        event("example.video", start, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(videoSample(start, 80, true));
        journal.add(videoSample(end, 74, false));
        journal.finishUsage();
        assertEquals(2, read().size());
        journal.close();
        usageAccess(false);
        AtomicReference<Journal.Overview> home = new AtomicReference<>();
        journal.overview(6*Analysis.HOUR,0, home::set);
        await(() -> home.get() != null);
        UsageReport today = home.get().today;
        UsageReport analysis = report(today.range);
        assertEquals(end - Math.max(start, today.range.from), today.total.recovered);
        assertEquals(today.total.recovered, analysis.total.recovered);
        assertEquals(today.total.unlocked, analysis.total.unlocked);
        assertEquals(0, today.total.covered);
        assertEquals(0, today.total.drop, 0);
        assertTrue(Double.isNaN(today.total.litRate()));
    }
    @Test public void recoveryRequiresValidBoundsAndDoesNotExtrapolateBeyondAnObservedStop() throws Exception {
        usageAccess(true);
        long t = yesterday().from + 9*Analysis.HOUR;
        Sample first = videoSample(t, 80, true);
        assertFalse(GapRecovery.eligible(first, videoSample(t+15*min, 79, false)));
        assertFalse(GapRecovery.eligible(first, videoSample(t+Analysis.DAY+1, 60, false)));
        assertFalse(GapRecovery.eligible(first, new Sample(t+20*min, 79, 0, 300, 3900, 0, 0, false)));
        event("example.video", t+min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("example.video", t+3*min, UsageEvents.Event.ACTIVITY_STOPPED);
        event("example.video", t+4*min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("android", t+6*min, UsageEvents.Event.SCREEN_NON_INTERACTIVE);
        event("android", t+8*min, UsageEvents.Event.SCREEN_INTERACTIVE);
        event("example.video", t+9*min, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(first);
        journal.add(videoSample(t+25*min, 71, false));
        assertEquals(4*min, report(yesterday()).total.recovered);
    }
    @Test public void sameAppNavigationSurvivesOldActivityEventsAcrossBatchesUntilRealPause() throws Exception {
        usageAccess(true);
        UsageReport.Range day = yesterday();
        long t = day.from + 9*Analysis.HOUR;
        UsageStatsManager manager = app.getSystemService(UsageStatsManager.class);
        String[] names = {"Home", "Player", "Home", "Home", "Player"};
        int[] types = {UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_RESUMED,
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED, UsageEvents.Event.ACTIVITY_PAUSED};
        int[] offsets = {0, 9, 10, 11, 25};
        for (int i=0; i<types.length; ++i) {
            shadowOf(manager).addEvent(EventBuilder.buildEvent().setPackage("example.video").setClass(names[i])
                    .setTimeStamp(t+offsets[i]*min).setEventType(types[i]).build());
        }
        event("example.chat", t+26*min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("example.video", t+27*min, UsageEvents.Event.ACTIVITY_STOPPED);
        for (int i=0; i<=30; ++i) journal.add(videoSample(t+i*min, 80-i/6, i==0));
        journal.finishUsage();
        UsageReport r = report(day);
        assertEquals(29*min, r.identified);
        assertEquals(0, r.total.recovered);
        assertEquals(25*min, r.apps.get(0).used);
        assertEquals(1, r.apps.get(0).groups.size());
        assertEquals(4*min, r.apps.get(1).used);
    }
    @Test public void quickUnlockAndRegrantNeverResurrectAPreviousForegroundActivity() throws Exception {
        usageAccess(true);
        UsageReport.Range day = yesterday();
        long t = day.from + 9*Analysis.HOUR;
        event("example.before", t, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(videoSample(t, 80, true));
        journal.add(new Sample(t+15000, 80, 0, 300, 3800, 0, 0, false, Sample.LOCKED));
        journal.add(videoSample(t+30000, 80, false));
        journal.add(videoSample(t+min, 80, false));
        assertEquals(15000, report(day).identified);
        journal.usagePermissionChanged();
        event("example.whileDisabled", t+min+5000, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(videoSample(t+min+10000, 80, false));
        event("example.current", t+min+20000, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(videoSample(t+2*min, 80, false));
        assertEquals(15000+40000, report(day).identified);
    }
    @Test public void recoveryIgnoresDelayedStopFromAnotherActivityOfTheSameApp() throws Exception {
        usageAccess(true);
        long t = yesterday().from + 9*Analysis.HOUR;
        UsageStatsManager manager = app.getSystemService(UsageStatsManager.class);
        String[] names = {"Home", "Player", "Home", "Player"};
        int[] types = {UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_RESUMED,
                UsageEvents.Event.ACTIVITY_STOPPED, UsageEvents.Event.ACTIVITY_PAUSED};
        int[] offsets = {1, 2, 3, 26};
        for (int i = 0; i < types.length; ++i) {
            shadowOf(manager).addEvent(EventBuilder.buildEvent().setPackage("example.video").setClass(names[i])
                    .setTimeStamp(t+offsets[i]*min).setEventType(types[i]).build());
        }
        journal.add(videoSample(t, 80, true));
        journal.add(videoSample(t+30*min, 75, false));
        assertEquals(25*min, report(yesterday()).total.recovered);
    }
    @Test public void recoveryRejectsEmptyEventsRestartsRebootsAndPermissionChanges() throws Exception {
        usageAccess(true);
        UsageReport.Range day = yesterday();
        long t = day.from + 9*Analysis.HOUR;
        event("example.video", t, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(videoSample(t, 80, true));
        journal.add(videoSample(t+min, 79, false));
        journal.add(videoSample(t+30*min, 77, false)); // No events in this interval.
        event("example.video", t+31*min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("android", t+50*min, UsageEvents.Event.DEVICE_SHUTDOWN);
        journal.add(videoSample(t+60*min, 74, false));
        event("example.video", t+61*min, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(videoSample(t+90*min, 73, true));
        event("example.video", t+91*min, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.usagePermissionChanged();
        journal.add(videoSample(t+120*min, 70, false));
        read();
        usageAccess(false);
        event("example.video", t+121*min, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(videoSample(t+150*min, 65, false));
        read();
        usageAccess(true);
        journal.add(videoSample(t+180*min, 61, false));
        UsageReport r = report(day);
        assertEquals(0, r.total.recovered);
        assertEquals(min, r.identified);
        assertEquals(0, r.pendingGaps);
    }
    @Test public void recoverLegacyOnlyAfterConfirmationAndOnlyOnce() throws Exception {
        usageAccess(true);
        UsageReport.Range day = yesterday();
        long t = day.from + 9*Analysis.HOUR;
        SQLiteDatabase db = journal.getWritableDatabase();
        try {
            oldReadingTable(db);
            db.execSQL("DROP TABLE legacy_gap");
            db.execSQL("DROP TABLE sampling_event");
            db.execSQL("DROP TABLE foreground");
            db.execSQL("CREATE TABLE foreground (begin_ms INTEGER, end_ms INTEGER, pkg TEXT)");
            db.execSQL("CREATE INDEX foreground_time ON foreground(end_ms)");
            db.execSQL("INSERT INTO foreground VALUES(?,?,?)", new Object[]{t-min, t, "example.old"});
            db.execSQL("INSERT INTO reading VALUES(?,80,0,300,3900,10,3300000,1,1)", new Object[]{t});
            db.execSQL("INSERT INTO reading VALUES(?,75,0,300,3900,10,3300000,0,1)", new Object[]{t+30*min});
            db.execSQL("INSERT INTO reading VALUES(?,71,0,300,3900,10,3300000,1,1)", new Object[]{t+60*min});
            db.setVersion(2);
        } finally { journal.close(); }
        event("example.video", t+min, UsageEvents.Event.ACTIVITY_RESUMED);
        event("example.video", t+21*min, UsageEvents.Event.ACTIVITY_PAUSED);
        assertEquals(1, report(day).pendingGaps);
        assertEquals(0, journal.getReadableDatabase().compileStatement("SELECT recovered FROM foreground").simpleQueryForLong());
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日"); click("‹"); shows("补录缺失时长");
        click("补录缺失时长");
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        assertEquals(0, report(day).total.recovered);
        SQLiteDatabase upgraded = journal.getWritableDatabase();
        upgraded.execSQL("CREATE TRIGGER fail_retire BEFORE DELETE ON legacy_gap BEGIN SELECT RAISE(ABORT, 'test'); END");
        AtomicReference<Long> failed = new AtomicReference<>(-1L);
        journal.recoverLegacy(day, failed::set);
        await(() -> failed.get() == null);
        assertEquals(1, report(day).pendingGaps);
        assertEquals(0, report(day).total.recovered);
        upgraded.execSQL("DROP TRIGGER fail_retire");
        click("补录缺失时长");
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shows("20 分钟 来自系统补录"); shows("仅计时长"); shows("前台应用时长");
        assertNull(find(content(), "补录缺失时长"));
        assertNull(find(content(), "约 0.0%"));
        draw("recovery-only");
        AtomicReference<Long> second = new AtomicReference<>();
        journal.recoverLegacy(day, second::set);
        await(() -> second.get() != null);
        assertEquals(0L, second.get().longValue());
        UsageReport r = report(day);
        assertEquals(20*min, r.total.unlocked);
        assertEquals(0, r.total.covered);
        assertEquals(0, r.pendingGaps);
        assertEquals(2, journal.getReadableDatabase().compileStatement("SELECT count(*) FROM foreground").simpleQueryForLong());
    }
    @Test public void recorderRecoversOnlyWhenOptedInAndStartsANewSession() throws Exception {
        RecorderService first = Robolectric.buildService(RecorderService.class).create().get();
        try {
            assertEquals(android.app.Service.START_NOT_STICKY, first.onStartCommand(null, 0, 1));
            assertFalse(RecorderService.running());
            assertEquals(android.app.Service.START_STICKY, first.onStartCommand(new Intent(), 0, 2));
        } finally { first.onDestroy(); }
        int oldCount = read().size();
        RecorderService restarted = Robolectric.buildService(RecorderService.class).create().get();
        try {
            assertEquals(android.app.Service.START_STICKY, restarted.onStartCommand(null, 0, 3));
            assertTrue(read().get(oldCount).boundary);
            String entries = history();
            assertTrue(entries.contains("系统重建"));
            assertTrue(entries.contains("开启记录"));
            assertFalse(RecorderService.diagnostics().contains("开启记录"));
            assertEquals(android.app.Service.START_NOT_STICKY, restarted.onStartCommand(
                    new Intent("com.bjut.batterydiary.STOP"), 0, 4));
            assertNull(guard());
        } finally { restarted.onDestroy(); }
        RecorderService stopped = Robolectric.buildService(RecorderService.class).create().get();
        try {
            assertEquals(android.app.Service.START_NOT_STICKY, stopped.onStartCommand(null, 0, 5));
            assertFalse(RecorderService.running());
        } finally { stopped.onDestroy(); }
        read();
    }
    @Test public void usageBatchesPersistAndDrillDownWithoutCountingChatTwice() throws Exception {
        usageAccess(true);
        fakeApp("example.game", "王者荣耀");
        fakeApp("example.chat", "微信");
        long min = Analysis.MINUTE;
        long start = LocalDate.now().minusDays(1).atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        int resume = UsageEvents.Event.ACTIVITY_RESUMED, pause = UsageEvents.Event.ACTIVITY_PAUSED;
        UsageStatsManager manager = app.getSystemService(UsageStatsManager.class);
        shadowOf(manager).addEvent("example.game", start, resume);
        shadowOf(manager).addEvent("example.chat", start+15*min, resume);
        shadowOf(manager).addEvent("example.game", start+15*min+1, pause);
        shadowOf(manager).addEvent("example.game", start+17*min, resume);
        shadowOf(manager).addEvent("example.chat", start+90*min, resume);
        for (int n = 0; n <= 110; n++) {
            journal.add(new Sample(start+n*min, 95-n/4, 0, 310,3900,-2000000,3500000,n==0,Sample.UNLOCKED));
        }
        journal.finishUsage();
        assertEquals(111, read().size());
        journal.close();
        AtomicReference<UsageReport> saved = new AtomicReference<>();
        UsageReport.Range day = new UsageReport.Range(LocalDate.now().minusDays(1), UsageReport.DAY,
                System.currentTimeMillis(), ZoneId.systemDefault());
        journal.usage(day, (data, daily, weekly, unavailable) -> saved.set(data));
        await(() -> saved.get() != null);
        UsageReport r = saved.get();
        assertEquals(110*min, r.total.unlocked);
        assertEquals(110*min, r.identified);
        assertEquals(2, r.apps.size());
        assertEquals(88*min, r.apps.get(0).used);
        assertEquals(1, r.apps.get(0).groups.size());
        assertEquals(2, r.apps.get(0).groups.get(0).parts.size());
        assertEquals(27, r.attributed, .001);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日");
        click("‹"); shows("王者荣耀"); shows("微信");
        shows("前台期间掉电排行"); shows("约 22.0%"); shows("占总掉电 81.5%");
        shows("记录覆盖率 " + Ui.coverage(r)); draw("usage");
        assertTrue(find(content(), "采样详情").performClick());
        AlertDialog sampling = ShadowAlertDialog.getLatestAlertDialog();
        String summary = shadowOf(sampling).getMessage().toString();
        assertTrue(summary.contains("开录覆盖率 100.0%"));
        assertTrue(summary.contains("最近采样"));
        sampling.dismiss();
        click("王者荣耀");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        View details = dialog.getWindow().getDecorView();
        View merged = find(details, "09:00 – 10:30");
        assertNotNull(find(details, "切出不超过 2 分钟"));
        assertNotNull(merged);
        assertFalse(((TextView)merged).getText().toString().contains("2 段"));
        assertNull(find(details, "09:17:00"));
        assertTrue(((View) merged.getParent()).performClick());
        assertNotNull(find(details, "09:17:00"));
        assertNotNull(find(details, "1 小时 28 分"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        draw("usage-detail", details);
        dialog.dismiss();
        click("近 7 天与 30 天对比");
        AlertDialog comparison = ShadowAlertDialog.getLatestAlertDialog();
        View table = comparison.getWindow().getDecorView();
        await(() -> find(table, "14.7%/h") != null);
        assertNotNull(find(table, "近 30 天"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        draw("comparison", table);
        comparison.dismiss();
        click("按周"); shows("每日明细"); draw("usage-week");
        click("按月"); shows("每日明细"); assertTrue(find(content(), "按月").isSelected());
        journal.clear();
        assertTrue(read().isEmpty());
        assertEquals(0, journal.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM foreground").simpleQueryForLong());
    }
    @Test public void serviceTracksUnlockAndDoesNotWriteAgainAfterClear() throws Exception {
        PowerManager power = app.getSystemService(PowerManager.class);
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        shadowOf(power).setIsScreenOn(false);
        RecorderService service = Robolectric.buildService(RecorderService.class).create().get();
        try {
            service.onStartCommand(new Intent(), 0, 1);
            assertEquals(Sample.OFF, read().get(0).screen);
            shadowOf(keyguard).setKeyguardLocked(true);
            shadowOf(power).setIsScreenOn(true);
            app.sendBroadcast(new Intent(Intent.ACTION_SCREEN_ON));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(Sample.LOCKED, read().get(1).screen);
            shadowOf(keyguard).setKeyguardLocked(false);
            app.sendBroadcast(new Intent(Intent.ACTION_USER_PRESENT));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(Sample.UNLOCKED, read().get(2).screen);
            RecorderService.clearHistory(app);
        } finally { service.onDestroy(); }
        assertTrue(read().isEmpty());
    }
    @Test public void permissionRevocationDiscardsUncommittedAppIntervals() throws Exception {
        usageAccess(true);
        long start = System.currentTimeMillis() - 2 * Analysis.MINUTE;
        shadowOf(app.getSystemService(UsageStatsManager.class)).addEvent("example.game", start, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(new Sample(start, 80, 0, 310,3900,100,3500000,true,Sample.UNLOCKED));
        assertEquals(1, read().size());
        usageAccess(false);
        journal.add(new Sample(start+Analysis.MINUTE, 79, 0, 310,3900,100,3500000,false,Sample.OFF));
        journal.finishUsage();
        assertEquals(2, read().size());
        assertEquals(0, journal.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM foreground").simpleQueryForLong());
    }
    @Test public void regrantWithinABatchDoesNotBackfillTimeWithoutAccess() throws Exception {
        usageAccess(true);
        long min = Analysis.MINUTE, start = System.currentTimeMillis() - 6*min;
        UsageStatsManager manager = app.getSystemService(UsageStatsManager.class);
        shadowOf(manager).addEvent("example.a", start, UsageEvents.Event.ACTIVITY_RESUMED);
        shadowOf(manager).addEvent("example.b", start+4*min, UsageEvents.Event.ACTIVITY_RESUMED);
        journal.add(new Sample(start, 80, 0, 310,3900,100,3500000,true,Sample.UNLOCKED));
        assertEquals(1, read().size());
        usageAccess(false);
        journal.add(new Sample(start+min, 79, 0, 310,3900,100,3500000,false,Sample.UNLOCKED));
        assertEquals(2, read().size());
        usageAccess(true);
        journal.add(new Sample(start+4*min, 78, 0, 310,3900,100,3500000,false,Sample.UNLOCKED));
        journal.add(new Sample(start+5*min, 77, 0, 310,3900,100,3500000,false,Sample.OFF));
        journal.finishUsage();
        assertEquals(4, read().size());
        SQLiteDatabase db = journal.getReadableDatabase();
        assertEquals(1, db.compileStatement("SELECT COUNT(*) FROM foreground").simpleQueryForLong());
        assertEquals(min, db.compileStatement("SELECT SUM(end_ms - begin_ms) FROM foreground WHERE pkg='example.b'")
                .simpleQueryForLong());
    }

    @Test public void unverifiedDeviceUnitsStayOutOfChartsAndOverview() throws Exception {
        long t = System.currentTimeMillis() - 3*min;
        journal.add(new Sample(t,82,0,300,4100,-450,4100,true,Sample.OFF));
        journal.add(new Sample(t+min,81,0,300,4100,-430,4050,false,Sample.OFF));
        read();
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CURRENT_NOW,-430L);
        shadowOf(app.getSystemService(BatteryManager.class)).setLongProperty(BATTERY_PROPERTY_CHARGE_COUNTER,4050L);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("电池温度"); click("电池温度");
        shows("4050（单位待核对）"); shows("-430"); shows("单位待核对");
        click("趋势"); shows("有效采样"); click("净功率");
        assertEquals(0,trend().count);
        assertTrue(trend().unknownPower);
        assertTrue(Double.isNaN(trend().max));
        click("日记"); shows("放电  82% → 81%"); click("放电  82% → 81%");
        assertNotNull(find(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(),"未计入峰值"));
    }

    @Test public void narrowTrendAndDiaryUseSameHistoryWithoutRewritingRawValues() throws Exception {
        RecorderService.prefs(app).edit().putInt(RecorderService.DESIGN_KEY,5000).commit();
        long t = System.currentTimeMillis() - 8*Analysis.HOUR;
        for (int j=0;j<8;j++) {
            int level = 20 + 20*(j/4) + 10*Math.min(j%4,2);
            journal.add(new Sample(t+j*5*min,level,j%4==3?0:1,310,4000,j%4==3?-400:6000,
                    level*50,j==0,Sample.OFF));
        }
        for (int j=40;j<=470;j+=10)
            journal.add(new Sample(t+j*min,60,0,310,4000,-400,3000,false,Sample.OFF));
        List<Sample> all = read();
        assertEquals(1.6,all.get(all.size()-1).watts(),.00001);
        AtomicReference<List<Sample>> shortView = new AtomicReference<>();
        journal.load(t+2*Analysis.HOUR,5000,shortView::set);
        await(() -> shortView.get()!=null);
        assertEquals(1.6,shortView.get().get(0).watts(),.00001);
        assertEquals(-400,journal.getReadableDatabase().compileStatement(
                "SELECT ua FROM reading ORDER BY rowid DESC LIMIT 1").simpleQueryForLong());
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("电池温度"); click("趋势"); shows("有效采样"); click("净功率");
        assertEquals(24,trend().max,.00001);
        assertTrue(trend().inferredPower);
        click("日记"); shows("充电  40% → 60%"); click("充电  40% → 60%");
        View details = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        assertNotNull(find(details,"≈24.00 W"));
        assertNotNull(find(details,"5000 mAh"));
    }

    @Test public void singlePointPowerSwitchGroupExposesEachOriginalEvent() throws Exception {
        long t = yesterday().from + 8*Analysis.HOUR;
        int[] sources = {0,2,0,1,2,1};
        int[] delays = {0,5000,5014,5943,6825,6827};
        for (int i=0;i<6;i++) journal.add(new Sample(t+delays[i],22,sources[i],310,4000,-400,1100000,
                i==0,Sample.OFF));
        read();
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("电池温度"); click("日记"); shows("短暂电源切换");
        View group = find(content(),"短暂电源切换");
        assertTrue(group.performClick());
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(2,dialog.getListView().getCount());
        assertTrue(dialog.getListView().getItemAtPosition(0).toString().contains("USB"));
        assertTrue(dialog.getListView().getItemAtPosition(1).toString().contains("未接电"));
        dialog.dismiss();
        assertEquals(6,read().size());
    }
}
