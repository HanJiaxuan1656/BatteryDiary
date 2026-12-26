package com.bjut.batterydiary;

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
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

/** An opt-in foreground service. No boot receiver, wake lock, polling alarm or remote endpoint. */
public final class RecorderService extends Service {
    private static final String CHANNEL = "recording", REMINDER = "charge80";
    private static final String STOP = "com.bjut.batterydiary.STOP";
    private static final String RESUMABLE = "resumableRecording";
    private static final int ONGOING = 1, ALERT = 2;
    // Preserve the original preference and channel IDs across upgrades.
    static final String ALERT_KEY = "alert80", TARGET_KEY = "alertTarget", DESIGN_KEY = "design";
    static final int MIN_TARGET = 50, MAX_TARGET = 100;
    private static RecorderService active;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Analysis.Alert latch = new Analysis.Alert();
    private NotificationManager notifications;
    private AppOpsManager appOps;
    private boolean clearing;
    private final AppOpsManager.OnOpChangedListener permissionChanged = (op, pkg) -> {
        if (!getPackageName().equals(pkg)) return;
        handler.post(() -> {
            if (active != this || clearing) return;
            // Even a revoke/regrant between consecutive readings ends this batch.
            Journal.get(this).usagePermissionChanged();
            captureEnd();
        });
    };
    private Sample last;
    private String shown;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", MODE_PRIVATE);
    }
    static boolean running() { return active != null; }
    static void stopRecording(Context app) {
        prefs(app).edit().remove(RESUMABLE).apply();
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
            active.check(Battery.read(active, active.last == null));
        }
    }

    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            check(Battery.from(c, intent, last == null));
        }
    };
    private final BroadcastReceiver screenChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            check(Battery.read(RecorderService.this, last == null));
        }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            check(Battery.read(RecorderService.this, last == null));
            handler.postDelayed(this, Analysis.MINUTE);
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        // Only Android's restart of an opted-in service may arrive without a start intent.
        if ((intent == null ? !prefs(this).getBoolean(RESUMABLE, false) : STOP.equals(intent.getAction()))
                || Journal.get(this).restoring()) {
            prefs(this).edit().remove(RESUMABLE).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active == this) return START_STICKY;
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                "连续记录", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(REMINDER,
                "充电提醒", NotificationManager.IMPORTANCE_HIGH));
        try {
            startForeground(ONGOING, ongoing("正在读取电池信息"));
        } catch (RuntimeException e) {
            prefs(this).edit().remove(RESUMABLE).apply();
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
        registerReceiver(changes, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        IntentFilter display = new IntentFilter(Intent.ACTION_SCREEN_ON);
        display.addAction(Intent.ACTION_SCREEN_OFF);
        display.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screenChanges, display);
        tick.run();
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

    private void check(Battery battery) {
        if (battery == null || clearing) return;
        Sample s = battery.value;
        if (Analysis.shouldRecord(last, s)) {
            if (!s.plugged() && last != null && last.plugged()) notifications.cancel(ALERT);
            Journal.get(this).add(s);
            last = s;
            BatteryWidget.refresh(this, battery);
        }
        String label = s.level + "%  ·  " + battery.state();
        if (!label.equals(shown)) {
            notifications.notify(ONGOING, ongoing(label));
            shown = label;
        }
        int target = alertTarget(this);
        if (latch.update(s, prefs(this).getBoolean(ALERT_KEY, false) && canAlert(this), target)) {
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
        if (active != null) active.clearing = true;
        stopRecording(app);
        Journal.get(app).clear();
    }
    static void checkpoint() {
        if (active != null && !active.clearing) active.captureEnd();
    }
    private void captureEnd() {
        Battery b = Battery.read(this, last == null);
        if (b != null && (last == null || b.value.time > last.time)) {
            last = b.value;
            Journal.get(this).add(last);
        }
    }
    @Override public void onDestroy() {
        if (active == this) {
            if (!clearing) {
                captureEnd();
                Journal.get(this).finishUsage();
            }
            active = null;
            if (appOps != null) {
                try { appOps.stopWatchingMode(permissionChanged); }
                catch (RuntimeException unsupported) { /* Nothing else to unregister for this op. */ }
            }
            unregisterReceiver(screenChanges);
            unregisterReceiver(changes);
            handler.removeCallbacks(tick);
            notifications.cancel(ALERT);
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
        notifyView();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
