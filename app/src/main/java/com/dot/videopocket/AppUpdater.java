package com.dot.videopocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/** Checks and stages public, signature-matched updates. Android remains the installer. */
final class AppUpdater {
    private static final long CHECK_PERIOD_MS = 24L * 60 * 60 * 1000;
    private static final int MAX_RELEASE_BYTES = 512 * 1024;
    private static final String LAST_CHECK = "lastAttempt";
    private final Activity activity;
    private final SharedPreferences prefs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean visible = true;
    private boolean busy;
    private boolean offering;
    private boolean userRequestedCheck;
    private boolean destroyed;
    private File waitingForPermission;
    private volatile boolean shutdown;
    private final Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityResumed(Activity a) {
            if (a != activity) return;
            visible = true;
            File pending = waitingForPermission;
            waitingForPermission = null;
            if (pending == null) { check(false); return; }
            if (pending.isFile() && activity.getPackageManager().canRequestPackageInstalls()) {
                // The user selected this verified APK just before visiting Android settings.
                install(pending);
            } else {
                toast("未授予安装权限。可稍后再次检查更新");
            }
        }
        @Override public void onActivityPaused(Activity a) { if (a == activity) visible = false; }
        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityStarted(Activity a) {}
        @Override public void onActivityStopped(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
        @Override public void onActivityDestroyed(Activity a) {}
    };

    AppUpdater(Activity activity) {
        this.activity = activity;
        prefs = activity.getSharedPreferences("app-update", Activity.MODE_PRIVATE);
        activity.getApplication().registerActivityLifecycleCallbacks(lifecycle);
    }

    /** Main-thread API. An automatic check makes no APK download by itself. */
    void check(boolean manual) {
        if (destroyed) return;
        if (busy || offering) {
            if (manual) {
                userRequestedCheck = true;
                toast("正在处理更新");
            }
            return;
        }
        long now = System.currentTimeMillis(), previous = prefs.getLong(LAST_CHECK, 0);
        if (!manual && previous > 0 && now >= previous && now - previous < CHECK_PERIOD_MS) return;
        prefs.edit().putLong(LAST_CHECK, now).apply();
        busy = true;
        userRequestedCheck = manual;
        if (manual) toast("正在检查更新…");
        worker.execute(() -> {
            try {
                final Release release = discover();
                reply(() -> {
                    final boolean interactive = userRequestedCheck;
                    busy = false;
                    userRequestedCheck = false;
                    if (release == null) { if (interactive) toast("已是最新正式版"); }
                    else offer(release);
                });
            } catch (Exception ex) {
                reply(() -> {
                    boolean tell = userRequestedCheck;
                    userRequestedCheck = false;
                    busy = false;
                    if (tell) showFailure("检查更新失败", ex, ex instanceof PackageManager.NameNotFoundException
                        ? "无法读取当前应用版本。" : "无法核对版本信息，请稍后重试。");
                });
            }
        });
    }

    private void reply(Runnable r) { activity.runOnUiThread(() -> { if (!destroyed && !activity.isFinishing()) r.run(); }); }
    private void toast(String s) { if (visible && !destroyed && !activity.isFinishing()) Toast.makeText(activity, s, Toast.LENGTH_SHORT).show(); }

    private void showFailure(String title, Exception ex, String fallback) {
        if (!visible || destroyed || activity.isFinishing()) return;
        new AlertDialog.Builder(activity).setTitle(title)
            .setMessage(UpdateFailure.describe(ex, fallback))
            .setPositiveButton("知道了", null).show();
    }

    private void offer(Release release) {
        if (!visible || destroyed || activity.isFinishing()) {
            // The user may have switched apps before the automatic response arrived. Retry at next foreground.
            prefs.edit().remove(LAST_CHECK).apply();
            return;
        }
        offering = true;
        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle("发现新版本 " + release.tag.substring(1))
            .setMessage(String.format(java.util.Locale.ROOT,
                "来源：GitHub 正式发布 · %.1f MB\n下载后会校验安装包；安装前仍需在 Android 确认。",
                release.size / 1048576.0))
            .setNegativeButton("稍后", null)
            .setPositiveButton("下载更新", (d, which) -> download(release))
            .create();
        dialog.setOnDismissListener(d -> offering = false);
        dialog.show();
    }

    private void download(Release release) {
        busy = true;
        toast("正在下载并校验更新…");
        worker.execute(() -> {
            try {
                File apk = stage(release);
                reply(() -> {
                    busy = false;
                    userRequestedCheck = false;
                    if (visible) install(apk);
                    // A later manual check reuses the verified bytes without another download.
                });
            } catch (Exception ex) {
                reply(() -> {
                    busy = false;
                    userRequestedCheck = false;
                    showFailure("更新安装包获取失败", ex, ex instanceof VerificationException
                        ? "安装包完整性、版本或签名校验失败，已停止安装。"
                        : "下载或保存失败，请检查网络和存储空间。");
                });
            }
        });
    }

    private PackageInfo installed() throws PackageManager.NameNotFoundException {
        if (!UpdatePolicy.PACKAGE.equals(activity.getPackageName())) throw new PackageManager.NameNotFoundException("Unexpected package");
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
    }

    private Release discover() throws IOException, JSONException, PackageManager.NameNotFoundException {
        PackageInfo local = installed();
        JSONObject release = getJson(UpdatePolicy.API, null, null, MAX_RELEASE_BYTES);
        if (!Boolean.FALSE.equals(release.get("draft")) || !Boolean.FALSE.equals(release.get("prerelease")))
            throw new IOException("Not a stable release");
        String tag = strictString(release, "tag_name");
        if (!UpdatePolicy.stableTag(tag)) throw new IOException("Unexpected release tag");
        String installedTag = "v" + local.versionName;
        if (!UpdatePolicy.stableTag(installedTag)) throw new IOException("Unexpected installed version name");
        if (UpdatePolicy.compareStable(tag, installedTag) <= 0) return null;

        String file = UpdatePolicy.apkAsset(tag);
        JSONArray assets = release.getJSONArray("assets");
        JSONObject metaAsset = asset(assets, tag, "update.json");
        JSONObject apkAsset = asset(assets, tag, file);
        long metaSize = strictPositive(metaAsset, "size");
        long apkSize = strictPositive(apkAsset, "size");
        if (metaSize > UpdatePolicy.MAX_META_BYTES || apkSize > UpdatePolicy.MAX_APK_BYTES)
            throw new IOException("Unexpected asset size");
        JSONObject meta = getJson(UpdatePolicy.assetUrl(tag, "update.json"), tag, "update.json", UpdatePolicy.MAX_META_BYTES);
        String hash = strictString(meta, "sha256");
        long code = strictPositive(meta, "versionCode"), size = strictPositive(meta, "size");
        if (strictPositive(meta, "schemaVersion") != 1 || !tag.equals(strictString(meta, "tag"))
                || !UpdatePolicy.digest(hash) || size != apkSize
                || !UpdatePolicy.isUpgrade(local.getLongVersionCode(), code)) {
            throw new UpdateFailure("更新清单与发布版本或安装包大小不匹配，已停止更新。");
        }
        if (apkAsset.has("digest") && !apkAsset.isNull("digest") &&
                !("sha256:" + hash).equals(strictString(apkAsset, "digest"))) {
            throw new UpdateFailure("更新清单与 GitHub 的安装包校验值不一致，已停止更新。");
        }
        return new Release(tag, code, hash, size);
    }

    private static JSONObject asset(JSONArray assets, String tag, String name) throws JSONException, IOException {
        JSONObject found = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (!name.equals(a.optString("name"))) continue;
            if (found != null || !"uploaded".equals(strictString(a, "state"))
                    || !UpdatePolicy.allowedInitial(strictString(a, "browser_download_url"), tag, name)) {
                throw new IOException("Invalid or ambiguous release asset");
            }
            found = a;
        }
        if (found == null) throw new UpdateFailure("发布版本缺少 " + name + "，请等待发布完成。");
        return found;
    }

    private static long strictPositive(JSONObject json, String name) throws JSONException, IOException {
        Object value = json.get(name);
        if (!(value instanceof Integer || value instanceof Long) || ((Number)value).longValue() <= 0)
            throw new IOException("Invalid positive integer " + name);
        return ((Number)value).longValue();
    }
    private static String strictString(JSONObject json, String name) throws JSONException, IOException {
        Object value = json.get(name);
        if (!(value instanceof String)) throw new IOException("Invalid string " + name);
        return (String)value;
    }

    private HttpsURLConnection connect(String start, String tag, String name) throws IOException {
        if (tag == null ? !UpdatePolicy.API.equals(start) : !UpdatePolicy.allowedInitial(start, tag, name))
            throw new IOException("Untrusted source");
        String link = start;
        for (int hop = 0; hop < 4; hop++) {
            if (shutdown || Thread.currentThread().isInterrupted()) throw new IOException("Update stopped");
            HttpsURLConnection connection = (HttpsURLConnection)new URL(link).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(18000);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "VideoPocket-Android-Updater");
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (tag == null) {
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            }
            boolean opened = false;
            try {
                int status = connection.getResponseCode();
                if (status == 200) { opened = true; return connection; }
                if (tag == null || !(status == 301 || status == 302 || status == 303 || status == 307 || status == 308))
                    throw UpdateFailure.http(status, connection.getHeaderField("X-RateLimit-Remaining"),
                        connection.getHeaderField("Retry-After"));
                String next = connection.getHeaderField("Location");
                if (!UpdatePolicy.allowedTransition(link, next, tag, name)) throw new UpdateFailure("下载地址跳转到未受信任的来源，已停止更新。");
                link = next;
            } finally {
                if (!opened) close(connection);
            }
        }
        throw new IOException("Too many redirects");
    }
    private void close(HttpsURLConnection c) { c.disconnect(); }

    private JSONObject getJson(String link, String tag, String asset, int max) throws IOException {
        String source = tag == null ? "GitHub 版本接口（api.github.com）" : "更新清单（update.json）";
        try {
            return new JSONObject(readJson(link, tag, asset, max));
        } catch (JSONException ex) {
            throw new UpdateFailure(source + "返回的内容不是有效的 JSON。");
        } catch (IOException ex) {
            throw new UpdateFailure(source + "\n" + UpdateFailure.describe(ex, "请求失败，请检查网络后重试。"));
        }
    }

    private String readJson(String link, String tag, String asset, int max) throws IOException {
        HttpsURLConnection c = connect(link, tag, asset);
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(40);
            for (int n; (n = in.read(buffer)) >= 0;) {
                if (System.nanoTime() > deadline) throw new java.net.SocketTimeoutException();
                if (shutdown || out.size() + n > max) throw new IOException("Response too large or interrupted");
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally { close(c); }
    }

    private File stage(Release release) throws IOException, PackageManager.NameNotFoundException {
        File dir = UpdateFileProvider.directory(activity);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("No staging directory");
        File candidate = new File(dir, "update-" + release.hash + ".apk");
        if (candidate.isFile()) {
            if (candidate.length() == release.size && release.hash.equals(hashFile(candidate, release.size))) {
                verifyArchive(candidate, release);
                return candidate;
            }
            if (!candidate.delete()) throw new IOException("Could not remove damaged staging file");
        }
        if (dir.getUsableSpace() < release.size + 1024 * 1024) throw new UpdateFailure("存储空间不足，请清理空间后重试。");
        File partial = File.createTempFile("download-", ".part.apk", dir);
        String asset = UpdatePolicy.apkAsset(release.tag);
        try {
            HttpsURLConnection c = connect(UpdatePolicy.assetUrl(release.tag, asset), release.tag, asset);
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(partial)) {
                long declared = c.getContentLengthLong();
                if (declared != -1 && declared != release.size) throw new VerificationException("Unexpected content length");
                MessageDigest md = sha256();
                long actual = 0, deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(10);
                byte[] buffer = new byte[32768];
                for (int n; (n = in.read(buffer)) >= 0;) {
                    if (shutdown || Thread.currentThread().isInterrupted() || System.nanoTime() > deadline) throw new IOException("Update stopped");
                    actual += n;
                    if (actual > release.size) throw new VerificationException("Too many bytes");
                    md.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                }
                if (actual != release.size || !release.hash.equals(hex(md.digest()))) throw new VerificationException("APK checksum mismatch");
                out.getFD().sync();
            } finally { close(c); }
            verifyArchive(partial, release);
            if (!partial.renameTo(candidate)) throw new IOException("Could not commit staged update");
            removeExpired(dir, candidate);
            return candidate;
        } finally { if (partial.exists()) partial.delete(); }
    }

    private void verifyArchive(File apk, Release release) throws PackageManager.NameNotFoundException, IOException {
        PackageInfo local = installed();
        PackageInfo archived = activity.getPackageManager().getPackageArchiveInfo(
            apk.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (archived == null || !local.packageName.equals(archived.packageName)
                || archived.getLongVersionCode() != release.code || !UpdatePolicy.isUpgrade(local.getLongVersionCode(), release.code)
                || !release.tag.substring(1).equals(archived.versionName)
                || archived.applicationInfo == null || archived.applicationInfo.minSdkVersion > android.os.Build.VERSION.SDK_INT
                || !sameSigners(local, archived)) throw new VerificationException("APK identity, version, SDK or signer mismatch");
    }
    private static boolean sameSigners(PackageInfo left, PackageInfo right) {
        if (left.signingInfo == null || right.signingInfo == null) return false;
        Signature[] a = left.signingInfo.getApkContentsSigners(), b = right.signingInfo.getApkContentsSigners();
        if (a == null || b == null || a.length == 0 || a.length != b.length) return false;
        Set<Signature> leftSet = new HashSet<>(), rightSet = new HashSet<>();
        java.util.Collections.addAll(leftSet, a);
        java.util.Collections.addAll(rightSet, b);
        return leftSet.size() == a.length && rightSet.size() == b.length && leftSet.equals(rightSet);
    }

    @SuppressWarnings("deprecation")
    private void install(File apk) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity)
                .setTitle("需要 Android 安装授权")
                .setMessage("请在系统设置中允许「视频口袋」安装未知应用。返回后会显示 Android 安装确认，已下载的文件无需重下。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("打开系统设置", (d, n) -> {
                    try {
                        waitingForPermission = apk;
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName())));
                    } catch (RuntimeException ex) {
                        waitingForPermission = null;
                        toast("请从 Android 设置手动允许安装");
                    }
                }).show();
            return;
        }
        Uri uri = UpdateFileProvider.uri(activity, apk.getName());
        Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
            .setDataAndType(uri, UpdatePolicy.APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        install.setClipData(ClipData.newRawUri("VideoPocket update", uri));
        try { activity.startActivity(install); }
        catch (RuntimeException ex) { toast("Android 未能打开安装界面"); }
    }

    private static void removeExpired(File dir, File keep) {
        File[] old = dir.listFiles();
        if (old == null) return;
        long threshold = System.currentTimeMillis() - java.util.concurrent.TimeUnit.DAYS.toMillis(7);
        for (File f : old) {
            String name = f.getName();
            if (!f.equals(keep) && f.lastModified() < threshold &&
                    (UpdatePolicy.stagedFile(name) || name.matches("download-[0-9]+[.]part[.]apk"))) f.delete();
        }
    }

    private String hashFile(File file, long expected) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[32768];
            long total = 0;
            for (int n; (n = in.read(buffer)) >= 0;) {
                total += n;
                if (shutdown || total > expected) throw new IOException("Unexpected cached file");
                digest.update(buffer, 0, n);
            }
            if (total != expected) throw new IOException("Unexpected cached file size");
        }
        return hex(digest.digest());
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String hex(byte[] bytes) {
        String alphabet = "0123456789abcdef";
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) { s.append(alphabet.charAt((b & 255) >>> 4)); s.append(alphabet.charAt(b & 15)); }
        return s.toString();
    }

    void destroy() {
        activity.getApplication().unregisterActivityLifecycleCallbacks(lifecycle);
        destroyed = true;
        shutdown = true;
        worker.shutdownNow();
        // Read/connect timeouts bound network work interrupted by Activity destruction.
    }

    private static final class VerificationException extends IOException {
        private static final long serialVersionUID = 1L;
        VerificationException(String message) { super(message); }
    }
    private static final class Release {
        final String tag, hash;
        final long code, size;
        Release(String tag, long code, String hash, long size) {
            this.tag = tag; this.code = code; this.hash = hash; this.size = size;
        }
    }
}
