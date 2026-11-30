package com.asoft.ios;

import android.content.Context;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Single authoritative registry of every static log file produced by ASoftware iOS.
 * Eliminates duplicated hardcoded log lists across RunLogs, LiveTerminalDialog, AppLog.repairDamagedLogs,
 * and LogHtmlExporter. Dynamic archives (reboot-* bundles, setup/phone/logs/*.txt, CrashReport records,
 * and GPU Check reports) are discovered alongside this catalog.
 */
final class LogCatalog {
    enum Location {
        RUN_DIR,
        EXTERNAL_LOG_DIR,
        EXTERNAL_ROOT
    }

    enum Gate {
        NONE,
        KGSL_TRACE,
        QEMU_LOG
    }

    static final class Spec {
        final String key;
        final String title;
        final String category;
        final String meta;
        final Location location;
        final String fileName;
        final String fallbackInLogDir; // optional fallback filename inside AppLog.dir(c)
        final Charset charset;
        final boolean live;
        final boolean repairable;
        final Gate gate;

        Spec(String key, String title, String category, String meta, Location location, String fileName,
             String fallbackInLogDir, Charset charset, boolean live, boolean repairable, Gate gate) {
            this.key = key;
            this.title = title;
            this.category = category;
            this.meta = meta;
            this.location = location;
            this.fileName = fileName;
            this.fallbackInLogDir = fallbackInLogDir;
            this.charset = charset;
            this.live = live;
            this.repairable = repairable;
            this.gate = gate;
        }
    }

    private static final Charset LATIN1 = StandardCharsets.ISO_8859_1;
    private static final Charset UTF8 = StandardCharsets.UTF_8;

    private static final List<Spec> SPECS;

    static {
        List<Spec> s = new ArrayList<>();
        s.add(new Spec("console", "iOS console (serial.txt)", "System",
                "The guest's serial console: launchd, migrators, AMFI, panics",
                Location.RUN_DIR, "serial.txt", "last-serial.txt", LATIN1, true, true, Gate.NONE));
        s.add(new Spec("app-log", "App log (app.txt)", "System",
                "App decisions, GPU compat flags, starts, saves, and reboot archive events",
                Location.RUN_DIR, "app.txt", "app.txt", UTF8, true, true, Gate.NONE));
        s.add(new Spec("stderr", "QEMU stderr (qemu-stderr.txt)", "System",
                "The engine: el-sample stats, native-EL0 TLB invalidations, stub waits",
                Location.RUN_DIR, "qemu-stderr.txt", "last-qemu-stderr.txt", LATIN1, true, true, Gate.NONE));
        s.add(new Spec("qemu", "QEMU guest errors (qemu.log)", "System",
                "-d guest_errors,unimp: what TCG could not do",
                Location.RUN_DIR, "qemu.log", null, LATIN1, true, true, Gate.QEMU_LOG));
        s.add(new Spec("cmdline", "QEMU command line (cmdline.txt)", "System",
                "This run's QEMU arguments",
                Location.RUN_DIR, "cmdline.txt", null, UTF8, true, true, Gate.NONE));
        s.add(new Spec("kgsl-trace", "KGSL & Vulkan shim trace (kgsl-trace.txt)", "GPU",
                "Sync-written Vulkan host imports and KGSL ioctls",
                Location.RUN_DIR, CompatConfig.TRACE_FILE, "last-" + CompatConfig.TRACE_FILE, LATIN1, true, true, Gate.KGSL_TRACE));
        s.add(new Spec("kgsl-trace-prev", "KGSL trace rotated slice (kgsl-trace.txt.prev)", "GPU",
                "Previous 2 MiB rotated slice of the KGSL/Vulkan shim trace",
                Location.RUN_DIR, CompatConfig.TRACE_FILE + ".prev", null, LATIN1, false, true, Gate.KGSL_TRACE));
        s.add(new Spec("boot-diag", "Boot & stall diagnostics (boot-diag.txt)", "System",
                "App version, files/permissions, QEMU thread state, optional WADB check",
                Location.RUN_DIR, BootDiagnostics.FILE_NAME, "last-" + BootDiagnostics.FILE_NAME, UTF8, true, true, Gate.NONE));
        s.add(new Spec("ui-freeze", "UI Freeze / ANR watchdog (last-ui-freeze.txt)", "Crash Record",
                "Main-thread stall stack & thread snapshot captured by FreezeWatchdog",
                Location.RUN_DIR, FreezeWatchdog.FILE_NAME, null, UTF8, false, true, Gate.NONE));
        s.add(new Spec("last-app-crash", "Last App Crash (last-app-crash.txt)", "Crash Record",
                "Uncaught Java exception captured by global CrashHandler",
                Location.RUN_DIR, CrashHandler.CRASH_FILE, null, UTF8, false, true, Gate.NONE));
        s.add(new Spec("touch-log", "Touch diagnostics (touch.txt)", "Input",
                "Optional touchlog capture from ScreenActivity",
                Location.RUN_DIR, "touch.txt", null, UTF8, true, true, Gate.NONE));
        s.add(new Spec("engine", "Engine test log (el0bench.log)", "System",
                "What the engine test measured (el0bench.log)",
                Location.EXTERNAL_ROOT, EngineService.LOG, null, UTF8, false, false, Gate.NONE));
        s.add(new Spec("last-console", "Previous run: iOS console", "Previous Run",
                "The end of the boot before this one",
                Location.EXTERNAL_LOG_DIR, "last-serial.txt", null, LATIN1, false, false, Gate.NONE));
        s.add(new Spec("last-stderr", "Previous run: QEMU stderr", "Previous Run",
                "The end of the boot before this one",
                Location.EXTERNAL_LOG_DIR, "last-qemu-stderr.txt", null, LATIN1, false, false, Gate.NONE));
        s.add(new Spec("last-kgsl-trace", "Previous run: KGSL/Vulkan trace", "Previous Run",
                "The end of the shim trace before this boot",
                Location.EXTERNAL_LOG_DIR, "last-" + CompatConfig.TRACE_FILE, null, LATIN1, false, false, Gate.NONE));
        s.add(new Spec("last-boot-diag", "Previous run: boot diagnostics", "Previous Run",
                "Boot & stall diagnostics from the previous run",
                Location.EXTERNAL_LOG_DIR, "last-" + BootDiagnostics.FILE_NAME, null, UTF8, false, false, Gate.NONE));
        SPECS = Collections.unmodifiableList(s);
    }

    private LogCatalog() {}

    static List<Spec> specs() {
        return SPECS;
    }

    static File resolveFile(Context c, Spec s) {
        switch (s.location) {
            case RUN_DIR:
                return new File(Guest.runDir(c), s.fileName);
            case EXTERNAL_LOG_DIR:
                return new File(AppLog.dir(c), s.fileName);
            case EXTERNAL_ROOT:
            default:
                return new File(c.getExternalFilesDir(null), s.fileName);
        }
    }

    static File resolveFallback(Context c, Spec s) {
        return s.fallbackInLogDir != null ? new File(AppLog.dir(c), s.fallbackInLogDir) : null;
    }

    /** Returns every active log file that should be checked and self-healed if F2FS zero-filled it. */
    static List<File> repairableFiles(Context c) {
        List<File> out = new ArrayList<>();
        for (Spec s : SPECS) {
            if (s.repairable) {
                out.add(resolveFile(c, s));
            }
        }
        // Also repair the external app.txt mirror in files/log/app.txt
        out.add(new File(AppLog.dir(c), "app.txt"));
        return out;
    }

    /** Returns a clear explanation when a log is disabled by settings, or null when enabled. */
    static String disabledNotice(Spec s, CompatConfig.Config compat, PerfConfig perf) {
        if (s.gate == Gate.KGSL_TRACE && compat != null && !compat.kgslTrace) {
            return "[Disabled by setting]\nKGSL crash trace is turned OFF in Settings > iOS 26 GPU compatibility (#92) for maximum performance.\nEnable it there only when diagnosing GPU issues.";
        }
        if (s.gate == Gate.QEMU_LOG && perf != null && perf.disableQemuLog) {
            return "[Disabled by setting]\nQEMU guest_errors log is turned OFF in Advanced performance > Disable QEMU guest_errors log (-d off).\nTurn that switch OFF there and restart iOS to record qemu.log.";
        }
        return null;
    }

    /** Category label for a RunLogs item key (used by LogHtmlExporter). */
    static String categoryForKey(String key) {
        if (key == null) return "System";
        if (key.startsWith("reboot:")) return "Reboot Archive";
        if (key.startsWith("setup:")) return "Setup";
        for (Spec s : SPECS) {
            if (s.key.equals(key)) {
                return s.category;
            }
        }
        return key.startsWith("last-") ? "Previous Run" : "System";
    }
}
