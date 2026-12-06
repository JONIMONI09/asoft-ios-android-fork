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
     * Scans active LogCatalog files, previous-run logs, and reboot-* archives for F2FS NUL corruption
     * or dead '[Damaged log: ...]' placeholders, repairing surviving text or removing dead files.
     */
    static int repairDamagedLogs(Context c) {
        if (c == null) {
            return 0;
        }
        int fixed = 0;
        for (File f : LogCatalog.repairableFiles(c)) {
            if (RunLogs.repairFileIfDamaged(f)) {
                fixed++;
            }
        }
        File logRoot = dir(c);
        File[] top = logRoot.listFiles();
        if (top != null) {
            for (File f : top) {
                if (f.isFile() && f.getName().startsWith("last-")) {
                    if (RunLogs.isDamagedPlaceholder(f)) {
                        if (f.delete()) {
                            fixed++;
                        }
                    } else if (RunLogs.repairFileIfDamaged(f)) {
                        if (f.length() == 0) {
                            f.delete();
                        }
                        fixed++;
                    }
                } else if (f.isDirectory() && f.getName().startsWith(REBOOT_DIR_PREFIX)) {
                    File[] children = f.listFiles();
                    int remaining = 0;
                    if (children != null) {
                        for (File ch : children) {
                            if (!ch.isFile()) {
                                continue;
                            }
                            if (RunLogs.isDamagedPlaceholder(ch)) {
                                if (ch.delete()) {
                                    fixed++;
                                }
                            } else if (RunLogs.repairFileIfDamaged(ch)) {
                                fixed++;
                                if (ch.length() == 0) {
                                    ch.delete();
                                } else {
                                    remaining++;
                                }
                            } else if (ch.length() > 0) {
                                remaining++;
                            } else {
                                ch.delete();
                            }
                        }
                    }
                    if (remaining == 0) {
                        f.delete();
                    }
                }
            }
        }
        if (fixed > 0 && !CompatConfig.liveDisableAllLogging) {
            note(c, "logs: repaired/cleaned " + fixed + " F2FS-damaged log file(s)");
        }
        return fixed;
    }

    /**
     * Deletes every log file, crash record, previous-run log, reboot archive, and setup log slice
     * in the app so the user can start from a completely clean slate.
     */
    static int deleteAllLogs(Context c) {
        if (c == null) {
            return 0;
        }
        int removed = 0;
        for (LogCatalog.Spec s : LogCatalog.specs()) {
            File f = LogCatalog.resolveFile(c, s);
            if (f != null && f.isFile() && f.delete()) {
                removed++;
            }
            File fb = LogCatalog.resolveFallback(c, s);
            if (fb != null && fb.isFile() && fb.delete()) {
                removed++;
            }
        }
        File run = Guest.runDir(c);
        File watch = new File(run, REBOOT_WATCH_FILE);
        if (watch.isFile() && watch.delete()) {
            removed++;
        }
        File logRoot = dir(c);
        File[] extFiles = logRoot.listFiles();
        if (extFiles != null) {
            for (File f : extFiles) {
                if (f.isDirectory()) {
                    File[] children = f.listFiles();
                    if (children != null) {
                        for (File ch : children) {
                            if (ch.delete()) {
                                removed++;
                            }
                        }
                    }
                    f.delete();
                } else if (f.delete()) {
                    removed++;
                }
            }
        }
        File setupLogs = new File(PhoneSetup26.work(c), "phone/logs");
        File[] kept = setupLogs.listFiles();
        if (kept != null) {
            for (File f : kept) {
                if (f.isFile() && f.delete()) {
                    removed++;
                }
            }
        }
        int recs = CrashReport.files(c).size();
        CrashReport.deleteAll(c);
        removed += recs;
        return removed;
    }

    /**
     * Arms the hard-reboot log preservation net before spawning QEMU: repairs any leftover NUL-damaged logs,
     * pre-creates log files, fsyncs app.txt, writes reboot-watch.txt with fsync, and fsyncs files/run/ so
     * F2FS never drops newly created log dentries or startup config lines on a sudden SoC watchdog reboot.
     */
    static void armRebootWatch(Context c, String configSummary) {
        boolean traceActive = configSummary != null && configSummary.contains("kgslTrace=on");
        armRebootWatch(c, configSummary, traceActive);
    }

    static void armRebootWatch(Context c, String configSummary, boolean traceActive) {
        if (c == null || CompatConfig.liveDisableAllLogging) {
            return;
        }
        repairDamagedLogs(c);
        File run = Guest.runDir(c);
        run.mkdirs();
        String[] targets = traceActive
                ? new String[] {CompatConfig.TRACE_FILE, "serial.txt", "qemu-stderr.txt", "app.txt"}
                : new String[] {"serial.txt", "qemu-stderr.txt", "app.txt"};
        for (String name : targets) {
            File f = new File(run, name);
            if (!f.exists() || "app.txt".equals(name)) {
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

    /** Metadata about a hard-reboot log archive preserved on app startup. */
    static final class RebootArchive {
        final File dir;
        final String name;
        final String started;
        final String config;
        final int copied;

        RebootArchive(File dir, String name, String started, String config, int copied) {
            this.dir = dir;
            this.name = name;
            this.started = started == null ? "" : started;
            this.config = config == null ? "" : config;
            this.copied = copied;
        }
    }

    /**
     * Called once on app startup (AsoftApp.onCreate): if reboot-watch.txt is still present, the device
     * rebooted or the process died hard while QEMU was running. Immediately archives all surviving run
     * logs into a permanent timestamped folder under files/log/reboot-<timestamp>/ so subsequent boots
     * never overwrite them, and returns the archive metadata for AppExit crash reporting.
     */
    static RebootArchive archiveRebootLogsIfDirty(Context c) {
        if (c == null || CompatConfig.liveDisableAllLogging) {
            return null;
        }
        File run = Guest.runDir(c);
        File watch = new File(run, REBOOT_WATCH_FILE);
        if (!watch.isFile()) {
            return null;
        }
        String started = "";
        String config = "";
        try {
            String watchText = RunLogs.tail(watch, 16_384, StandardCharsets.UTF_8);
            for (String line : watchText.split("\r?\n")) {
                if (line.startsWith("started=")) {
                    started = line.substring("started=".length()).trim();
                } else if (line.startsWith("config=")) {
                    config = line.substring("config=".length()).trim();
                }
            }
        } catch (Throwable ignored) {
            // best effort metadata extraction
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
                if (tail.startsWith("[Damaged log:")) {
                    continue; // do not archive dead zero-content F2FS placeholders
                }
                File out = new File(dest, name);
                try (FileOutputStream fos = new FileOutputStream(out, false)) {
                    fos.write(tail.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                    fos.getFD().sync();
                }
                copied++;
            } catch (IOException ignored) {
                // continue archiving the remaining files
            }
        }
        if (copied == 0) {
            dest.delete();
        } else {
            fsyncDir(dest);
        }
        watch.delete();
        fsyncDir(run);
        pruneOldRebootArchives(logRoot);
        if (copied > 0) {
            note(c, "reboot-archive: preserved " + copied + " log file(s) in " + dest.getName());
        }
        return new RebootArchive(copied > 0 ? dest : null, dest.getName(), started, config, copied);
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

    private static volatile int flushGen = 0;
    private static volatile Thread flushThread;

    /**
     * Lightweight 2-second background F2FS fsync flusher for serial.txt, qemu-stderr.txt, and kgsl-trace.txt.
     * Only calls fsync when a file's length/mtime actually changed, preventing 42 KB zero-filled NUL extents
     * on a sudden hard reboot with virtually zero runtime overhead.
     */
    static synchronized void startPeriodicFlush(Context c, int qemuPid) {
        if (c == null || qemuPid <= 0 || CompatConfig.liveDisableAllLogging || !CompatConfig.load(c).keepCrashLogs) {
            stopPeriodicFlush();
            return;
        }
        stopPeriodicFlush();
        final int myGen = ++flushGen;
        final Context app = c.getApplicationContext();
        final String[] names = {"serial.txt", "qemu-stderr.txt", CompatConfig.TRACE_FILE};
        Thread t = new Thread(() -> {
            long[] lastLen = new long[names.length];
            long[] lastMod = new long[names.length];
            File run = Guest.runDir(app);
            while (flushGen == myGen && Render.alive(qemuPid) && !CompatConfig.liveDisableAllLogging) {
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException e) {
                    return;
                }
                if (flushGen != myGen || CompatConfig.liveDisableAllLogging) {
                    return;
                }
                for (int i = 0; i < names.length; i++) {
                    File f = new File(run, names[i]);
                    if (!f.isFile()) {
                        continue;
                    }
                    long len = f.length();
                    long mod = f.lastModified();
                    if (len > 0 && (len != lastLen[i] || mod != lastMod[i])) {
                        lastLen[i] = len;
                        lastMod[i] = mod;
                        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw")) {
                            raf.getFD().sync();
                        } catch (IOException ignored) {
                            // best effort
                        }
                    }
                }
            }
        }, "f2fs-log-flush");
        t.setDaemon(true);
        flushThread = t;
        t.start();
    }

    static synchronized void stopPeriodicFlush() {
        flushGen++;
        Thread t = flushThread;
        flushThread = null;
        if (t != null) {
            t.interrupt();
        }
    }
}
