package com.bjut.batterydiary;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Storage Access Framework: the user selects a single document, never a directory. */
final class DiaryFiles {
    static final int CSV = 101, BACKUP = 102, RESTORE = 103, DIAGNOSTICS = 104, BATTERY_ONLY = 105, LEGACY_CSV = 106;
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private final MainActivity app;
    private final Journal journal;
    private AlertDialog dialog;

    DiaryFiles(MainActivity app) {
        this.app = app;
        journal = Journal.get(app);
    }
    void menu() {
        int[] actions = {CSV, BACKUP, BATTERY_ONLY, RESTORE, DIAGNOSTICS, LEGACY_CSV};
        dialog = new AlertDialog.Builder(app).setTitle("导出与备份")
                .setItems(new String[]{"导出电池采样 CSV（含单位核对）", "备份电池日记", "备份日记（不含应用记录）", "从备份恢复", "导出采样诊断 TXT", "导出旧版 CSV（原始值）"},
                        (d, index) -> explain(actions[index])).setNegativeButton("取消", null).show();
    }
    void exportDiagnostics() { explain(DIAGNOSTICS); }
    private void explain(int action) {
        boolean restore = action == RESTORE;
        if (restore && RecorderService.running()) { message("请先关闭连续记录，再恢复日记。"); return; }
        String detail = action == CSV ? "导出近 30 天原值、单位判定和换算值。推测单位标记为 INFERRED，存疑或缺失时换算列留空。不含应用包名，不能用于恢复。"
                : action == LEGACY_CSV ? "保留旧版九列原值，列名中的单位未经核对。仅用于兼容旧表格，不能用于恢复。"
                : action == DIAGNOSTICS ? "导出当前采样状态、系统省电状态及近 7 天关键事件，含时间和接电状态，不含应用包名、使用内容或设备标识。请在分享前检查文件。"
                : restore ? "选择可信的 .bdj 备份。将先校验文件并预览可恢复的数据，确认前不会覆盖日记。"
                : action == BATTERY_ONLY ? "只备份近 30 天的电池采样和屏幕状态，不含应用包名或使用时段。文件未加密。恢复此文件会替换全部日记，包括本机的应用记录。"
                : "备份近 30 天的电池采样、屏幕状态及已记录的前台应用包名和时段。不含设置和授权。文件未加密，请妥善保管。";
        if (!restore) detail += "\n\n如选择云盘，文件可能由该服务上传。建议选择本机存储。";
        dialog = new AlertDialog.Builder(app).setTitle(restore ? "恢复日记" : "保存到文件")
                .setMessage(detail).setNegativeButton("取消", null)
                .setPositiveButton(restore ? "选择备份" : "选择位置", (d, i) -> pick(action)).show();
    }
    private void pick(int action) {
        boolean restore = action == RESTORE;
        Intent intent = new Intent(restore ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(restore ? "*/*" : isCsv(action) ? "text/csv"
                        : action == DIAGNOSTICS ? "text/plain" : "application/octet-stream");
        if (!restore) intent.putExtra(Intent.EXTRA_TITLE, "BatteryDiary-" + Ui.date(System.currentTimeMillis(), "yyyyMMdd-HHmmss")
                + (action == LEGACY_CSV ? "-legacy.csv" : action == CSV ? ".csv" : action == DIAGNOSTICS ? "-diagnostics.txt"
                        : action == BATTERY_ONLY ? "-battery.bdj" : ".bdj"));
        try { app.startActivityForResult(intent, action); }
        catch (ActivityNotFoundException | SecurityException e) { message("系统文件选择器不可用。"); }
    }
    void result(int action, int result, Intent data) {
        if (action < CSV || action > LEGACY_CSV || result != Activity.RESULT_OK || app.isFinishing() || app.isDestroyed()) return;
        Uri uri = data == null ? null : data.getData();
        if (uri == null || !"content".equals(uri.getScheme())) { message("无法访问所选文件。"); return; }
        if (action == DIAGNOSTICS) {
            AlertDialog saving = dialog = new AlertDialog.Builder(app).setMessage("正在导出采样诊断…")
                    .setNegativeButton("隐藏", null).show();
            String summary = "电池日记 v" + BuildConfig.VERSION_NAME + " · " + Ui.date(System.currentTimeMillis(), "yyyy-MM-dd HH:mm:ss Z")
                    + "\n" + app.samplingSnapshot() + "\n\n近 7 天关键事件（新到旧）\n";
            journal.diagnostics(Journal.MAX_EVENTS, history -> {
                if (history == null) finish(saving, "无法读取采样诊断，未导出。");
                else FILES.execute(() -> writeDiagnostics(uri, summary + (history.isEmpty() ? "暂无记录" : history), saving));
            });
        } else if (action == RESTORE) {
            if (RecorderService.running()) { message("请先关闭连续记录，再恢复日记。"); return; }
            AlertDialog check = dialog = new AlertDialog.Builder(app).setMessage("正在校验备份…")
                    .setNegativeButton("取消", null).show();
            FILES.execute(() -> read(uri, check));
        } else {
            AlertDialog saving = dialog = new AlertDialog.Builder(app).setMessage("正在导出日记…")
                    .setNegativeButton("隐藏", null).show();
            RecorderService.checkpoint();
            int design = app.design();
            journal.snapshot(action == BACKUP, archive -> {
                if (archive == null) finish(saving, "无法读取日记，或记录数超过备份上限。");
                else if (archive.rows.isEmpty()) finish(saving, "没有可导出的采样，所选文件为空。");
                else FILES.execute(() -> write(uri, archive, action, design, saving));
            });
        }
    }
    private void writeDiagnostics(Uri uri, String text, AlertDialog saving) {
        try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IOException();
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            app.runOnUiThread(() -> finish(saving, "诊断写入失败，请检查保存位置和可用空间。"));
            return;
        }
        app.runOnUiThread(() -> finish(saving, "已导出采样诊断。"));
    }
    private static boolean isCsv(int action) { return action == CSV || action == LEGACY_CSV; }

    private void write(Uri uri, DiaryArchive archive, int action, int design, AlertDialog saving) {
        try (OutputStream out = app.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IOException();
            if (action == CSV) archive.checkedCsv(out, design);
            else if (action == LEGACY_CSV) archive.csv(out);
            else archive.write(out);
        } catch (IOException | RuntimeException e) {
            app.runOnUiThread(() -> finish(saving, "写入失败，文件可能不完整。请检查保存位置和可用空间。"));
            return;
        }
        app.runOnUiThread(() -> finish(saving, (isCsv(action) ? "已导出 " : "已备份 ") + archive.rows.size() + " 条采样。"));
    }
    private void read(Uri uri, AlertDialog check) {
        DiaryArchive archive;
        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException();
            archive = DiaryArchive.read(in, System.currentTimeMillis());
        } catch (IOException | RuntimeException e) {
            app.runOnUiThread(() -> {
                if (dialog == check && check.isShowing()) finish(check, "备份无效、无法读取或已超过 30 天。原日记未更改。");
            });
            return;
        }
        DiaryInventory incoming = DiaryInventory.of(archive);
        journal.inventory(local -> {
            if (dialog != check || !check.isShowing()) return;
            if (local == null) finish(check, "无法读取本机日记，已取消恢复。");
            else if (RecorderService.running()) finish(check, "请先关闭连续记录，再恢复日记。");
            else confirm(archive, incoming, local);
        });
    }
    private void confirm(DiaryArchive archive, DiaryInventory incoming, DiaryInventory local) {
        dismiss();
        if (app.isFinishing() || app.isDestroyed()) return;
        dialog = new AlertDialog.Builder(app).setTitle("替换当前日记？")
                .setMessage(local.replacement(incoming, archive.savedAt))
                .setNegativeButton("取消", null).setPositiveButton("替换并恢复", (d, i) -> {
                    AlertDialog applying = dialog = new AlertDialog.Builder(app).setMessage("正在恢复日记…").setCancelable(false).show();
                    journal.restore(archive, local, ok -> finish(applying, ok ? "已恢复日记，连续记录仍关闭。"
                            : "未替换原日记。请确认已停录、空间充足，并重新核对备份和本机记录。"));
                }).setOnDismissListener(d -> { if (dialog == d) dialog = null; }).show();
    }
    void dismiss() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
    private void finish(AlertDialog operation, String text) {
        if (dialog == operation) dismiss();
        message(text);
    }
    private void message(String text) { Toast.makeText(app.getApplicationContext(), text, Toast.LENGTH_LONG).show(); }
}
