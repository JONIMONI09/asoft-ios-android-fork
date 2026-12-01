package com.asoft.ios;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

/**
 * Crash-safe, update-safe & reboot-safe settings store backed by an atomic, fsynced
 * {@code files/asoft-settings.properties} file.
 *
 * <p>Every settings module ({@link CompatConfig}, {@link PerfConfig}, {@link UpdateCheck},
 * {@link MemoryCleaner}, {@link SetupService}, and {@link MainActivity}) writes through here on
 * save. On startup ({@link AsoftApp#onCreate()}), {@link #restoreIfNeeded(Context)} restores any
 * SharedPreferences lost or corrupted by an app update or F2FS hard reboot.
 */
final class SettingsStore {
    private static final String FILE_NAME = "asoft-settings.properties";
    private static final Object LOCK = new Object();

    private SettingsStore() {}

    static File storeFile(Context c) {
        return new File(c.getFilesDir(), FILE_NAME);
    }

    /** Captures all persistent app settings from SharedPreferences and writes them atomically with fsync. */
    static void saveAll(Context c) {
        if (c == null) {
            return;
        }
        synchronized (LOCK) {
            try {
                Properties props = new Properties();
                exportBoolean(c, CompatConfig.PREFS, "vanilla_fallback", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "kgsl_trace", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "sync_logging", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "multi_vma_bounce", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "kgsl_cache_sync", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "feature_guard", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "submit_throttle", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "lazy_surfaces_off", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "all_host_bounce", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "import_thread_always", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "tu_debug_safe", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "verbose_engine_logs", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "disable_all_logging", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "keep_crash_logs", true, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "dev_unlock_guards", false, props, "compat.");
                exportBoolean(c, CompatConfig.PREFS, "gpu_prompt_handled", false, props, "compat.");

                exportInt(c, "perf_config", "vcpus", 0, props, "perf.");
                exportBoolean(c, "perf_config", "pinFastCores", false, props, "perf.");
                exportInt(c, "perf_config", "tbSizeMiB", 768, props, "perf.");
                exportBoolean(c, "perf_config", "diskIoThread", false, props, "perf.");
                exportBoolean(c, "perf_config", "diskWriteback", false, props, "perf.");
                exportInt(c, "perf_config", "el0Stubs", 24, props, "perf.");
                exportInt(c, "perf_config", "el0DelayMs", 20000, props, "perf.");
                exportBoolean(c, "perf_config", "disableQemuLog", false, props, "perf.");
                exportInt(c, "perf_config", "frameCapFps", 0, props, "perf.");
                exportInt(c, "perf_config", "touchPacing", PerfConfig.TOUCH_BALANCED, props, "perf.");
                exportBoolean(c, "perf_config", "logInteractionTiming", false, props, "perf.");

                exportBoolean(c, "update", "check", true, props, "update.");
                exportBoolean(c, "update", "show_whats_new", true, props, "update.");
                if (c.getSharedPreferences("update", Context.MODE_PRIVATE).contains("fork_channel")) {
                    exportBoolean(c, "update", "fork_channel", false, props, "update.");
                }

                exportBoolean(c, "asoft", "auto-crash-issue", false, props, "asoft.");
                exportBoolean(c, "memory", "enabled", false, props, "memory.");
                exportBoolean(c, "setup", "keep-screen-on", true, props, "setup.");
                exportBoolean(c, "setup", "wifi-only", true, props, "setup.");
                long now = System.currentTimeMillis();
                props.setProperty("_saved_at", Long.toString(now));

                saveToFile(storeFile(c), props);
                c.getSharedPreferences(CompatConfig.PREFS, Context.MODE_PRIVATE).edit()
                        .putLong("_settings_store_ts", now)
                        .commit();
            } catch (Throwable ignored) {
                // best effort; SharedPreferences remains primary
            }
        }
    }

    /**
     * Restores missing, wiped, or F2FS-rolled-back SharedPreferences from
     * {@code files/asoft-settings.properties} on app startup. If no backup exists yet, creates one.
     */
    static void restoreIfNeeded(Context c) {
        if (c == null) {
            return;
        }
        synchronized (LOCK) {
            File f = storeFile(c);
            if (!f.isFile() || f.length() <= 0) {
                saveAll(c);
                return;
            }
            Properties props = loadFromFile(f);
            if (props.isEmpty()) {
                return;
            }

            SharedPreferences compatSp = c.getSharedPreferences(CompatConfig.PREFS, Context.MODE_PRIVATE);
            long storeTs = 0L;
            try {
                String tsStr = props.getProperty("_saved_at");
                if (tsStr != null) storeTs = Long.parseLong(tsStr.trim());
            } catch (NumberFormatException ignored) {
                // default 0
            }
            long spTs = compatSp.getLong("_settings_store_ts", 0L);
            // Force-restore all keys if the fsynced store is newer than SharedPreferences (e.g. F2FS rollback after hard reboot)
            boolean forceRestore = storeTs > spTs;

            SharedPreferences.Editor compatEd = null;
            for (String key : new String[] {
                    "vanilla_fallback", "kgsl_trace", "sync_logging", "multi_vma_bounce",
                    "kgsl_cache_sync", "feature_guard", "submit_throttle", "lazy_surfaces_off",
                    "all_host_bounce", "import_thread_always", "tu_debug_safe", "verbose_engine_logs",
                    "disable_all_logging", "keep_crash_logs", "dev_unlock_guards", "gpu_prompt_handled"
            }) {
                String val = props.getProperty("compat." + key);
                if (val != null && (forceRestore || !compatSp.contains(key))) {
                    if (compatEd == null) compatEd = compatSp.edit();
                    compatEd.putBoolean(key, Boolean.parseBoolean(val));
                }
            }
            if (compatEd != null) {
                if (storeTs > 0) compatEd.putLong("_settings_store_ts", storeTs);
                compatEd.commit();
            }

            SharedPreferences.Editor perfEd = null;
            SharedPreferences perfSp = c.getSharedPreferences("perf_config", Context.MODE_PRIVATE);
            for (String key : new String[] {
                    "pinFastCores", "diskIoThread", "diskWriteback", "disableQemuLog", "logInteractionTiming"
            }) {
                String val = props.getProperty("perf." + key);
                if (val != null && (forceRestore || !perfSp.contains(key))) {
                    if (perfEd == null) perfEd = perfSp.edit();
                    perfEd.putBoolean(key, Boolean.parseBoolean(val));
                }
            }
            for (String key : new String[] {"vcpus", "tbSizeMiB", "el0Stubs", "el0DelayMs", "frameCapFps", "touchPacing"}) {
                String val = props.getProperty("perf." + key);
                if (val != null && (forceRestore || !perfSp.contains(key))) {
                    try {
                        int iv = Integer.parseInt(val.trim());
                        if (perfEd == null) perfEd = perfSp.edit();
                        perfEd.putInt(key, iv);
                    } catch (NumberFormatException ignored) {
                        // skip malformed int
                    }
                }
            }
            if (perfEd != null) perfEd.commit();

            restoreBooleans(c, "update", "update.", props, new String[] {"check", "show_whats_new", "fork_channel"}, forceRestore);
            restoreBooleans(c, "asoft", "asoft.", props, new String[] {"auto-crash-issue"}, forceRestore);
            restoreBooleans(c, "memory", "memory.", props, new String[] {"enabled"}, forceRestore);
            restoreBooleans(c, "setup", "setup.", props, new String[] {"keep-screen-on", "wifi-only"}, forceRestore);
        }
    }

    private static void restoreBooleans(Context c, String prefsName, String prefix, Properties props, String[] keys, boolean forceRestore) {
        SharedPreferences sp = c.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = null;
        for (String key : keys) {
            String val = props.getProperty(prefix + key);
            if (val != null && (forceRestore || !sp.contains(key))) {
                if (ed == null) ed = sp.edit();
                ed.putBoolean(key, Boolean.parseBoolean(val));
            }
        }
        if (ed != null) ed.commit();
    }

    private static void exportBoolean(Context c, String prefsName, String key, boolean def, Properties out, String prefix) {
        SharedPreferences sp = c.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
        out.setProperty(prefix + key, Boolean.toString(sp.getBoolean(key, def)));
    }

    private static void exportInt(Context c, String prefsName, String key, int def, Properties out, String prefix) {
        SharedPreferences sp = c.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
        out.setProperty(prefix + key, Integer.toString(sp.getInt(key, def)));
    }

    static void saveToFile(File target, Properties props) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        File tmp = new File(target.getPath() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            props.store(fos, "ASoftware iOS persistent settings");
            fos.flush();
            try {
                fos.getFD().sync();
            } catch (IOException ignored) {
                // best effort on non-syncable filesystems
            }
        }
        if (!tmp.renameTo(target)) {
            if (target.exists()) {
                target.delete();
            }
            if (!tmp.renameTo(target)) {
                throw new IOException("Failed to rename settings store to " + target);
            }
        }
        if (parent != null) {
            AppLog.fsyncDir(parent);
        }
    }

    static Properties loadFromFile(File target) {
        Properties props = new Properties();
        if (target == null || !target.isFile()) {
            return props;
        }
        try (FileInputStream fis = new FileInputStream(target)) {
            props.load(fis);
        } catch (IOException ignored) {
            // return partial/empty properties
        }
        return props;
    }
}
