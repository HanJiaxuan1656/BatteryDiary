package com.bjut.batterydiary;

import android.app.AlertDialog;
import android.app.Application;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.SharedPreferences;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAlertDialog;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class UpdateTest {
    private Application app;
    private SharedPreferences state;
    private JSONObject data;
    private final int next = BuildConfig.VERSION_CODE + 1;

    @Before public void init() throws Exception {
        app = RuntimeEnvironment.getApplication();
        state = UpdateJob.prefs(app);
        state.edit().clear().commit();
        data = new JSONObject().put("schema", 1).put("packageName", BuildConfig.APPLICATION_ID)
                .put("versionCode", next).put("versionName", "1.2.3").put("minSdk", 26)
                .put("notes", "测试更新").put("apkSize", 3)
                .put("sha256", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
    private Release release() throws JSONException { return new Release(data.toString()); }
    @Test public void rejectsBadFeedBeforeOfferingOrDownloading() throws Exception {
        assertTrue(release().newer());
        Object[][] cases = {{"schema", 2}, {"versionCode", -1}, {"versionCode", 4294967297L},
                {"apkSize", 0}, {"apkSize", 67108865}, {"packageName", "example.other"},
                {"versionName", "1.0.0/../x"}, {"sha256", "bad"}, {"notes", " "}};
        for (Object[] test : cases) {
            String key = (String) test[0];
            Object old = data.get(key);
            data.put(key, test[1]);
            assertThrows(JSONException.class, this::release);
            data.put(key, old);
        }
    }
    @Test public void onlyTrustedHttpsRedirects() throws Exception {
        assertTrue(Release.allowed(new URL(Release.PAGE)));
        assertTrue(Release.allowed(new URL("https://release-assets.githubusercontent.com/abc")));
        for (String url : new String[]{"http://github.com/", "https://github.com.example.org/",
                "https://bad@github.com/", "https://github.com:444/", "file:///tmp/update"}) {
            assertFalse(Release.allowed(new URL(url)));
        }
    }
    @Test public void checksLengthDigestAndSingleSigner() throws Exception {
        byte[] content = {'a', 'b', 'c'};
        Release r = release();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        Release.copy(new ByteArrayInputStream(content), out, 3, digest);
        assertArrayEquals(content, out.toByteArray());
        byte[] sha = digest.digest();
        assertTrue(r.matches(3, sha));
        assertFalse(r.matches(2, sha));
        sha[0] ^= 1;
        assertFalse(r.matches(3, sha));
        assertThrows(IOException.class, () -> Release.copy(new ByteArrayInputStream(content), out, 2, null));
        Signature a = new Signature("0123"), b = new Signature("1234");
        Signature[] installed = {a};
        assertTrue(Release.sameSigner(installed, new Signature[]{new Signature("0123")}));
        assertFalse(Release.sameSigner(installed, new Signature[]{b}));
        assertFalse(Release.sameSigner(installed, new Signature[]{a, b}));
        assertFalse(Release.sameSigner(installed, null));
    }
    @Test public void noJobUntilOptInAndNoJobAfterOptOut() {
        JobScheduler jobs = app.getSystemService(JobScheduler.class);
        assertFalse(UpdateJob.schedule(app));
        assertNull(jobs.getPendingJob(UpdateJob.ID));
        UpdateJob.configure(app, true);
        JobInfo job = jobs.getPendingJob(UpdateJob.ID);
        assertEquals(12 * Analysis.HOUR, job.getIntervalMillis());
        assertTrue(job.isRequireBatteryNotLow());
        assertNotNull(job.getRequiredNetwork());
        UpdateJob.configure(app, false);
        assertNull(jobs.getPendingJob(UpdateJob.ID));
        assertFalse(UpdateJob.enabled(app));
        long now = System.currentTimeMillis();
        assertTrue(UpdateJob.fresh(now, now - 1));
        assertFalse(UpdateJob.fresh(now, now + 1));
        assertFalse(UpdateJob.fresh(now, now - UpdateJob.INTERVAL));
    }
    @Test public void systemServiceFailuresDoNotMarkAnUpdateAsAnnouncedOrBlockOptOut() throws Exception {
        android.content.Context restricted = new android.content.ContextWrapper(app) {
            @Override public Object getSystemService(String name) {
                if (JOB_SCHEDULER_SERVICE.equals(name) || NOTIFICATION_SERVICE.equals(name)) {
                    throw new SecurityException("Unavailable in this profile");
                }
                return super.getSystemService(name);
            }
        };
        UpdateJob.configure(restricted, true);
        assertFalse(UpdateJob.schedule(restricted));
        UpdateJob.notifyOnce(restricted, release());
        assertFalse(state.contains("announced"));
        assertFalse(RecorderService.canAlert(restricted));
        UpdateJob.configure(restricted, false);
        assertFalse(UpdateJob.enabled(app));
    }
    @Test public void oldSkippedOrIncompatibleVersionsStaySilent() throws Exception {
        assertFalse(UpdateJob.eligible(app, release()));
        state.edit().putBoolean("enabled", true).apply();
        assertTrue(UpdateJob.eligible(app, release()));
        data.put("versionCode", BuildConfig.VERSION_CODE);
        assertFalse(UpdateJob.eligible(app, release()));
        data.put("versionCode", next).put("minSdk", 36);
        assertFalse(UpdateJob.eligible(app, release()));
        data.put("minSdk", 26);
        state.edit().putInt("ignored", next).apply();
        assertFalse(UpdateJob.eligible(app, release()));
        data.put("versionCode", next + 1);
        assertTrue(UpdateJob.eligible(app, release()));
    }
    @Test public void oneNotificationPerVersionAndDisableClearsIt() throws Exception {
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(true);
        UpdateJob.configure(app, true);
        UpdateJob.notifyOnce(app, release());
        assertNotNull(shadowOf(nm).getNotification(UpdateJob.ID));
        nm.cancel(UpdateJob.ID);
        UpdateJob.notifyOnce(app, release());
        assertNull(shadowOf(nm).getNotification(UpdateJob.ID));
        data.put("versionCode", next + 1);
        UpdateJob.notifyOnce(app, release());
        assertNotNull(shadowOf(nm).getNotification(UpdateJob.ID));
        UpdateJob.configure(app, false);
        assertNull(shadowOf(nm).getNotification(UpdateJob.ID));
    }
    @Test public void opensCachedPromptAndHonorsSkipWithoutNetwork() throws Exception {
        UpdateJob.configure(app, true);
        state.edit().putLong("checked", System.currentTimeMillis()).putString("latest", data.toString()).apply();
        try (ActivityController<MainActivity> activity = Robolectric.buildActivity(MainActivity.class).setup()) {
            drain();
            AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
            if (MainActivity.PREVIEW) {
                assertNull(prompt);
                return;
            }
            assertTrue(prompt.isShowing());
            assertEquals("发现新版 1.2.3", shadowOf(prompt).getTitle().toString());
            prompt.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(next, state.getInt("ignored", 0));
            state.edit().remove("prompted").apply();
            activity.pause().stop().restart().start().resume();
            drain();
            assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
        }
    }
    private void drain() throws Exception {
        UpdateJob.IO.submit(() -> {}).get(5, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }
    @Test public void packageProviderDoesNotExposeArbitraryFilesOrAllowWrites() throws Exception {
        UpdateProvider provider = Robolectric.setupContentProvider(UpdateProvider.class);
        Files.write(UpdateProvider.apk(app).toPath(), new byte[]{1, 2, 3});
        try (Cursor c = provider.query(UpdateProvider.URI, null, null, null, null);
             ParcelFileDescriptor fd = provider.openFile(UpdateProvider.URI, "r")) {
            assertTrue(c.moveToFirst());
            assertEquals(3, c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE)));
            assertNotNull(fd);
        }
        Uri other = Uri.withAppendedPath(UpdateProvider.URI, "private.db");
        assertThrows(FileNotFoundException.class, () -> provider.openFile(other, "r"));
        assertThrows(FileNotFoundException.class, () -> provider.openFile(UpdateProvider.URI, "rw"));
    }
}
