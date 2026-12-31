package com.bjut.batterydiary;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Android exposes standard settings screens, but not every manufacturer's background controls. */
final class BackgroundGuide {
    private final MainActivity app;
    private final Ui ui;
    private final Boolean restricted, exempt, saver;
    private final boolean enhanced;

    BackgroundGuide(MainActivity app, Ui ui) {
        this.app = app;
        this.ui = ui;
        restricted = Build.VERSION.SDK_INT < 28 ? null : check(() ->
                app.getSystemService(ActivityManager.class).isBackgroundRestricted());
        exempt = check(() -> app.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(app.getPackageName()));
        saver = check(() -> app.getSystemService(PowerManager.class).isPowerSaveMode());
        enhanced = RecorderService.prefs(app).getBoolean(RecorderService.CHARGE_GUARD_KEY, false);
    }

    private static Boolean check(BooleanSupplier query) {
        try { return query.getAsBoolean(); }
        catch (RuntimeException unsupported) { return null; }
    }

    private static String state(Boolean value, String yes, String no) {
        return value == null ? "请手动查看" : value ? yes : no;
    }

    String optimization() { return state(exempt, "已豁免", "未豁免"); }
    boolean restrictedOrSaving() { return Boolean.TRUE.equals(restricted) || Boolean.TRUE.equals(saver); }
    String hint() {
        if (Boolean.TRUE.equals(restricted)) return "系统已限制后台活动";
        if (Boolean.TRUE.equals(saver)) return "省电模式可能延迟采样";
        return "设备唤醒时约每分钟采样";
    }

    void render(LinearLayout body) {
        String name = app.getString(R.string.app_name);
        ui.add(body, ui.note("连续记录不需要一直打开页面。如果切换应用或锁屏后经常漏记，可按需调整以下设置。放宽限制可能增加耗电。"), 0);
        LinearLayout options = ui.card(body, 12);
        ui.pad(options, 16, 2);
        option(options, "应用信息", state(restricted, "后台受限", "未报告后台限制"),
                "在“电池”或“应用耗电管理”中允许后台活动，或选择“不受限制”。", appInfo());
        ui.divider(options);
        option(options, "电池优化", state(exempt, "已豁免", "未豁免"),
                "选择“所有应用”，找到“" + name + "”并选择“不优化”。若询问是否允许优化，请选“不允许”。",
                new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        ui.divider(options);
        option(options, "省电模式", state(saver, "已开启", "已关闭"),
                "省电或超级省电模式可能暂停后台任务。可暂时关闭，对比记录是否改善。",
                new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS));
        LinearLayout extra = ui.card(body, 12);
        ui.add(extra, ui.text("找不到对应选项？", 16, ui.ink, true), 0);
        ui.add(extra, ui.note(searchTip(Build.BRAND, Build.MANUFACTURER)), 8);
        ui.add(extra, ui.note("如果最近任务支持加锁，可在“" + name + "”卡片菜单中加锁，避免一键清理时误关。部分手机需要下滑卡片。"), 8);
        ui.add(body, ui.note("菜单名称因系统版本而异，没有的选项可以跳过。系统未报告限制也可能漏采，重启手机后请手动开录。"), 12);
        app.actionRow(body, "后台采样诊断", ui.green, app::samplingDiagnostics);
    }

    private void option(LinearLayout box, String title, String status, String detail, Intent intent) {
        LinearLayout item = ui.column();
        ui.pad(item, 0, 15);
        LinearLayout row = ui.row();
        ui.weight(row, ui.text(title, 16, ui.ink, true));
        TextView value = ui.text(status + "  ›", 14, ui.green, true);
        row.addView(value);
        ui.add(item, row, 0);
        ui.add(item, ui.note(detail), 6);
        ui.action(item, 0, 12, () -> open(intent, title));
        ui.add(box, item, 0);
    }

    // Use brand first for sub-brands. These are search hints, not private activity names or
    // claims that a particular firmware exposes these switches.
    static String searchTip(String brand, String maker) {
        for (String device : new String[]{brand, maker}) {
            switch (device.toLowerCase(Locale.ROOT).trim()) {
                case "honor": case "huawei":
                    return "在手机设置中搜索“应用启动管理”或“启动管理”，将本应用改为手动管理，允许后台活动。";
                case "xiaomi": case "redmi": case "poco":
                    return "在手机设置中搜索“应用智能省电”或“省电策略”，将本应用设为“无限制”。也可检查“后台自启动”。";
                case "oppo": case "oneplus": case "realme":
                    return "在手机设置中搜索“应用耗电管理”或“耗电管理”，允许本应用在后台运行。也可检查“自启动管理”。";
                case "vivo": case "iqoo":
                    return "在手机设置中搜索“后台耗电管理”或“后台高耗电”，按需为本应用选择“允许后台高耗电”。也可检查“自启动”。";
                case "samsung":
                    return "在手机设置中搜索“后台使用限制”，检查本应用是否在休眠或深度休眠列表中，按需移出或加入“从不休眠的应用”。";
            }
        }
        return "在手机设置中搜索“后台运行”“应用耗电管理”或“启动管理”，允许本应用在后台活动。也可长按应用图标，进入“应用信息 → 电池”。";
    }

    String snapshot() {
        return RecorderService.diagnostics() + "\n充电时加强采样：" + (enhanced ? "开启" : "关闭")
                + "\n\n省电模式：" + state(saver, "开启", "关闭")
                + "\n电池优化：" + state(exempt, "已豁免", "未豁免")
                + "\n系统后台限制：" + state(restricted, "受限", "未报告限制");
    }

    void diagnostics(boolean showGuide) {
        String message = snapshot() + "\n\n深度休眠时采样可能变慢。以上是当前状态，不能排除厂商限制。"
                + (enhanced ? "" : "息屏充电时常漏采，可在设置中开启“充电时加强采样”。");
        AlertDialog.Builder dialog = new AlertDialog.Builder(app).setTitle("后台采样诊断")
                .setMessage(message)
                .setNeutralButton("导出诊断", (d, i) -> app.exportDiagnostics())
                .setNegativeButton("关闭", null);
        if (showGuide) dialog.setPositiveButton("后台记录设置", (d, i) -> app.backgroundSettings());
        AlertDialog shown = dialog.show();
        Journal.get(app).diagnostics(12, history -> {
            if (!shown.isShowing() || app.isFinishing() || app.isDestroyed()) return;
            shown.setMessage(message + "\n\n近 7 天关键事件（最近 12 条）\n" + (history == null ? "读取失败"
                    : history.isEmpty() ? "暂无记录" : history));
        });
    }

    private Intent appInfo() {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.getPackageName()));
    }
    void notificationSettings() {
        open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, app.getPackageName()), "通知");
    }
    private void open(Intent intent, String title) {
        if (launch(intent)) return;
        boolean notification = Settings.ACTION_APP_NOTIFICATION_SETTINGS.equals(intent.getAction());
        if ((notification || Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS.equals(intent.getAction())) && launch(appInfo())) {
            String option = notification ? "通知" : "电池";
            Toast.makeText(app, "无法直达“" + title + "”，请查看应用信息中的" + option + "选项，或在手机设置中搜索。", Toast.LENGTH_LONG).show();
            return;
        }
        launch(new Intent(Settings.ACTION_SETTINGS));
        Toast.makeText(app, "请在手机设置中搜索“" + title + "”", Toast.LENGTH_LONG).show();
    }
    private boolean launch(Intent intent) {
        try { app.startActivity(intent); return true; }
        catch (ActivityNotFoundException | SecurityException unsupported) { return false; }
    }
}
