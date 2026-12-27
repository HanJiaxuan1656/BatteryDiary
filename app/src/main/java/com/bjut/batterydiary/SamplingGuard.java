package com.bjut.batterydiary;

import android.app.AlarmManager;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import static com.bjut.batterydiary.Analysis.MINUTE;

/** A single, service-scoped fallback. It cannot start the recorder or replay missed ticks. */
final class SamplingGuard {
    static final String TAG = "BatteryDiary:sample";
    private static final long DELAY = Analysis.DELAYED, WINDOW = 10 * MINUTE;
    private final AlarmManager alarms;
    private final Handler handler;
    private final Runnable sample;
    private AlarmManager.OnAlarmListener pending;
    private boolean wake;
    private long earliest;

    SamplingGuard(AlarmManager alarms, Handler handler, Runnable sample) {
        this.alarms = alarms;
        this.handler = handler;
        this.sample = sample;
    }

    synchronized void arm(boolean mayWake, boolean recorded) {
        long now = SystemClock.elapsedRealtime();
        // Move the deadline only when samples actually arrive, not on duplicate broadcasts.
        if (pending != null && wake == mayWake && (!recorded || earliest > now + MINUTE)) return;
        cancel();
        if (alarms == null) return;
        wake = mayWake;
        earliest = now + DELAY;
        pending = new AlarmManager.OnAlarmListener() {
            @Override public void onAlarm() {
                synchronized (SamplingGuard.this) {
                    if (pending != this) return; // Cancelled while delivery was queued.
                    pending = null;
                }
                // Sampling may re-arm the guard or race a stop on the main thread.
                sample.run();
            }
        };
        try {
            int type = wake ? AlarmManager.ELAPSED_REALTIME_WAKEUP : AlarmManager.ELAPSED_REALTIME;
            alarms.setWindow(type, earliest, WINDOW, TAG, pending, handler);
        } catch (RuntimeException unsupported) {
            pending = null;
            Log.w(TAG, "System scheduling unavailable", unsupported);
        }
    }

    synchronized void cancel() {
        AlarmManager.OnAlarmListener old = pending;
        pending = null;
        if (old == null) return;
        try { alarms.cancel(old); }
        catch (RuntimeException unavailable) { Log.w(TAG, "Could not cancel sample", unavailable); }
    }

    synchronized String status() {
        return pending == null ? "未安排" : wake ? "充电时可唤醒处理器" : "不唤醒处理器";
    }
}
