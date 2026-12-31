package com.bjut.batterydiary;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import static android.view.ViewGroup.LayoutParams.*;
import static com.bjut.batterydiary.RecorderService.*;
import static com.bjut.batterydiary.Ui.*;

public final class MainActivity extends Activity {
    static final boolean PREVIEW = "preview".equals(BuildConfig.BUILD_TYPE);
    private static final String[] TITLES = {"电池日记", "用电趋势", "充放电日记", "电池健康", "设置", "用电分析", "后台记录设置", "记录质量", "续航回测"};
    private static final String[] TABS = {"概览", "趋势", "日记", "健康", "分析"};
    private static final int[] ICONS = {R.drawable.ic_overview, R.drawable.ic_chart,
            R.drawable.ic_journal, R.drawable.ic_health, R.drawable.ic_usage};
    private static final int SETTINGS = 4, BACKGROUND = 6, QUALITY = 7, REVIEW = 8;
    static final int USAGE = 5;
    static final long[] WINDOWS = {6 * Analysis.HOUR, Analysis.DAY, 7 * Analysis.DAY};
    private static final int ALERT_REQUEST = 80, TRACK_REQUEST = 81, UPDATE_REQUEST = 82;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable journalChanged = this::onJournalChanged;
    // 静置在概览或分析时也要跨日，停录后没有新采样来推动刷新。
    private final BroadcastReceiver clockChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!visible || page == SETTINGS || page == BACKGROUND) return;
            reload(false);
        }
    };
    private Journal.PageRead pageRead;
    private boolean visible, settingsRunning, entering;
    private TextView waiting;
    private final Runnable loading = this::showLoading;
    private void showLoading() {
        if (!visible || body.getChildCount() > 0) return;
        waiting = ui.note("正在读取本机记录…");
        waiting.setGravity(Gravity.CENTER);
        waiting.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.add(body, waiting, 32);
    }
    private int[] offsets = new int[TITLES.length];
    private int restoreY = -1;
    private final Runnable liveRefresh = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            // 当后台不再写入时也要让状态从正常变为延迟/中断；只看内存中的自动保存时间，
            // 不重新查日记，不读传感器，离开页面或停录后不再刷新。
            if (page == QUALITY && status != null) {
                Ui.update(status, needsResume(MainActivity.this) ? "上次记录已中断" : recordingStatus());
                if (running()) handler.postDelayed(this, 5000);
                return;
            }
            if (pages == null || pages.live == null) return;
            refreshBadge();
            if (status != null) Ui.update(status, getString(R.string.sampling_status, recordingStatus()));
            pages.live.accept(Battery.read(MainActivity.this, false));
            handler.postDelayed(this, 5000);
        }
    };
    private Ui ui;
    private TextView status, reportBack, recordingBadge;
    private boolean alertBlocked;
    private ScrollView scroll;
    private LinearLayout header, tabs, body;
    private Journal journal;
    private SharedPreferences preferences;
    private Pages pages;
    private UpdateController updates;
    private DiaryFiles files;
    private UsagePage usage;
    private int page, previous, guideFrom, request, qualityFrom, reviewFrom;
    private java.time.LocalDate qualityDate;
    private final QualityPage.Position qualityPosition = new QualityPage.Position();
    int metric, window = 1, filter, limit = 30;
    boolean readingsOpen;
    long trendFrom, trendTo, trendSelection = -1;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            page = state.getInt("page"); previous = state.getInt("previous");
            guideFrom = state.getInt("guideFrom");
            qualityFrom = state.getInt("qualityFrom");
            reviewFrom = state.getInt("reviewFrom");
            if (state.containsKey("qualityDate")) qualityDate = java.time.LocalDate.ofEpochDay(state.getLong("qualityDate"));
            qualityPosition.restore(state);
            metric = state.getInt("metric"); window = state.getInt("window"); filter = state.getInt("filter");
            limit = state.getInt("diaryLimit", 30);
            readingsOpen = state.getBoolean("readingsOpen");
            trendFrom = state.getLong("trendFrom");
            trendTo = state.getLong("trendTo");
            trendSelection = state.getLong("trendSelection", -1);
            int[] saved = state.getIntArray("offsets");
            if (saved != null && saved.length == offsets.length) offsets = saved;
            restoreY = offsets[page];
        }
        ui = new Ui(this);
        usage = new UsagePage(this, ui, state);
        journal = Journal.get(this);
        preferences = prefs(this);
        updates = new UpdateController(this);
        files = new DiaryFiles(this);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.paper);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets padding = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                v.setPadding(padding.left, padding.top, padding.right, padding.bottom);
                return insets;
            });
        }
        header = ui.row();
        ui.add(root, header, 0);
        scroll = new ScrollView(this) {
            @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                // 等异步查询返回并测量完内容，再恢复阅读位置；空白过渡帧不能消耗这个位置。
                if (restoreY >= 0 && body.getChildCount() > 0 && waiting == null) {
                    scrollTo(0, restoreY);
                    restoreY = -1;
                }
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        body = ui.column();
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        ui.divider(root);
        tabs = ui.row();
        tabs.setBackgroundColor(ui.surface);
        ui.add(root, tabs, 0);
        // 横屏、平板和分屏按扣除系统栏后的可用宽度对齐标题、正文和导航。
        scroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL) alignContent(r - l);
        });
        alignContent(getResources().getDisplayMetrics().widthPixels);
        setContentView(root);
        chrome();
    }

    private void alignContent(int width) {
        int margin = Math.max(ui.dp(16), (width - ui.dp(580)) / 2);
        body.setPadding(margin, ui.dp(4), margin, ui.dp(28));
        header.setPadding(margin, ui.dp(8), margin, ui.dp(8));
        int nav = margin - ui.dp(10);
        tabs.setPadding(nav, ui.dp(6), nav, ui.dp(6));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        usage.save(out);
        qualityPosition.save(out);
        offsets[page] = readingPosition();
        out.putIntArray("offsets", offsets.clone());
        out.putInt("diaryLimit", limit);
        out.putBoolean("readingsOpen", readingsOpen);
        out.putLong("trendFrom", trendFrom);
        out.putLong("trendTo", trendTo);
        out.putLong("trendSelection", trendSelection);
        out.putInt("page", page); out.putInt("previous", previous);
        out.putInt("guideFrom", guideFrom);
        out.putInt("qualityFrom", qualityFrom);
        out.putInt("reviewFrom", reviewFrom);
        if (qualityDate != null) out.putLong("qualityDate", qualityDate.toEpochDay());
        out.putInt("metric", metric); out.putInt("window", window); out.putInt("filter", filter);
    }
    @Override protected void onStart() {
        super.onStart();
        visible = true;
        IntentFilter clock = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        clock.addAction(Intent.ACTION_TIME_CHANGED);
        clock.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(clockChanged, clock);
        BatteryWidget.refresh(this, null);
        checkpoint();
        journal.listener = journalChanged;
        if (page != BACKGROUND) reload(false);
        if (!PREVIEW) updates.start();
    }
    @Override protected void onResume() {
        super.onResume();
        // A settings panel can pause us without stopping the activity.
        if (page == BACKGROUND || ((page == 0 || page == SETTINGS)
                && alertBlocked != (preferences.getBoolean(ALERT_KEY, false) && !canAlert(this)))) reload(false);
    }
    @Override protected void onStop() {
        visible = false;
        unregisterReceiver(clockChanged);
        if (journal.listener == journalChanged) journal.listener = null;
        if (!isChangingConfigurations()) checkpoint();
        ++request;
        if (pageRead != null) pageRead.cancel();
        handler.removeCallbacks(liveRefresh);
        handler.removeCallbacks(loading);
        body.animate().cancel();
        body.setAlpha(1f);
        body.setTranslationY(0);
        updates.stop();
        super.onStop();
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        files.result(code, result, data);
    }
    @Override protected void onDestroy() {
        files.dismiss();
        super.onDestroy();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (BatteryWidget.OPEN.equals(intent.getAction())) navigate(0);
        if (!PREVIEW && UpdateJob.enabled(this)) updates.check(false);
    }
    @Override public void onBackPressed() {
        if (page == BACKGROUND) navigate(guideFrom, true);
        else if (page == QUALITY) navigate(qualityFrom, true);
        else if (page == REVIEW) navigate(reviewFrom, true);
        else if (page == SETTINGS) navigate(previous, true);
        else if (page == USAGE && usage.fromReport()) usage.returnToReport();
        else if (page != 0) navigate(0);
        else super.onBackPressed();
    }
    int readingPosition() { return restoreY < 0 ? scroll.getScrollY() : restoreY; }
    void scrollToSection(View section) {
        restoreY = -1;
        scroll.scrollTo(0, Math.max(0, section.getTop() - ui.dp(12)));
    }
    void navigate(int next) { navigate(next, false); }
    private void navigate(int next, boolean resumePosition) {
        offsets[page] = readingPosition();
        restoreY = resumePosition ? offsets[next] : 0;
        if (next == BACKGROUND) guideFrom = page;
        if (next == SETTINGS && page != BACKGROUND && page != QUALITY && page != REVIEW) previous = page;
        if (next == USAGE) checkpoint();
        entering = page != next;
        page = next;
        body.removeAllViews();
        chrome();
        reload(false);
    }
    private void selectTab(int index) {
        if (page != index) navigate(index, true);
        else {
            if (restoreY >= 0) restoreY = 0;
            scroll.scrollTo(0, 0);
        }
    }
    void changePeriod(int offset) {
        restoreY = offset;
        body.removeAllViews();
        syncReportBack();
        reload(false);
    }

    private void syncReportBack() {
        if (reportBack == null) return;
        reportBack.setVisibility(usage.fromReport() ? View.VISIBLE : View.GONE);
        Ui.update(reportBack, usage.fromReport() ? usage.returnLabel() : "");
    }

    private TextView headerAction(String title, Runnable click) {
        TextView button = ui.text(title, 14, ui.green, true);
        ui.pad(button, 10, 12);
        button.setMinimumHeight(ui.dp(44));
        button.setGravity(Gravity.CENTER);
        ui.action(button, 0, 12, click);
        header.addView(button);
        return button;
    }

    private void chrome() {
        header.removeAllViews();
        boolean subpage = page == SETTINGS || page >= BACKGROUND;
        if (subpage) header.addView(headerButton(R.drawable.ic_back, "返回", this::onBackPressed));
        boolean brand = page == 0 && !ui.compact;
        if (brand && !PREVIEW) {
            ImageView mark = ui.icon(R.drawable.ic_charge, LIME, 6);
            mark.setBackground(ui.shape(PINE, 12));
            header.addView(mark, ui.dp(34), ui.dp(34));
        }
        TextView title = ui.text(page == 0 ? getString(R.string.app_name) : TITLES[page],
                ui.compact || (page == 0 && PREVIEW) ? 21 : 24, ui.ink, true);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        if (subpage || (brand && !PREVIEW)) title.setPadding(ui.dp(10), 0, 0, 0);
        ui.weight(header, title);
        recordingBadge = null;
        if (brand) {
            recordingBadge = ui.dotLabel("记录中", ui.green, 13);
            ui.pad(recordingBadge, 10, 7);
            ui.action(recordingBadge, ui.mint, 18, this::samplingDiagnostics);
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
            slot.setMarginEnd(ui.dp(8));
            header.addView(recordingBadge, slot);
            refreshBadge();
        }
        reportBack = page == USAGE ? headerAction("", usage::returnToReport) : null;
        syncReportBack();
        if (page == SETTINGS && !PREVIEW) headerAction("手动检查更新", () -> updates.check(true));
        if (!subpage) header.addView(headerButton(R.drawable.ic_settings, "设置", () -> navigate(SETTINGS)));
        tabs.removeAllViews();
        tabs.setVisibility(subpage ? View.GONE : View.VISIBLE);
        if (subpage) return;
        for (int i = 0; i < TABS.length; i++) {
            int index = i == 4 ? USAGE : i, color = page == index ? ui.green : ui.muted;
            LinearLayout item = ui.column();
            item.setGravity(Gravity.CENTER);
            ImageView icon = ui.icon(ICONS[i], color, 5);
            if (index == page) icon.setBackground(ui.shape(ui.mint, 17));
            item.addView(icon, ui.dp(56), ui.dp(33));
            TextView caption = ui.text(TABS[i], 12, color, page == index);
            caption.setPadding(0, ui.dp(3), 0, 0);
            caption.setGravity(Gravity.CENTER);
            item.addView(caption);
            item.setMinimumHeight(ui.dp(56));
            item.setSelected(page == index);
            ui.action(item, Color.TRANSPARENT, 16, () -> selectTab(index));
            ui.weight(tabs, item);
        }
    }
    private void refreshBadge() {
        if (recordingBadge == null) return;
        recordingBadge.setVisibility(running() ? View.VISIBLE : View.GONE);
        if (!running()) return;
        boolean issue = samplingIssue();
        if (recordingBadge.isSelected() != issue) {
            recordingBadge.setSelected(issue);
            int color = issue ? ui.danger : ui.green;
            recordingBadge.setTextColor(color);
            recordingBadge.getCompoundDrawablesRelative()[0].setTint(color);
            ui.action(recordingBadge, issue ? ui.surface : ui.mint, 18, this::samplingDiagnostics);
            recordingBadge.setText(issue ? "采样异常" : "记录中");
        }
        recordingBadge.setContentDescription(recordingStatus() + "，查看采样诊断");
    }
    private View headerButton(int icon, String label, Runnable click) {
        ImageView button = ui.icon(icon, ui.ink, 13);
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setContentDescription(label);
        ui.action(button, ui.surface, 24, click);
        button.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        return button;
    }

    private void onJournalChanged() {
        // 这些页面没有历史曲线。常规写入不能打断设置交互，服务启停仍需同步开关。
        if (page == BACKGROUND || page == REVIEW || (page == SETTINGS && settingsRunning == running())) return;
        reload(false);
    }

    /** Ignore stale reads after switching tabs or stopping the activity. */
    void reload(boolean resetScroll) {
        handler.removeCallbacks(loading);
        if (waiting != null) { body.removeView(waiting); waiting = null; }
        int key = ++request;
        if (pageRead != null) pageRead.cancel();
        handler.removeCallbacks(liveRefresh);
        status = null;
        if (resetScroll) { restoreY = 0; body.removeAllViews(); }
        if (page == SETTINGS || page == BACKGROUND) {
            pages = null;
            body.removeAllViews();
            if (page == BACKGROUND) new BackgroundGuide(this, ui).render(body);
            else settings();
            transition();
            return;
        }
        if (body.getChildCount() == 0) handler.postDelayed(loading, 180);
        if (page == QUALITY) {
            pages = null;
            UsageReport.Range day = new UsageReport.Range(qualityDate, UsageReport.DAY, System.currentTimeMillis(),
                    java.time.ZoneId.systemDefault());
            pageRead = journal.quality(day, data -> {
                if (key != request) return;
                if (restoreY < 0 && body.getChildCount() > 0) restoreY = scroll.getScrollY();
                if (!preparePage(data != null)) return;
                status = new QualityPage(this, ui).render(body, data, qualityPosition);
                liveRefresh.run();
            });
            return;
        }
        if (page == REVIEW) {
            pages = null;
            pageRead = journal.review(data -> {
                if (key != request || !preparePage(data != null)) return;
                new QualityPage(this, ui).review(body, data);
            });
            return;
        }
        if (page == USAGE) {
            pages = null;
            pageRead = journal.usage(usage.range(), (report, daily, weekly, unavailable) -> {
                if (key != request || !preparePage(report != null)) return;
                usage.render(body, report, daily, weekly, unavailable);
            });
            return;
        }
        if (page == 0) {
            pageRead = journal.overview(WINDOWS[0], design(), data -> {
                if (key != request) return;
                if (!preparePage(data != null)) {
                    controls(body, 12);
                    return;
                }
                if (needsResume(this)) resumeCard(data.lastSaved);
                pages = new Pages(this, ui, body, data.recent);
                pages.overview(data.today, data.night, usage::openToday, data.factor);
                liveRefresh.run();
            });
            return;
        }
        if (page == 2) {
            pageRead = journal.diary(running(), design(), data -> {
                if (key != request || !preparePage(data != null)) return;
                pages = new Pages(this, ui, body);
                pages.renderDiary(data.sessions, data.cycle);
            });
            return;
        }
        if (page == 3) {
            int capacity = design();
            pageRead = journal.health(running(), capacity, data -> {
                if (key != request || !preparePage(data != null)) return;
                pages = new Pages(this, ui, body);
                pages.health(data, capacity);
                liveRefresh.run();
            });
            return;
        }
        pageRead = journal.load(System.currentTimeMillis() - WINDOWS[window], design(), data -> {
            if (key != request || !preparePage(data != null)) return;
            pages = new Pages(this, ui, body, data);
            pages.trends();
        });
    }
    private void transition() {
        if (!entering) return;
        entering = false;
        body.animate().cancel();
        body.setTranslationY(0);
        body.setAlpha(1f);
        if (!visible || !android.animation.ValueAnimator.areAnimatorsEnabled()) return;
        body.setAlpha(.82f);
        body.setTranslationY(ui.dp(6));
        body.animate().translationY(0).alpha(1f).setDuration(155).start();
    }
    private boolean preparePage(boolean available) {
        handler.removeCallbacks(loading);
        waiting = null;
        body.removeAllViews();
        transition();
        pages = null;
        if (!available || journal.error) {
            LinearLayout error = ui.card(body, 8);
            ui.add(error, ui.text("本地记录读写失败，请检查剩余存储空间。", 14, ui.danger, false), 0);
            actionRow(error, "重新读取", ui.green, () -> reload(false));
        }
        return available;
    }

    private void resumeCard(long lastSaved) {
        LinearLayout card = ui.card(body, 0);
        ui.add(card, ui.text("连续记录已中断", 17, ui.ink, true), 0);
        String last = lastSaved > 0 ? "最近保存：" + date(lastSaved, "M/d HH:mm:ss") + "\n" : "";
        ui.add(card, ui.note(last + "继续后从现在另起一段，不补算中间的掉电。"), 7);
        LinearLayout actions = ui.row();
        TextView off = ui.text("保持关闭", 14, ui.muted, true);
        TextView resume = ui.text("继续记录", 14, ui.green, true);
        for (TextView button : new TextView[]{off, resume}) {
            button.setGravity(Gravity.CENTER);
            button.setMinimumHeight(ui.dp(48));
            ui.weight(actions, button);
        }
        // 系统可能已在展示提示后重建服务。旧按钮不能误把刚恢复的服务关掉。
        ui.action(off, 0, 14, () -> {
            if (needsResume(this)) stopRecording(this);
            reload(false);
        });
        ui.action(resume, ui.mint, 14, () -> { if (needsResume(this)) startTracking(); });
        ui.add(card, actions, 12);
    }

    void startTracking() {
        if (running()) return;
        if (journal.restoring()) { message("正在恢复日记，请稍后再开启记录。"); return; }
        Intent service = new Intent(this, RecorderService.class);
        try {
            startForegroundService(service);
            if (needsPermission()) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, TRACK_REQUEST);
        } catch (IllegalStateException | SecurityException e) {
            message("无法启动，请允许应用在后台运行");
            reload(false);
        }
    }
    private boolean needsPermission() {
        return Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED;
    }
    private void changeAlert() {
        if (preferences.getBoolean(ALERT_KEY, false)) { saveAlert(false); return; }
        if (needsPermission() && !preferences.getBoolean("askedForAlert", false)) {
            preferences.edit().putBoolean("askedForAlert", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ALERT_REQUEST);
        } else if (!canAlert(this)) {
            notificationSettings();
        } else saveAlert(true);
    }
    private void notificationSettings() {
        new BackgroundGuide(this, ui).notificationSettings();
    }
    private void saveAlert(boolean on) {
        preferences.edit().putBoolean(ALERT_KEY, on).apply();
        alertChanged();
        reload(false);
    }
    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        boolean granted = results.length != 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (code == UPDATE_REQUEST) {
            if (!granted) message("未允许通知，打开应用时仍会提醒更新");
            updates.check(false);
            reload(false);
        } else if (code == ALERT_REQUEST && granted && canAlert(this)) saveAlert(true);
        else {
            if (!granted) message("未授权通知，仍可记录，但无法发送充电提醒");
            reload(false);
        }
    }

    void quality(java.time.LocalDate date) {
        qualityPosition.reset();
        qualityDate = date == null || date.equals(java.time.LocalDate.now()) ? null : date;
        if (page == QUALITY) { changePeriod(0); return; }
        qualityFrom = page;
        navigate(QUALITY);
    }
    void forecastReview() {
        reviewFrom = page;
        navigate(REVIEW);
    }
    void backgroundSettings() { navigate(BACKGROUND); }
    void editNight() { new NightSettings(ui).show(() -> reload(false)); }
    void samplingDiagnostics() { new BackgroundGuide(this, ui).diagnostics(page != BACKGROUND); }
    String samplingSnapshot() { return new BackgroundGuide(this, ui).snapshot(); }
    void exportDiagnostics() { files.exportDiagnostics(); }

    // 正常记录时把诊断入口放到曲线下方；权限受限、后台限制或异常状态仍在开关旁显示。
    View controls(LinearLayout parent, int gap) {
        refreshBadge();
        boolean recording = running(), on = preferences.getBoolean(ALERT_KEY, false);
        alertBlocked = on && !canAlert(this);
        BackgroundGuide background = recording ? new BackgroundGuide(this, ui) : null;
        android.content.res.Configuration config = getResources().getConfiguration();
        // 两侧各留 48dp 开关和图标，还需容纳最长的「100% 提醒」。
        boolean paired = page == 0 && recording && !ui.compact && !alertBlocked
                && Math.min(config.screenWidthDp, 580) >= 248 + 136 * config.fontScale
                && !background.restrictedOrSaving() && !samplingIssue() && !journal.error;
        LinearLayout box = ui.card(parent, gap);
        ui.pad(box, 16, paired ? 7 : 3);
        LinearLayout group = paired ? ui.row() : box;
        if (paired) ui.add(box, group, 0);
        toggle(group, R.drawable.ic_record, "连续记录", recording ? background.hint() : "记录电池趋势、亮屏时间与用电日记",
                recording, recording ? () -> stopRecording(this) : this::startTracking);
        if (paired) {
            View split = new View(this);
            split.setBackgroundColor(ui.line);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Math.max(1, ui.dp(.7f)), ui.dp(28));
            p.leftMargin = p.rightMargin = ui.dp(13);
            group.addView(split, p);
        } else ui.divider(box);
        String detail = on && !recording ? "已保存，开启连续记录后生效" : "连续记录时生效，不会自动断电";
        String target = alertTarget(this) + "% 提醒";
        toggle(group, R.drawable.ic_bell, paired ? target : "充到 " + target, detail, on, this::changeAlert);
        if (alertBlocked) actionRow(box, "通知已关闭，去设置", ui.heat, this::notificationSettings);
        if (page == SETTINGS) {
            ui.divider(box);
            actionRow(box, "充电提醒阈值", ui.ink, alertTarget(this) + "%", this::chooseTarget);
            ui.divider(box);
            LinearLayout night = ui.compact ? ui.column() : ui.row();
            ui.pad(night, 0, 14);
            TextView schedule = ui.text("夜间待机时段", 15, ui.ink, true);
            if (ui.compact) ui.add(night, schedule, 0); else ui.weight(night, schedule);
            night.addView(ui.text(NightSettings.read(this).label() + "  ›", 14, ui.muted, false));
            ui.action(night, 0, 10, this::editNight);
            ui.add(box, night, 0);
            ui.divider(box);
            boolean enhanced = preferences.getBoolean(CHARGE_GUARD_KEY, false);
            toggle(box, R.drawable.ic_charge, "充电时加强采样", "连续记录且正在充电时，允许唤醒处理器补采，可能增加耗电",
                    enhanced, () -> {
                        preferences.edit().putBoolean(CHARGE_GUARD_KEY, !enhanced).apply();
                        guardChanged();
                        reload(false);
                    });
            ui.divider(box);
            actionRow(box, "后台记录设置", ui.green, this::backgroundSettings);
            ui.divider(box);
            actionRow(box, "后台采样诊断", ui.green, this::samplingDiagnostics);
        } else if (recording) {
            LinearLayout hint = ui.compact ? ui.column() : ui.row();
            status = ui.text(getString(R.string.sampling_status, recordingStatus()), 13, ui.ink, true);
            ui.pad(status, 0, 10);
            status.setMinHeight(ui.dp(44));
            status.setGravity(Gravity.CENTER_VERTICAL);
            ui.action(status, 0, 10, this::samplingDiagnostics);
            if (ui.compact) ui.add(hint, status, 0); else ui.weight(hint, status);
            TextView guide = ui.text("检查后台设置  ›", 14, ui.green, true);
            ui.pad(guide, 0, 10);
            guide.setMinHeight(ui.dp(44));
            guide.setGravity(Gravity.CENTER_VERTICAL);
            ui.action(guide, 0, 10, this::backgroundSettings);
            hint.addView(guide);
            if (paired) return hint;
            ui.divider(box);
            ui.add(box, hint, 0);
        }
        return null;
    }
    private void chooseTarget() {
        NumberPicker picker = new NumberPicker(this);
        picker.setMinValue(MIN_TARGET);
        picker.setMaxValue(MAX_TARGET);
        picker.setWrapSelectorWheel(false);
        picker.setFormatter(n -> n + "%");
        picker.setValue(alertTarget(this));
        picker.setDescendantFocusability(NumberPicker.FOCUS_BLOCK_DESCENDANTS);
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(picker, WRAP_CONTENT, WRAP_CONTENT);
        new AlertDialog.Builder(this).setTitle("充电提醒阈值")
                .setMessage("仅在连续记录和提醒均开启时生效。每次接电最多提醒一次，不会自动断电。")
                .setView(box).setNegativeButton("取消", null).setPositiveButton("保存", (dialog, which) -> {
                    if (picker.getValue() == alertTarget(this)) return;
                    preferences.edit().putInt(TARGET_KEY, picker.getValue()).apply();
                    alertChanged();
                    reload(false);
                }).show();
    }
    private void toggle(LinearLayout box, int resource, String title, String detail, boolean checked, Runnable click) {
        LinearLayout row = ui.row();
        boolean paired = box.getOrientation() == LinearLayout.HORIZONTAL;
        boolean reminder = resource == R.drawable.ic_bell;
        int size = ui.dp(paired ? 19 : 38);
        ImageView icon = ui.icon(resource, reminder ? ui.blue : ui.green, paired ? 0 : 8);
        if (!paired) icon.setBackground(ui.shape(reminder ? ui.blueTint : ui.mint, 14));
        row.addView(icon, size, size);
        LinearLayout copy = ui.column();
        ui.pad(copy, paired ? 5 : 10, 0);
        ui.add(copy, ui.text(title, paired ? 14 : 15, ui.ink, true), 0);
        if (!paired) {
            ui.pad(row, 0, page == 0 ? 11 : 12);
            if (page != 0 || !reminder || checked && !running()) ui.add(copy, ui.note(detail), 3);
        }
        ui.weight(row, copy);
        Switch control = ui.switchControl(checked);
        control.setOnCheckedChangeListener((button, requested) -> {
            // A thumb drag changes the value without a click. Keep the confirmed
            // state until the service or the permission dialog reports the result.
            if (requested == checked) return;
            button.setChecked(checked);
            click.run();
        });
        if (paired) control.setMinimumHeight(ui.dp(48));
        control.setFocusable(false);
        control.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(control);
        row.setContentDescription(title + (checked ? "，已开启，" : "，已关闭，") + detail);
        ui.action(row, 0, 12, control::performClick);
        if (paired) ui.weight(box, row); else ui.add(box, row, 0);
    }
    private void changeUpdates() {
        boolean enable = !UpdateJob.enabled(this);
        updates.stop();
        UpdateJob.configure(this, enable);
        reload(false);
        if (!enable) return;
        if (needsPermission()) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, UPDATE_REQUEST);
        else updates.start();
    }
    private void section(String title, int icon, int gap) {
        TextView label = ui.heading(title, icon);
        ui.pad(label, 4, 2);
        ui.add(body, label, gap);
    }
    private void settings() {
        settingsRunning = running();
        section("记录与提醒", R.drawable.ic_bell, 0);
        controls(body, 8);
        ui.add(body, ui.note("可从通知栏停止记录。系统休眠或限制后台活动时可能漏采，重启手机后需重新开启。"), 8);
        section("系统与权限", R.drawable.ic_settings, 18);
        LinearLayout system = ui.card(body, 8);
        ui.pad(system, 16, 4);
        actionRow(system, "管理应用统计权限", ui.ink, usage::permission);
        ui.divider(system);
        actionRow(system, "系统通知设置", ui.ink, this::notificationSettings);
        ui.divider(system);
        actionRow(system, "电池日记自身耗电", ui.ink, usage::validation);
        section("本机数据", R.drawable.ic_journal, 18);
        LinearLayout data = ui.card(body, 8);
        ui.pad(data, 16, 4);
        actionRow(data, "记录质量", ui.green, () -> quality(null));
        ui.divider(data);
        actionRow(data, "续航回测", ui.green, this::forecastReview);
        ui.divider(data);
        actionRow(data, "导出与备份", ui.green, files::menu);
        ui.divider(data);
        actionRow(data, "清空电池日记", ui.danger, () -> new AlertDialog.Builder(this)
                .setTitle("清空所有记录？").setMessage("将停止连续记录，并永久清除趋势、充放电日记、亮屏时间、应用使用记录、采样诊断和容量估算样本。设置会保留。")
                .setNegativeButton("取消", null).setPositiveButton("停止并清空", (d, i) -> {
                    clearHistory(this);
                    offsets = new int[TITLES.length];
                    limit = 30;
                    trendFrom = trendTo = 0;
                    trendSelection = -1;
                    usage = new UsagePage(this, ui, null);
                    navigate(0);
                }).show());
        ui.add(body, ui.note("日记只在本机保留约 30 天。导出的文件需自行保管和删除。"), 8);
        section("关于电池日记", R.drawable.ic_charge, 18);
        LinearLayout about = ui.card(body, 8);
        ui.pad(about, 16, 3);
        if (!PREVIEW) {
            toggle(about, R.drawable.ic_update, "自动检查更新", "约每 12 小时检查 GitHub，有新版时提醒",
                    UpdateJob.enabled(this), this::changeUpdates);
            ui.divider(about);
        }
        actionRow(about, "读数说明", ui.ink, () -> new AlertDialog.Builder(this).setTitle("读数说明")
                .setMessage("净功率\n电池端净电流绝对值与电压的乘积，不等于充电器输出。不同机型的电流方向和精度可能不同。≈ 表示单位为推测。电荷用设计容量和多个电量点核对，电流另需两次充电积分支持。单位存疑时保留原值，净功率显示“—”。"
                        + "\n\n续航估算\n按当前场景估算，样本不足时参考近期混合用法。解锁亮屏和混合使用至少 10 分钟、息屏至少 1 小时，均需下降至少 2 个百分点。"
                        + "只看本段放电最近最多 3 小时，不跨停录、超过 15 分钟的中断或电量回升。点概览电量卡片上的预估时间查看依据。")
                .setPositiveButton("关闭", null).show());
        ui.add(body, ui.note("当前版本  " + BuildConfig.VERSION_NAME + (BuildConfig.DEBUG ? "  ·  调试版" : "")), 10);
        ui.add(body, ui.note(PREVIEW ? "离线体验版与正式版分别保存记录，测试时请只开启一个版本的连续记录。"
                : "检查更新和下载时会连接 GitHub，不上传电池或应用数据。"), 6);
    }
    void actionRow(LinearLayout box, String title, int color, Runnable click) {
        actionRow(box, title, color, null, click);
    }
    private void actionRow(LinearLayout box, String title, int color, String value, Runnable click) {
        LinearLayout row = ui.row();
        ui.pad(row, 0, 14);
        ui.weight(row, ui.text(title, 15, color, true));
        if (value != null) row.addView(ui.text(value + "  ", 15, ui.green, true));
        row.addView(ui.text("›", 20, ui.muted, false));
        ui.action(row, 0, 10, click);
        ui.add(box, row, 0);
    }
    int design() { return preferences.getInt(DESIGN_KEY, 0); }
    void askDesign() {
        EditText input = new EditText(this);
        input.setHint("例如 5000");
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        if (design() > 0) input.setText(String.valueOf(design()));
        input.setSelectAllOnFocus(true);
        LinearLayout box = ui.column();
        ui.pad(box, 22, 8);
        ui.add(box, input, 0);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("设计容量（mAh）")
                .setMessage("请查看手机官方规格中的电池容量，不要填写当前剩余电量。")
                .setView(box).setPositiveButton("保存", null).setNegativeButton("取消", null)
                .setNeutralButton("清除", (d, i) -> setDesign(0)).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            int n = value.matches("[0-9]{1,5}") ? Integer.parseInt(value) : 0;
            if (n < 500 || n > 30000) { input.setError("请输入 500–30000 mAh"); return; }
            setDesign(n);
            dialog.dismiss();
        });
    }
    private void setDesign(int n) {
        preferences.edit().putInt(DESIGN_KEY, n).apply();
        reload(false);
    }
    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
