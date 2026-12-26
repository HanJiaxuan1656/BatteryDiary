package com.bjut.batterydiary;

import android.app.Application;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.database.sqlite.SQLiteDatabase;
import android.os.PowerManager;
import org.robolectric.shadows.ShadowAlertDialog;
import java.time.LocalDate;
import java.time.ZoneId;
import android.app.NotificationManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.BatteryManager;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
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
    @After public void finish() {
        if (screen != null) screen.pause().stop().destroy();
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
        for (int attempt=0; attempt<500; ++attempt) {
            shadowOf(Looper.getMainLooper()).idle();
            if (done.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("Timed out waiting for UI or journal");
    }
    private List<Sample> read() throws Exception {
        AtomicReference<List<Sample>> result = new AtomicReference<>();
        journal.load(0, result::set);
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
    @Test public void freshInstallAndNavigation() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("74%"); shows("还没有电量曲线");
        draw("overview");
        click("趋势"); shows("这个时段没有记录");
        click("日记"); shows("暂无符合条件的日记");
        click("健康"); shows("填写容量"); shows("86 次");
        draw("health");
        screen.get().navigate(4); shows("系统通知设置");
        shows("手动检查更新"); shows("自动检查更新"); shows(BuildConfig.VERSION_NAME);
        assertFalse(UpdateJob.enabled(app));
        draw("settings");
    }
    @Test public void recordingControlStartsServiceFromHome() throws Exception {
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("连续记录");
        click("连续记录");
        Intent started = shadowOf(app).getNextStartedService();
        assertNotNull(started);
        assertEquals(RecorderService.class.getName(), started.getComponent().getClassName());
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
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        shows("74%"); draw("recorded");
        click("趋势"); shows("有效采样"); click("6 小时"); await(() -> find(content(), "6 小时").isSelected()); shows("301"); draw("chart");
        click("日记"); shows("放电  88%"); draw("diary");
        click("接电"); await(() -> find(content(), "放电  88%") == null);
        click("健康"); shows("96.0%"); shows("4800 mAh"); draw("capacity");
    }

    private void usageAccess(boolean grant) {
        shadowOf(app.getSystemService(AppOpsManager.class)).setMode(AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), app.getPackageName(), grant ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED);
        assertEquals(grant, UsageCapture.allowed(app));
    }
    private UsageReport report() throws Exception {
        AtomicReference<UsageReport> result = new AtomicReference<>();
        UsageReport.Range r = new UsageReport.Range(null, UsageReport.MONTH,
                System.currentTimeMillis(), ZoneId.systemDefault());
        journal.usage(r, (data, unavailable) -> result.set(data));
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
            db.execSQL("CREATE TABLE reading(time INTEGER,level INTEGER,source INTEGER,temp INTEGER,mv INTEGER,ua INTEGER,uah INTEGER,boundary INTEGER)");
            db.execSQL("INSERT INTO reading VALUES(?,76,0,320,3900,10,3300000,1)", new Object[]{System.currentTimeMillis()-1000});
            db.setVersion(1);
        } finally { journal.close(); }
        Sample old = read().get(0);
        assertEquals(76, old.level);
        assertEquals(Sample.UNKNOWN, old.screen);
        assertEquals(0, report().total.covered);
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
        shadowOf(manager).addEvent("example.game", start+15*min+30000, resume);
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
        journal.usage(day, (data, unavailable) -> saved.set(data));
        await(() -> saved.get() != null);
        UsageReport r = saved.get();
        assertEquals(110*min, r.total.unlocked);
        assertEquals(110*min, r.identified);
        assertEquals(2, r.apps.size());
        assertEquals(90*min-30000, r.apps.get(0).used);
        assertEquals(2, r.apps.get(0).groups.get(0).parts.size());
        assertEquals(27, r.attributed, .001);
        screen = Robolectric.buildActivity(MainActivity.class).setup();
        click("分析"); shows("按日");
        click("‹"); shows("王者荣耀"); shows("微信"); draw("usage");
        click("王者荣耀");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        View details = dialog.getWindow().getDecorView();
        View merged = find(details, "09:00 – 10:30");
        assertNotNull(merged);
        assertTrue(((View) merged.getParent()).performClick());
        assertNotNull(find(details, "09:15:30"));
        assertNotNull(find(details, "1 小时 29 分 30 秒"));
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
        draw("usage-detail", details);
        dialog.dismiss();
        click("按周"); shows("每日明细"); draw("usage-week");
        click("按月"); await(() -> find(content(), "按月").isSelected()); shows("每日明细");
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
}
