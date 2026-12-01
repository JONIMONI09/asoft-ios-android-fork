package com.asoft.ios;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Is a newer release out? One read-only GET of the public GitHub API, no sign-in, at the app's
 * start and then at most every 6 hours while its process lives. Nothing is downloaded: the home
 * screen only says so and links to the release page. A switch in the home screen's Settings turns it off.
 *
 * A release's notes may carry a short message for the app in an HTML comment (GitHub's page does
 * not show it), anywhere in the body:
 * <pre>
 * &lt;!-- app-notice
 * level: critical
 * text: Adreno 740 and 750 GPUs can now run iOS 26 and watchOS.
 * --&gt;
 * </pre>
 * level is critical (red), important (amber) or normal; text may span several text: lines.
 */
final class UpdateCheck {
    static final String RELEASE_PAGE = "https://github.com/alpersamur3/asoft-ios-android/releases/latest";
    static final String FORK_RELEASE_PAGE = "https://github.com/JONIMONI09/asoft-ios-android-fork/releases";
    // the list, not /releases/latest: the notice's color is the highest level among every release
    // this app has not got yet, so someone two releases behind still sees a critical one in between
    private static final String API = "https://api.github.com/repos/alpersamur3/asoft-ios-android/releases?per_page=10";
    private static final long EVERY_MS = 15 * 60_000L;
    private static final long BG_MIN_GAP_MS = 60_000L;
    // a dismissed critical notice comes back after this long: it is about something that hurts
    private static final long CRITICAL_AGAIN_MS = 24 * 3600_000L;
    private static final String AVAIL_CHANNEL = "apk_update_avail";
    private static final int AVAIL_NOTE_ID = 43;
    private static final int MAX_BODY = 1 << 20;
    private static final int MAX_TEXT = 300;
    private static final Pattern VERSION = Pattern.compile("(\\d{1,8})\\.(\\d{1,8})(?:\\.(\\d{1,8}))?(?:\\.(\\d{1,8}))?");
    private static final Pattern ADVANCED_BUILD = Pattern.compile("-advanced-(\\d{1,8})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLOCK = Pattern.compile("<!--\\s*app-notice\\b");

    static final int NORMAL = 0, IMPORTANT = 1, CRITICAL = 2;

    /** What the home screen announces: the newest release's tag, its text (or null) and the level. */
    static final class Notice {
        final String tag;
        final String text;
        final int level;

        Notice(String tag, String text, int level) {
            this.tag = tag;
            this.text = text;
            this.level = level;
        }
    }

    private static volatile Notice latest;
    private static volatile long lastAsked;
    private static final java.util.concurrent.atomic.AtomicBoolean CHECKING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private UpdateCheck() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("update", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("check", true);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("check", on).commit();
        SettingsStore.saveAll(c);
        lastAsked = 0;
        if (!on) {
            clearUpdateNotification(c);
        }
    }

    static boolean showWhatsNewEnabled(Context c) {
        return prefs(c).getBoolean("show_whats_new", true);
    }

    static void setShowWhatsNewEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("show_whats_new", on).commit();
        SettingsStore.saveAll(c);
    }

    /** Reads CI-generated release notes bundled in assets/whats_new.txt, or returns empty string if absent. */
    static String readBundledWhatsNew(Context c) {
        if (c == null) {
            return "";
        }
        try (java.io.InputStream in = c.getAssets().open("whats_new.txt")) {
            byte[] buf = new byte[8192];
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int n;
            while ((n = in.read(buf)) != -1 && out.size() < 32768) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (java.io.IOException ignored) {
            return "";
        }
    }

    static boolean shouldAutoShowWhatsNew(Context c) {
        if (c == null || !showWhatsNewEnabled(c)) {
            return false;
        }
        String notes = readBundledWhatsNew(c);
        if (notes.isEmpty()) {
            return false;
        }
        String curVer = version(c);
        String seenVer = prefs(c).getString("whats_new_seen_ver", "");
        return !curVer.equals(seenVer);
    }

    static void markWhatsNewSeen(Context c) {
        if (c == null) {
            return;
        }
        prefs(c).edit().putString("whats_new_seen_ver", version(c)).commit();
    }

    static boolean useForkChannel(Context c) {
        SharedPreferences p = prefs(c);
        if (p.contains("fork_channel")) {
            return p.getBoolean("fork_channel", false);
        }
        return advancedBuild(version(c)) >= 0;
    }

    static void setUseForkChannel(Context c, boolean fork) {
        prefs(c).edit().putBoolean("fork_channel", fork)
                .remove("cached_tag").remove("cached_text").remove("cached_level").remove("notified_tag")
                .commit();
        SettingsStore.saveAll(c);
        latest = null;
        lastAsked = 0;
        clearUpdateNotification(c);
    }

    private static void saveCachedNotice(Context c, Notice n) {
        SharedPreferences.Editor ed = prefs(c).edit()
                .putLong("last_checked_at", System.currentTimeMillis());
        if (n == null) {
            ed.remove("cached_tag").remove("cached_text").remove("cached_level");
        } else {
            ed.putString("cached_tag", n.tag)
                    .putString("cached_text", n.text == null ? "" : n.text)
                    .putInt("cached_level", n.level);
        }
        ed.commit();
    }

    /** Updates the cached/displayed latest tag when ApkUpdater fetches a newer release directly. */
    static void noteLatestTag(Context c, String tag) {
        if (c == null || tag == null || tag.isEmpty()) {
            return;
        }
        Notice cur = latest != null ? latest : loadCachedNotice(c);
        if (cur == null || newer(tag, cur.tag)) {
            Notice updated = new Notice(tag, cur != null && tag.equals(cur.tag) ? cur.text : null, NORMAL);
            latest = updated;
            saveCachedNotice(c, updated);
        }
    }

    private static Notice loadCachedNotice(Context c) {
        SharedPreferences p = prefs(c);
        String tag = p.getString("cached_tag", null);
        if (tag == null || tag.isEmpty()) {
            return null;
        }
        String text = p.getString("cached_text", "");
        int level = p.getInt("cached_level", NORMAL);
        return new Notice(tag, text.isEmpty() ? null : text, level);
    }

    static String releasePage(Context c) {
        return useForkChannel(c) ? FORK_RELEASE_PAGE : RELEASE_PAGE;
    }

    static String apiUrl(boolean forkChannel) {
        return forkChannel ? ApkUpdater.FORK_API : API;
    }

    private static boolean debug(Context c) {
        return (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    /** A debug build's test file in files/, or null when there is none (or this is a release build). */
    static String testFile(Context c, String name) {
        if (!debug(c)) {
            return null;
        }
        File f = new File(c.getFilesDir(), name);
        try {
            if (f.exists()) {
                return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            }
        } catch (java.io.IOException e) {
            // as if it were not there
        }
        return null;
    }

    /** This app's version; a debug build takes it from files/update-test-version, for testing the notice. */
    static String version(Context c) {
        String test = testFile(c, "update-test-version");
        if (test != null) {
            return test.trim();
        }
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private static int[] parts(String s) {
        int[] p = new int[4];
        Matcher m = VERSION.matcher(s == null ? "" : s);
        if (m.find()) {
            for (int i = 0; i < p.length; i++) {
                String g = m.group(i + 1);
                p[i] = g == null ? 0 : Integer.parseInt(g);
            }
        }
        return p;
    }

    private static int advancedBuild(String s) {
        if (s == null) {
            return -1;
        }
        Matcher m = ADVANCED_BUILD.matcher(s);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    static boolean newer(String tag, String version) {
        int[] a = parts(tag);
        int[] b = parts(version);
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                return a[i] > b[i];
            }
        }
        int ab = advancedBuild(tag);
        int bb = advancedBuild(version);
        return ab > bb;
    }

    /** What the home screen should announce now, or null (restores saved state immediately on app entry). */
    static Notice toShow(Context c) {
        if (!enabled(c)) {
            return null;
        }
        Notice n = latest;
        if (n == null) {
            n = loadCachedNotice(c);
            latest = n;
        }
        if (n == null || !newer(n.tag, version(c))) {
            return null;
        }
        SharedPreferences p = prefs(c);
        if (!n.tag.equals(p.getString("dismissed", ""))) {
            return n;
        }
        if (n.level < CRITICAL) {
            return null;
        }
        // wall time, since it has to outlive the process; a clock set back counts as time gone by
        long at = p.getLong("dismissedAt", 0);
        long now = System.currentTimeMillis();
        return now - at >= CRITICAL_AGAIN_MS || now < at ? n : null;
    }

    static void dismiss(Context c, String tag) {
        prefs(c).edit().putString("dismissed", tag).putLong("dismissedAt", System.currentTimeMillis()).commit();
        clearUpdateNotification(c);
    }

    /** Posts a status-bar notification with a "Download now" button once per new release tag. */
    static void postUpdateNotification(Context c, Notice n) {
        if (c == null || n == null || !enabled(c) || !newer(n.tag, version(c))) {
            return;
        }
        SharedPreferences p = prefs(c);
        if (n.tag.equals(p.getString("notified_tag", ""))) {
            return;
        }
        p.edit().putString("notified_tag", n.tag).commit();
        Quiet.run(c, "update available notification", () -> {
            android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
            if (nm == null) {
                return;
            }
            nm.createNotificationChannel(new android.app.NotificationChannel(
                    AVAIL_CHANNEL, "App update available", android.app.NotificationManager.IMPORTANCE_DEFAULT));
            android.content.Intent openIntent = new android.content.Intent(c, MainActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
            android.app.PendingIntent openPi = android.app.PendingIntent.getActivity(
                    c, 430, openIntent,
                    android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            android.content.Intent dlIntent = new android.content.Intent(c, MainActivity.class)
                    .putExtra(MainActivity.EXTRA_DOWNLOAD_UPDATE, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
            android.app.PendingIntent dlPi = android.app.PendingIntent.getActivity(
                    c, 431, dlIntent,
                    android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            String body = n.text != null && !n.text.isEmpty()
                    ? n.text
                    : "New version " + n.tag + " is available (installed: " + version(c) + ").";
            android.app.Notification.Builder b = new android.app.Notification.Builder(c, AVAIL_CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("ASoftware " + n.tag + " is available")
                    .setContentText(body)
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(body))
                    .setContentIntent(openPi)
                    .setAutoCancel(true)
                    .addAction(new android.app.Notification.Action.Builder(null, "Download now", dlPi).build());
            nm.notify(AVAIL_NOTE_ID, b.build());
        });
    }

    static void clearUpdateNotification(Context c) {
        if (c == null) {
            return;
        }
        Quiet.run(c, "clear update available notification", () -> {
            android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
            if (nm != null) {
                nm.cancel(AVAIL_NOTE_ID);
            }
        });
    }

    /** Forces a fresh update check every time the app is entered. */
    static void checkOnStart(Activity a, Runnable done) {
        lastAsked = 0;
        check(a, done);
    }

    /** Periodic check while the app stays open (every 15 minutes). */
    static void checkPeriodic(Activity a, Runnable done) {
        check(a, done);
    }

    /** Background check when leaving the app (throttled to 60 s so rapid switches don't spam GitHub). */
    static void checkInBackground(Context c) {
        if (c == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!enabled(c) || CHECKING.get() || (lastAsked != 0 && now - lastAsked < BG_MIN_GAP_MS)) {
            return;
        }
        runCheck(c.getApplicationContext(), null, null, null);
    }

    /** Asks GitHub in the background when it is time to, then runs @done on the screen's thread. */
    static void check(Activity a, Runnable done) {
        long now = SystemClock.elapsedRealtime();
        if (!enabled(a) || CHECKING.get() || (lastAsked != 0 && now - lastAsked < EVERY_MS)) {
            return;
        }
        String testBody = testFile(a, "update-test-notice");
        runCheck(a.getApplicationContext(), a, done, testBody);
    }

    private static void runCheck(Context c, Activity a, Runnable done, String testBody) {
        if (!CHECKING.compareAndSet(false, true)) {
            return;
        }
        lastAsked = SystemClock.elapsedRealtime();
        String version = version(c);
        boolean forkChannel = useForkChannel(c);
        Thread t = new Thread(() -> {
            boolean ok = true;
            try {
                Notice n = fetch(version, testBody, forkChannel);
                latest = n;
                saveCachedNotice(c, n);
                if (n != null && toShow(c) != null) {
                    postUpdateNotification(c, n);
                } else if (n == null) {
                    clearUpdateNotification(c);
                }
                AppLog.note(c, n == null ? "update check (" + (forkChannel ? "fork" : "upstream") + "): nothing newer than " + version
                        : "update check (" + (forkChannel ? "fork" : "upstream") + "): " + n.tag + " (level " + n.level
                        + (n.text != null ? ", with a text" : "") + "), this app " + version);
            } catch (Exception e) {
                AppLog.note(c, "update check failed: " + e);
                ok = false;
                lastAsked = 0;      // retry on next app open instead of silencing
            } finally {
                CHECKING.set(false);
            }
            // the project's list of tested phones rides on this check: its schedule, its switch (WorksReport.fetchList: once a day)
            WorksReport.fetchList(c, version);
            if (!ok || a == null || done == null) {
                return;
            }
            a.runOnUiThread(() -> {
                if (!a.isDestroyed()) {
                    done.run();
                }
            });
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    /** The newest published release above @version with its text, at the highest level among all of them; null if none. */
    private static Notice fetch(String version, String testBody, boolean forkChannel) throws Exception {
        String json = get(apiUrl(forkChannel), "application/vnd.github+json", version, MAX_BODY);
        return selectNotice(json, version, testBody, forkChannel);
    }

    /** Pure JSON release selection helper (testable on JVM without Android org.json stubs). */
    @SuppressWarnings("unchecked")
    static Notice selectNotice(String json, String version, String testBody, boolean allowPrerelease) {
        Object parsed = MiniJson.parse(json);
        if (!(parsed instanceof List)) {
            return null;
        }
        String tag = null;
        String body = null;
        // the highest level among the newer releases other than the newest; the newest's own is
        // added at the end, so that the debug test body really stands in for it
        int older = NORMAL;
        for (Object item : (List<?>) parsed) {
            if (!(item instanceof Map)) {
                continue;
            }
            Map<String, Object> r = (Map<String, Object>) item;
            if (MiniJson.bool(r, "draft") || (!allowPrerelease && MiniJson.bool(r, "prerelease"))) {
                continue;
            }
            String t = MiniJson.str(r, "tag_name");
            if (t.isEmpty() || !newer(t, version)) {
                continue;
            }
            String b = MiniJson.str(r, "body");
            // the list comes newest first, but go by the version number in case one was edited later
            if (tag == null || newer(t, tag)) {
                if (tag != null) {
                    older = Math.max(older, level(block(body)));
                }
                tag = t;
                body = b;
            } else {
                older = Math.max(older, level(block(b)));
            }
        }
        if (tag == null) {
            return null;
        }
        if (testBody != null) {
            body = testBody;
        }
        String[] newest = block(body);
        return new Notice(tag, text(newest), Math.max(older, level(newest)));
    }

    /** A GET of @url (GitHub's API or raw.githubusercontent.com), no sign-in; the answer may be @max bytes long. */
    static String get(String url, String accept, String version, int max) throws java.io.IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(15_000);
            h.setReadTimeout(15_000);
            h.setRequestProperty("Accept", accept);
            h.setRequestProperty("User-Agent", "ASoftware-Android/" + version);
            if (h.getResponseCode() != 200) {
                throw new java.io.IOException("HTTP " + h.getResponseCode());
            }
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            try (InputStream in = h.getInputStream()) {
                byte[] b = new byte[16384];
                for (int n; (n = in.read(b)) > 0; ) {
                    body.write(b, 0, n);
                    if (body.size() > max) {
                        throw new java.io.IOException("answer too long");
                    }
                }
            }
            return body.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }

    /**
     * The lines inside the first app-notice comment of a release body, or an empty array. Notes
     * written on Windows come with CRLF, so every line end is made \n first. A comment never closed
     * runs to the end, as it does on GitHub's page too.
     */
    static String[] block(String body) {
        if (body == null) {
            return new String[0];
        }
        String s = body.replace("\r\n", "\n").replace('\r', '\n');
        Matcher m = BLOCK.matcher(s);
        if (!m.find()) {
            return new String[0];
        }
        int end = s.indexOf("-->", m.end());
        return s.substring(m.end(), end < 0 ? s.length() : end).split("\n");
    }

    /** The value of a "key: value" line (key in any case), or null when the line is something else. */
    private static String field(String line, String key) {
        String l = line.trim();
        int colon = l.indexOf(':');
        if (colon < 0 || !l.substring(0, colon).trim().equalsIgnoreCase(key)) {
            return null;
        }
        return l.substring(colon + 1).trim();
    }

    /** The block's level; a missing or unknown one (a typo, a level added later) is normal. */
    static int level(String[] block) {
        for (String line : block) {
            String v = field(line, "level");
            if (v != null) {
                switch (v.toLowerCase(Locale.ROOT)) {
                    case "critical":
                        return CRITICAL;
                    case "important":
                        return IMPORTANT;
                    default:
                        return NORMAL;
                }
            }
        }
        return NORMAL;
    }

    /** The block's text: its text: lines one under the other, as plain text, cut at ~300 characters; null if none. */
    static String text(String[] block) {
        StringBuilder sb = new StringBuilder();
        for (String line : block) {
            String v = field(line, "text");
            if (v == null || v.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            // it goes into a TextView as it is: drop control characters (tabs too) so nothing odd shows
            for (int i = 0; i < v.length(); i++) {
                char ch = v.charAt(i);
                sb.append(Character.isISOControl(ch) ? ' ' : ch);
            }
        }
        String s = sb.toString().trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.length() > MAX_TEXT) {
            int cut = MAX_TEXT - 1;
            // never split a surrogate pair (an emoji) in two
            if (Character.isHighSurrogate(s.charAt(cut - 1))) {
                cut--;
            }
            s = s.substring(0, cut).trim() + "…";
        }
        return s;
    }
}
