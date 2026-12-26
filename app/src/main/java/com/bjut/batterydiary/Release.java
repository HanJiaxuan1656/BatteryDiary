package com.bjut.batterydiary;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** The update feed never supplies a URL or a filename. Both are pinned to this repository. */
final class Release {
    static final String PAGE = "https://github.com/HanJiaxuan1656/BatteryDiary/releases";
    private static final int MAX_JSON = 32 * 1024, MAX_APK = 64 * 1024 * 1024;
    final String name, notes, sha256;
    final int code, minSdk, bytes;

    Release(String json) throws JSONException {
        JSONObject data = new JSONObject(json);
        name = data.getString("versionName");
        code = positive(data, "versionCode");
        minSdk = positive(data, "minSdk");
        bytes = positive(data, "apkSize");
        notes = data.getString("notes").trim();
        sha256 = data.getString("sha256");
        if (positive(data, "schema") != 1 || !BuildConfig.APPLICATION_ID.equals(data.getString("packageName"))
                || !name.matches("[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}") || !sha256.matches("[a-f0-9]{64}")
                || bytes > MAX_APK || notes.length() > 4000 || notes.isEmpty()) {
            throw new JSONException("Invalid release metadata");
        }
    }
    private static int positive(JSONObject data, String key) throws JSONException {
        Object value = data.get(key);
        if (!(value instanceof Integer) || (int) value <= 0) throw new JSONException(key);
        return (int) value;
    }
    boolean newer() { return code > BuildConfig.VERSION_CODE; }
    boolean compatible() { return minSdk <= Build.VERSION.SDK_INT; }

    static boolean allowed(URL url) {
        String host = url.getHost();
        return "https".equals(url.getProtocol()) && url.getUserInfo() == null
                && (url.getPort() == -1 || url.getPort() == 443)
                && ("github.com".equals(host) || "release-assets.githubusercontent.com".equals(host)
                    || "objects.githubusercontent.com".equals(host));
    }
    private static boolean fetch(String path, OutputStream out, int limit, MessageDigest digest) throws IOException {
        URL url = new URL(PAGE + path);
        for (int n = 0; n <= 5 && allowed(url); n++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(12000);
                connection.setRequestProperty("User-Agent", "BatteryDiary");
                connection.setRequestProperty("Accept-Encoding", "identity");
                int status = connection.getResponseCode();
                if (status == 404) return false;
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Missing redirect");
                    url = new URL(url, location);
                    continue;
                }
                if (status != 200 || connection.getContentLengthLong() > limit) throw new IOException("Unexpected response");
                try (InputStream in = connection.getInputStream()) { copy(in, out, limit, digest); }
                return true;
            } finally { connection.disconnect(); }
        }
        throw new IOException("Unexpected redirect");
    }
    static void copy(InputStream in, OutputStream out, int limit, MessageDigest digest) throws IOException {
        byte[] buffer = new byte[16384];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (count > limit) throw new IOException("Response too large");
            out.write(buffer, 0, count);
            if (digest != null) digest.update(buffer, 0, count);
            limit -= count;
        }
    }
    static String latest() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!fetch("/latest/download/update.json", out, MAX_JSON, null)) return null;
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
    void download(Context context) throws IOException, PackageManager.NameNotFoundException {
        if (!newer() || !compatible()) throw new SecurityException();
        File temp = File.createTempFile("download-", ".apk", context.getCacheDir());
        try {
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
            try (OutputStream output = new FileOutputStream(temp)) {
                if (!fetch("/download/v" + name + "/BatteryDiary.apk", output, bytes, digest)) {
                    throw new IOException("Missing APK");
                }
            }
            if (!matches(temp.length(), digest.digest())) throw new SecurityException();
            verifyPackage(context.getPackageManager(), temp);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (!temp.renameTo(UpdateProvider.apk(context))) throw new IOException("Cannot save APK");
        } finally { temp.delete(); }
    }
    boolean matches(long length, byte[] digest) {
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(Integer.toHexString((b & 0xff) | 0x100).substring(1));
        return length == bytes && sha256.contentEquals(hex);
    }
    @SuppressLint("PackageManagerGetSignatures") // Before API 28 require exactly one signer on both packages.
    private void verifyPackage(PackageManager pm, File file) throws PackageManager.NameNotFoundException {
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo current = pm.getPackageInfo(BuildConfig.APPLICATION_ID, flags);
        PackageInfo next = pm.getPackageArchiveInfo(file.getPath(), flags);
        if (next == null || next.applicationInfo == null || !BuildConfig.APPLICATION_ID.equals(next.packageName)
                || !name.equals(next.versionName) || next.applicationInfo.minSdkVersion != minSdk
                || (Build.VERSION.SDK_INT >= 28 ? next.getLongVersionCode() : next.versionCode) != code
                || !sameSigner(signers(current), signers(next))) throw new SecurityException();
    }
    private static Signature[] signers(PackageInfo pkg) {
        if (Build.VERSION.SDK_INT < 28) return pkg.signatures;
        return pkg.signingInfo == null ? null : pkg.signingInfo.getApkContentsSigners();
    }
    static boolean sameSigner(Signature[] a, Signature[] b) {
        return a != null && b != null && a.length == 1 && b.length == 1 && a[0] != null && a[0].equals(b[0]);
    }
}
