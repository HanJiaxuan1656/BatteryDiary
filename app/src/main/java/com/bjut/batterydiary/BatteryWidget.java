package com.bjut.batterydiary;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** No alarms, wake locks or app-usage details on the home screen. */
public final class BatteryWidget extends AppWidgetProvider {
    static final String OPEN = "com.bjut.batterydiary.WIDGET_OPEN";
    private static final String REFRESH = "com.bjut.batterydiary.WIDGET_REFRESH";
    private static Boolean installed;

    @Override public void onReceive(Context app, Intent intent) {
        if (REFRESH.equals(intent.getAction())) refresh(app, null);
        else super.onReceive(app, intent);
    }
    @Override public void onUpdate(Context app, AppWidgetManager manager, int[] ids) {
        installed = true;
        update(app, manager, ids, null);
    }
    @Override public void onDisabled(Context app) { installed = false; }

    static void refresh(Context app, Battery battery) {
        if (Boolean.FALSE.equals(installed)) return;
        update(app, null, null, battery);
    }
    private static void update(Context app, AppWidgetManager manager, int[] ids, Battery battery) {
        try {
            if (manager == null) manager = AppWidgetManager.getInstance(app);
            if (manager == null) return;
            if (ids == null) ids = manager.getAppWidgetIds(new ComponentName(app, BatteryWidget.class));
            installed = ids.length > 0;
            if (installed) manager.updateAppWidget(ids, views(app, battery == null ? Battery.read(app, false) : battery));
        } catch (RuntimeException unavailable) {
            // A missing or restarting widget host must never interrupt the recorder.
            installed = null;
        }
    }
    static RemoteViews views(Context app, Battery battery) {
        RemoteViews views = new RemoteViews(app.getPackageName(), R.layout.battery_widget);
        Intent launch = new Intent(app, MainActivity.class).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Intent refresh = new Intent(app, BatteryWidget.class).setAction(REFRESH);
        views.setOnClickPendingIntent(R.id.widget_open, PendingIntent.getActivity(app, 0, launch, PendingIntent.FLAG_IMMUTABLE));
        views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(app, 0, refresh, PendingIntent.FLAG_IMMUTABLE));
        if (battery == null) {
            views.setTextViewText(R.id.widget_level, "读数暂不可用");
            views.setTextViewText(R.id.widget_state, app.getString(R.string.widget_hint));
        } else {
            Sample s = battery.value;
            String temp = s.temperature == Sample.NA ? "" : "  ·  " + Ui.decimal(s.celsius(), 1, "°C");
            views.setTextViewText(R.id.widget_level, s.level + "%" + temp);
            String state = battery.status == android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING && s.plugged()
                    ? "暂停充电" : battery.state();
            views.setTextViewText(R.id.widget_state, state + " · " + Ui.date(s.time, "M/d HH:mm"));
        }
        return views;
    }
}
