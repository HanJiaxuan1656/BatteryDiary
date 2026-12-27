package com.bjut.batterydiary;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONException;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Periodic, best-effort notifications. No boot receiver, foreground service or background APK download. */
public final class UpdateJob extends JobService {
    static final int ID = 3;
    private static final String CHANNEL = "versions";
    static final long INTERVAL = 12 * Analysis.HOUR;
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private Future<?> work;
    private JobParameters active;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("updates", MODE_PRIVATE); }
    static boolean enabled(Context c) { return prefs(c).getBoolean("enabled", false); }
    static void configure(Context c, boolean enable) {
        if (!enable) {
            prefs(c).edit().putBoolean("enabled", false).remove("checked").remove("latest").remove("failedAt").apply();
            try { c.getSystemService(JobScheduler.class).cancel(ID); }
            catch (RuntimeException unavailable) { /* 即使系统取消失败，任务也会先检查 enabled 再联网。 */ }
            cancelNotice(c);
            return;
        }
        prefs(c).edit().putBoolean("enabled", true).apply();
        schedule(c);
    }
    static boolean schedule(Context c) {
        if (!enabled(c)) return false;
        try {
            JobScheduler jobs = c.getSystemService(JobScheduler.class);
            if (jobs == null) return false;
            if (jobs.getPendingJob(ID) != null) return true;
            JobInfo job = new JobInfo.Builder(ID, new ComponentName(c, UpdateJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true)
                    .setPeriodic(INTERVAL).build();
            return jobs.schedule(job) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException unavailable) { return false; }
    }
    static boolean fresh(long now, long then) { return then > 0 && now >= then && now - then < INTERVAL; }
    static boolean eligible(Context c, Release r) {
        return enabled(c) && r != null && r.newer() && r.compatible()
                && r.code != prefs(c).getInt("ignored", 0);
    }

    // Foreground and periodic checks share one cache; manual checks always contact GitHub.
    interface Result { void accept(Release release, boolean failed); }
    static Future<?> check(Context context, boolean manual, Result callback) {
        Context app = context.getApplicationContext();
        SharedPreferences state = prefs(app);
        Handler main = new Handler(Looper.getMainLooper());
        return IO.submit(() -> {
            try {
                if (!manual && !enabled(app)) {
                    main.post(() -> callback.accept(null, true));
                    return;
                }
                long now = System.currentTimeMillis();
                boolean cached = !manual && fresh(now, state.getLong("checked", 0));
                long failedAt = state.getLong("failedAt", 0);
                if (!manual && !cached && now >= failedAt && now - failedAt < 30 * Analysis.MINUTE) {
                    main.post(() -> callback.accept(null, true));
                    return;
                }
                String json = cached ? state.getString("latest", null) : Release.latest();
                Release release = json == null ? null : new Release(json);
                if (Thread.currentThread().isInterrupted()) return;
                main.post(() -> {
                    if (!cached && enabled(app)) {
                        state.edit().putLong("checked", now).putString("latest", json).remove("failedAt").apply();
                    }
                    callback.accept(release, false);
                });
            } catch (IOException | JSONException | RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) return;
                main.post(() -> {
                    if (enabled(app)) state.edit().putLong("failedAt", System.currentTimeMillis()).apply();
                    callback.accept(null, true);
                });
            }
        });
    }
    static void cancelNotice(Context c) {
        try { c.getSystemService(NotificationManager.class).cancel(ID); }
        catch (RuntimeException unavailable) { /* 通知服务不可用时仍能打开前台更新提示。 */ }
    }
    static void notifyOnce(Context c, Release r) {
        if (!eligible(c, r)) { cancelNotice(c); return; }
        SharedPreferences state = prefs(c);
        if (state.getInt("announced", 0) == r.code) return;
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm == null || !nm.areNotificationsEnabled()) return;
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "版本更新", NotificationManager.IMPORTANCE_DEFAULT));
            NotificationChannel channel = nm.getNotificationChannel(CHANNEL);
            if (channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return;
            Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent tap = PendingIntent.getActivity(c, ID, open, PendingIntent.FLAG_IMMUTABLE);
            nm.notify(ID, new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_update)
                    .setContentTitle("电池日记 " + r.name + " 可更新").setContentText("轻触查看新版内容，再决定是否下载。")
                    .setContentIntent(tap).setAutoCancel(true).build());
            state.edit().putInt("announced", r.code).apply();
        } catch (RuntimeException unavailable) { /* 未成功发送不写 announced，仍可在前台检查。 */ }
    }
    @Override public boolean onStartJob(JobParameters params) {
        if (!enabled(this)) return false;
        active = params;
        work = check(this, false, (release, failed) -> {
            if (active != params) return;
            active = null;
            work = null;
            if (!failed) notifyOnce(this, release);
            jobFinished(params, false);
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        active = null;
        if (work != null) work.cancel(true);
        work = null;
        return false;
    }
}
