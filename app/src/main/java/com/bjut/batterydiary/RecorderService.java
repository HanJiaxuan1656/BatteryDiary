package com.bjut.batterydiary;

import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

/** User-started foreground service. Only a live recording owns a timer and a fallback alarm. */
public final class RecorderService extends Service {
    private static final String CHANNEL = "recording", REMINDER = "charge80";
    private static final String STOP = "com.bjut.batterydiary.STOP";
    private static final String RESUMABLE = "resumableRecording";
    private static final int ONGOING = 1, ALERT = 2;
    // Preserve the original preference and channel IDs across upgrades.
    static final String ALERT_KEY = "alert80", TARGET_KEY = "alertTarget", DESIGN_KEY = "design";
    static final String CHARGE_GUARD_KEY = "chargeSamplingGuard";
    static final int MIN_TARGET = 50, MAX_TARGET = 100;
    private static RecorderService active;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Analysis.Alert latch = new Analysis.Alert();
    private NotificationManager notifications;
    private AppOpsManager appOps;
    private final SamplingStats stats = new SamplingStats();
    private HandlerThread timer;
    private Handler worker;
    private SamplingGuard guard;
    private boolean stopped, awaitingUnplug;
    private final AppOpsManager.OnOpChangedListener permissionChanged = (op, pkg) -> {
        if (!getPackageName().equals(pkg)) return;
        handler.post(() -> {
            if (active != this || stopped) return;
            // Even a revoke/regrant between consecutive readings ends this batch.
            Journal.get(this).usagePermissionChanged();
            sample("授权变化", null, true);
        });
    };
    private Sample last;
    private String shown;
    private Battery queued;
    private boolean wasPlugged = true;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", MODE_PRIVATE);
    }
    static boolean running() { return active != null && !active.stopped; }
    static String recordingStatus() {
        return running() ? active.stats.status(SystemClock.elapsedRealtime()) : "已停止记录";
    }
    static void stopRecording(Context app) {
        prefs(app).edit().remove(RESUMABLE).apply();
        if (active != null) active.halt(false);
        app.stopService(new Intent(app, RecorderService.class));
    }
    static int alertTarget(Context c) {
        int target = prefs(c).getInt(TARGET_KEY, 80);
        return target >= MIN_TARGET && target <= MAX_TARGET ? target : 80;
    }
    static boolean canAlert(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = nm.getNotificationChannel(REMINDER);
        return nm.areNotificationsEnabled() && (ch == null || ch.getImportance() > NotificationManager.IMPORTANCE_NONE);
    }
    static void alertChanged() {
        if (active != null) {
            active.notifications.cancel(ALERT);
            active.sample("提醒设置", null, true);
        }
    }
    static void guardChanged() {
        if (running()) {
            Journal.get(active).event(prefs(active).getBoolean(CHARGE_GUARD_KEY, false)
                    ? "已开启充电加强采样" : "已关闭充电加强采样");
            active.sample("采样设置", null, true);
        }
    }
    static String diagnostics() {
        RecorderService service = active;
        if (service == null || service.stopped) return "连续记录未运行";
        return recordingStatus() + "\n" + service.stats.summary() + "\n系统兜底：" + service.guard.status();
    }

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            // Some devices deliver the sticky intent inside registerReceiver. Startup reads it below.
            if (active != RecorderService.this) return;
            String action = intent.getAction();
            String source = Intent.ACTION_BATTERY_CHANGED.equals(action) ? "电池变化"
                    : Intent.ACTION_TIME_TICK.equals(action) ? "系统分钟广播"
                    : Intent.ACTION_POWER_CONNECTED.equals(action) ? "接入电源"
                    : Intent.ACTION_POWER_DISCONNECTED.equals(action) ? "断开电源" : "屏幕状态变化";
            sample(source, intent, false);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            synchronized (RecorderService.this) {
                if (stopped) return;
                sample("定时采样", null, false);
                worker.postDelayed(this, Analysis.MINUTE);
            }
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        // Only Android's restart of an opted-in service may arrive without a start intent.
        if ((intent == null ? !prefs(this).getBoolean(RESUMABLE, false) : STOP.equals(intent.getAction()))
                || Journal.get(this).restoring()) {
            prefs(this).edit().remove(RESUMABLE).apply();
            if (active == this) halt(false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active == this) return stopped ? START_NOT_STICKY : START_STICKY;
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                "连续记录", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(REMINDER,
                "充电提醒", NotificationManager.IMPORTANCE_HIGH));
        IntentFilter events = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        events.addAction(Intent.ACTION_SCREEN_ON);
        events.addAction(Intent.ACTION_SCREEN_OFF);
        events.addAction(Intent.ACTION_USER_PRESENT);
        events.addAction(Intent.ACTION_TIME_TICK);
        events.addAction(Intent.ACTION_POWER_CONNECTED);
        events.addAction(Intent.ACTION_POWER_DISCONNECTED);
        try {
            startForeground(ONGOING, ongoing("正在读取电池信息"));
            timer = new HandlerThread("battery-sampling");
            timer.start();
            worker = new Handler(timer.getLooper());
            guard = new SamplingGuard(getSystemService(AlarmManager.class), worker,
                    () -> sample("系统兜底", null, false));
            registerReceiver(changes, events);
        } catch (RuntimeException e) {
            if (timer != null) timer.quit();
            stopForeground(STOP_FOREGROUND_REMOVE);
            prefs(this).edit().remove(RESUMABLE).apply();
            Journal.get(this).event("连续记录启动失败");
            Toast.makeText(this, "系统未允许启动连续记录", Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }
        active = this;
        prefs(this).edit().putBoolean(RESUMABLE, true).apply();
        try {
            appOps = getSystemService(AppOpsManager.class);
            if (appOps != null) appOps.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, getPackageName(), permissionChanged);
        } catch (RuntimeException unsupported) {
            appOps = null; // Permission is also checked on each unlocked sample.
        }
        String reason = intent == null ? "系统重建" : "开启记录";
        Journal.get(this).event(reason + (prefs(this).getBoolean(CHARGE_GUARD_KEY, false) ? " · 充电加强已开启" : ""));
        sample(reason, null, true);
        worker.postDelayed(tick, Analysis.MINUTE);
        notifyView();
        return START_STICKY;
    }

    private PendingIntent openApp() {
        Intent launch = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE);
    }
    private Notification ongoing(String state) {
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, RecorderService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_status).setContentTitle(getString(R.string.app_name) + " · 记录中")
                .setContentText(state).setContentIntent(openApp()).setOngoing(true)
                .setOnlyAlertOnce(true).setShowWhen(false)
                .addAction(new Notification.Action.Builder(null, "停止记录", stop).build()).build();
    }

    // Timers run independently of UI rendering. Serialize them with broadcasts, checkpoints and
    // stop/clear so that the journal FIFO never receives a stale sample after a clear.
    private synchronized void sample(String source, Intent event, boolean checkpoint) {
        if (stopped) return;
        String action = event == null ? null : event.getAction();
        boolean minute = Intent.ACTION_TIME_TICK.equals(action);
        boolean scheduled = !checkpoint && (event == null || minute);
        boolean due = scheduled && stats.due(SystemClock.elapsedRealtime());
        if (minute && !due) return;
        // The sticky battery intent may still say "charging" immediately after unplugging.
        if (Intent.ACTION_POWER_DISCONNECTED.equals(action)) awaitingUnplug = true;
        if (Intent.ACTION_POWER_CONNECTED.equals(action)) awaitingUnplug = false;
        boolean batteryChange = Intent.ACTION_BATTERY_CHANGED.equals(action);
        Battery battery = readBattery(batteryChange ? event : null);
        if (battery == null) {
            if (stats.invalidReading()) Journal.get(this).event("未取得有效电池读数 · " + source);
            guard.arm(false, false);
            return;
        }
        Sample s = battery.value;
        if (!s.plugged()) awaitingUnplug = false; // The sticky state caught up.
        // 只有定时任务可以越过刚保存的界面读数。重复电池广播不应推迟兜底闹钟。
        boolean recorded = checkpoint ? last == null || s.time > last.time : Analysis.shouldRecord(last, s)
                || (due && s.time > last.time);
        if (recorded) {
            save(s, source, checkpoint);
            last = s;
        }
        boolean mayWake = !awaitingUnplug && s.plugged() && s.level < 100
                && battery.status == BatteryManager.BATTERY_STATUS_CHARGING
                && prefs(this).getBoolean(CHARGE_GUARD_KEY, false);
        guard.arm(mayWake, recorded);
        // 兜底策略已同步。只有重复电池广播可省去主线程任务；设置变化、状态切换以及
        // 可能刚获通知权限的达标提醒仍照常处理。用已排队的状态比较，不能读主线程的 shown。
        if (batteryChange && !recorded && queued != null && s == queued.value && battery.status == queued.status
                && !(s.plugged() && s.level >= alertTarget(this) && prefs(this).getBoolean(ALERT_KEY, false))) return;
        queued = battery;
        handler.post(() -> publish(battery, recorded));
    }

    private void save(Sample s, String source, boolean checkpoint) {
        SamplingStats.Reading stamp = stats.record(s.time, SystemClock.elapsedRealtime(),
                SystemClock.uptimeMillis(), source, checkpoint);
        Journal.get(this).add(s, stats, stamp);
    }

    private Battery readBattery(Intent event) {
        try {
            return event == null ? Battery.read(this, last == null) : Battery.onChange(this, event, last);
        } catch (RuntimeException unavailable) {
            Log.w(SamplingGuard.TAG, "Battery read failed", unavailable);
            return null;
        }
    }

    private void publish(Battery battery, boolean recorded) {
        if (stopped) return;
        Sample s = battery.value;
        if (recorded) BatteryWidget.refresh(this, battery);
        String label = s.level + "%  ·  " + battery.state();
        if (!label.equals(shown)) {
            if (!s.plugged() && wasPlugged) notifications.cancel(ALERT);
            wasPlugged = s.plugged();
            notifications.notify(ONGOING, ongoing(label));
            shown = label;
        }
        int target = alertTarget(this);
        // 只有可能发出提醒才向系统查询通知权限和渠道。拔线仍必须传给 latch，重置本轮提醒。
        boolean enabled = latch.pending(s, target) && prefs(this).getBoolean(ALERT_KEY, false);
        if (latch.update(s, enabled && canAlert(this), target)) {
            notifications.notify(ALERT, new Notification.Builder(this, REMINDER)
                    .setSmallIcon(R.drawable.ic_status).setContentTitle("电量已达到 " + target + "%")
                    .setContentText("当前电量 " + s.level + "%，可以按需断开电源。")
                    .setContentIntent(openApp()).setAutoCancel(true).build());
        }
    }

    private void notifyView() {
        Runnable listener = Journal.get(this).listener;
        if (listener != null) listener.run();
    }
    static void clearHistory(Context app) {
        if (active != null) active.halt(true);
        stopRecording(app);
        Journal.get(app).clear();
    }
    static void checkpoint() {
        if (active != null) active.sample("界面切换", null, true);
    }
    private synchronized void halt(boolean discard) {
        if (stopped) return;
        stopped = true;
        guard.cancel();
        timer.quit();
        if (!discard) {
            Battery b = readBattery(null);
            if (b != null && (last == null || b.value.time > last.time)) save(b.value, "结束记录", true);
            Journal.get(this).event(prefs(this).getBoolean(RESUMABLE, false) ? "记录服务结束" : "手动停止记录");
            Journal.get(this).finishUsage();
        }
    }
    @Override public void onDestroy() {
        if (active == this) {
            halt(false);
            active = null;
            if (appOps != null) {
                try { appOps.stopWatchingMode(permissionChanged); }
                catch (RuntimeException unsupported) { /* Nothing else to unregister for this op. */ }
            }
            unregisterReceiver(changes);
            notifications.cancel(ALERT);
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
        notifyView();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
