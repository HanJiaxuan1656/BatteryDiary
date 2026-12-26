package com.bjut.batterydiary;

import android.app.Application;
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
        View v = content();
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
        shows("自动检查更新"); shows(BuildConfig.VERSION_NAME);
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
}
