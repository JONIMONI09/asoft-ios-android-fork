package com.asoft.ios;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The logs of the system that runs, for the Logs screen at any time, not only after a failure: the guest's
 * serial console, QEMU's stderr (the native-EL0 engine's own lines), QEMU's guest-error log, the command line,
 * the boot before this one, and the setup's kept slices. Logs reads them while they are still being written;
 * a file longer than {@link #VIEW_BYTES} is shown from its end, which is the part that names a stall.
 */
final class RunLogs {
    /** What the viewer shows of one file: its end (the whole log is never cut). */
    static final int VIEW_BYTES = 300_000;
    /** What Share as a file sends: more than the viewer, for a chat's or a paste site's limit. */
    static final int SHARE_BYTES = 2_000_000;

    static final class Item {
        final String key, title, meta;
        final File file;
        final Charset charset;
        final boolean live;

        Item(String key, String title, String meta, File file, Charset charset, boolean live) {
            this.key = key;
            this.title = title;
            this.meta = meta;
            this.file = file;
            this.charset = charset;
            this.live = live;
        }

        long length() {
            return file.length();
        }
    }

    private static final Charset LATIN1 = StandardCharsets.ISO_8859_1;

    private RunLogs() {}

    /** Every log that is there now, the running system's first; empty files are left out. */
    static List<Item> all(Context c) {
        File run = Guest.runDir(c), log = AppLog.dir(c);
        List<Item> out = new ArrayList<>();
        item(out, "console", "iOS console", "The guest's serial console: launchd, migrators, AMFI, panics",
                new File(run, "serial.txt"), LATIN1, true);
        item(out, "stderr", "QEMU stderr", "The engine: el-sample stats, native-EL0 TLB invalidations, stub waits",
                new File(run, "qemu-stderr.txt"), LATIN1, true);
        item(out, "qemu", "QEMU guest errors", "-d guest_errors,unimp: what TCG could not do",
                new File(run, "qemu.log"), LATIN1, true);
        item(out, "cmdline", "QEMU command line", "This run's QEMU arguments", new File(run, "cmdline.txt"),
                StandardCharsets.UTF_8, true);
        item(out, "kgsl-trace", "KGSL & Vulkan shim trace", "Sync-written Vulkan host imports and KGSL ioctls",
                new File(run, CompatConfig.TRACE_FILE), LATIN1, true);
        item(out, "app-log", "App log (app.txt)", "App decisions, GPU compat flags, starts, saves, and reboot archive events",
                new File(run, "app.txt"), StandardCharsets.UTF_8, true);
        item(out, "boot-diag", "Boot & stall diagnostics", "App version, files/permissions, QEMU thread state, optional WADB check",
                new File(run, BootDiagnostics.FILE_NAME), StandardCharsets.UTF_8, true);
        // Preserved hard-reboot archives (newest first, never overwritten by the next boot)
        File[] reboots = log.listFiles(f -> f.isDirectory() && f.getName().startsWith(AppLog.REBOOT_DIR_PREFIX));
        if (reboots != null && reboots.length > 0) {
            Arrays.sort(reboots, (a, b) -> b.getName().compareTo(a.getName()));
            for (File rd : reboots) {
                String stamp = rd.getName().substring(AppLog.REBOOT_DIR_PREFIX.length());
                File[] files = rd.listFiles();
                if (files == null) continue;
                Arrays.sort(files, Comparator.comparing(File::getName));
                for (File f : files) {
                    if (f.isFile() && f.length() > 0) {
                        item(out, "reboot:" + stamp + ":" + f.getName(),
                                "Reboot " + stamp + ": " + f.getName(),
                                "Auto-archived after hard reboot (F2FS-synced)",
                                f, LATIN1, false);
                    }
                }
            }
        }
        item(out, "engine", "Engine test log", "What the engine test measured (el0bench.log)",
                new File(c.getExternalFilesDir(null), EngineService.LOG), StandardCharsets.UTF_8, false);
        item(out, "last-console", "Previous run: console", "The end of the boot before this one",
                new File(log, "last-serial.txt"), LATIN1, false);
        item(out, "last-stderr", "Previous run: QEMU stderr", "The end of the boot before this one",
                new File(log, "last-qemu-stderr.txt"), LATIN1, false);
        item(out, "last-kgsl-trace", "Previous run: KGSL/Vulkan trace", "The end of the shim trace before this boot",
                new File(log, "last-" + CompatConfig.TRACE_FILE), LATIN1, false);
        item(out, "last-boot-diag", "Previous run: boot diagnostics", "Boot & stall diagnostics from the previous run",
                new File(log, "last-" + BootDiagnostics.FILE_NAME), StandardCharsets.UTF_8, false);
        // the setup's kept evidence: the console and QEMU's stderr around the first no-answer and pid jump,
        // and the lasts of a stall (PhoneSetup26.stalled, SetupTick)
        File[] kept = new File(PhoneSetup26.work(c), "phone/logs").listFiles();
        if (kept != null) {
            Arrays.sort(kept, Comparator.comparingLong(File::lastModified).reversed()
                    .thenComparing(File::getName));
            for (File f : kept) {
                if (f.isFile() && f.getName().endsWith(".txt")) {
                    item(out, "setup:" + f.getName(), "Setup: " + f.getName(), "Kept around a stall or a pid jump", f, LATIN1, false);
                }
            }
        }
        return out;
    }

    private static void item(List<Item> out, String key, String title, String meta, File f, Charset cs, boolean live) {
        if (f.isFile() && f.length() > 0) {
            out.add(new Item(key, title, meta, f, cs, live));
        }
    }

    /** The item with @key, or null: a key comes from this list, never from a path. */
    static Item find(Context c, String key) {
        for (Item i : all(c)) {
            if (i.key.equals(key)) {
                return i;
            }
        }
        return null;
    }

    /**
     * The last @maxBytes of @f in @cs, its first partial line dropped; a file that fits is all there. On a file
     * being written the reader can catch a half line at the end: the next Refresh has the rest.
     * Automatically strips F2FS zero-filled (NUL) blocks left by hard reboots so surviving text is recovered.
     */
    static String tail(File f, int maxBytes, Charset cs) {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long len = in.length(), from = Math.max(0, len - maxBytes);
            byte[] b = new byte[(int) (len - from)];
            in.seek(from);
            in.readFully(b);
            String s = new String(b, cs);
            int nl = from > 0 ? s.indexOf('\n') : -1;
            String slice = nl >= 0 ? s.substring(nl + 1) : s;
            return sanitizeAndRecover(slice, len);
        } catch (IOException e) {
            return "(" + f.getName() + " could not be read: " + e.getMessage() + ")";
        }
    }

    /**
     * Recovers readable text from logs partially or wholly zero-filled (0x00 NUL bytes) by F2FS
     * crash recovery after a hard kernel freeze / SoC watchdog reboot.
     */
    static String sanitizeAndRecover(String raw, long fileBytes) {
        if (raw == null || raw.isEmpty()) {
            return raw == null ? "" : raw;
        }
        int nulCount = 0;
        for (int i = 0; i < raw.length(); i++) {
            if (raw.charAt(i) == '\0') {
                nulCount++;
            }
        }
        if (nulCount == 0) {
            return raw;
        }
        StringBuilder clean = new StringBuilder(Math.max(0, raw.length() - nulCount));
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\0') {
                continue;
            }
            if (ch == '\n' || ch == '\r' || ch == '\t' || ch >= 0x20) {
                clean.append(ch);
            }
        }
        String recovered = clean.toString().trim();
        if (recovered.isEmpty()) {
            return "[Damaged log: " + size(Math.max(fileBytes, raw.length()))
                    + " of zero-filled (NUL) bytes — F2FS rolled back unwritten blocks during a hard reboot.\n"
                    + "Keep 'Safety: Keep & auto-archive crash/reboot logs' (and 'Crash-safe O_SYNC logging' during crash tests) "
                    + "ON in Settings > iOS 26 GPU compatibility (#92) so future logs survive reboots.]";
        }
        return "[Recovered log: stripped " + size(nulCount)
                + " of zero-filled (NUL) F2FS blocks from a hard reboot — showing surviving readable text below]\n\n"
                + recovered;
    }

    /** Fast check: returns true if the start or end (up to 64 KB each) of @f contains 0x00 NUL bytes. */
    static boolean hasNulBytes(File f) {
        if (f == null || !f.isFile() || f.length() <= 0) {
            return false;
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            int chunk = (int) Math.min(len, 65_536L);
            byte[] buf = new byte[chunk];
            raf.seek(0);
            raf.readFully(buf);
            for (byte b : buf) {
                if (b == 0) {
                    return true;
                }
            }
            if (len > chunk) {
                raf.seek(len - chunk);
                raf.readFully(buf);
                for (byte b : buf) {
                    if (b == 0) {
                        return true;
                    }
                }
            }
        } catch (IOException ignored) {
            // unreadable
        }
        return false;
    }

    /**
     * Self-heals a single F2FS NUL-damaged log file:
     * - If readable text survived, rewrites the file cleanly with ONLY the surviving text (0 NUL bytes) + fsync.
     * - If 100% NUL-filled (no readable text), replaces it with a fresh empty file + fsync so new logs write cleanly.
     * Returns true if the file was damaged and repaired/reset.
     */
    static boolean repairFileIfDamaged(File f) {
        if (!hasNulBytes(f)) {
            return false;
        }
        try {
            long len = f.length();
            int maxRead = (int) Math.min(len, 512_000L);
            byte[] rawBytes = new byte[maxRead];
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                raf.seek(Math.max(0L, len - maxRead));
                raf.readFully(rawBytes);
            }
            StringBuilder clean = new StringBuilder();
            for (byte b : rawBytes) {
                int ch = b & 0xff;
                if (ch == 0) {
                    continue;
                }
                if (ch == '\n' || ch == '\r' || ch == '\t' || ch >= 0x20) {
                    clean.append((char) ch);
                }
            }
            String recovered = clean.toString().trim();
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false)) {
                if (!recovered.isEmpty()) {
                    fos.write((recovered + "\n").getBytes(StandardCharsets.ISO_8859_1));
                }
                fos.flush();
                fos.getFD().sync();
            }
            AppLog.fsyncDir(f.getParentFile());
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    static String size(long b) {
        return b >= 1_000_000 ? String.format(Locale.ROOT, "%.1f MB", b / 1e6)
                : String.format(Locale.ROOT, "%d KB", Math.max(1, b / 1000));
    }
}
