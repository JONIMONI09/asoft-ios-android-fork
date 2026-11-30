package com.asoft.ios;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.provider.Settings;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipFile;

/**
 * Verified in-app GitHub Release APK updater: fetches the latest release APK for the chosen channel
 * (Upstream or Fork CI), downloads it into cache/share/update.apk while computing SHA-256, verifies
 * ZIP/APK structure, package name, signing certificate compatibility, and SHA-256 digest, and then
 * invokes Android's native package installer UI.
 */
final class ApkUpdater {
    static final String UPSTREAM_API = "https://api.github.com/repos/alpersamur3/asoft-ios-android/releases?per_page=5";
    static final String FORK_API = "https://api.github.com/repos/JONIMONI09/asoft-ios-android-fork/releases?per_page=5";
    static final String APK_FILE_NAME = "update.apk";

    static final class ReleaseAsset {
        final String tag;
        final String assetName;
        final String downloadUrl;
        final String expectedSha256; // lowercase hex, or null if GitHub did not provide a digest
        final long sizeBytes;

        ReleaseAsset(String tag, String assetName, String downloadUrl, String expectedSha256, long sizeBytes) {
            this.tag = tag;
            this.assetName = assetName;
            this.downloadUrl = downloadUrl;
            this.expectedSha256 = expectedSha256;
            this.sizeBytes = sizeBytes;
        }
    }

    static final class VerifyResult {
        final File apkFile;
        final boolean zipApkValid;
        final boolean packageMatch;
        final boolean signed;
        final boolean signatureMatch;
        final boolean hashChecked;
        final boolean hashMatch;
        final String actualSha256;
        final String apkVersion;
        final String error;

        VerifyResult(File apkFile, boolean zipApkValid, boolean packageMatch, boolean signed,
                     boolean signatureMatch, boolean hashChecked, boolean hashMatch,
                     String actualSha256, String apkVersion, String error) {
            this.apkFile = apkFile;
            this.zipApkValid = zipApkValid;
            this.packageMatch = packageMatch;
            this.signed = signed;
            this.signatureMatch = signatureMatch;
            this.hashChecked = hashChecked;
            this.hashMatch = hashMatch;
            this.actualSha256 = actualSha256;
            this.apkVersion = apkVersion;
            this.error = error;
        }

        boolean allGreen() {
            return zipApkValid && packageMatch && signed && signatureMatch && (!hashChecked || hashMatch) && error == null;
        }

        String summaryLines(String tag) {
            StringBuilder sb = new StringBuilder();
            sb.append("Release: ").append(tag);
            if (apkVersion != null && !apkVersion.isEmpty()) {
                sb.append(" (v").append(apkVersion).append(")");
            }
            sb.append("\n\n");
            sb.append(zipApkValid ? "[OK] " : "[FAIL] ").append("Valid APK archive (AndroidManifest + classes.dex)\n");
            sb.append(packageMatch ? "[OK] " : "[FAIL] ").append("Package name matches com.asoft.ios\n");
            sb.append(signed ? "[OK] " : "[FAIL] ").append("APK is cryptographically signed\n");
            sb.append(signatureMatch ? "[OK] " : "[WARN] ").append(signatureMatch
                    ? "Signing key matches installed app (in-place update)\n"
                    : "Different signing key (uninstall required before installing!)\n");
            if (hashChecked) {
                sb.append(hashMatch ? "[OK] " : "[FAIL] ").append("SHA-256 matches GitHub release digest\n");
            } else {
                sb.append("[OK] SHA-256 computed: ").append(shortHash(actualSha256)).append("\n");
            }
            if (error != null) {
                sb.append("\nError: ").append(error);
            }
            return sb.toString();
        }
    }

    interface ProgressCb {
        void onProgress(long doneBytes, long totalBytes);
    }

    private ApkUpdater() {}

    /** Parses GitHub releases JSON and returns the newest release containing an .apk asset, or null. */
    @SuppressWarnings("unchecked")
    static ReleaseAsset parseLatestApk(String json, boolean allowPrerelease) {
        Object parsed = MiniJson.parse(json);
        if (!(parsed instanceof List)) {
            return null;
        }
        for (Object item : (List<?>) parsed) {
            if (!(item instanceof Map)) {
                continue;
            }
            Map<String, Object> rel = (Map<String, Object>) item;
            if (MiniJson.bool(rel, "draft")) {
                continue;
            }
            if (!allowPrerelease && MiniJson.bool(rel, "prerelease")) {
                continue;
            }
            String tag = MiniJson.str(rel, "tag_name");
            Object assetsObj = rel.get("assets");
            if (!(assetsObj instanceof List)) {
                continue;
            }
            for (Object ao : (List<?>) assetsObj) {
                if (!(ao instanceof Map)) {
                    continue;
                }
                Map<String, Object> a = (Map<String, Object>) ao;
                String name = MiniJson.str(a, "name");
                if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    continue;
                }
                String url = MiniJson.str(a, "browser_download_url");
                if (url == null || url.isEmpty()) {
                    continue;
                }
                String digest = extractSha256(MiniJson.str(a, "digest"));
                long size = (long) MiniJson.num(a, "size", -1);
                return new ReleaseAsset(tag == null ? "" : tag, name, url, digest, size);
            }
        }
        return null;
    }

    static String extractSha256(String digestField) {
        if (digestField == null) {
            return null;
        }
        String d = digestField.trim().toLowerCase(Locale.ROOT);
        if (d.startsWith("sha256:")) {
            d = d.substring(7).trim();
        }
        return d.matches("[0-9a-f]{64}") ? d : null;
    }

    /** Checks that @f is a valid ZIP archive containing AndroidManifest.xml and classes.dex. */
    static boolean isValidApkZip(File f) {
        if (f == null || !f.isFile() || f.length() < 64) {
            return false;
        }
        try (ZipFile z = new ZipFile(f)) {
            return z.getEntry("AndroidManifest.xml") != null && z.getEntry("classes.dex") != null;
        } catch (IOException e) {
            return false;
        }
    }

    static boolean sha256Matches(String actual, String expected) {
        return actual != null && expected != null && actual.equalsIgnoreCase(expected.trim());
    }

    static boolean isTransientNetworkError(Throwable t) {
        while (t != null) {
            if (t instanceof java.net.UnknownHostException
                    || t instanceof java.net.SocketTimeoutException
                    || t instanceof java.net.ConnectException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    static ReleaseAsset fetchLatest(Context c, boolean forkChannel) throws Exception {
        String api = forkChannel ? FORK_API : UPSTREAM_API;
        String ver = UpdateCheck.version(c);
        String json = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                json = UpdateCheck.get(api, "application/vnd.github+json", ver, 1 << 20);
                break;
            } catch (IOException e) {
                if (attempt == 1 || !isTransientNetworkError(e)) {
                    throw e;
                }
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        ReleaseAsset asset = parseLatestApk(json, forkChannel);
        if (asset == null) {
            throw new IOException("No APK asset found in latest release.");
        }
        return asset;
    }

    private static final String PREFS_STATE = "apk_updater_state";
    private static final String KEY_PENDING = "pending_in_progress";
    private static final String KEY_TAG = "pending_tag";
    private static final String KEY_NAME = "pending_name";
    private static final String KEY_URL = "pending_url";
    private static final String KEY_SHA = "pending_sha";
    private static final String KEY_SIZE = "pending_size";

    static void savePendingDownload(Context c, ReleaseAsset asset) {
        if (c == null || asset == null) {
            return;
        }
        c.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_PENDING, true)
                .putString(KEY_TAG, asset.tag)
                .putString(KEY_NAME, asset.assetName)
                .putString(KEY_URL, asset.downloadUrl)
                .putString(KEY_SHA, asset.expectedSha256)
                .putLong(KEY_SIZE, asset.sizeBytes)
                .commit();
    }

    static void clearPendingDownload(Context c) {
        if (c == null) {
            return;
        }
        c.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE).edit().clear().commit();
    }

    static ReleaseAsset loadPendingDownload(Context c) {
        if (c == null) {
            return null;
        }
        android.content.SharedPreferences p = c.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE);
        if (!p.getBoolean(KEY_PENDING, false)) {
            return null;
        }
        String url = p.getString(KEY_URL, null);
        if (url == null || url.isEmpty()) {
            clearPendingDownload(c);
            return null;
        }
        return new ReleaseAsset(
                p.getString(KEY_TAG, ""),
                p.getString(KEY_NAME, APK_FILE_NAME),
                url,
                p.getString(KEY_SHA, null),
                p.getLong(KEY_SIZE, -1L));
    }

    static boolean isDownloadActive() {
        return activeConn != null;
    }

    /** Deletes all .apk and .apk.part files in @dir and returns [removedCount, freedBytes]. */
    static long[] clearCacheDir(File dir) {
        long freed = 0;
        long removed = 0;
        File[] files = dir != null ? dir.listFiles() : null;
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (f.isFile() && (n.endsWith(".apk") || n.endsWith(".apk.part"))) {
                    long len = f.length();
                    if (f.delete()) {
                        freed += len;
                        removed++;
                    }
                }
            }
        }
        return new long[] {removed, freed};
    }

    static void clearCache(Context c) {
        long[] res = clearCacheDir(ShareProvider.dir(c));
        if (res[0] > 0) {
            AppLog.note(c, String.format(java.util.Locale.ROOT,
                    "updater: cleared %d leftover APK cache file(s) (%.1f MB)", res[0], res[1] / 1e6));
        }
    }

    static final String ACTION_STOP_DOWNLOAD = "com.asoft.ios.ACTION_STOP_APK_DOWNLOAD";
    private static final String NOTE_CHANNEL = "apk_update";
    private static final int NOTE_ID = 42;
    private static volatile boolean activeCancelled;
    private static volatile HttpURLConnection activeConn;

    static final class DownloadStoppedException extends IOException {
        DownloadStoppedException() {
            super("Download stopped");
        }
    }

    /** Aborts any active APK download immediately and dismisses its notification. */
    static void requestStopDownload(Context c) {
        activeCancelled = true;
        HttpURLConnection conn = activeConn;
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Exception ignored) {
                // best effort
            }
        }
        clearDownloadNotification(c);
    }

    /** Posts or updates the ongoing APK download notification with progress bar and ONLY a Stop button (no Resume). */
    static void postDownloadNotification(Context c, String tag, long done, long total) {
        if (c == null) {
            return;
        }
        Quiet.run(c, "apk download notification", () -> {
            android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
            if (nm == null) {
                return;
            }
            nm.createNotificationChannel(new android.app.NotificationChannel(
                    NOTE_CHANNEL, "App updates", android.app.NotificationManager.IMPORTANCE_LOW));
            int pct = total > 0 ? (int) Math.min(100, (done * 100L) / total) : -1;
            String text = total > 0
                    ? pct + "% (" + (done >> 20) + " / " + (total >> 20) + " MB)"
                    : (done >> 20) + " MB downloaded…";
            android.app.PendingIntent open = android.app.PendingIntent.getActivity(
                    c, 0,
                    new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.PendingIntent stopPi = android.app.PendingIntent.getBroadcast(
                    c, 1,
                    new Intent(ACTION_STOP_DOWNLOAD).setPackage(c.getPackageName()),
                    android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            android.app.Notification.Builder n = new android.app.Notification.Builder(c, NOTE_CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle("Downloading ASoftware " + tag)
                    .setContentText(text)
                    .setContentIntent(open)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                    .setProgress(100, Math.max(0, pct), pct < 0)
                    .addAction(new android.app.Notification.Action.Builder(null, "Stop", stopPi).build());
            nm.notify(NOTE_ID, n.build());
        });
    }

    static void clearDownloadNotification(Context c) {
        if (c == null) {
            return;
        }
        Quiet.run(c, "clear apk download notification", () -> {
            android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
            if (nm != null) {
                nm.cancel(NOTE_ID);
            }
        });
    }

    static VerifyResult downloadAndVerify(Context c, ReleaseAsset asset, ProgressCb cb) throws Exception {
        activeCancelled = false;
        savePendingDownload(c, asset);
        File dir = ShareProvider.dir(c);
        dir.mkdirs();
        File out = new File(dir, APK_FILE_NAME);
        File tmp = new File(dir, APK_FILE_NAME + ".part");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");

        postDownloadNotification(c, asset.tag, 0, asset.sizeBytes);
        HttpURLConnection conn = (HttpURLConnection) new URL(asset.downloadUrl).openConnection();
        activeConn = conn;
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        conn.setRequestProperty("User-Agent", "ASoftware-Android/" + UpdateCheck.version(c));
        try {
            if (activeCancelled) {
                throw new DownloadStoppedException();
            }
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code + " downloading APK");
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                total = asset.sizeBytes;
            }
            long done = 0;
            try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                long lastCb = 0;
                while ((n = in.read(buf)) != -1) {
                    if (activeCancelled) {
                        throw new DownloadStoppedException();
                    }
                    fos.write(buf, 0, n);
                    sha.update(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastCb >= 300 || done == total) {
                        lastCb = now;
                        postDownloadNotification(c, asset.tag, done, total);
                        if (cb != null) {
                            cb.onProgress(done, total);
                        }
                    }
                }
                fos.flush();
            }
            if (activeCancelled) {
                throw new DownloadStoppedException();
            }
            if (!tmp.renameTo(out)) {
                throw new IOException("Could not finalize downloaded APK");
            }
            clearPendingDownload(c);
        } catch (Exception e) {
            tmp.delete();
            if (activeCancelled) {
                throw new DownloadStoppedException();
            }
            throw e;
        } finally {
            activeConn = null;
            conn.disconnect();
            clearDownloadNotification(c);
        }

        String actualSha = hex(sha.digest());
        boolean hashChecked = asset.expectedSha256 != null;
        boolean hashMatch = !hashChecked || sha256Matches(actualSha, asset.expectedSha256);
        boolean zipValid = isValidApkZip(out);

        PackageManager pm = c.getPackageManager();
        PackageInfo archive = pm.getPackageArchiveInfo(out.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        boolean pkgMatch = archive != null && c.getPackageName().equals(archive.packageName);
        String apkVer = archive != null ? archive.versionName : "";

        String apkCert = signingCertSha256(archive);
        boolean signed = apkCert != null;
        PackageInfo installed = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        String installedCert = signingCertSha256(installed);
        boolean sigMatch = signed && installedCert != null && apkCert.equalsIgnoreCase(installedCert);

        String err = null;
        if (!zipValid) {
            err = "Downloaded file is not a valid APK archive.";
        } else if (!pkgMatch) {
            err = "APK package name does not match " + c.getPackageName() + ".";
        } else if (!signed) {
            err = "APK is not signed.";
        } else if (hashChecked && !hashMatch) {
            err = "SHA-256 checksum mismatch.";
        }
        return new VerifyResult(out, zipValid, pkgMatch, signed, sigMatch, hashChecked, hashMatch, actualSha, apkVer, err);
    }

    static void launchInstaller(Activity a, File apk) {
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + a.getPackageName()));
            a.startActivity(perm);
            return;
        }
        Uri uri = ShareProvider.uri(a, apk);
        Intent install = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        a.startActivity(install);
    }

    private static String signingCertSha256(PackageInfo pi) {
        if (pi == null) {
            return null;
        }
        SigningInfo si = pi.signingInfo;
        if (si == null) {
            return null;
        }
        Signature[] sigs = si.hasMultipleSigners() ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
        if (sigs == null || sigs.length == 0) {
            return null;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(sigs[0].toByteArray()));
        } catch (Exception e) {
            return null;
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static String shortHash(String h) {
        return h != null && h.length() > 16 ? h.substring(0, 16) + "…" : String.valueOf(h);
    }
}
