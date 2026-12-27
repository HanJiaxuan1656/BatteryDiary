package com.bjut.batterydiary;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

import static android.os.BatteryManager.*;

/** Reads the sticky broadcast and public framework properties. No private device files. */
final class Battery {
    final Sample value;
    final int status, cycles, health;
    final String technology;

    static Battery read(Context context, boolean boundary) {
        try {
            Intent i = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            return from(context, i, boundary);
        } catch (RuntimeException unavailable) {
            // 个别系统服务重启期间连粘性广播也读不到。概览和记录服务都按缺读数处理。
            return null;
        }
    }

    static Battery from(Context context, Intent i, boolean boundary) {
        return from(context, i, boundary, null);
    }

    // 仅供 ACTION_BATTERY_CHANGED 使用。界面、定时兜底和停录等强制采样始终读完整属性。
    static Battery onChange(Context context, Intent i, Sample last) {
        return from(context, i, last == null, last);
    }

    private static Battery from(Context context, Intent i, boolean boundary, Sample last) {
        if (i == null || !i.getBooleanExtra(EXTRA_PRESENT, true)) return null;
        int raw = i.getIntExtra(EXTRA_LEVEL, -1), scale = i.getIntExtra(EXTRA_SCALE, 0);
        int source = i.getIntExtra(EXTRA_PLUGGED, -1);
        if (scale <= 0 || raw < 0 || raw > scale || source < 0) return null;
        int level = Math.round(raw * 100f / scale), screen = screen(context);
        long time = System.currentTimeMillis();
        // 温度、电压等变动也会引起广播。若本次不会入库，复用上次读数而不创建伪采样，
        // 仍从新广播读取充电状态，让暂停充电、充满等变化及时更新通知和唤醒策略。
        if (last != null && !Analysis.shouldRecord(last, time, level, source, screen)) return new Battery(last, i);
        BatteryManager bm = context.getSystemService(BatteryManager.class);
        int current = property(bm, BATTERY_PROPERTY_CURRENT_NOW);
        int charge = property(bm, BATTERY_PROPERTY_CHARGE_COUNTER);
        int temperature = i.getIntExtra(EXTRA_TEMPERATURE, Sample.NA);
        int mv = i.getIntExtra(EXTRA_VOLTAGE, Sample.NA);
        Sample s = new Sample(time, level, source,
                temperature >= -500 && temperature <= 1200 ? temperature : Sample.NA,
                mv > 0 && mv <= 20000 ? mv : Sample.NA,
                Math.abs((long) current) <= 30_000_000 ? current : Sample.NA,
                charge > 0 && charge <= 30_000_000 ? charge : Sample.NA, boundary, screen);
        return new Battery(s, i);
    }

    private static int screen(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        if (power == null || keyguard == null) return Sample.UNKNOWN;
        if (!power.isInteractive()) return Sample.OFF;
        return keyguard.isKeyguardLocked() || keyguard.isDeviceLocked() ? Sample.LOCKED : Sample.UNLOCKED;
    }

    private static int property(BatteryManager manager, int key) {
        if (manager == null) return Sample.NA;
        try {
            long n = manager.getLongProperty(key);
            return n > Integer.MAX_VALUE || n < Integer.MIN_VALUE ? Sample.NA : (int) n;
        } catch (RuntimeException unsupported) {
            return Sample.NA;
        }
    }

    private Battery(Sample s, Intent i) {
        value = s;
        health = i.getIntExtra(EXTRA_HEALTH, BATTERY_HEALTH_UNKNOWN);
        status = i.getIntExtra(EXTRA_STATUS, BATTERY_STATUS_UNKNOWN);
        cycles = Build.VERSION.SDK_INT >= 34 ? i.getIntExtra(EXTRA_CYCLE_COUNT, -1) : -1;
        technology = i.getStringExtra(EXTRA_TECHNOLOGY);
    }

    String state() {
        if (!value.plugged()) return "放电中";
        if (status == BATTERY_STATUS_FULL) return "已充满";
        if (status == BATTERY_STATUS_CHARGING) return "充电中";
        if (status == BATTERY_STATUS_NOT_CHARGING) return "已接电 · 暂停充电";
        return "已接电";
    }

    // 仅概览正在显示、系统报告正在充电时查询。没有可靠结果时再用本段电量估算。
    ChargeAnalysis.Forecast chargingForecast(Context app, Analysis.Session latest) {
        if (!value.plugged() || value.level >= 100 || status != BATTERY_STATUS_CHARGING) {
            return ChargeAnalysis.Forecast.UNAVAILABLE;
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                BatteryManager manager = app.getSystemService(BatteryManager.class);
                long ms = manager == null ? -1 : manager.computeChargeTimeRemaining();
                if (ms > 0 && ms <= Analysis.DAY) return new ChargeAnalysis.Forecast(ms, 0, 0);
            } catch (RuntimeException unsupported) { /* 部分系统没有实现该接口。 */ }
        }
        return ChargeAnalysis.forecast(latest, value);
    }

    String chargingHint(ChargeAnalysis.Forecast forecast) {
        long ms = forecast.remaining;
        if (ms <= 0) return sourceName(value.source);
        if (forecast.system()) return "系统预计 " + Ui.duration(ms) + "后充满";
        return "按近期速度，" + (ms < Analysis.MINUTE ? "不足 1 分钟" : "约 " + Ui.duration(ms)) + "后充满";
    }

    static String sourceName(int source) {
        switch (source) {
            case BATTERY_PLUGGED_AC: return "交流电源";
            case BATTERY_PLUGGED_USB: return "USB";
            case BATTERY_PLUGGED_WIRELESS: return "无线充电";
            case BATTERY_PLUGGED_DOCK: return "底座";
            case 0: return "未接电";
            default: return "外部电源";
        }
    }

    String healthName() {
        switch (health) {
            case BATTERY_HEALTH_GOOD: return "良好";
            case BATTERY_HEALTH_OVERHEAT: return "过热";
            case BATTERY_HEALTH_DEAD: return "失效";
            case BATTERY_HEALTH_OVER_VOLTAGE: return "电压过高";
            case BATTERY_HEALTH_UNSPECIFIED_FAILURE: return "异常";
            case BATTERY_HEALTH_COLD: return "过冷";
            default: return "未提供";
        }
    }
}
