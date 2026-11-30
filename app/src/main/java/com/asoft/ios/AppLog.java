package com.asoft.ios;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * The app's own log: what it decided and why (starts, saves, loads, qemu-img failures). Kept in
 * the app's private files and, readable over USB and adb even on a release build, in
 * Android/data/com.asoft.ios/files/log/: with QEMU's and the guest's last lines of the run
 * before. Nothing typed into iOS is logged.
 */
final class AppLog {
    private AppLog() {}

    static File dir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "log");
        d.mkdirs();
        return d;
    }

    static synchronized void note(Context c, String s) {
        try {
            note0(c, s);
        } catch (RuntimeException e) {
            // a dead system_server fails the storage lookups too; a log line must not end a thread
        }
    }

    static void writeLineSync(File f, String line, boolean sync) throws IOException {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(f, true)) {
            fos.write(bytes);
            fos.flush();
            if (sync) {
                try {
                    fos.getFD().sync();
                } catch (IOException ignored) {
                    // filesystems that refuse fsync keep the flushed write
                }
            }
        }
    }

    private static void note0(Context c, String s) {
        if (CompatConfig.liveDisableAllLogging) {
            return;
        }
        String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()) + " " + s;
        boolean sync = false;
        try {
            sync = CompatConfig.isSyncLogActive(c);
        } catch (RuntimeException ignored) {
            sync = false;
        }
        for (File f : new File[] {new File(Guest.runDir(c), "app.txt"), new File(dir(c), "app.txt")}) {
            try {
                writeLineSync(f, line, sync);
            } catch (IOException ignored) {
                // nowhere to say it
            }
        }
    }

    /** QEMU's and the guest's last lines, before a new start overwrites them. */
    static void keepRunLogs(Context c) {
        if (CompatConfig.liveDisableAllLogging) {
            return;
        }
        for (String n : new String[] {"qemu-stderr.txt", "serial.txt", CompatConfig.TRACE_FILE, BootDiagnostics.FILE_NAME}) {
            File from = new File(Guest.runDir(c), n);
            if (!from.isFile()) {
                continue;
            }
            try {
                // the end only: a churning console can be tens of MB, and readAllLines would hold all of it
                List<String> lines = Arrays.asList(RunLogs.tail(from, 512_000, StandardCharsets.ISO_8859_1).split("\n"));
                List<String> tail = lines.subList(Math.max(0, lines.size() - 2000), lines.size());
                Files.write(new File(dir(c), "last-" + n).toPath(), tail, StandardCharsets.ISO_8859_1);
            } catch (IOException ignored) {
                // keep going without it
            }
        }
    }

    static final String REBOOT_WATCH_FILE = "reboot-watch.txt";
    static final String REBOOT_DIR_PREFIX = "reboot-";
    private static final int MAX_REBOOT_ARCHIVES = 5;

    /** Best-effort fsync on a directory so F2FS/ext4 persists newly created file entries across hard reboots. */
    static void fsyncDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(
                dir.toPath(), java.nio.file.StandardOpenOption.READ)) {
            ch.force(true);
        } catch (IOException | RuntimeException ignored) {
            // some filesystems or sandboxed hosts refuse directory fsync
        }
    }

    /**
     * Arms the hard-reboot log preservation net before spawning QEMU: pre-creates log files, writes
     * reboot-watch.txt with fsync, and fsyncs files/run/ so F2FS never drops newly created log dentries
     * on a sudden SoC watchdog reboot.
     */
    static void armRebootWatch(Context c, String configSummary) {
        if (c == null || CompatConfig.liveDisableAllLogging) {
            return;
        }
        File run = Guest.runDir(c);
        run.mkdirs();
        for (String name : new String[] {CompatConfig.TRACE_FILE, "serial.txt", "qemu-stderr.txt", "app.txt"}) {
            File f = new File(run, name);
            if (!f.exists()) {
                try (FileOutputStream fos = new FileOutputStream(f, true)) {
                    fos.getFD().sync();
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
        File watch = new File(run, REBOOT_WATCH_FILE);
        String ts = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date());
        String content = "started=" + ts + "\nconfig=" + (configSummary == null ? "" : configSummary) + "\n";
        try (FileOutputStream fos = new FileOutputStream(watch, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            fos.getFD().sync();
        } catch (IOException ignored) {
            // best effort
        }
        fsyncDir(run);
    }

    /** Clears the reboot-watch marker when QEMU exits normally (no device reboot occurred). */
    static void disarmRebootWatch(Context c) {
        if (c == null) {
            return;
        }
        File run = Guest.runDir(c);
        File watch = new File(run, REBOOT_WATCH_FILE);
        if (watch.isFile() && watch.delete()) {
            fsyncDir(run);
        }
    }

    /**
     * Called once on app startup (AsoftApp.onCreate): if reboot-watch.txt is still present, the device
     * rebooted or the process died hard while QEMU was running. Immediately archives all surviving run
     * logs into a permanent timestamped folder under files/log/reboot-<timestamp>/ so subsequent boots
     * never overwrite them.
     */
    static void archiveRebootLogsIfDirty(Context c) {
        if (c == null) {
            return;
        }
        File run = Guest.runDir(c);
        File watch = new File(run, REBOOT_WATCH_FILE);
        if (!watch.isFile()) {
            return;
        }
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(new java.util.Date());
        File logRoot = dir(c);
        File dest = new File(logRoot, REBOOT_DIR_PREFIX + stamp);
        dest.mkdirs();
        int copied = 0;
        String[] targets = {
                REBOOT_WATCH_FILE,
                CompatConfig.TRACE_FILE,
                "serial.txt",
                "qemu-stderr.txt",
                "app.txt",
                "cmdline.txt",
                BootDiagnostics.FILE_NAME
        };
        for (String name : targets) {
            File src = new File(run, name);
            if (!src.isFile() || src.length() == 0) {
                continue;
            }
            try {
                String tail = RunLogs.tail(src, 1_024_000, StandardCharsets.ISO_8859_1);
                File out = new File(dest, name);
                try (FileOutputStream fos = new FileOutputStream(out, false)) {
                    fos.write(tail.getBytes(StandardCharsets.ISO_8859_1));
                    fos.flush();
                    fos.getFD().sync();
                }
                copied++;
            } catch (IOException ignored) {
                // continue archiving the remaining files
            }
        }
        fsyncDir(dest);
        watch.delete();
        fsyncDir(run);
        pruneOldRebootArchives(logRoot);
        note(c, "reboot-archive: preserved " + copied + " log file(s) in " + dest.getName());
    }

    private static void pruneOldRebootArchives(File logRoot) {
        File[] dirs = logRoot.listFiles(f -> f.isDirectory() && f.getName().startsWith(REBOOT_DIR_PREFIX));
        if (dirs == null || dirs.length <= MAX_REBOOT_ARCHIVES) {
            return;
        }
        Arrays.sort(dirs, (a, b) -> b.getName().compareTo(a.getName()));
        for (int i = MAX_REBOOT_ARCHIVES; i < dirs.length; i++) {
            File[] children = dirs[i].listFiles();
            if (children != null) {
                for (File ch : children) {
                    ch.delete();
                }
            }
            dirs[i].delete();
        }
    }
}
