package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;
import java.util.concurrent.Future;

/** Only a visible activity can offer, download or hand off an update. */
final class UpdateController {
    private final MainActivity app;
    private final SharedPreferences state;
    private Future<?> task;
    private AlertDialog dialog;
    private int generation;
    private boolean awaitingPermission;

    UpdateController(MainActivity app) {
        this.app = app;
        state = UpdateJob.prefs(app);
    }
    void start() {
        if (awaitingPermission) {
            awaitingPermission = false;
            if (app.getPackageManager().canRequestPackageInstalls()) install();
            else message("未允许安装，已取消更新。电池记录不受影响。");
        } else if (UpdateJob.enabled(app)) {
            if (!UpdateJob.schedule(app)) message("后台检查不可用，仍会在打开应用时检查。");
            check(false);
        }
    }
    void stop() {
        generation++;
        if (task != null) task.cancel(true);
        task = null;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
    private void message(String text) { Toast.makeText(app, text, Toast.LENGTH_LONG).show(); }
    private void progress(String title, String detail) {
        dialog = new AlertDialog.Builder(app).setTitle(title).setMessage(detail)
                .setNegativeButton("取消", (d, i) -> stop()).setOnCancelListener(d -> stop()).show();
    }
    void check(boolean manual) {
        if (!manual && (task != null || (dialog != null && dialog.isShowing()))) return;
        stop();
        int id = generation;
        if (manual) progress("正在检查更新", "正在获取 GitHub 上的最新正式版信息…");
        task = UpdateJob.check(app, manual, (release, failed) -> {
            if (id != generation || app.isFinishing() || app.isDestroyed()) return;
            task = null;
            if (dialog != null) dialog.dismiss();
            if (failed) {
                if (manual) problem("无法获取版本信息，请稍后重试或查看 GitHub 发布页。");
            } else if (release == null) {
                if (manual) message("还没有可用的正式版更新信息");
            } else if (!release.newer()) {
                if (manual) message("已是最新版本");
            } else if (!release.compatible()) {
                if (manual) problem("新版需要 Android API " + release.minSdk + " 或更高版本。");
            } else if (manual || shouldPrompt(release)) {
                offer(release);
            }
        });
    }
    private boolean shouldPrompt(Release r) {
        return UpdateJob.eligible(app, r) && (state.getInt("prompted", 0) != r.code
                || !UpdateJob.fresh(System.currentTimeMillis(), state.getLong("promptTime", 0)));
    }
    private void offer(Release r) {
        app.getSystemService(NotificationManager.class).cancel(UpdateJob.ID);
        state.edit().putInt("announced", r.code).putInt("prompted", r.code)
                .putLong("promptTime", System.currentTimeMillis()).apply();
        String body = r.notes + "\n\n当前版本 " + BuildConfig.VERSION_NAME + "  ·  " + (r.bytes + 1023) / 1024 + " KB";
        AlertDialog.Builder builder = new AlertDialog.Builder(app).setTitle("发现新版 " + r.name)
                .setNegativeButton("稍后", null)
                .setNeutralButton("跳过此版", (d, i) -> state.edit().putInt("ignored", r.code).apply());
        if (BuildConfig.DEBUG) {
            builder.setMessage(body + "\n\n当前是调试版，不能直接覆盖安装正式版。卸载会清空日记。")
                    .setPositiveButton("查看发布页", (d, i) -> openPage());
        } else {
            builder.setMessage(body + "\n\n将从 GitHub 下载，可能使用移动流量。安装前还需系统确认。")
                    .setPositiveButton("下载更新", (d, i) -> download(r));
        }
        dialog = builder.show();
    }
    private void download(Release r) {
        stop();
        int id = generation;
        progress("正在下载 " + r.name, "下载后将核对安装包和签名，请保持应用在前台。");
        task = UpdateJob.IO.submit(() -> {
            String failure = null;
            try { r.download(app.getApplicationContext()); }
            catch (SecurityException e) { failure = "安装包内容或签名不匹配，已停止安装。请勿卸载当前应用。"; }
            catch (Exception e) { failure = "下载失败，请检查网络和可用空间后重试。"; }
            String error = failure;
            app.runOnUiThread(() -> {
                if (id != generation || app.isFinishing() || app.isDestroyed()) return;
                task = null;
                dialog.dismiss();
                if (error != null) problem(error);
                else install();
            });
        });
    }
    private void install() {
        if (!UpdateProvider.apk(app).isFile()) { message("安装包已清理，请重新下载。"); return; }
        try {
            if (app.getPackageManager().canRequestPackageInstalls()) {
                app.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(UpdateProvider.URI, UpdateProvider.MIME)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            } else {
                dialog = new AlertDialog.Builder(app).setTitle("安装包已通过校验")
                        .setMessage("请在系统设置中允许电池日记安装应用，返回后由系统确认安装。")
                        .setNegativeButton("取消", null).setPositiveButton("去设置", (d, i) -> {
                            try {
                                app.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + app.getPackageName())));
                                awaitingPermission = true;
                            } catch (ActivityNotFoundException | SecurityException e) { problem("系统不允许从此来源安装。"); }
                        }).show();
            }
        } catch (ActivityNotFoundException | SecurityException e) { problem("无法打开系统安装器。"); }
    }
    private void problem(String text) {
        dialog = new AlertDialog.Builder(app).setTitle("更新未完成").setMessage(text)
                .setNegativeButton("关闭", null).setPositiveButton("查看发布页", (d, i) -> openPage()).show();
    }
    private void openPage() {
        try { app.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Release.PAGE))); }
        catch (ActivityNotFoundException | SecurityException e) { message("没有可用的浏览器"); }
    }
}
