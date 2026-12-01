package com.asoft.ios;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.os.Build;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * "Free memory while iOS runs": every 90 s, while iOS runs, and once before a setup's helper VM job on a phone
 * short of memory (beforeHelper), the background processes
 * of the phone's other apps are ended the way Android ends them when memory runs short: not a force
 * stop, so their alarms, jobs and notifications stay, but an app left in the background starts afresh
 * when opened. iOS needs 4 to 8 GB, and a save writes 3 GB more, which Android otherwise answers by
 * ending this app.
 *
 * Android 13 and older: ActivityManager.killBackgroundProcesses, for the apps a person starts. Android 14
 * and later let an app end only its own processes: there the app asks adb's shell on this phone for
 * "am kill-all" (every cached process; nothing in the foreground, so not this app, its QEMU or its
 * services), which works once the user has paired the app with Wireless debugging (WirelessAdb). With a
 * pairing the same is used on older Androids too.
 */
final class MemoryCleaner {
    private static final String PREFS = "asoft", KEY = "free_ram";
    private static final long PERIOD_MS = 90_000;
    private static Thread loop;

    private MemoryCleaner() {}

    static boolean supported(int sdkInt, boolean wadbPaired, boolean shizukuGranted) {
        return sdkInt < 34 || wadbPaired || shizukuGranted;
    }

    /** Without a pairing (WirelessAdb) or Shizuku only up to Android 13. */
    static boolean supported(Context c) {
        return supported(Build.VERSION.SDK_INT, WirelessAdb.paired(c), ShizukuBridge.granted());
    }

    static boolean enabled(Context c) {
        return supported(c) && prefs(c).getBoolean(KEY, false);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY, on).commit();
        SettingsStore.saveAll(c);
        if (on && Guest.running()) {
            start(c);
        } else if (!on) {
            stop();
        }
    }

    /** Immediately stops the background memory-cleaner loop when disabled or when iOS stops. */
    static synchronized void stop() {
        Thread t = loop;
        loop = null;
        if (t != null) {
            t.interrupt();
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Runs the rounds in the background until iOS stops; a second call while it runs does nothing. */
    static synchronized void start(Context c) {
        if (!enabled(c) || loop != null && loop.isAlive()) {
            return;
        }
        Context app = c.getApplicationContext();
        loop = new Thread(() -> {
            // the first round once QEMU is up, then every PERIOD_MS while it runs
            for (int i = 0; i < 100 && !Guest.running() && !Thread.currentThread().isInterrupted(); i++) {
                sleep(200);
            }
            while (!Thread.currentThread().isInterrupted() && Guest.running() && enabled(app)) {
                if (busy.compareAndSet(false, true)) {
                    try {
                        round(app, "free memory", 30_000);
                    } finally {
                        busy.set(false);
                    }
                }
                sleep(PERIOD_MS);
            }
        }, "free-memory");
        loop.setDaemon(true);
        loop.start();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** The apps a person starts (the launcher's list), but this one, the launcher and the keyboard. */
    private static Set<String> others(Context c) {
        Set<String> skip = new HashSet<>();
        skip.add(c.getPackageName());
        ResolveInfo home = c.getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
        if (home != null && home.activityInfo != null) {
            skip.add(home.activityInfo.packageName);
        }
        String ime = android.provider.Settings.Secure.getString(c.getContentResolver(),
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
        if (ime != null && ime.contains("/")) {
            skip.add(ime.substring(0, ime.indexOf('/')));
        }
        Set<String> out = new HashSet<>();
        List<ResolveInfo> apps = c.getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        for (ResolveInfo r : apps) {
            String p = r.activityInfo.packageName;
            if (!skip.contains(p)) {
                out.add(p);
            }
        }
        return out;
    }

    private static long availableMb(ActivityManager am) {
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem >> 20;
    }

    /** The last round's failure through adb, said once in the log until it changes. */
    private static String adbSaid;

    /** A round is running (the timer's or beforeSave's): the other one skips. */
    private static final java.util.concurrent.atomic.AtomicBoolean busy =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * One round now, when the user has this on: Save and close calls it with iOS paused, right before the
     * save writes its state, so what the other apps hold in the background goes first. Skipped while the
     * timer's round runs (that one frees the same).
     */
    static void beforeSave(Context c) {
        if (!enabled(c)) {
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            AppLog.note(c, "free memory before the save: the timer's round is running");
            return;
        }
        try {
            round(c, "free memory before the save", 10_000);
        } finally {
            busy.set(false);
        }
    }

    /**
     * One round before a helper VM job on a phone short of memory (Helper.beforeJob), when the user has this on:
     * the setup's build needs its memory as iOS does, and Android's memory killer ends the VM half way otherwise.
     * True when a round ran.
     */
    static boolean beforeHelper(Context c) {
        if (!enabled(c) || !busy.compareAndSet(false, true)) {
            return false;
        }
        try {
            round(c, "free memory before the helper VM", 30_000);
            return true;
        } finally {
            busy.set(false);
        }
    }

    /**
     * One round before a setup boot (PhoneSetup26.startCool): iOS's DataMigration boots need the room more than
     * any other step, and it is the step Android's memory killer has ended most often.
     */
    static void beforeBoot(Context c) {
        if (!enabled(c) || !busy.compareAndSet(false, true)) {
            return;
        }
        try {
            round(c, "free memory before the boot", 30_000);
        } finally {
            busy.set(false);
        }
        // and the 90 s rounds go on while this boot's QEMU runs
        start(c);
    }

    interface ShellBackend {
        String run(String cmd, int timeoutMs) throws java.io.IOException;
    }

    static final class ShellResult {
        final String output;
        final String backend;

        ShellResult(String output, String backend) {
            this.output = output;
            this.backend = backend;
        }
    }

    /**
     * Runs a privileged shell command, preferring live Shizuku (instant Binder check, no stale
     * Wireless ADB retry stall) and falling back to Wireless ADB if paired.
     * Returns null when neither backend is available.
     */
    static ShellResult runPrivilegedShell(
            boolean shizukuGranted,
            boolean wadbPaired,
            ShellBackend shizuku,
            ShellBackend wadb,
            String cmd,
            int timeoutMs) throws java.io.IOException {
        java.io.IOException firstErr = null;
        if (shizukuGranted) {
            try {
                return new ShellResult(shizuku.run(cmd, timeoutMs), "Shizuku");
            } catch (java.io.IOException e) {
                firstErr = e;
            }
        }
        if (wadbPaired) {
            try {
                return new ShellResult(wadb.run(cmd, timeoutMs), "wireless adb");
            } catch (java.io.IOException e) {
                if (firstErr != null) {
                    throw new java.io.IOException("Shizuku: " + firstErr.getMessage()
                            + "; wireless adb: " + e.getMessage(), e);
                }
                throw e;
            }
        }
        if (firstErr != null) {
            throw firstErr;
        }
        return null;
    }

    static ShellResult runPrivilegedShell(Context c, String cmd, int timeoutMs) throws java.io.IOException {
        return runPrivilegedShell(
                ShizukuBridge.granted(),
                WirelessAdb.paired(c),
                ShizukuBridge::shell,
                (command, timeout) -> WirelessAdb.shell(c, command, timeout),
                cmd,
                timeoutMs);
    }

    /**
     * One round on the user's request (the memory sheet before a start): am kill-all. Returns {available before,
     * after} in MB; through Shizuku or the pairing when available, else the app's own killBackgroundProcesses
     * (Android 13 and older, cached processes).
     */
    static long[] freeNow(Context c, int timeoutMs) throws java.io.IOException {
        ActivityManager am = c.getSystemService(ActivityManager.class);
        long before = Helper.available(c) >> 20;
        ShellResult res = runPrivilegedShell(c, "am kill-all", timeoutMs);
        if (res == null) {
            for (String p : others(c)) {
                try {
                    am.killBackgroundProcesses(p);
                } catch (SecurityException ignored) {
                    // the platform refuses it on Android 14+: the pairing is the way there
                }
            }
        }
        sleep(1500);
        // the same source as the sheet's "Free X of Y" (MemAvailable): ActivityManager's number can differ
        return new long[] {before, Helper.available(c) >> 20};
    }

    /** A process line of "dumpsys meminfo": "  1,228,800K: com.foo (pid 12 / activities)". */
    private static final java.util.regex.Pattern TOP =
            java.util.regex.Pattern.compile("^\\s*([0-9,]+)K:\\s+(.+?)(?:\\s+\\(pid.*)?$");

    /** The memory sheet's dumpsys: the top processes and the Total/Free/Used/Lost/ZRAM summary. */
    static final class Info {
        String top = "", summary = "";
    }

    /** What the memory sheet shows, from one "dumpsys meminfo"; without Shizuku or pairing, only why there is none. */
    static Info info(Context c, int n, int timeoutMs) {
        Info i = new Info();
        try {
            ShellResult res = runPrivilegedShell(c, "dumpsys meminfo", timeoutMs);
            if (res == null) {
                i.top = "Wireless debugging is not paired (and Shizuku is not granted): the apps cannot be listed (the kill still ends this app's "
                        + "background processes on Android 13 and older).";
                return i;
            }
            i.top = topLines(res.output, n);
            i.summary = summaryLines(res.output);
            return i;
        } catch (java.io.IOException e) {
            i.top = "Could not list the apps: " + e.getMessage();
            return i;
        }
    }

    /** "Total RAM: 11,700,000K": the summary line of dumpsys meminfo, in the list's MB (KiB). */
    private static final java.util.regex.Pattern RAM =
            java.util.regex.Pattern.compile("^\\s*(Total|Free|Used|Lost) RAM:\\s*([0-9,]+)K", java.util.regex.Pattern.MULTILINE);
    private static final java.util.regex.Pattern ZRAM =
            java.util.regex.Pattern.compile("^\\s*ZRAM:\\s*([0-9,]+)K physical used for ([0-9,]+)K",
                    java.util.regex.Pattern.MULTILINE);

    /** "Used 5371 MB · Free 4785 MB · Lost 1172 MB · ZRAM 1953 MB (swap 3906 MB)", what is not in the top list. */
    static String summaryLines(String dumpsys) {
        if (dumpsys == null) {
            return "";
        }
        long total = -1, free = -1, used = -1, lost = -1, zram = -1, swap = -1;
        java.util.regex.Matcher m = RAM.matcher(dumpsys);
        while (m.find()) {
            long kb;
            try {
                kb = Long.parseLong(m.group(2).replace(",", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            switch (m.group(1)) {
                case "Total": total = kb; break;
                case "Free": free = kb; break;
                case "Used": used = kb; break;
                default: lost = kb; break;
            }
        }
        java.util.regex.Matcher z = ZRAM.matcher(dumpsys);
        if (z.find()) {
            try {
                zram = Long.parseLong(z.group(1).replace(",", ""));
                swap = Long.parseLong(z.group(2).replace(",", ""));
            } catch (NumberFormatException ignored) {
                // no ZRAM line
            }
        }
        StringBuilder b = new StringBuilder();
        if (used >= 0) b.append("Used ").append(mb(used)).append(" MB");
        if (free >= 0) b.append(b.length() > 0 ? " · " : "").append("Free ").append(mb(free)).append(" MB");
        if (lost >= 0) b.append(b.length() > 0 ? " · " : "").append("Lost ").append(mb(lost)).append(" MB");
        if (zram >= 0) {
            b.append(b.length() > 0 ? " · " : "").append("ZRAM ").append(mb(zram)).append(" MB");
            if (swap >= 0) b.append(" (swap ").append(mb(swap)).append(" MB)");
        }
        if (b.length() == 0 && total >= 0) {
            b.append("Total ").append(mb(total)).append(" MB");
        }
        return b.toString();
    }

    private static long mb(long kb) {
        return Math.round(kb / 1024.0);
    }

    /** The first @n process lines of @dumpsys's "Total PSS by process" (a test without adb). */
    static String topLines(String dumpsys, int n) {
        if (dumpsys == null) {
            return "";
        }
        int at = dumpsys.indexOf("Total PSS by process:");
        if (at < 0) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        int got = 0;
        for (String l : dumpsys.substring(at).split("\n")) {
            java.util.regex.Matcher m = TOP.matcher(l);
            if (m.matches()) {
                if (got >= n) {
                    break;
                }
                long kb;
                try {
                    kb = Long.parseLong(m.group(1).replace(",", ""));
                } catch (NumberFormatException e) {
                    continue;
                }
                if (got++ > 0) {
                    b.append('\n');
                }
                b.append(m.group(2).trim()).append(" — ").append(Math.round(kb / 1024.0)).append(" MB");
            } else if (got > 0) {
                break;      // the categories follow the processes
            }
        }
        return b.toString();
    }

    private static void round(Context c, String what, int adbTimeoutMs) {
        ActivityManager am = c.getSystemService(ActivityManager.class);
        long before = availableMb(am);
        try {
            ShellResult res = runPrivilegedShell(c, "am kill-all", adbTimeoutMs);
            if (res != null) {
                sleep(1500);
                adbSaid = null;
                AppLog.note(c, what + ": am kill-all through " + res.backend
                        + ", available " + before + " -> " + availableMb(am) + " MB");
                return;
            }
        } catch (java.io.IOException e) {
            String why = String.valueOf(e.getMessage());
            if (!why.equals(adbSaid)) {
                adbSaid = why;
                AppLog.note(c, what + ": privileged shell failed: " + why);
            }
            if (Build.VERSION.SDK_INT >= 34) {
                return;     // nothing else an app may do here
            }
        }
        Set<String> apps = others(c);
        for (String p : apps) {
            try {
                am.killBackgroundProcesses(p);
            } catch (SecurityException e) {
                AppLog.note(c, what + ": refused (" + e.getMessage() + ")");
                return;
            }
        }
        sleep(1500);
        AppLog.note(c, what + ": " + apps.size() + " apps' background processes ended, available "
                + before + " -> " + availableMb(am) + " MB");
    }
}
