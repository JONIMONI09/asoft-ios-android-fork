package com.asoft.ios;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Logs: what the app kept when something went wrong (CrashReport's records, newest first: when, what, the cause
 * in a line), the app's own log, the logs of the system that runs now (RunLogs: the guest's console, QEMU's
 * stderr, the setup's kept slices) and the last GPU check's report. A tap opens one (this screen again, with
 * EXTRA_ITEM) with its text, scrubbed as it would be sent, and Share, Report on GitHub and, for a record, Delete.
 * Reached from the home screen's Settings and from Set up, which shows its Logs button even on a fresh app.
 * The home screen's style: rounded groups of rows on black.
 */
public class LogsActivity extends Activity {
    /** Which log to show: RECORD + its id, APP_LOG, GPU, MANAGE, or RUN + a key of RunLogs; none: the list. */
    static final String EXTRA_ITEM = "item";
    static final String RECORD = "record:", APP_LOG = "applog", GPU = "gpucheck", RUN = "run:", MANAGE = "manage";

    private static final int BG = Color.BLACK, LINE = 0xff26262a, TEXT = 0xfff5f5f7, DIM = 0xff8e8e93, FAINT = 0xff636366,
            LINK = 0xff6cb2ff, RED = 0xffff5a50;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    /** The part of the app's log Logs shows and shares: its end (the log is never cut). */
    private static final int APP_LOG_BYTES = 150_000;

    private LinearLayout box;
    private String item;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(LinearLayout to, String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        to.addView(t);
        return t;
    }

    private TextView link(LinearLayout to, String s, int color, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15);
        t.setTextColor(color);
        t.setPadding(dp(14), dp(10), dp(10), dp(10));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28ffffff), null, round(Color.WHITE, 14)));
        t.setOnClickListener(l);
        to.addView(t);
        return t;
    }

    /** A rounded group of rows, as the home screen's Settings. */
    private LinearLayout group(int topDp) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable s = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xff19191c, 0xff111113});
        s.setCornerRadius(dp(22));
        s.setStroke(Math.max(1, dp(0.75f)), LINE);
        g.setBackground(s);
        g.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topDp);
        box.addView(g, lp);
        return g;
    }

    /** A row: @title over @sub (none when empty), @value on the right; a hairline above all but the first. */
    private void row(LinearLayout group, String title, String sub, String value, View.OnClickListener l) {
        if (group.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(LINE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
            lp.leftMargin = dp(18);
            group.addView(line, lp);
        }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(18), dp(12), dp(16), dp(12));
        r.setMinimumHeight(dp(54));
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        r.setBackgroundResource(tv.resourceId);
        r.setOnClickListener(l);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        text(col, title, 15.5f, TEXT);
        if (!sub.isEmpty()) {
            TextView s = text(col, sub, 13, DIM);
            s.setMaxLines(2);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            s.setPadding(0, dp(3), 0, 0);
        }
        if (!value.isEmpty()) {
            TextView v = text(r, value, 14, DIM);
            v.setPadding(dp(12), 0, 0, 0);
        }
        TextView chevron = text(r, "›", 19, FAINT);
        chevron.setPadding(dp(8), 0, 0, dp(2));
        group.addView(r);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        DevNight.apply(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFitsSystemWindows(true);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(20), dp(16), dp(28));
        scroll.addView(box);
        setContentView(scroll);
        item = getIntent().getStringExtra(EXTRA_ITEM);
        if (MANAGE.equals(item)) {
            showManageLogging();
        } else if (item != null) {
            showItem();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (item == null) {
            showList();         // a log opened from here may have been deleted meanwhile
        } else if (MANAGE.equals(item)) {
            showManageLogging();
        }
    }

    private void title(String s) {
        TextView t = text(box, s, 25, TEXT);
        t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
    }

    private void open(String what) {
        startActivity(new Intent(this, LogsActivity.class).putExtra(EXTRA_ITEM, what));
    }

    // -- the list

    private static String canonicalKey(File f) {
        if (f == null) {
            return "";
        }
        try {
            return f.getCanonicalPath();
        } catch (Exception ignored) {
            return f.getAbsolutePath();
        }
    }

    private static boolean isArchiveItem(RunLogs.Item it) {
        return it.key.startsWith("reboot:") || it.key.startsWith("last-") || it.key.startsWith("setup:");
    }

    private android.widget.Switch switchRow(LinearLayout group, String title, String sub, boolean checked, boolean enabled,
                           android.widget.CompoundButton.OnCheckedChangeListener listener) {
        if (group.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(LINE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
            lp.leftMargin = dp(18);
            group.addView(line, lp);
        }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(18), dp(12), dp(14), dp(12));
        r.setMinimumHeight(dp(56));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, dp(10), 0);
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        text(col, title, 15.5f, enabled ? TEXT : 0xff98989f);
        if (!sub.isEmpty()) {
            TextView s = text(col, sub, 13, enabled ? DIM : 0xff787880);
            s.setMaxLines(2);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            s.setPadding(0, dp(3), 0, 0);
        }
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(checked);
        sw.setEnabled(enabled);
        sw.setMinHeight(dp(44));
        if (enabled && listener != null) {
            sw.setOnCheckedChangeListener(listener);
        }
        r.addView(sw, new LinearLayout.LayoutParams(-2, -2));
        group.addView(r);
        return sw;
    }

    private void showManageLogging() {
        box.removeAllViews();
        title("Extra logging & tools");
        TextView sub = text(box, "Choose exactly what gets recorded, export an offline HTML Diagnostic Dossier, "
                + "run a health check, or delete stored logs.", 13.5f, DIM);
        sub.setPadding(0, dp(6), 0, dp(4));

        CompatConfig.Config compat = CompatConfig.load(this);
        PerfConfig perf = PerfConfig.load(this);
        boolean loggingOff = compat.disableAllLogging;

        if (loggingOff) {
            TextView offBanner = new TextView(this);
            offBanner.setText("Master logging is turned OFF. Turn on \"Enable logging\" below to re-activate individual diagnostic switches.");
            offBanner.setTextSize(13);
            offBanner.setTypeface(MEDIUM);
            offBanner.setTextColor(0xffffe0a3);
            offBanner.setPadding(dp(14), dp(11), dp(14), dp(11));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xff2a2010);
            bg.setCornerRadius(dp(14));
            bg.setStroke(Math.max(1, dp(0.75f)), 0xff6e4e18);
            offBanner.setBackground(bg);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
            blp.topMargin = dp(12);
            box.addView(offBanner, blp);
        }

        // Master switch at top of submenu too for convenience
        TextView mHead = text(box, "Master control", 13, DIM);
        mHead.setTypeface(MEDIUM);
        mHead.setPadding(dp(18), dp(18), dp(18), dp(8));
        LinearLayout masterGroup = group(0);
        final android.widget.Switch swMaster = switchRow(masterGroup, "Enable logging",
                loggingOff ? "All runtime logs, Live Terminal & crash checks are OFF"
                        : "Turn OFF to silence all logs, crash checks & Live Terminal",
                !loggingOff, true, (btn, isChecked) -> {
                    CompatConfig.setAllLoggingDisabled(this, !isChecked);
                    Toast.makeText(this, isChecked
                            ? "Logging enabled"
                            : "All logging turned OFF", Toast.LENGTH_SHORT).show();
                    showManageLogging();
                });

        // Card 1: Unified list of every logged source in the app
        TextView wHead = text(box, "What is logged", 13, DIM);
        wHead.setTypeface(MEDIUM);
        wHead.setPadding(dp(18), dp(22), dp(18), dp(8));
        LinearLayout whatGroup = group(0);
        final android.widget.Switch swKeepCrash = switchRow(whatGroup, "Keep & auto-archive crash logs",
                "F2FS-safe log flush & automatic reboot log archiving",
                !loggingOff && compat.keepCrashLogs, !loggingOff, (btn, isChecked) -> {
                    CompatConfig.Config c2 = CompatConfig.load(this).copy();
                    c2.keepCrashLogs = isChecked;
                    CompatConfig.save(this, c2);
                });
        final android.widget.Switch swQemuLog = switchRow(whatGroup, "QEMU debug log",
                "Records QEMU guest errors & unimplemented ops to qemu.log (next start)",
                !loggingOff && !perf.disableQemuLog, !loggingOff, (btn, isChecked) -> {
                    PerfConfig p2 = PerfConfig.load(this);
                    p2.disableQemuLog = !isChecked;
                    PerfConfig.save(this, p2);
                });
        final android.widget.Switch swTapTiming = switchRow(whatGroup, "Tap & swipe latency logging",
                "Logs tap-to-frame response times & swipe FPS into app.txt (live)",
                !loggingOff && perf.logInteractionTiming, !loggingOff, (btn, isChecked) -> {
                    PerfConfig p2 = PerfConfig.load(this);
                    p2.logInteractionTiming = isChecked;
                    PerfConfig.save(this, p2);
                });
        final android.widget.Switch swKgslTrace = switchRow(whatGroup, "KGSL GPU crash trace",
                "Logs Vulkan host imports & KGSL ioctls to kgsl-trace.txt (next start)",
                !loggingOff && compat.kgslTrace, !loggingOff, (btn, isChecked) -> {
                    CompatConfig.Config c2 = CompatConfig.load(this).copy();
                    c2.kgslTrace = isChecked;
                    CompatConfig.save(this, c2);
                });
        final android.widget.Switch swSyncLog = switchRow(whatGroup, "Crash-safe O_SYNC logging",
                "Flushes logs directly to storage so lines survive a hard reboot",
                !loggingOff && compat.syncLogging, !loggingOff, (btn, isChecked) -> {
                    CompatConfig.Config c2 = CompatConfig.load(this).copy();
                    c2.syncLogging = isChecked;
                    CompatConfig.save(this, c2);
                });
        final android.widget.Switch swVerbose = switchRow(whatGroup, "Verbose engine memory logs",
                "Detailed reims vGPU & metal2vulkan memory logs (large files)",
                !loggingOff && compat.verboseEngineLogs, !loggingOff, (btn, isChecked) -> {
                    CompatConfig.Config c2 = CompatConfig.load(this).copy();
                    c2.verboseEngineLogs = isChecked;
                    CompatConfig.save(this, c2);
                });

        TextView saveBtn = new TextView(this);
        saveBtn.setText("Save settings");
        saveBtn.setTextSize(14.5f);
        saveBtn.setTypeface(Typeface.DEFAULT_BOLD);
        saveBtn.setTextColor(0xffffffff);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable saveBg = new GradientDrawable();
        saveBg.setColor(0xff0a84ff);
        saveBg.setCornerRadius(dp(14));
        saveBtn.setBackground(saveBg);
        saveBtn.setOnClickListener(v -> {
            CompatConfig.Config c2 = CompatConfig.load(this).copy();
            c2.disableAllLogging = !swMaster.isChecked();
            if (!c2.disableAllLogging) {
                c2.keepCrashLogs = swKeepCrash.isChecked();
                c2.kgslTrace = swKgslTrace.isChecked();
                c2.syncLogging = swSyncLog.isChecked();
                c2.verboseEngineLogs = swVerbose.isChecked();
            }
            CompatConfig.save(this, c2);
            PerfConfig p2 = PerfConfig.load(this);
            if (!c2.disableAllLogging) {
                p2.disableQemuLog = !swQemuLog.isChecked();
                p2.logInteractionTiming = swTapTiming.isChecked();
            }
            PerfConfig.save(this, p2);
            SettingsStore.saveAll(this);
            Toast.makeText(this, "Settings saved & fsynced (preserved across updates & hard reboots)", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(-1, -2);
        sblp.topMargin = dp(12);
        box.addView(saveBtn, sblp);

        // Card 2: Tools & Maintenance (no "(HTML)" clutter in titles)
        TextView tHead = text(box, "Tools & maintenance", 13, DIM);
        tHead.setTypeface(MEDIUM);
        tHead.setPadding(dp(18), dp(22), dp(18), dp(8));
        LinearLayout toolsGroup = group(0);
        row(toolsGroup, "Diagnostic Dossier",
                "Exports an interactive offline HTML report to Downloads with search, timeline & charts",
                "Export", v -> confirmHtmlExport());
        row(toolsGroup, "Health check & repair logs",
                "Scans active logs & reboot archives for F2FS NUL corruption or dead placeholders",
                "Check", v -> repairLogsNow());
        row(toolsGroup, "Delete all logs",
                "Permanently removes all runtime logs, crash records, previous runs & reboot archives",
                "Delete", v -> confirmDeleteAllLogs());
    }

    private void showList() {
        new Thread(() -> {
            List<CrashReport.Record> recs = new ArrayList<>();
            for (File f : CrashReport.files(this)) {
                CrashReport.Record r = CrashReport.parse(f, false);
                if (r != null) {
                    recs.add(r);
                }
            }
            Set<String> unseen = CrashReport.unseen(this);
            File appLogFile = new File(Guest.runDir(this), "app.txt");
            long appLog = appLogFile.length();
            GpuCheck.Result gpu = GpuCheck.dir(this).isDirectory() ? GpuCheck.last(this) : null;
            List<RunLogs.Item> running = RunLogs.all(this);
            boolean loggingOff = CompatConfig.isAllLoggingDisabled(this);
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    list(recs, unseen, appLogFile, appLog, gpu, running, loggingOff);
                }
            });
        }, "logs-list").start();
    }

    private void list(List<CrashReport.Record> recs, Set<String> unseen, File appLogFile, long appLog,
                      GpuCheck.Result gpu, List<RunLogs.Item> running, boolean loggingOff) {
        box.removeAllViews();
        title("Logs");
        TextView sub = text(box, "Manage logging, inspect live iOS/QEMU/App logs, or search archived logs by date. "
                + "Nothing is sent automatically.", 13.5f, DIM);
        sub.setPadding(0, dp(6), 0, dp(4));

        if (loggingOff) {
            TextView offBanner = new TextView(this);
            offBanner.setText("Logging is turned OFF — no live streams, crash records, or background log checks are active.");
            offBanner.setTextSize(13);
            offBanner.setTypeface(MEDIUM);
            offBanner.setTextColor(0xffffe0a3);
            offBanner.setPadding(dp(14), dp(11), dp(14), dp(11));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xff2a2010);
            bg.setCornerRadius(dp(14));
            bg.setStroke(Math.max(1, dp(0.75f)), 0xff6e4e18);
            offBanner.setBackground(bg);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
            blp.topMargin = dp(12);
            box.addView(offBanner, blp);
        }

        // Section 1: Minimalist Manage Logging card (Enable logging + Extra logging & tools submenu)
        TextView mh = text(box, "Manage Logging", 13, DIM);
        mh.setTypeface(MEDIUM);
        mh.setPadding(dp(18), dp(18), dp(18), dp(8));
        LinearLayout manageGroup = group(0);
        switchRow(manageGroup, "Enable logging",
                loggingOff ? "Logging is OFF (Live Terminal & crash recording disabled)"
                        : "Records iOS console, QEMU, App log, and crash reports",
                !loggingOff, true, (btn, isChecked) -> {
                    CompatConfig.setAllLoggingDisabled(this, !isChecked);
                    Toast.makeText(this, isChecked
                            ? "Logging enabled (applies immediately; QEMU/serial on next start)"
                            : "All logging turned OFF (Live Terminal & crash recording disabled)",
                            Toast.LENGTH_LONG).show();
                    showList();
                });
        row(manageGroup, "Extra logging & tools",
                "Diagnostic switches, offline HTML dossier, health check & delete all logs",
                "", v -> open(MANAGE));

        if (loggingOff) {
            LinearLayout offCard = group(20);
            LinearLayout pad = new LinearLayout(this);
            pad.setOrientation(LinearLayout.VERTICAL);
            pad.setPadding(dp(18), dp(20), dp(18), dp(20));
            TextView offTitle = text(pad, "Logging is turned off", 17, TEXT);
            offTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            TextView offBody = text(pad,
                    "All log entries and crash records are hidden while logging is disabled.\n"
                            + "Turn \"Enable logging\" back on above (or in Extra logging & tools) to record and view logs.",
                    13.5f, DIM);
            offBody.setPadding(0, dp(6), 0, dp(14));
            TextView turnOn = new TextView(this);
            turnOn.setText("Turn logging ON");
            turnOn.setTextSize(14);
            turnOn.setTypeface(Typeface.DEFAULT_BOLD);
            turnOn.setTextColor(0xff0a84ff);
            turnOn.setGravity(Gravity.CENTER);
            turnOn.setPadding(dp(16), dp(11), dp(16), dp(11));
            GradientDrawable btnBg = new GradientDrawable();
            btnBg.setColor(0x220a84ff);
            btnBg.setCornerRadius(dp(12));
            btnBg.setStroke(Math.max(1, dp(0.75f)), 0x660a84ff);
            turnOn.setBackground(btnBg);
            turnOn.setOnClickListener(v -> {
                CompatConfig.setAllLoggingDisabled(this, false);
                Toast.makeText(this, "Logging enabled", Toast.LENGTH_SHORT).show();
                showList();
            });
            pad.addView(turnOn, new LinearLayout.LayoutParams(-1, -2));
            offCard.addView(pad);
            return;
        }

        // Deduplicate RunLogs by canonical path and separate active vs archived logs
        java.util.Set<String> seenPaths = new java.util.HashSet<>();
        seenPaths.add(canonicalKey(appLogFile)); // app.txt is already shown once under "The app's own logs"
        List<RunLogs.Item> activeLogs = new ArrayList<>();
        List<RunLogs.Item> archivedLogs = new ArrayList<>();
        for (RunLogs.Item it : running) {
            String ck = canonicalKey(it.file);
            if (!ck.isEmpty() && !seenPaths.add(ck)) {
                continue;
            }
            if (isArchiveItem(it)) {
                archivedLogs.add(it);
            } else {
                activeLogs.add(it);
            }
        }

        boolean hasAppLog = appLogFile != null && appLogFile.isFile() && appLog > 0;
        boolean hasGpu = gpu != null && gpu.ran;
        int archiveTotal = archivedLogs.size() + recs.size();
        boolean anyLogsPresent = hasAppLog || hasGpu || !recs.isEmpty() || !activeLogs.isEmpty() || archiveTotal > 0;

        if (!anyLogsPresent) {
            LinearLayout emptyCard = group(20);
            LinearLayout pad = new LinearLayout(this);
            pad.setOrientation(LinearLayout.VERTICAL);
            pad.setPadding(dp(18), dp(20), dp(18), dp(20));
            TextView emptyTitle = text(pad, "No logs available", 17, TEXT);
            emptyTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            TextView emptyBody = text(pad,
                    "There are currently no stored logs, crash records, or archived sessions.\n"
                            + "New logs will appear here automatically while logging is enabled.",
                    13.5f, DIM);
            emptyBody.setPadding(0, dp(6), 0, 0);
            emptyCard.addView(pad);
            return;
        }

        // Section 2: Recent Crash Records (up to 5 on main screen; all searchable in Archive)
        final int maxMainRecs = 5;
        if (!recs.isEmpty()) {
            TextView rh = text(box, "Recent crash records", 13, DIM);
            rh.setTypeface(MEDIUM);
            rh.setPadding(dp(18), dp(24), dp(18), dp(8));
            LinearLayout g = group(0);
            int showCount = Math.min(recs.size(), maxMainRecs);
            for (int i = 0; i < showCount; i++) {
                CrashReport.Record r = recs.get(i);
                String when = MainActivity.nice(r.time);
                String head = (unseen.contains(r.id) ? "● " : "") + r.summary();
                String cause = CrashText.shortCause(r.cause);
                row(g, head, when + (cause.isEmpty() || r.summary().contains(cause) ? "" : "  ·  " + cause), "", v -> open(RECORD + r.id));
            }
        }

        // Section 3: App's own logs (only entries that actually exist on disk — zero ENOENT or duplication)
        if (hasAppLog || hasGpu) {
            TextView h = text(box, "The app's own logs", 13, DIM);
            h.setTypeface(MEDIUM);
            h.setPadding(dp(18), dp(24), dp(18), dp(8));
            LinearLayout g = group(0);
            if (hasAppLog) {
                row(g, "App log", "What the app decided and why: starts, saves, setups",
                        size(appLog), v -> open(APP_LOG));
            }
            if (hasGpu) {
                row(g, "GPU check", gpu.summary, gpu.pass ? "passed" : "not passed", v -> open(GPU));
            }
        }

        // Section 4: Active system logs (current session only, zero duplicates)
        if (!activeLogs.isEmpty()) {
            TextView sh = text(box, "Current session logs", 13, DIM);
            sh.setTypeface(MEDIUM);
            sh.setPadding(dp(18), dp(24), dp(18), dp(8));
            LinearLayout sg = group(0);
            for (RunLogs.Item it : activeLogs) {
                row(sg, it.title, it.meta, RunLogs.size(it.length()), v -> open(RUN + it.key));
            }
        }

        // Section 5: Searchable Log Archive (Reboot archives, Previous runs, Setup slices, and all Crash records)
        if (archiveTotal > 0) {
            TextView ah = text(box, "Archive", 13, DIM);
            ah.setTypeface(MEDIUM);
            ah.setPadding(dp(18), dp(24), dp(18), dp(8));
            LinearLayout ag = group(0);
            row(ag, "Log Archive (search by date)",
                    "Previous runs, hard-reboot bundles, setup slices & crash history",
                    archiveTotal + (archiveTotal == 1 ? " item" : " items"),
                    v -> showArchiveDialog(archivedLogs, recs));
        }
    }

    private void confirmDeleteAllLogs() {
        new AlertDialog.Builder(this)
                .setTitle("Delete all logs?")
                .setMessage("This permanently removes all runtime logs, crash records, previous-run logs, setup slices, and reboot archives.")
                .setPositiveButton("Delete all", (d, w) -> {
                    Toast.makeText(this, "Deleting all logs…", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        int removed = AppLog.deleteAllLogs(this);
                        runOnUiThread(() -> {
                            if (!isDestroyed()) {
                                Toast.makeText(this,
                                        removed > 0 ? "Deleted " + removed + " log file(s) & record(s)"
                                                : "No log files to delete",
                                        Toast.LENGTH_LONG).show();
                                if (MANAGE.equals(item)) {
                                    showManageLogging();
                                } else {
                                    showList();
                                }
                            }
                        });
                    }, "logs-delete-all").start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showArchiveDialog(List<RunLogs.Item> archivedLogs, List<CrashReport.Record> recs) {
        final java.text.SimpleDateFormat dateFmt = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US);
        final class ArchEntry {
            final String title, shortTitle, groupHeader, category, sub, dateKey, searchBlob, openTarget, sizeLabel;
            final int dotColor;
            final long sortTime;

            ArchEntry(String title, String shortTitle, String groupHeader, String category, int dotColor,
                      String sub, String dateKey, String searchBlob, String openTarget, String sizeLabel, long sortTime) {
                this.title = title;
                this.shortTitle = shortTitle;
                this.groupHeader = groupHeader;
                this.category = category;
                this.dotColor = dotColor;
                this.sub = sub;
                this.dateKey = dateKey;
                this.searchBlob = searchBlob.toLowerCase(java.util.Locale.ROOT);
                this.openTarget = openTarget;
                this.sizeLabel = sizeLabel;
                this.sortTime = sortTime;
            }
        }
        List<ArchEntry> all = new ArrayList<>();
        for (RunLogs.Item it : archivedLogs) {
            long mod = it.file.lastModified();
            String dStr = mod > 0 ? dateFmt.format(new java.util.Date(mod)) : "";
            boolean isReboot = it.key.startsWith("reboot:");
            String cat = isReboot ? "reboots" : "previous";
            String shortTitle = it.title;
            String groupHdr = isReboot ? "REBOOT ARCHIVES" : "PREVIOUS RUNS";
            if (isReboot) {
                int colon = it.title.indexOf(": ");
                if (colon > 0 && colon + 2 < it.title.length()) {
                    String prefix = it.title.substring(0, colon).trim(); // e.g. "Reboot 20261201-141117"
                    shortTitle = it.title.substring(colon + 2).trim();
                    groupHdr = prefix.toUpperCase(java.util.Locale.ROOT) + (dStr.isEmpty() ? "" : " · " + dStr);
                }
            }
            all.add(new ArchEntry(
                    it.title,
                    shortTitle,
                    groupHdr,
                    cat,
                    isReboot ? 0xffff9f0a : 0xff0a84ff,
                    it.meta,
                    dStr,
                    it.title + " " + it.meta + " " + dStr + " " + it.key,
                    RUN + it.key,
                    RunLogs.size(it.length()),
                    mod));
        }
        for (CrashReport.Record r : recs) {
            String when = MainActivity.nice(r.time);
            String cause = CrashText.shortCause(r.cause);
            all.add(new ArchEntry(
                    "Crash: " + r.summary(),
                    r.summary(),
                    "CRASH RECORDS",
                    "crashes",
                    0xffff5a50,
                    when + (cause.isEmpty() ? "" : " · " + cause),
                    r.time != null ? r.time : when,
                    r.summary() + " " + cause + " " + r.time + " " + when + " crash",
                    RECORD + r.id,
                    "record",
                    r.file != null ? r.file.lastModified() : 0L));
        }
        all.sort((a, b) -> Long.compare(b.sortTime, a.sortTime));

        // Custom header row with count badge & '?' help
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(20), dp(18), dp(18), dp(8));
        TextView titleTxt = new TextView(this);
        titleTxt.setText("Log Archive");
        titleTxt.setTextSize(18.5f);
        titleTxt.setTypeface(Typeface.DEFAULT_BOLD);
        titleTxt.setTextColor(TEXT);
        titleRow.addView(titleTxt, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView countBadge = new TextView(this);
        countBadge.setText(all.size() + (all.size() == 1 ? " item" : " items"));
        countBadge.setTextSize(11.5f);
        countBadge.setTypeface(MEDIUM);
        countBadge.setTextColor(0xff8cc4ff);
        countBadge.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(0x220a84ff);
        cbg.setCornerRadius(dp(10));
        cbg.setStroke(Math.max(1, dp(0.75f)), 0x550a84ff);
        countBadge.setBackground(cbg);
        titleRow.addView(countBadge);

        TextView helpBtn = new TextView(this);
        helpBtn.setText("?");
        helpBtn.setTextSize(14);
        helpBtn.setTypeface(Typeface.DEFAULT_BOLD);
        helpBtn.setTextColor(0xffd1d1d6);
        helpBtn.setGravity(Gravity.CENTER);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(0xff26262a);
        hbg.setCornerRadius(dp(14));
        helpBtn.setBackground(hbg);
        helpBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Log Archive Guide")
                .setMessage("• Reboot Archives: Logs automatically preserved after a hard device freeze/reboot (F2FS-synced).\n\n"
                        + "• Crash Records: Recorded app crashes, unexpected reboots, and setup failures.\n\n"
                        + "• Filter: Use the category pills, keyword search, or date field (e.g. Today) to jump straight to any run.")
                .setPositiveButton("Got it", null)
                .show());
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(28), dp(28));
        hlp.leftMargin = dp(8);
        titleRow.addView(helpBtn, hlp);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(6), dp(18), dp(10));

        // Dark tonal search & date filter card
        LinearLayout filterCard = new LinearLayout(this);
        filterCard.setOrientation(LinearLayout.VERTICAL);
        filterCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        GradientDrawable fbg = new GradientDrawable();
        fbg.setColor(0xff19191c);
        fbg.setCornerRadius(dp(16));
        fbg.setStroke(Math.max(1, dp(0.75f)), LINE);
        filterCard.setBackground(fbg);

        GradientDrawable inputBg1 = new GradientDrawable();
        inputBg1.setColor(0xff111114);
        inputBg1.setCornerRadius(dp(11));
        inputBg1.setStroke(Math.max(1, dp(0.75f)), 0xff2c2c34);
        android.widget.EditText etQuery = new android.widget.EditText(this);
        etQuery.setHint("Search keyword (panic, serial, kgsl…)");
        etQuery.setHintTextColor(0xff787880);
        etQuery.setTextColor(TEXT);
        etQuery.setSingleLine(true);
        etQuery.setTextSize(13.5f);
        etQuery.setBackground(inputBg1);
        etQuery.setPadding(dp(12), dp(9), dp(12), dp(9));
        filterCard.addView(etQuery, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout dateRow = new LinearLayout(this);
        dateRow.setOrientation(LinearLayout.HORIZONTAL);
        dateRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams drlp = new LinearLayout.LayoutParams(-1, -2);
        drlp.topMargin = dp(8);

        GradientDrawable inputBg2 = new GradientDrawable();
        inputBg2.setColor(0xff111114);
        inputBg2.setCornerRadius(dp(11));
        inputBg2.setStroke(Math.max(1, dp(0.75f)), 0xff2c2c34);
        android.widget.EditText etDate = new android.widget.EditText(this);
        etDate.setHint("Date (yyyy-MM-dd)");
        etDate.setHintTextColor(0xff787880);
        etDate.setTextColor(TEXT);
        etDate.setSingleLine(true);
        etDate.setTextSize(13);
        etDate.setBackground(inputBg2);
        etDate.setPadding(dp(12), dp(8), dp(12), dp(8));
        dateRow.addView(etDate, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView btnToday = new TextView(this);
        btnToday.setText("Today");
        btnToday.setTextSize(12.5f);
        btnToday.setTypeface(MEDIUM);
        btnToday.setTextColor(0xff8cc4ff);
        btnToday.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable tbg = new GradientDrawable();
        tbg.setColor(0xff162436);
        tbg.setCornerRadius(dp(10));
        tbg.setStroke(Math.max(1, dp(0.75f)), 0xff2c5282);
        btnToday.setBackground(tbg);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.leftMargin = dp(6);
        dateRow.addView(btnToday, tlp);

        TextView btnClear = new TextView(this);
        btnClear.setText("Clear");
        btnClear.setTextSize(12.5f);
        btnClear.setTypeface(MEDIUM);
        btnClear.setTextColor(0xffc7c7cc);
        btnClear.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable clrBg = new GradientDrawable();
        clrBg.setColor(0xff232329);
        clrBg.setCornerRadius(dp(10));
        clrBg.setStroke(Math.max(1, dp(0.75f)), 0xff363640);
        btnClear.setBackground(clrBg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.leftMargin = dp(6);
        dateRow.addView(btnClear, clp);
        filterCard.addView(dateRow, drlp);

        // Quick Category Filter Pills (All · Reboots · Crashes · Previous)
        final String[] catKeys = {"all", "reboots", "crashes", "previous"};
        final String[] catLabels = {"All", "Reboots", "Crashes", "Previous"};
        final String[] activeCat = {"all"};
        final TextView[] catBtns = new TextView[catKeys.length];
        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(-1, -2);
        prlp.topMargin = dp(10);
        for (int i = 0; i < catKeys.length; i++) {
            TextView pill = new TextView(this);
            pill.setText(catLabels[i]);
            pill.setTextSize(12);
            pill.setTypeface(MEDIUM);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(8), dp(6), dp(8), dp(6));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) plp.leftMargin = dp(6);
            pillRow.addView(pill, plp);
            catBtns[i] = pill;
        }
        filterCard.addView(pillRow, prlp);
        root.addView(filterCard);

        ScrollView sc = new ScrollView(this);
        LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(0, dp(8), 0, dp(4));
        sc.addView(listContainer);
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(-1, dp(310));
        sclp.topMargin = dp(4);
        root.addView(sc, sclp);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        Runnable stylePills = () -> {
            for (int i = 0; i < catKeys.length; i++) {
                boolean sel = activeCat[0].equals(catKeys[i]);
                catBtns[i].setTextColor(sel ? 0xffffffff : 0xffa1a1aa);
                GradientDrawable pbg = new GradientDrawable();
                pbg.setColor(sel ? 0xff0a84ff : 0xff222227);
                pbg.setCornerRadius(dp(9));
                catBtns[i].setBackground(pbg);
            }
        };

        Runnable render = () -> {
            stylePills.run();
            listContainer.removeAllViews();
            String q = etQuery.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            String dFilter = etDate.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            String dCompact = dFilter.replace("-", "");

            // Group matching entries by section header (e.g. REBOOT 20261201-141117 · 2026-12-01 14:11)
            LinkedHashMap<String, List<ArchEntry>> grouped = new LinkedHashMap<>();
            int shown = 0;
            for (ArchEntry e : all) {
                if (!"all".equals(activeCat[0]) && !activeCat[0].equals(e.category)) {
                    continue;
                }
                if (!q.isEmpty() && !e.searchBlob.contains(q)) {
                    continue;
                }
                if (!dFilter.isEmpty()) {
                    String dk = e.dateKey.toLowerCase(java.util.Locale.ROOT);
                    String dkCompact = dk.replace("-", "");
                    if (!dk.contains(dFilter) && !dkCompact.contains(dCompact)
                            && !e.searchBlob.contains(dFilter) && !e.searchBlob.contains(dCompact)) {
                        continue;
                    }
                }
                shown++;
                List<ArchEntry> bucket = grouped.get(e.groupHeader);
                if (bucket == null) {
                    bucket = new ArrayList<>();
                    grouped.put(e.groupHeader, bucket);
                }
                bucket.add(e);
            }

            countBadge.setText(shown + " / " + all.size());
            if (shown == 0) {
                LinearLayout emptyCard = new LinearLayout(this);
                emptyCard.setOrientation(LinearLayout.VERTICAL);
                emptyCard.setGravity(Gravity.CENTER);
                emptyCard.setPadding(dp(18), dp(22), dp(18), dp(22));
                GradientDrawable ebg = new GradientDrawable();
                ebg.setColor(0xff19191c);
                ebg.setCornerRadius(dp(16));
                ebg.setStroke(Math.max(1, dp(0.75f)), LINE);
                emptyCard.setBackground(ebg);
                TextView emptyTxt = text(emptyCard, "No archived logs match your filter.", 13.5f, DIM);
                emptyTxt.setGravity(Gravity.CENTER);
                TextView resetLink = text(emptyCard, "Reset filters", 13.5f, LINK);
                resetLink.setTypeface(MEDIUM);
                resetLink.setPadding(dp(10), dp(10), dp(10), dp(2));
                resetLink.setOnClickListener(v -> {
                    activeCat[0] = "all";
                    etQuery.setText("");
                    etDate.setText("");
                });
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
                elp.topMargin = dp(8);
                listContainer.addView(emptyCard, elp);
                return;
            }

            boolean firstSection = true;
            for (Map.Entry<String, List<ArchEntry>> ge : grouped.entrySet()) {
                TextView sec = new TextView(this);
                sec.setText(ge.getKey());
                sec.setTextSize(11.5f);
                sec.setTypeface(MEDIUM);
                sec.setTextColor(0xff8e8e93);
                sec.setPadding(dp(6), dp(firstSection ? 4 : 14), dp(6), dp(6));
                firstSection = false;
                listContainer.addView(sec);

                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                GradientDrawable cardBg = new GradientDrawable();
                cardBg.setColor(0xff19191c);
                cardBg.setCornerRadius(dp(16));
                cardBg.setStroke(Math.max(1, dp(0.75f)), LINE);
                card.setBackground(cardBg);
                card.setClipToOutline(true);

                List<ArchEntry> entries = ge.getValue();
                for (int i = 0; i < entries.size(); i++) {
                    ArchEntry e = entries.get(i);
                    if (i > 0) {
                        View div = new View(this);
                        div.setBackgroundColor(LINE);
                        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
                        dlp.leftMargin = dp(14);
                        dlp.rightMargin = dp(14);
                        card.addView(div, dlp);
                    }
                    LinearLayout r = new LinearLayout(this);
                    r.setOrientation(LinearLayout.HORIZONTAL);
                    r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setMinimumHeight(dp(50));
                    r.setPadding(dp(14), dp(10), dp(12), dp(10));
                    android.util.TypedValue tv = new android.util.TypedValue();
                    getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
                    r.setBackgroundResource(tv.resourceId);

                    View dot = new View(this);
                    GradientDrawable dbg = new GradientDrawable();
                    dbg.setShape(GradientDrawable.OVAL);
                    dbg.setColor(e.dotColor);
                    dot.setBackground(dbg);
                    LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
                    dotLp.rightMargin = dp(10);
                    r.addView(dot, dotLp);

                    LinearLayout col = new LinearLayout(this);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.setPadding(0, 0, dp(8), 0);
                    TextView t = text(col, e.shortTitle, 14f, TEXT);
                    t.setTypeface(MEDIUM);
                    if (e.sub != null && !e.sub.isEmpty()) {
                        TextView s = text(col, e.sub, 11.5f, DIM);
                        s.setMaxLines(1);
                        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        s.setPadding(0, dp(2), 0, 0);
                    }
                    r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

                    TextView sz = text(r, e.sizeLabel, 12f, 0xffa1a1aa);
                    sz.setPadding(dp(6), 0, dp(4), 0);
                    TextView chev = text(r, "›", 17f, FAINT);
                    chev.setPadding(dp(4), 0, 0, dp(1));

                    r.setOnClickListener(v -> {
                        if (dlgRef[0] != null) {
                            dlgRef[0].dismiss();
                        }
                        open(e.openTarget);
                    });
                    card.addView(r);
                }
                listContainer.addView(card, new LinearLayout.LayoutParams(-1, -2));
            }
        };

        for (int i = 0; i < catKeys.length; i++) {
            final String ck = catKeys[i];
            catBtns[i].setOnClickListener(v -> {
                activeCat[0] = ck;
                render.run();
            });
        }
        btnToday.setOnClickListener(v -> {
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
            etDate.setText(today);
            etDate.setSelection(today.length());
        });
        btnClear.setOnClickListener(v -> {
            activeCat[0] = "all";
            etQuery.setText("");
            etDate.setText("");
            render.run();
        });

        android.text.TextWatcher tw = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) { render.run(); }
        };
        etQuery.addTextChangedListener(tw);
        etDate.addTextChangedListener(tw);
        render.run();

        dlgRef[0] = new AlertDialog.Builder(this)
                .setCustomTitle(titleRow)
                .setView(root)
                .setNegativeButton("Close", null)
                .show();
    }

    private void repairLogsNow() {
        Toast.makeText(this, "Running log health check & repair…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            int fixed = AppLog.repairDamagedLogs(this);
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    Toast.makeText(this,
                            fixed > 0 ? "Repaired/cleaned " + fixed + " damaged or placeholder log(s)"
                                    : "Health check passed: all logs and archives are healthy",
                            Toast.LENGTH_LONG).show();
                    if (MANAGE.equals(item)) {
                        showManageLogging();
                    } else {
                        showList();
                    }
                }
            });
        }, "logs-repair").start();
    }

    private void confirmHtmlExport() {
        new AlertDialog.Builder(this)
                .setTitle("Diagnostic Dossier")
                .setMessage("Combines all available logs (App log, iOS console, QEMU stderr, KGSL trace, GPU check, crash records, and reboot archives) into one self-contained, offline English HTML report.\n\n"
                        + "• Recovers or flags F2FS zero-filled logs\n"
                        + "• Individual log selector & combined view\n"
                        + "• Symbol, keyword, regex & time search\n"
                        + "• Interactive severity & timeline charts\n"
                        + "• Works offline on any phone, tablet, or PC\n\n"
                        + "Saved directly to your Downloads folder.")
                .setPositiveButton("Export to Downloads", (d, w) -> exportDiagnosticDossier())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void exportDiagnosticDossier() {
        Toast.makeText(this, "Exporting Diagnostic Dossier…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                LogHtmlExporter.ExportResult res = LogHtmlExporter.exportToDownloads(this);
                runOnUiThread(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    AlertDialog.Builder b = new AlertDialog.Builder(this)
                            .setTitle("Diagnostic Dossier saved")
                            .setMessage("Saved " + res.logCount + " log" + (res.logCount == 1 ? "" : "s")
                                    + " (" + size(res.htmlBytes) + ") to:\n" + res.displayPath)
                            .setNegativeButton("Done", null);
                    if (res.uri != null) {
                        b.setPositiveButton("Open in Browser", (d, w) -> {
                            try {
                                Intent view = new Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(res.uri, "text/html")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                startActivity(view);
                            } catch (Exception e) {
                                Toast.makeText(this, "No HTML viewer found; open from Downloads: " + res.fileName,
                                        Toast.LENGTH_LONG).show();
                            }
                        });
                        b.setNeutralButton("Share", (d, w) -> {
                            Intent share = new Intent(Intent.ACTION_SEND)
                                    .setType("text/html")
                                    .putExtra(Intent.EXTRA_STREAM, res.uri)
                                    .putExtra(Intent.EXTRA_SUBJECT, res.fileName)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(share, "Share Diagnostic Dossier"));
                        });
                    }
                    b.show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        new AlertDialog.Builder(this)
                                .setTitle("Export failed")
                                .setMessage("Could not save Diagnostic Dossier to Downloads:\n" + e.getMessage())
                                .setPositiveButton("OK", null)
                                .show();
                    }
                });
            }
        }, "logs-html-export").start();
    }

    private static String size(long b) {
        return b >= 1e6 ? String.format(java.util.Locale.ROOT, "%.1f MB", b / 1e6) : String.format(java.util.Locale.ROOT, "%d KB", Math.max(1, b / 1000));
    }

    // -- one log

    /** What one log shows: its title, a line about it, its text (scrubbed) and the ways to send it on. */
    private static final class Shown {
        String title = "", meta = "", text = "";
        CrashReport.Record record;
        GpuCheck.Result gpu;
        RunLogs.Item run;
    }

    private void showItem() {
        box.removeAllViews();
        title("Logs");
        text(box, "Loading…", 14, DIM).setPadding(0, dp(12), 0, 0);
        new Thread(() -> {
            Shown s = new Shown();
            Map<String, String> pre = CrashReport.prefixes(this);
            if (item.startsWith(RECORD)) {
                s.record = CrashReport.find(this, item.substring(RECORD.length()));
                if (s.record != null) {
                    CrashReport.seen(this, s.record.id);
                    s.title = s.record.summary();
                    s.meta = MainActivity.nice(s.record.time) + "  ·  " + (CrashReport.GUEST.equals(s.record.kind) ? "a guest's end"
                            : CrashReport.SETUP.equals(s.record.kind) ? "a setup that stopped" : "the app's own end");
                    s.text = CrashReport.shareText(this, s.record);
                }
            } else if (APP_LOG.equals(item)) {
                s.title = "App log";
                s.meta = "Its newest part: what the app decided and why (starts, saves, setups, the helper VM).";
                File appFile = new File(Guest.runDir(this), "app.txt");
                s.text = (!appFile.isFile() || appFile.length() == 0)
                        ? "No app log recorded yet."
                        : CrashText.scrub(CrashReport.tailText(appFile, APP_LOG_BYTES), pre);
            } else if (item.startsWith(RUN)) {
                s.run = RunLogs.find(this, item.substring(RUN.length()));
                if (s.run != null) {
                    long len = s.run.length();
                    s.title = s.run.title;
                    s.meta = s.run.meta + "  ·  " + (len > RunLogs.VIEW_BYTES
                            ? "the last " + RunLogs.size(RunLogs.VIEW_BYTES) + " of " + RunLogs.size(len)
                            : RunLogs.size(len));
                    s.text = CrashText.scrub(RunLogs.tail(s.run.file, RunLogs.VIEW_BYTES, s.run.charset), pre);
                }
            } else if (GPU.equals(item)) {
                s.gpu = GpuCheck.last(this);
                s.title = "GPU check";
                s.meta = s.gpu.summary;
                s.text = CrashText.scrub(s.gpu.report, pre);
            }
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                if (s.title.isEmpty()) {
                    Toast.makeText(this, "This log is gone", Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                }
                showItem(s);
            });
        }, "logs-item").start();
    }

    private void showItem(Shown s) {
        box.removeAllViews();
        TextView t = text(box, s.title, 20, TEXT);
        t.setTypeface(MEDIUM);
        TextView m = text(box, s.meta, 13.5f, DIM);
        m.setPadding(0, dp(6), 0, 0);
        android.widget.HorizontalScrollView actionScroll = new android.widget.HorizontalScrollView(this);
        actionScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(-dp(14), dp(8), 0, dp(4));
        actionScroll.addView(actions);
        box.addView(actionScroll, new LinearLayout.LayoutParams(-1, -2));
        link(actions, "Share", LINK, v -> {
            if (s.record != null) {
                CrashReport.share(this, s.record);
            } else {
                CrashReport.share(this, s.title, s.text);
            }
        });
        link(actions, "Share as a file", LINK, v -> {
            if (s.record != null) {
                new Thread(() -> {
                    String all = CrashReport.shareText(this, s.record);
                    runOnUiThread(() -> CrashReport.shareFile(this, s.record.summary(), all));
                }, "share-log").start();
            } else if (s.run != null) {
                // more than the viewer shows, still the end: a live console's whole file can be tens of MB
                new Thread(() -> {
                    String all = CrashText.scrub(RunLogs.tail(s.run.file, RunLogs.SHARE_BYTES, s.run.charset),
                            CrashReport.prefixes(this));
                    runOnUiThread(() -> CrashReport.shareFile(this, s.run.title, all));
                }, "share-log").start();
            } else {
                CrashReport.shareFile(this, s.title, s.text);
            }
        });
        if (s.run != null) {
            link(actions, "Refresh", LINK, v -> showItem());     // the file goes on being written
        }
        link(actions, "Report on GitHub", LINK, v -> report(s));
        if (s.record != null) {
            link(actions, "Delete", RED, v -> new AlertDialog.Builder(this)
                    .setTitle("Delete this record?")
                    .setMessage("It cannot be shared or reported afterwards.")
                    .setPositiveButton("Delete", (d, w) -> {
                        CrashReport.delete(this, s.record.id);
                        finish();
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
        }
        TextView body = text(box, s.text, 11, 0xffcfcfcf);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setPadding(dp(12), dp(10), dp(12), dp(10));
        body.setBackground(round(0xff111113, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        body.setLayoutParams(lp);
    }

    /** The GitHub issue of what @s shows: a record's own report, else the log under the app's and phone's facts. */
    private void report(Shown s) {
        if (s.record != null) {
            CrashReport.openIssue(this, s.record);
            return;
        }
        LinkedHashMap<String, String> facts = new LinkedHashMap<>();
        facts.put("App", CrashReport.appVersion(this));
        facts.put("Phone", CrashReport.phone());
        List<String> lines = new ArrayList<>(Arrays.asList(s.text.split("\n")));
        if (s.gpu != null) {
            if (!s.gpu.pass && !s.gpu.never) {
                // "not supported yet" is a known limit of the GPU's driver: its issue first, a new report only on purpose
                String family = CrashText.gpuFamily(CrashText.gpuName(s.gpu.report));
                new AlertDialog.Builder(this)
                        .setTitle("This GPU is not supported yet")
                        .setMessage(CrashText.GPU_KNOWN)
                        .setPositiveButton(family.isEmpty() ? "See the GPU issues" : "See the " + family + " issues",
                                (d, w) -> CrashReport.openGpuIssues(this, family))
                        .setNeutralButton("Report anyway", (d, w) -> reportGpu(s, facts, lines))
                        .setNegativeButton("Cancel", null)
                        .show();
                return;
            }
            reportGpu(s, facts, lines);
            return;
        }
        String line = CrashText.telling(lines);
        if (line == null) {
            new AlertDialog.Builder(this)
                    .setTitle("Nothing to report")
                    .setMessage("This log holds only routine lines: no error, no stop. If something went wrong anyway, "
                            + "describe it in words.")
                    .setPositiveButton("Describe it", (d, w) -> CrashReport.openInWords(this, facts))
                    .setNegativeButton("Close", null)
                    .show();
            return;
        }
        List<CrashText.Block> blocks = new ArrayList<>();
        blocks.add(new CrashText.Block(s.title, lines, 1));
        CrashReport.openIssue(this, CrashText.logTitle(line), s.title + ", from Logs", line, facts, blocks);
    }

    private void reportGpu(Shown s, LinkedHashMap<String, String> facts, List<String> lines) {
        List<CrashText.Block> blocks = new ArrayList<>();
        blocks.add(new CrashText.Block("The GPU check's report", lines, 1));
        CrashReport.openIssue(this, "GPU check: " + s.gpu.summary, s.gpu.summary,
                s.gpu.why.isEmpty() ? s.gpu.summary : String.join("; ", s.gpu.why), facts, blocks);
    }
}
