package com.asoft.ios;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Floating-bar live iOS/QEMU/App terminal log viewer with text & date filtering and live follow toggle.
 * Exposes every log file available in the app, explains when a log is disabled by settings
 * (e.g. qemu.log or kgsl-trace.txt), performs all file I/O and filtering off the UI thread to prevent ANRs,
 * and does zero work when closed or paused.
 */
final class LiveTerminalDialog {
    private static final int MAX_TAIL_BYTES = 48 * 1024;
    private static final long POLL_MS = 800L;

    private static final class Source {
        final String label;
        final File file;
        final boolean live;
        final String disabledNotice;

        Source(String label, File file, boolean live, String disabledNotice) {
            this.label = label;
            this.file = file;
            this.live = live;
            this.disabledNotice = disabledNotice;
        }
    }

    private LiveTerminalDialog() {}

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

    private static List<Source> buildSources(Activity a) {
        File logDir = AppLog.dir(a);
        PerfConfig perf = PerfConfig.load(a);
        CompatConfig.Config compat = CompatConfig.load(a);

        List<Source> list = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();

        // 1. Live RUN_DIR sources (strictly bound to live files — never silently fall back to static last-*.txt)
        for (LogCatalog.Spec s : LogCatalog.specs()) {
            if (s.location == LogCatalog.Location.RUN_DIR) {
                File f = LogCatalog.resolveFile(a, s);
                String ck = canonicalKey(f);
                if (!ck.isEmpty() && seen.add(ck)) {
                    list.add(new Source(s.title, f, s.live, LogCatalog.disabledNotice(s, compat, perf)));
                }
            }
        }

        // 2. Non-empty Previous-run & external LogCatalog entries (deduplicated)
        for (LogCatalog.Spec s : LogCatalog.specs()) {
            if (s.location != LogCatalog.Location.RUN_DIR) {
                File f = LogCatalog.resolveFile(a, s);
                if (f != null && f.isFile() && f.length() > 0 && seen.add(canonicalKey(f))) {
                    list.add(new Source(s.title, f, false, null));
                }
            }
        }

        // 3. Preserved hard-reboot archives (newest first, non-empty only)
        File[] reboots = logDir.listFiles(f -> f.isDirectory() && f.getName().startsWith(AppLog.REBOOT_DIR_PREFIX));
        if (reboots != null && reboots.length > 0) {
            java.util.Arrays.sort(reboots, (x, y) -> y.getName().compareTo(x.getName()));
            for (File rd : reboots) {
                String stamp = rd.getName().substring(AppLog.REBOOT_DIR_PREFIX.length());
                File[] files = rd.listFiles();
                if (files == null) continue;
                java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
                for (File f : files) {
                    if (f.isFile() && f.length() > 0 && seen.add(canonicalKey(f))) {
                        list.add(new Source("Reboot " + stamp + ": " + f.getName(), f, false, null));
                    }
                }
            }
        }

        // 4. Kept setup logs (non-empty only)
        File[] kept = new File(PhoneSetup26.work(a), "phone/logs").listFiles();
        if (kept != null) {
            for (File f : kept) {
                if (f.isFile() && f.length() > 0 && f.getName().endsWith(".txt") && seen.add(canonicalKey(f))) {
                    list.add(new Source("Setup: " + f.getName(), f, false, null));
                }
            }
        }
        return list;
    }

    /** Picks iOS console if non-empty; otherwise picks the first non-empty live stream so data appears immediately. */
    private static int chooseInitialSource(List<Source> sources) {
        if (sources.isEmpty()) {
            return 0;
        }
        Source first = sources.get(0);
        if (first.disabledNotice == null && first.file != null && first.file.isFile() && first.file.length() > 0) {
            return 0;
        }
        for (int i = 1; i < sources.size(); i++) {
            Source s = sources.get(i);
            if (s.live && s.disabledNotice == null && s.file != null && s.file.isFile() && s.file.length() > 0) {
                return i;
            }
        }
        return 0;
    }

    static void show(Activity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) {
            return;
        }
        if (CompatConfig.isAllLoggingDisabled(a)) {
            new AlertDialog.Builder(a)
                    .setTitle("Live Terminal — Logging is OFF")
                    .setMessage("Logging is currently turned OFF.\n\n"
                            + "No live streams (iOS serial, QEMU stderr, App log, or KGSL trace) and no crash records are being recorded.\n\n"
                            + "Open Manage Logs to turn logging back ON.")
                    .setPositiveButton("Open Manage Logs", (d, w) ->
                            a.startActivity(new android.content.Intent(a, LogsActivity.class)))
                    .setNegativeButton("Close", null)
                    .show();
            return;
        }
        final List<Source> sources = buildSources(a);
        final int initialSel = chooseInitialSource(sources);
        String[] labels = new String[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            labels[i] = sources.get(i).label;
        }

        float d = a.getResources().getDisplayMetrics().density;
        int dp6 = Math.round(6 * d);
        int dp8 = Math.round(8 * d);
        int dp12 = Math.round(12 * d);

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp12, dp8, dp12, dp8);

        // Top controls: Source selector + Live Follow checkbox
        LinearLayout topRow = new LinearLayout(a);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        Spinner spSource = new Spinner(a);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spSource.setAdapter(adapter);
        spSource.setSelection(initialSel, false);
        topRow.addView(spSource, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        CheckBox cbLive = new CheckBox(a);
        cbLive.setText("Live");
        cbLive.setChecked(true);
        topRow.addView(cbLive, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(topRow);

        // Filter row: keyword search + date/time filter + Today shortcut
        LinearLayout filterRow = new LinearLayout(a);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);

        EditText etSearch = new EditText(a);
        etSearch.setHint("Search (e.g. input:, panic)");
        etSearch.setSingleLine(true);
        etSearch.setTextSize(13);
        filterRow.addView(etSearch, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f));

        EditText etDate = new EditText(a);
        etDate.setHint("Time (MM-dd / HH:)");
        etDate.setSingleLine(true);
        etDate.setTextSize(13);
        filterRow.addView(etDate, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f));

        Button btnToday = new Button(a);
        btnToday.setText("Today");
        btnToday.setAllCaps(false);
        btnToday.setTextSize(12);
        btnToday.setOnClickListener(v -> {
            String today = new SimpleDateFormat("MM-dd", Locale.US).format(new Date());
            etDate.setText(today);
            etDate.setSelection(today.length());
        });
        filterRow.addView(btnToday, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(filterRow);

        // Quick severity/topic filter + action toolbar
        LinearLayout chipRow = new LinearLayout(a);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        chipRow.setPadding(0, dp6 / 2, 0, dp6 / 2);
        final int[] sevMode = {0}; // 0=All, 1=Errors, 2=Warnings, 3=GPU
        String[] sevLabels = {"All", "Errors", "Warn", "GPU"};
        Button[] sevBtns = new Button[sevLabels.length];

        TextView tvMeta = new TextView(a);
        tvMeta.setTextSize(11);
        tvMeta.setPadding(0, dp8 / 2, 0, dp8 / 2);

        ScrollView scroll = new ScrollView(a);
        scroll.setBackgroundColor(0xff111418);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(320 * d));
        TextView tvLog = new TextView(a);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextSize(11);
        tvLog.setTextColor(0xffe6edf3);
        tvLog.setPadding(dp8, dp8, dp8, dp8);
        tvLog.setTextIsSelectable(true);
        scroll.addView(tvLog);

        final Handler handler = new Handler(Looper.getMainLooper());
        final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "live-terminal-io");
            t.setDaemon(true);
            return t;
        });
        final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicInteger gen = new java.util.concurrent.atomic.AtomicInteger(0);
        final int[] selIndex = {initialSel};
        final String[] lastPath = {""};
        final long[] lastLen = {-1L};
        final long[] lastMod = {-1L};
        final String[] lastRaw = {""};
        final String[] lastShown = {""};
        final String[] lastDisplayed = {null};
        final String[] lastMeta = {null};

        Runnable refreshAsync = () -> {
            if (closed.get() || sources.isEmpty()) {
                return;
            }
            if (CompatConfig.liveDisableAllLogging) {
                tvMeta.setText("Logging is OFF");
                tvLog.setText("Logging is turned OFF. Open Manage Logs to re-enable live streams.");
                return;
            }
            final int myGen = gen.incrementAndGet();
            final Source src = sources.get(selIndex[0]);
            final String q = etSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
            final String dt = etDate.getText().toString().trim().toLowerCase(Locale.ROOT);
            final int sev = sevMode[0];
            final boolean live = cbLive.isChecked();
            worker.execute(() -> {
                if (closed.get() || myGen != gen.get()) {
                    return;
                }
                if (src.disabledNotice != null) {
                    String meta = src.label + " · DISABLED";
                    a.runOnUiThread(() -> {
                        if (closed.get() || a.isFinishing() || a.isDestroyed() || myGen != gen.get()) {
                            return;
                        }
                        if (!meta.equals(lastMeta[0])) {
                            lastMeta[0] = meta;
                            tvMeta.setText(meta);
                        }
                        if (!src.disabledNotice.equals(lastDisplayed[0])) {
                            lastDisplayed[0] = src.disabledNotice;
                            tvLog.setText(src.disabledNotice);
                        }
                    });
                    return;
                }
                File f = src.file;
                String path = canonicalKey(f);
                long len = (f != null && f.isFile()) ? f.length() : 0L;
                long mod = (f != null && f.isFile()) ? f.lastModified() : 0L;
                if (!path.equals(lastPath[0]) || len != lastLen[0] || mod != lastMod[0]) {
                    lastPath[0] = path;
                    lastLen[0] = len;
                    lastMod[0] = mod;
                    lastRaw[0] = len > 0 ? readTail(f, MAX_TAIL_BYTES) : "";
                }
                String raw = lastRaw[0];
                int totalLines = countLines(raw);
                String filtered = filterLines(raw, q, dt, sev);
                int shownLines = countLines(filtered);
                String fname = f != null ? f.getName() : "none";
                String displayText;
                if (!filtered.isEmpty()) {
                    displayText = filtered;
                } else if (raw.isEmpty()) {
                    displayText = src.live
                            ? "Waiting for live output from " + fname + "…\n"
                                    + "(iOS serial can stay quiet right after resuming a save — switch the dropdown above to QEMU stderr or App log for live engine output.)"
                            : "(" + fname + " is empty)";
                } else {
                    displayText = "(no lines match the current filter)";
                }
                lastShown[0] = filtered;
                String meta = String.format(Locale.ROOT,
                        "%s (%.1f KB) · %d / %d lines%s",
                        fname, len / 1024.0, shownLines, totalLines,
                        live ? " · LIVE" : " · PAUSED");
                a.runOnUiThread(() -> {
                    if (closed.get() || a.isFinishing() || a.isDestroyed() || myGen != gen.get()) {
                        return;
                    }
                    if (!meta.equals(lastMeta[0])) {
                        lastMeta[0] = meta;
                        tvMeta.setText(meta);
                    }
                    if (!displayText.equals(lastDisplayed[0])) {
                        lastDisplayed[0] = displayText;
                        tvLog.setText(displayText);
                        if (live) {
                            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                        }
                    }
                });
            });
        };

        for (int i = 0; i < sevLabels.length; i++) {
            final int idx = i;
            Button b = new Button(a);
            b.setText(sevLabels[i]);
            b.setAllCaps(false);
            b.setTextSize(11);
            b.setPadding(dp6, 0, dp6, 0);
            b.setMinimumWidth(0);
            b.setMinWidth(0);
            b.setAlpha(i == 0 ? 1.0f : 0.6f);
            b.setOnClickListener(v -> {
                sevMode[0] = idx;
                for (int j = 0; j < sevBtns.length; j++) {
                    sevBtns[j].setAlpha(j == idx ? 1.0f : 0.6f);
                }
                refreshAsync.run();
            });
            sevBtns[i] = b;
            chipRow.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }

        Button btnCopy = new Button(a);
        btnCopy.setText("Copy");
        btnCopy.setAllCaps(false);
        btnCopy.setTextSize(11);
        btnCopy.setPadding(dp6, 0, dp6, 0);
        btnCopy.setMinimumWidth(0);
        btnCopy.setMinWidth(0);
        btnCopy.setOnClickListener(v -> {
            String txt = lastShown[0];
            if (txt == null || txt.isEmpty()) {
                android.widget.Toast.makeText(a, "Nothing to copy", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("ASoftware Live Log", txt));
                android.widget.Toast.makeText(a, "Copied " + countLines(txt) + " lines", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        chipRow.addView(btnCopy, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        root.addView(chipRow);
        root.addView(tvMeta);
        root.addView(scroll, slp);

        final Runnable[] pollTask = new Runnable[1];
        pollTask[0] = () -> {
            if (closed.get() || a.isFinishing() || a.isDestroyed()) {
                return;
            }
            if (cbLive.isChecked()) {
                refreshAsync.run();
                handler.postDelayed(pollTask[0], POLL_MS);
            }
        };

        spSource.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                selIndex[0] = pos;
                lastPath[0] = "";
                lastLen[0] = -1L;
                lastMod[0] = -1L;
                lastRaw[0] = "";
                lastDisplayed[0] = null;
                refreshAsync.run();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                refreshAsync.run();
            }
        };
        etSearch.addTextChangedListener(watcher);
        etDate.addTextChangedListener(watcher);
        cbLive.setOnCheckedChangeListener((btn, isChecked) -> {
            handler.removeCallbacks(pollTask[0]);
            refreshAsync.run();
            if (isChecked) {
                handler.postDelayed(pollTask[0], POLL_MS);
            }
        });

        AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle("iOS Live Terminal")
                .setView(root)
                .setNeutralButton("Manage Logs", (d2, w2) ->
                        a.startActivity(new android.content.Intent(a, LogsActivity.class)))
                .setNegativeButton("Close", null)
                .create();
        dialog.setOnDismissListener(d2 -> {
            closed.set(true);
            handler.removeCallbacks(pollTask[0]);
            worker.shutdownNow();
        });
        dialog.show();
        refreshAsync.run();
        handler.postDelayed(pollTask[0], POLL_MS);
    }

    static String filterLines(String raw, String queryLower, String dateLower) {
        return filterLines(raw, queryLower, dateLower, 0);
    }

    static String filterLines(String raw, String queryLower, String dateLower, int sevMode) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        if ((queryLower == null || queryLower.isEmpty()) && (dateLower == null || dateLower.isEmpty()) && sevMode == 0) {
            return raw;
        }
        StringBuilder out = new StringBuilder();
        String[] lines = raw.split("\n");
        for (String line : lines) {
            String low = line.toLowerCase(Locale.ROOT);
            if (sevMode == 1 && !(low.contains("panic") || low.contains("fatal") || low.contains("segv")
                    || low.contains("abort") || low.contains("error") || low.contains("crash")
                    || low.contains("exception") || low.contains("failed"))) {
                continue;
            }
            if (sevMode == 2 && !(low.contains("warn") || low.contains("timeout") || low.contains("refused")
                    || low.contains("dropped") || low.contains("damaged log") || low.contains("recovered log"))) {
                continue;
            }
            if (sevMode == 3 && !(low.contains("kgsl") || low.contains("vk") || low.contains("turnip")
                    || low.contains("reims") || low.contains("ioctl") || low.contains("gpu"))) {
                continue;
            }
            if (queryLower != null && !queryLower.isEmpty() && !low.contains(queryLower)) {
                continue;
            }
            if (dateLower != null && !dateLower.isEmpty() && !low.contains(dateLower)) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(line);
        }
        return out.toString();
    }

    private static int countLines(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        int n = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                n++;
            }
        }
        return n;
    }

    private static String readTail(File f, int maxBytes) {
        if (f == null || !f.isFile()) {
            return "";
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            if (len <= 0) {
                return "";
            }
            long start = Math.max(0L, len - maxBytes);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String s = new String(buf, StandardCharsets.ISO_8859_1);
            if (start > 0) {
                int nl = s.indexOf('\n');
                if (nl >= 0 && nl + 1 < s.length()) {
                    s = s.substring(nl + 1);
                }
            }
            return RunLogs.sanitizeAndRecover(s.replace("\r", ""), len);
        } catch (Exception e) {
            return "(error reading " + f.getName() + ": " + e.getMessage() + ")";
        }
    }
}
