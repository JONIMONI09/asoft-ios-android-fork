package com.asoft.ios;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * The home screen: the devices on this phone. Each system (iOS 26, iOS 16, watchOS) is its device, drawn with
 * what its screen last showed (DeviceView), its state in a line, and the one thing to do next as its button;
 * what is rarely needed (a boot without the save, its screen and memory, erasing or removing it) is behind its "more"
 * corner. Under the devices the few settings of the app itself, and the engine test for comparing phones.
 */
public class MainActivity extends Activity {
    /** The crash notification's extra (CrashReport): the record's id, whose report this screen opens. */
    static final String EXTRA_CRASH = "crash";
    static final String EXTRA_DOWNLOAD_UPDATE = "download_update";
    static final String EXTRA_INSTALL_READY_UPDATE = "install_ready_update";
    private volatile ApkUpdater.ReadyUpdate readyUpdate;

    private static final int BG = Color.BLACK, LINE = 0xff26262a, TEXT = 0xfff5f5f7, DIM = 0xff8e8e93, FAINT = 0xff636366,
            LINK = 0xff6cb2ff, RED = 0xffff5a50, GREEN = 0xff32d74b, ORANGE = 0xffff9f0a;

    /** One system's panel. */
    private final class Panel {
        final int os;
        LinearLayout root;
        DeviceView device;
        View dot;
        TextView status, detail, primary, secondary, back, menu;
        /** iOS 26 only: "Install an .ipa…" and the one line of the apps added that way (Ipa26.apps). */
        TextView ipa, apps;
        /** "Works on this phone? Add it to the list of tested phones." (WorksReport.offered) */
        TextView works;
        /** "Report this crash", while the system's last end was its own (CrashReport.pendingFor). */
        TextView report;
        /** The picture on the device, and the file's time it was read at. */
        Bitmap shot;
        long shotTime;

        Panel(int os) {
            this.os = os;
        }
    }

    private LinearLayout box;
    private final Panel p26 = new Panel(Guest.IOS26), p16 = new Panel(Guest.IOS16), pWatch = new Panel(Guest.WATCH);
    private TextView hint, powerWarn, adbWarn, freeRamValue, setupScreenValue, wadbValue, compat26Value, updateValue, logsValue, footer, engineLog;
    private LinearLayout updateBar, gameSpaceBar, advanced;
    private TextView updateText, updateNote, updateGet, updateDismiss, gameSpaceText;
    private File pendingInstallApk;
    private String gameSpacePkg;
    /**
     * The clock check again every 10 s while this screen shows: at onResume the phone has just
     * lifted its CPU cap for the app's launch (A71: 2.21 GHz then, 1.56 a few seconds later).
     */
    private final Runnable powerRecheck = new Runnable() {
        @Override
        public void run() {
            showPowerWarning();
            powerWarn.postDelayed(this, 10_000);
        }
    };
    /** Power saving switched while this screen shows: the warning follows it. */
    private final android.content.BroadcastReceiver powerChanged = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context c, Intent i) {
            showPowerWarning();
        }
    };
    private final Runnable engineRefresh = new Runnable() {
        @Override
        public void run() {
            File f = new File(getExternalFilesDir(null), EngineService.LOG);
            try {
                if (f.exists() && engineLog.getVisibility() == View.VISIBLE && advanced.getVisibility() == View.VISIBLE) {
                    String[] lines = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n");
                    int from = Math.max(0, lines.length - 30);
                    String text = String.join("\n", java.util.Arrays.copyOfRange(lines, from, lines.length));
                    // only a change draws again: setText every second re-laid the page out and pulled the scroll
                    // position (and the selection) back to the log while it was being read
                    if (!text.equals(engineLog.getText().toString())) {
                        engineLog.setText(text);
                    }
                }
            } catch (IOException e) {
                if (!e.toString().equals(engineLog.getText().toString())) {
                    engineLog.setText(e.toString());
                }
            }
            engineLog.postDelayed(this, 1000);
        }
    };
    /**
     * While this screen shows: the panels follow what runs (a start, a turn off, a setup), and the settings rows
     * the pairing (WadbPairService). Only a change draws the panels again: their saves come from qemu-img.
     */
    private String shown = "";
    private boolean wasGuestRunning;
    private final Runnable follow = new Runnable() {
        @Override
        public void run() {
            boolean guestUp = Guest.running();
            if (wasGuestRunning && !guestUp) {
                UpdateCheck.checkOnStart(MainActivity.this, MainActivity.this::showUpdate);
            } else {
                UpdateCheck.checkPeriodic(MainActivity.this, MainActivity.this::showUpdate);
            }
            wasGuestRunning = guestUp;
            // (a crash record comes a moment after QEMU's end, from its own thread: its notice counts as a change)
            String now = guestUp + " " + Guest.state + " " + Guest.os(MainActivity.this) + " " + Guest.saving() + " "
                    + SetupService.busy() + " " + SetupService.state.step + SetupService.state.pct
                    + SetupService.state.paused + SetupService.state.pausing + SetupService.state.pauseAfterStep + " "
                    + Guest.startError + " " + CrashReport.pendingKey(MainActivity.this);
            if (!now.equals(shown)) {
                shown = now;
                refresh();
            } else {
                showSettings();
            }
            footer.postDelayed(this, 1500);
        }
    };

    // -- the pieces the screen is built from

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** The surface of a panel or a group: a little lighter at its top, a hairline around it. */
    private GradientDrawable surface(float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xff19191c, 0xff111113});
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, dp(0.75f)), LINE);
        return g;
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

    private static LinearLayout.LayoutParams top(LinearLayout.LayoutParams lp, int px) {
        lp.topMargin = px;
        return lp;
    }

    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    /** A panel's one main action: a light capsule, or (@outline) only its edge, for what is not there yet. */
    private TextView capsule(String s, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15);
        t.setTypeface(MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(38));
        t.setMinWidth(dp(92));
        t.setPadding(dp(20), dp(8), dp(20), dp(8));
        t.setOnClickListener(l);
        return t;
    }

    private void fill(TextView capsule, boolean outline) {
        GradientDrawable g = round(outline ? Color.TRANSPARENT : TEXT, 19);
        if (outline) {
            g.setStroke(dp(1.2f), 0xff6e6e73);
        }
        capsule.setTextColor(outline ? TEXT : 0xff0b0b0d);
        capsule.setBackground(new RippleDrawable(ColorStateList.valueOf(outline ? 0x30ffffff : 0x30000000), g, round(Color.WHITE, 19)));
    }

    private TextView link(String s, int color, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14.5f);
        t.setTextColor(color);
        t.setPadding(dp(14), dp(9), dp(8), dp(9));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28ffffff), null, round(Color.WHITE, 14)));
        t.setOnClickListener(l);
        return t;
    }

    private LinearLayout buildPanel(Panel c, String name, int kind, int[] tint) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(18), dp(18), dp(12), dp(18));
        root.setBackground(surface(26));
        c.root = root;

        c.device = new DeviceView(this, kind, tint);
        c.device.setOnClickListener(v -> primaryAction(c.os));
        root.addView(c.device, new LinearLayout.LayoutParams(dp(80), dp(kind == DeviceView.WATCH ? 132 : 164)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
        clp.leftMargin = dp(18);
        root.addView(col, clp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(head, name, 21, TEXT);
        title.setTypeface(MEDIUM);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        c.menu = new TextView(this);
        c.menu.setText("⋯");        // the "more" corner
        c.menu.setTextSize(22);
        c.menu.setTextColor(DIM);
        c.menu.setGravity(Gravity.CENTER);
        c.menu.setContentDescription("More for " + name);
        c.menu.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff), null, round(Color.WHITE, 20)));
        c.menu.setOnClickListener(v -> showMenu(c));
        head.addView(c.menu, new LinearLayout.LayoutParams(dp(40), dp(40)));
        col.addView(head);

        LinearLayout st = new LinearLayout(this);
        st.setOrientation(LinearLayout.HORIZONTAL);
        st.setGravity(Gravity.CENTER_VERTICAL);
        c.dot = new View(this);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dlp.rightMargin = dp(8);
        st.addView(c.dot, dlp);
        c.status = text(st, "", 14.5f, DIM);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(-1, -2);
        stlp.rightMargin = dp(8);
        col.addView(st, stlp);

        c.detail = text(col, "", 12.5f, DIM);
        c.detail.setLineSpacing(dp(1.5f), 1f);
        LinearLayout.LayoutParams dtl = top(new LinearLayout.LayoutParams(-1, -2), dp(8));
        dtl.rightMargin = dp(8);
        c.detail.setLayoutParams(dtl);

        c.report = link("Report this crash", RED, v -> {
            if (v.getTag() instanceof CrashReport.Record) {
                CrashReport.show(this, (CrashReport.Record) v.getTag());
            }
        });
        c.report.setTextSize(13.5f);
        c.report.setPadding(0, dp(8), dp(8), dp(2));
        c.report.setVisibility(View.GONE);
        col.addView(c.report, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        c.primary = capsule("", v -> primaryAction(c.os));
        actions.addView(c.primary, new LinearLayout.LayoutParams(-2, -2));
        c.secondary = link("Turn off", RED, v -> askTurnOff());
        c.secondary.setVisibility(View.GONE);
        actions.addView(c.secondary, new LinearLayout.LayoutParams(-2, -2));
        col.addView(actions, top(new LinearLayout.LayoutParams(-1, -2), dp(14)));

        c.back = link("", LINK, v -> goBack(c.os, (Guest.Snap) v.getTag()));
        c.back.setTextSize(13.5f);
        c.back.setPadding(0, dp(10), dp(8), dp(2));
        c.back.setVisibility(View.GONE);
        col.addView(c.back, new LinearLayout.LayoutParams(-2, -2));

        c.ipa = link("Install an .ipa…", LINK, v -> installIpa());
        c.ipa.setTextSize(13.5f);
        c.ipa.setPadding(0, dp(10), dp(8), dp(2));
        c.ipa.setVisibility(View.GONE);
        col.addView(c.ipa, new LinearLayout.LayoutParams(-2, -2));
        c.apps = text(col, "", 12.5f, FAINT);
        c.apps.setVisibility(View.GONE);
        // the works report's one quiet line (WorksReport), shown only while the home screen's offer for this system stands
        c.works = link("Works on this phone? Add it to the list of tested phones.", LINK, v -> WorksReport.show(this, c.os, this::showWorks));
        c.works.setTextSize(13.5f);
        c.works.setPadding(0, dp(10), dp(8), dp(2));
        c.works.setVisibility(View.GONE);
        col.addView(c.works, new LinearLayout.LayoutParams(-2, -2));
        return root;
    }

    /** A rounded group of rows. */
    private LinearLayout group(LinearLayout to, int topPx) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(surface(22));
        g.setClipToOutline(true);
        to.addView(g, top(new LinearLayout.LayoutParams(-1, -2), topPx));
        return g;
    }

    /** A row in a group: its name on the left, its value (the returned view) on the right; a thin line above all but the first. */
    private TextView row(LinearLayout group, String label, View.OnClickListener l) {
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
        r.setPadding(dp(18), dp(14), dp(16), dp(14));
        r.setMinimumHeight(dp(54));
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        r.setBackgroundResource(tv.resourceId);
        r.setOnClickListener(l);
        TextView name = text(r, label, 16, TEXT);
        name.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        TextView value = text(r, "", 15, DIM);
        value.setGravity(Gravity.END);
        value.setMaxWidth(dp(170));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-2, -2);
        vlp.leftMargin = dp(12);
        value.setLayoutParams(vlp);
        TextView chevron = text(r, "›", 19, FAINT);
        chevron.setPadding(dp(8), 0, 0, dp(2));
        group.addView(r);
        return value;
    }

    private void heading(LinearLayout to, String s) {
        TextView t = text(to, s, 13, DIM);
        t.setTypeface(MEDIUM);
        t.setPadding(dp(18), dp(30), dp(18), dp(10));
    }

    private TextView banner(int bg, int color) {
        TextView t = new TextView(this);
        t.setTextSize(14);
        t.setTextColor(color);
        t.setLineSpacing(dp(1.5f), 1f);
        t.setPadding(dp(16), dp(12), dp(16), dp(12));
        t.setBackground(round(bg, 18));
        return t;
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        DevNight.apply(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFitsSystemWindows(true);
        scroll.setVerticalScrollBarEnabled(false);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(20), dp(16), dp(28));
        scroll.addView(box);
        setContentView(scroll);

        // the logo's iPhone, the name, and the top-bar Settings hub button
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher_foreground);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        brand.addView(logo, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(names, "ASoftware", 25, TEXT);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        title.setLetterSpacing(-0.01f);
        text(names, "iPhone and Apple Watch software, on this phone", 13, DIM);
        brand.addView(names, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView settingsBtn = capsule("⚙ Settings", v -> showSettingsHubDialog());
        brand.addView(settingsBtn, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.leftMargin = -dp(8);
        blp.bottomMargin = dp(18);
        box.addView(brand, blp);

        addUpdateBar();
        // a setup that failed or the app's own end the user has not seen yet (RecordNotice): asks for its log
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.bottomMargin = dp(12);
        box.addView(new RecordNotice(this, null).view(), nlp);
        // nothing set up yet: the panels below say what each needs; this says where to begin
        hint = text(box, "Nothing is set up yet. Tap Set up on iOS 26 or iOS 16 below: it downloads from Apple and is built on this phone.",
                14, DIM);
        hint.setLineSpacing(dp(1.5f), 1f);
        hint.setPadding(dp(4), 0, dp(4), dp(14));
        hint.setVisibility(View.GONE);
        // power saving slows iOS several times over: say so above everything else
        powerWarn = banner(0xff241b0b, ORANGE);
        powerWarn.setOnClickListener(v -> PowerCheck.openSettings(this));
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(-1, -2);
        wlp.bottomMargin = dp(12);
        box.addView(powerWarn, wlp);
        powerWarn.setVisibility(View.GONE);
        adbWarn = banner(0xff142030, 0xff5a9bff);
        adbWarn.setOnClickListener(v -> {
            if (ShizukuBridge.available() && !ShizukuBridge.granted()) {
                WadbPairService.stop(this);
                ShizukuBridge.requestPermission();
            } else {
                wirelessDebugging();
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
        alp.bottomMargin = dp(12);
        box.addView(adbWarn, alp);
        adbWarn.setVisibility(View.GONE);
        addGameSpaceBanner();

        box.addView(buildPanel(p26, "iOS 26", DeviceView.ISLAND, new int[] {0xff5a9bff, 0xff4a5df0, 0xff5b36cf}),
                new LinearLayout.LayoutParams(-1, -2));
        box.addView(buildPanel(p16, "iOS 16", DeviceView.HOME, new int[] {0xff5ad1c8, 0xff2f8fe0, 0xff3a56c9}),
                top(new LinearLayout.LayoutParams(-1, -2), dp(12)));
        box.addView(buildPanel(pWatch, "watchOS", DeviceView.WATCH, null), top(new LinearLayout.LayoutParams(-1, -2), dp(12)));

        footer = text(box, "", 12.5f, FAINT);
        footer.setGravity(Gravity.CENTER);
        footer.setLayoutParams(top(new LinearLayout.LayoutParams(-1, -2), dp(26)));

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.window.OnBackInvokedCallback cb = this::handleHomeBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
            homeBackCallback = cb;
        }
        registerStopDownloadReceiver();

        boolean downloadFromIntent = false;
        boolean installReadyFromIntent = false;
        if (saved == null) {
            showCrashOf(getIntent());
            maybeAutoOpenLastCrashIssue();
            installReadyFromIntent = maybeInstallReadyUpdateFromIntent(getIntent());
            if (!installReadyFromIntent) {
                downloadFromIntent = maybeDownloadUpdateFromIntent(getIntent());
            }
            if (!downloadFromIntent && !installReadyFromIntent) {
                ApkUpdater.ReleaseAsset unfinished = ApkUpdater.loadPendingDownload(this);
                File maybeFinalized = new File(ShareProvider.dir(this), ApkUpdater.APK_FILE_NAME);
                if (unfinished != null && !maybeFinalized.isFile()) {
                    promptUnfinishedUpdate(unfinished);
                } else if (unfinished == null && UpdateCheck.shouldAutoShowWhatsNew(this)) {
                    box.post(() -> showWhatsNewDialog(false));
                }
            }
        }
        // Re-verify any already-downloaded APK on disk (real SHA-256 + signature) & clean only stale/corrupt files
        if (!downloadFromIntent && !ApkUpdater.isDownloadActive()) {
            verifyReadyUpdateAsync();
        }
    }

    private Object homeBackCallback;
    private long lastBackPressMs;

    private void handleHomeBack() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastBackPressMs <= 2000L) {
            finish();
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "Press back again to exit", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleHomeBack();
    }

    private void verifyReadyUpdateAsync() {
        new Thread(() -> {
            if (ApkUpdater.isDownloadActive()) {
                return;
            }
            // Single-pass verification (also recovers a completed APK if the device crashed during final check)
            ApkUpdater.ReadyUpdate valid = ApkUpdater.clearStaleCache(getApplicationContext());
            readyUpdate = valid;
            ApkUpdater.ReleaseAsset stillPending = valid == null ? ApkUpdater.loadPendingDownload(getApplicationContext()) : null;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    showUpdate();
                    if (stillPending != null) {
                        promptUnfinishedUpdate(stillPending);
                    }
                }
            });
        }, "update-ready-verify").start();
    }

    private boolean maybeInstallReadyUpdateFromIntent(Intent i) {
        if (i == null || !i.getBooleanExtra(EXTRA_INSTALL_READY_UPDATE, false)) {
            return false;
        }
        i.removeExtra(EXTRA_INSTALL_READY_UPDATE);
        ApkUpdater.clearReadyInstallNotification(this);
        box.post(this::openVerifiedReadyInstall);
        return true;
    }

    private boolean maybeDownloadUpdateFromIntent(Intent i) {
        if (i == null || !i.getBooleanExtra(EXTRA_DOWNLOAD_UPDATE, false)) {
            return false;
        }
        i.removeExtra(EXTRA_DOWNLOAD_UPDATE);
        UpdateCheck.clearUpdateNotification(this);
        box.post(this::startVerifiedApkUpdate);
        return true;
    }

    private void promptUnfinishedUpdate(ApkUpdater.ReleaseAsset asset) {
        if (asset == null || isFinishing() || isDestroyed()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Update not completed")
                .setMessage("The download for ASoftware " + asset.tag + " was not completed.\n\n"
                        + "Would you like to continue downloading it now? Choosing \"No\" clears the update cache.")
                .setPositiveButton("Continue", (d, w) -> {
                    ApkUpdater.clearCache(this);
                    beginVerifiedApkDownload(asset);
                })
                .setNegativeButton("No", (d, w) -> {
                    ApkUpdater.clearPendingDownload(this);
                    new Thread(() -> ApkUpdater.clearCache(getApplicationContext()), "update-cache-clear").start();
                    Toast.makeText(this, "Update cache cleared.", Toast.LENGTH_SHORT).show();
                })
                .setCancelable(false)
                .show();
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerStopDownloadReceiver() {
        android.content.IntentFilter stopFilter = new android.content.IntentFilter(ApkUpdater.ACTION_STOP_DOWNLOAD);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stopApkDownloadReceiver, stopFilter, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stopApkDownloadReceiver, stopFilter);
        }
    }

    private final android.content.BroadcastReceiver stopApkDownloadReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, Intent intent) {
            if (ApkUpdater.ACTION_STOP_DOWNLOAD.equals(intent != null ? intent.getAction() : null)) {
                ApkUpdater.requestStopDownload(MainActivity.this);
            }
        }
    };

    @Override
    protected void onDestroy() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && homeBackCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                    (android.window.OnBackInvokedCallback) homeBackCallback);
            homeBackCallback = null;
        }
        try {
            unregisterReceiver(stopApkDownloadReceiver);
        } catch (IllegalArgumentException ignored) {
            // already unregistered
        }
        if (!ApkUpdater.isDownloadActive()) {
            new Thread(() -> ApkUpdater.clearStaleCache(getApplicationContext()), "update-cache-close").start();
        }
        super.onDestroy();
    }

    @Override
    protected void onStart() {
        super.onStart();
        showUpdate();
        verifyReadyUpdateAsync();
        // Check immediately every time the app is entered (cold launch or returning from background)
        UpdateCheck.checkOnStart(this, this::showUpdate);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // If a verified update is downloaded & waiting to be installed, post the blue Android status-bar notification
        ApkUpdater.ReadyUpdate ru = readyUpdate != null ? readyUpdate : ApkUpdater.loadReadyUpdate(this);
        if (ru != null) {
            ApkUpdater.postReadyInstallNotification(getApplicationContext(), ru.tag);
        }
        // Check in the background when leaving the app so a newly published build notifies via status bar
        UpdateCheck.checkInBackground(getApplicationContext());
    }

    /** Opened again from the crash or update notification (CLEAR_TOP | SINGLE_TOP). */
    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        showCrashOf(i);
        if (!maybeInstallReadyUpdateFromIntent(i)) {
            maybeDownloadUpdateFromIntent(i);
        }
    }

    /** The report of the crash notification @i came from (its record, else the newest). */
    private void showCrashOf(Intent i) {
        if (i == null || !i.hasExtra(EXTRA_CRASH)) {
            return;
        }
        String id = i.getStringExtra(EXTRA_CRASH);
        i.removeExtra(EXTRA_CRASH);
        CrashReport.show(this, CrashReport.byId(this, id));
    }

    @Override
    protected void onResume() {
        super.onResume();
        android.content.IntentFilter f = new android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(powerChanged, f, RECEIVER_NOT_EXPORTED);   // a system broadcast still comes
        } else {
            registerReceiver(powerChanged, f);
        }
        shown = "";
        follow.run();
        showUpdate();
        showGameSpaceBanner();
        if (pendingInstallApk != null && pendingInstallApk.isFile() && getPackageManager().canRequestPackageInstalls()) {
            File apk = pendingInstallApk;
            pendingInstallApk = null;
            ApkUpdater.launchInstaller(this, apk);
        }
        powerWarn.postDelayed(powerRecheck, 3_000);
        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
            // Shizuku unavailable
        }
    }

    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizukuPermListener = (req, res) -> {
        if (req == ShizukuBridge.REQ_PERMISSION && res == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            WadbPairService.stop(this);
            MemoryCleaner.setEnabled(this, true);
            runOnUiThread(() -> {
                if (!isFinishing()) {
                    shown = "";
                    showSettings();
                    Toast.makeText(this, "Shizuku granted. Pairing search stopped; Free memory is now active.", Toast.LENGTH_LONG).show();
                }
            });
        }
    };

    @Override
    protected void onPause() {
        try {
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
            // Shizuku unavailable
        }
        unregisterReceiver(powerChanged);
        powerWarn.removeCallbacks(powerRecheck);
        footer.removeCallbacks(follow);
        super.onPause();
    }

    private void addGameSpaceBanner() {
        gameSpaceBar = new LinearLayout(this);
        gameSpaceBar.setOrientation(LinearLayout.VERTICAL);
        gameSpaceBar.setBackground(round(0xff241b0b, 18));
        gameSpaceBar.setPadding(dp(16), dp(12), dp(16), dp(10));
        gameSpaceText = text(gameSpaceBar, "", 13.5f, ORANGE);
        gameSpaceText.setLineSpacing(dp(1.5f), 1f);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(6), 0, 0);
        TextView openSettings = link("App settings", ORANGE, v -> GameEnvGuard.openGameSpaceSettings(this, gameSpacePkg));
        openSettings.setPadding(0, dp(4), dp(18), dp(4));
        TextView dismiss = link("Dismiss", 0xffa87a32, v -> {
            GameEnvGuard.dismissBanner(this);
            showGameSpaceBanner();
        });
        dismiss.setPadding(0, dp(4), dp(8), dp(4));
        actions.addView(openSettings);
        actions.addView(dismiss);
        gameSpaceBar.addView(actions);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        box.addView(gameSpaceBar, lp);
        gameSpaceBar.setVisibility(View.GONE);
    }

    private void showGameSpaceBanner() {
        if (gameSpaceBar == null) {
            return;
        }
        if (GameEnvGuard.isBannerDismissed(this)) {
            gameSpaceBar.setVisibility(View.GONE);
            return;
        }
        if (gameSpacePkg == null) {
            gameSpacePkg = GameEnvGuard.detectGameSpacePackage(this);
        }
        if (gameSpacePkg == null) {
            gameSpaceBar.setVisibility(View.GONE);
            return;
        }
        gameSpaceText.setText(GameEnvGuard.warningMessage(gameSpacePkg));
        gameSpaceBar.setVisibility(View.VISIBLE);
    }

    /**
     * The notice that a newer release is out, hidden until the check says so: the version line with
     * its two links, and under it the text the release notes may carry for the app.
     */
    private void addUpdateBar() {
        updateBar = new LinearLayout(this);
        updateBar.setOrientation(LinearLayout.VERTICAL);
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(16), dp(6), dp(6), dp(6));
        updateText = text(line, "", 14, 0xff8cc4ff);
        updateText.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        updateGet = link("Get it", 0xff8cc4ff, v -> startVerifiedApkUpdate());
        line.addView(updateGet);
        updateDismiss = link("Dismiss", 0xff5f84ad, v -> {
            UpdateCheck.Notice n = UpdateCheck.toShow(this);
            if (n != null) {
                UpdateCheck.dismiss(this, n.tag);
            }
            showUpdate();
        });
        line.addView(updateDismiss);
        updateBar.addView(line);
        // full width under the line, not squeezed beside the links: it can run to a few lines
        updateNote = text(updateBar, "", 13.5f, 0xffd1d1d6);
        updateNote.setPadding(dp(16), 0, dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        box.addView(updateBar, lp);
        updateBar.setOnClickListener(v -> startVerifiedApkUpdate());
        updateBar.setVisibility(View.GONE);
    }

    private void showUpdate() {
        showWorks();        // the update check's thread may just have fetched the list of tested phones
        ApkUpdater.ReadyUpdate ru = readyUpdate;
        if (ru != null && ru.apkFile != null && ru.apkFile.isFile()) {
            updateBar.setVisibility(View.VISIBLE);
            android.graphics.drawable.GradientDrawable blueBg = round(0xff0f2540, 18);
            blueBg.setStroke(Math.max(1, dp(0.75f)), 0xff2e6bb8);
            updateBar.setBackground(blueBg);
            updateText.setTextColor(0xff8cc4ff);
            updateGet.setTextColor(0xff6cb2ff);
            updateDismiss.setTextColor(0xff7ca0c8);
            updateText.setText("Install your update (" + ru.tag + ")");
            updateNote.setText("Downloaded & SHA-256 verified. Tap to install now.");
            updateNote.setVisibility(View.VISIBLE);
            updateGet.setText("Install now");
            updateGet.setOnClickListener(v -> openVerifiedReadyInstall());
            updateBar.setOnClickListener(v -> openVerifiedReadyInstall());
            updateDismiss.setText("Delete");
            updateDismiss.setOnClickListener(v -> {
                readyUpdate = null;
                new Thread(() -> ApkUpdater.clearCache(getApplicationContext()), "update-ready-del").start();
                showUpdate();
                Toast.makeText(this, "Downloaded update removed.", Toast.LENGTH_SHORT).show();
            });
        } else {
            UpdateCheck.Notice n = UpdateCheck.toShow(this);
            updateBar.setVisibility(n == null ? View.GONE : View.VISIBLE);
            if (n != null) {
                // background, accent, the dimmer Dismiss: the blue it always had, the power warning's
                // amber, or red for a release that fixes something that hurts
                int bg = 0xff0f2136, accent = 0xff8cc4ff, dim = 0xff5f84ad;
                if (n.level == UpdateCheck.CRITICAL) {
                    bg = 0xff2a0f0e;
                    accent = RED;
                    dim = 0xffb0524c;
                } else if (n.level == UpdateCheck.IMPORTANT) {
                    bg = 0xff241b0b;
                    accent = ORANGE;
                    dim = 0xffa87a32;
                }
                updateBar.setBackground(round(bg, 18));
                updateText.setTextColor(accent);
                updateGet.setTextColor(accent);
                updateDismiss.setTextColor(dim);
                updateText.setText(n.tag + " is out (this is " + UpdateCheck.version(this) + ")");
                updateNote.setText(n.text == null ? "" : n.text);
                updateNote.setVisibility(n.text == null ? View.GONE : View.VISIBLE);
                updateGet.setText("Get it");
                updateGet.setOnClickListener(v -> startVerifiedApkUpdate());
                updateBar.setOnClickListener(v -> startVerifiedApkUpdate());
                updateDismiss.setText("Dismiss");
                updateDismiss.setOnClickListener(v -> {
                    UpdateCheck.Notice curN = UpdateCheck.toShow(this);
                    if (curN != null) {
                        UpdateCheck.dismiss(this, curN.tag);
                    }
                    showUpdate();
                });
            }
        }
        if (updateValue != null) {
            updateValue.setText(!UpdateCheck.enabled(this) ? "Off"
                    : UpdateCheck.useForkChannel(this) ? "Fork CI" : "Upstream");
        }
    }

    private void showUpdateDialog() {
        final int current = !UpdateCheck.enabled(this) ? 2 : UpdateCheck.useForkChannel(this) ? 1 : 0;
        final AlertDialog[] dlgRef = new AlertDialog[1];

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(22), dp(18), dp(18), dp(8));
        TextView titleTxt = new TextView(this);
        titleTxt.setText("Updates");
        titleTxt.setTextSize(18.5f);
        titleTxt.setTypeface(Typeface.DEFAULT_BOLD);
        titleTxt.setTextColor(0xfff5f5f7);
        titleRow.addView(titleTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView verPill = makeCompatBadge("v" + UpdateCheck.version(this), 0xff8cc4ff, 0x220a84ff, 0x550a84ff);
        titleRow.addView(verPill);

        TextView helpBtn = new TextView(this);
        helpBtn.setText("?");
        helpBtn.setTextSize(14);
        helpBtn.setTypeface(Typeface.DEFAULT_BOLD);
        helpBtn.setTextColor(0xffd1d1d6);
        helpBtn.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable helpBg = new android.graphics.drawable.GradientDrawable();
        helpBg.setColor(0xff26262a);
        helpBg.setCornerRadius(dp(14));
        helpBtn.setBackground(helpBg);
        helpBtn.setOnClickListener(v -> showUpdatesHelpDialog());
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(28), dp(28));
        hlp.leftMargin = dp(8);
        titleRow.addView(helpBtn, hlp);

        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(18), dp(6), dp(18), dp(16));

        // Card 1: Current Channel & Branch summary -> taps into Channel submenu
        addCompatSectionHeader(listBox, "ACTIVE CHANNEL & BRANCH", 4);
        LinearLayout chCard = makeCompatCard(0xff19191c, 0xff26262a);
        LinearLayout chRow = new LinearLayout(this);
        chRow.setOrientation(LinearLayout.HORIZONTAL);
        chRow.setGravity(Gravity.CENTER_VERTICAL);
        chRow.setMinimumHeight(dp(58));
        chRow.setPadding(dp(14), dp(12), dp(14), dp(12));

        View dot = new View(this);
        android.graphics.drawable.GradientDrawable dotBg = new android.graphics.drawable.GradientDrawable();
        dotBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dotBg.setColor(current == 2 ? 0xff636366 : 0xff30d158);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotLp.rightMargin = dp(10);
        chRow.addView(dot, dotLp);

        LinearLayout chCol = new LinearLayout(this);
        chCol.setOrientation(LinearLayout.VERTICAL);
        chCol.setPadding(0, 0, dp(10), 0);
        TextView chTitle = new TextView(this);
        chTitle.setText(current == 1 ? "Fork CI (JONIMONI09)"
                : current == 0 ? "Upstream (alpersamur3)"
                : "Updates Off");
        chTitle.setTextSize(14.5f);
        chTitle.setTypeface(Typeface.DEFAULT_BOLD);
        chTitle.setTextColor(0xfff2f2f7);
        chCol.addView(chTitle);

        TextView chSub = new TextView(this);
        chSub.setText(current == 1 ? "Branch: work-ci-branch · Fork test builds"
                : current == 0 ? "Branch: main · Official upstream releases"
                : "Automatic update checks disabled");
        chSub.setTextSize(12);
        chSub.setTextColor(0xffa1a1aa);
        chSub.setPadding(0, dp(2), 0, 0);
        chCol.addView(chSub);
        chRow.addView(chCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView chRight = new TextView(this);
        chRight.setText("Change ›");
        chRight.setTextSize(13);
        chRight.setTextColor(LINK);
        chRow.addView(chRight);
        chRow.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showUpdateChannelDialog();
        });
        chCard.addView(chRow);
        listBox.addView(chCard);

        // Card 2: Quick Actions & Submenu
        addCompatSectionHeader(listBox, "ACTIONS", 14);
        LinearLayout actCard = makeCompatCard(0xff19191c, 0xff26262a);
        boolean hasReady = readyUpdate != null && readyUpdate.apkFile != null && readyUpdate.apkFile.isFile();
        String[][] actions = {
                {
                        hasReady ? "Install downloaded update (" + readyUpdate.tag + ")" : "Check & download now",
                        hasReady ? "Verified APK is ready on disk — tap to install" : "Checks for a new build or verifies an existing APK"
                },
                {"View What's New", "Read verified changes in this installed build"},
                {"More update options", "What's New auto-popup, GitHub releases & cache"}
        };
        for (int i = 0; i < actions.length; i++) {
            final int idx = i;
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(LINE);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
                dlp.leftMargin = dp(14);
                dlp.rightMargin = dp(14);
                actCard.addView(div, dlp);
            }
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setMinimumHeight(dp(54));
            r.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(0, 0, dp(10), 0);
            TextView t = new TextView(this);
            t.setText(actions[i][0]);
            t.setTextSize(14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(i == 0 ? (hasReady ? 0xff6be38a : LINK) : 0xfff2f2f7);
            col.addView(t);
            TextView s = new TextView(this);
            s.setText(actions[i][1]);
            s.setTextSize(11.5f);
            s.setTextColor(0xffa1a1aa);
            s.setPadding(0, dp(2), 0, 0);
            col.addView(s);
            r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView chev = new TextView(this);
            chev.setText("›");
            chev.setTextSize(18);
            chev.setTextColor(0xff636366);
            r.addView(chev);
            r.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                if (idx == 0) {
                    if (hasReady) {
                        openVerifiedReadyInstall();
                    } else {
                        startVerifiedApkUpdate();
                    }
                } else if (idx == 1) {
                    showWhatsNewDialog(true);
                } else {
                    showUpdateOptionsDialog();
                }
            });
            actCard.addView(r);
        }
        listBox.addView(actCard);

        ScrollView sc = new ScrollView(this);
        sc.addView(listBox);
        dlgRef[0] = new AlertDialog.Builder(this)
                .setCustomTitle(titleRow)
                .setView(sc)
                .setNegativeButton("Close", null)
                .show();
    }

    /** Submenu for choosing the update channel / branch. */
    private void showUpdateChannelDialog() {
        final int current = !UpdateCheck.enabled(this) ? 2 : UpdateCheck.useForkChannel(this) ? 1 : 0;
        final AlertDialog[] dlgRef = new AlertDialog[1];

        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(18), dp(12), dp(18), dp(16));

        LinearLayout chCard = makeCompatCard(0xff19191c, 0xff26262a);
        String[] chTitles = {"Fork CI (JONIMONI09)", "Upstream (alpersamur3)", "Off"};
        String[] chSubs = {
                "Branch: work-ci-branch · Latest Issue #92 & UX builds",
                "Branch: main · Official releases (different signing key)",
                "Disable automatic update checks & notifications"
        };
        int[] chMap = {1, 0, 2};
        for (int i = 0; i < 3; i++) {
            final int which = chMap[i];
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(LINE);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
                dlp.leftMargin = dp(14);
                dlp.rightMargin = dp(14);
                chCard.addView(div, dlp);
            }
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setMinimumHeight(dp(56));
            r.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(0, 0, dp(10), 0);
            TextView t = new TextView(this);
            t.setText(chTitles[i]);
            t.setTextSize(14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(0xfff2f2f7);
            col.addView(t);
            TextView s = new TextView(this);
            s.setText(chSubs[i]);
            s.setTextSize(11.5f);
            s.setTextColor(0xffa1a1aa);
            s.setPadding(0, dp(2), 0, 0);
            col.addView(s);
            r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView chk = new TextView(this);
            chk.setText(current == which ? "●" : "");
            chk.setTextSize(14);
            chk.setTypeface(Typeface.DEFAULT_BOLD);
            chk.setTextColor(0xff30d158);
            r.addView(chk);
            r.setOnClickListener(v -> {
                boolean switchingStream = which != 2 && current != 2 && which != current;
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                if (switchingStream) {
                    new AlertDialog.Builder(this)
                            .setTitle("Different signing key warning")
                            .setMessage("Switching between Upstream (alpersamur3) and Fork CI (JONIMONI09) uses a "
                                    + "different Android signing key. Android will require uninstalling the current app "
                                    + "first, which deletes app data unless you back it up beforehand.\n\nSwitch channel anyway?")
                            .setPositiveButton("Switch channel", (d2, w2) -> {
                                applyUpdateChannel(which);
                                showUpdateDialog();
                            })
                            .setNegativeButton("Cancel", (d2, w2) -> showUpdateDialog())
                            .show();
                } else {
                    applyUpdateChannel(which);
                    showUpdateDialog();
                }
            });
            chCard.addView(r);
        }
        listBox.addView(chCard);

        ScrollView sc = new ScrollView(this);
        sc.addView(listBox);
        dlgRef[0] = new AlertDialog.Builder(this)
                .setTitle("Update Channel & Branch")
                .setView(sc)
                .setNegativeButton("Back", (d, w) -> showUpdateDialog())
                .show();
    }

    /** Submenu for extra update preferences & links (What's New toggle, GitHub releases, cache cleanup). */
    private void showUpdateOptionsDialog() {
        final AlertDialog[] dlgRef = new AlertDialog[1];
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(18), dp(12), dp(18), dp(16));

        LinearLayout optCard = makeCompatCard(0xff19191c, 0xff26262a);
        android.widget.Switch swWhatsNew = addPerfCardSwitch(optCard, false,
                "Show What's New after updates",
                "Displays a short verified summary of changes once after installing a new build.",
                null, 0, UpdateCheck.showWhatsNewEnabled(this));
        swWhatsNew.setOnCheckedChangeListener((btn, isChecked) -> {
            UpdateCheck.setShowWhatsNewEnabled(this, isChecked);
            Toast.makeText(this, isChecked
                    ? "What's New enabled for future updates"
                    : "What's New hidden for future updates", Toast.LENGTH_SHORT).show();
        });

        View div1 = new View(this);
        div1.setBackgroundColor(LINE);
        LinearLayout.LayoutParams dlp1 = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
        dlp1.leftMargin = dp(14);
        dlp1.rightMargin = dp(14);
        optCard.addView(div1, dlp1);

        LinearLayout ghRow = new LinearLayout(this);
        ghRow.setOrientation(LinearLayout.HORIZONTAL);
        ghRow.setGravity(Gravity.CENTER_VERTICAL);
        ghRow.setMinimumHeight(dp(54));
        ghRow.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout ghCol = new LinearLayout(this);
        ghCol.setOrientation(LinearLayout.VERTICAL);
        TextView ghT = new TextView(this);
        ghT.setText("Open GitHub releases");
        ghT.setTextSize(14);
        ghT.setTypeface(Typeface.DEFAULT_BOLD);
        ghT.setTextColor(0xfff2f2f7);
        ghCol.addView(ghT);
        TextView ghS = new TextView(this);
        ghS.setText("View all builds & changelogs in your browser");
        ghS.setTextSize(11.5f);
        ghS.setTextColor(0xffa1a1aa);
        ghS.setPadding(0, dp(2), 0, 0);
        ghCol.addView(ghS);
        ghRow.addView(ghCol, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView ghChev = new TextView(this);
        ghChev.setText("›");
        ghChev.setTextSize(18);
        ghChev.setTextColor(0xff636366);
        ghRow.addView(ghChev);
        ghRow.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(UpdateCheck.releasePage(this))));
            } catch (android.content.ActivityNotFoundException e) {
                Toast.makeText(this, UpdateCheck.releasePage(this), Toast.LENGTH_LONG).show();
            }
        });
        optCard.addView(ghRow);

        if (readyUpdate != null && readyUpdate.apkFile != null && readyUpdate.apkFile.isFile()) {
            View div2 = new View(this);
            div2.setBackgroundColor(LINE);
            LinearLayout.LayoutParams dlp2 = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
            dlp2.leftMargin = dp(14);
            dlp2.rightMargin = dp(14);
            optCard.addView(div2, dlp2);

            LinearLayout clrRow = new LinearLayout(this);
            clrRow.setOrientation(LinearLayout.HORIZONTAL);
            clrRow.setGravity(Gravity.CENTER_VERTICAL);
            clrRow.setMinimumHeight(dp(54));
            clrRow.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout clrCol = new LinearLayout(this);
            clrCol.setOrientation(LinearLayout.VERTICAL);
            TextView clrT = new TextView(this);
            clrT.setText("Delete downloaded APK (" + readyUpdate.tag + ")");
            clrT.setTextSize(14);
            clrT.setTypeface(Typeface.DEFAULT_BOLD);
            clrT.setTextColor(RED);
            clrCol.addView(clrT);
            TextView clrS = new TextView(this);
            clrS.setText("Removes the cached update file from storage");
            clrS.setTextSize(11.5f);
            clrS.setTextColor(0xffa1a1aa);
            clrS.setPadding(0, dp(2), 0, 0);
            clrCol.addView(clrS);
            clrRow.addView(clrCol, new LinearLayout.LayoutParams(0, -2, 1f));
            clrRow.setOnClickListener(v -> {
                readyUpdate = null;
                new Thread(() -> ApkUpdater.clearCache(getApplicationContext()), "update-opt-clear").start();
                showUpdate();
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                Toast.makeText(this, "Downloaded update removed.", Toast.LENGTH_SHORT).show();
            });
            optCard.addView(clrRow);
        }

        listBox.addView(optCard);
        ScrollView sc = new ScrollView(this);
        sc.addView(listBox);
        dlgRef[0] = new AlertDialog.Builder(this)
                .setTitle("More Update Options")
                .setView(sc)
                .setNegativeButton("Back", (d, w) -> showUpdateDialog())
                .show();
    }

    /** Short plain-English guide for the Updates menu. */
    private void showUpdatesHelpDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Updates Guide")
                .setMessage(
                        "• Active Channel & Branch: Shows which repository and branch your updates come from "
                                + "(Fork CI uses work-ci-branch; Upstream uses main). Tap Change to switch.\n\n"
                                + "• Check & download now: Checks GitHub Releases, downloads the APK with live progress, "
                                + "and verifies SHA-256 checksum, package name, and signing key before installing.\n\n"
                                + "• Crash-safe cache: Verified downloads survive app closes or tablet reboots and are "
                                + "re-verified automatically before installation.\n\n"
                                + "• View What's New: Shows the CI-verified summary of changes bundled in your installed build.")
                .setPositiveButton("Got it", null)
                .show();
    }

    /** Shows the CI-verified What's New release notes bundled in assets/whats_new.txt. */
    private void showWhatsNewDialog(boolean manual) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        String notes = UpdateCheck.readBundledWhatsNew(this);
        if (notes.isEmpty()) {
            if (manual) {
                notes = "What's New in v" + UpdateCheck.version(this) + "\n\n"
                        + "- No bundled release notes found in this local build.\n"
                        + "- CI builds automatically generate and verify What's New from real git commits.";
            } else {
                UpdateCheck.markWhatsNewSeen(this);
                return;
            }
        }
        UpdateCheck.markWhatsNewSeen(this);

        // Parse optional header line ("What's New in ...") and individual bullet items
        String headerLine = "What's New";
        java.util.ArrayList<String> items = new java.util.ArrayList<>();
        for (String raw : notes.split("\r?\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (items.isEmpty() && line.toLowerCase(java.util.Locale.ROOT).startsWith("what's new")) {
                headerLine = line;
            } else if (line.startsWith("- ") || line.startsWith("• ") || line.startsWith("* ")) {
                items.add(line.substring(2).trim());
            } else {
                items.add(line);
            }
        }
        if (items.isEmpty()) {
            items.add(notes);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(16));

        // Hero header row
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTxt = new TextView(this);
        titleTxt.setText("What's New");
        titleTxt.setTextSize(20);
        titleTxt.setTypeface(Typeface.DEFAULT_BOLD);
        titleTxt.setTextColor(0xfff5f5f7);
        head.addView(titleTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(makeCompatBadge("v" + UpdateCheck.version(this), 0xff6be38a, 0x2230d158, 0x5530d158));
        root.addView(head);

        TextView sub = new TextView(this);
        sub.setText(headerLine.equals("What's New")
                ? "Verified changes in this build"
                : headerLine + " · Verified from git commits");
        sub.setTextSize(12);
        sub.setTextColor(0xff8e8e93);
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        // Structured dark tonal card with individual bullet rows + subtle staggered fade-in
        LinearLayout card = makeCompatCard(0xff19191c, 0xff26262a);
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(LINE);
                card.addView(div, new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f))));
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            row.setPadding(dp(14), dp(11), dp(14), dp(11));

            TextView dot = new TextView(this);
            dot.setText("●");
            dot.setTextSize(9);
            dot.setTextColor(0xff0a84ff);
            dot.setPadding(0, dp(4), dp(10), 0);
            row.addView(dot, new LinearLayout.LayoutParams(-2, -2));

            TextView txt = new TextView(this);
            txt.setText(items.get(i));
            txt.setTextSize(13.5f);
            txt.setTextColor(0xffe5e5ea);
            txt.setLineSpacing(dp(3), 1f);
            row.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));

            row.setAlpha(0f);
            row.setTranslationY(dp(6));
            row.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(Math.min(i * 45L, 270L))
                    .setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
            card.addView(row);
        }
        root.addView(card);

        // In-sheet dark-styled action footer
        final AlertDialog[] dlgRef = new AlertDialog[1];
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.topMargin = dp(16);

        TextView btnHide = new TextView(this);
        btnHide.setText("Hide future updates");
        btnHide.setTextSize(13);
        btnHide.setTextColor(0xff8e8e93);
        btnHide.setPadding(dp(4), dp(10), dp(12), dp(10));
        btnHide.setOnClickListener(v -> {
            UpdateCheck.setShowWhatsNewEnabled(this, false);
            safeDismiss(dlgRef[0]);
            Toast.makeText(this, "What's New hidden for future updates (re-enable anytime under Settings > Updates).", Toast.LENGTH_LONG).show();
        });
        footer.addView(btnHide, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView btnOk = new TextView(this);
        btnOk.setText("Got it");
        btnOk.setTextSize(13.5f);
        btnOk.setTypeface(Typeface.DEFAULT_BOLD);
        btnOk.setTextColor(0xffffffff);
        btnOk.setPadding(dp(22), dp(10), dp(22), dp(10));
        android.graphics.drawable.GradientDrawable okBg = new android.graphics.drawable.GradientDrawable();
        okBg.setColor(0xff0a84ff);
        okBg.setCornerRadius(dp(11));
        btnOk.setBackground(okBg);
        btnOk.setOnClickListener(v -> safeDismiss(dlgRef[0]));
        footer.addView(btnOk, new LinearLayout.LayoutParams(-2, -2));

        root.addView(footer, flp);

        ScrollView sc = new ScrollView(this);
        sc.addView(root);
        dlgRef[0] = new AlertDialog.Builder(this)
                .setView(sc)
                .show();
    }

    private void applyUpdateChannel(int which) {
        UpdateCheck.setEnabled(this, which != 2);
        UpdateCheck.setUseForkChannel(this, which == 1);
        showUpdate();
        UpdateCheck.check(this, this::showUpdate);
    }

    private void startVerifiedApkUpdate() {
        UpdateCheck.clearUpdateNotification(this);
        if (SetupService.busy() || Guest.running()) {
            new AlertDialog.Builder(this)
                    .setTitle("Update paused")
                    .setMessage("Setup or iOS is currently running. Finish or stop it first, then run the update.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        boolean fork = UpdateCheck.useForkChannel(this);
        AlertDialog progress = new AlertDialog.Builder(this)
                .setTitle("Connecting to GitHub")
                .setMessage("Checking latest release (" + (fork ? "Fork CI" : "Upstream") + ")…")
                .setCancelable(false)
                .show();
        new Thread(() -> {
            try {
                ApkUpdater.ReleaseAsset asset = ApkUpdater.fetchLatest(this, fork);
                String installed = UpdateCheck.version(this);
                boolean isNewer = UpdateCheck.newer(asset.tag, installed);
                long freeBytes = getFilesDir().getUsableSpace();
                String dlMb = asset.sizeBytes > 0 ? String.format(java.util.Locale.US, "%.1f MB", asset.sizeBytes / (1024.0 * 1024.0)) : "unknown size";
                String freeStr = freeBytes >= (1L << 30)
                        ? String.format(java.util.Locale.US, "%.1f GB", freeBytes / (double) (1L << 30))
                        : (freeBytes >> 20) + " MB";
                runOnUiThread(() -> {
                    safeDismiss(progress);
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (!isNewer) {
                        new AlertDialog.Builder(this)
                                .setTitle("App is up to date")
                                .setMessage("Installed version: " + installed
                                        + "\nLatest release: " + asset.tag
                                        + "\nDownload size: " + dlMb
                                        + "\nFree device storage: " + freeStr
                                        + "\n\nYou already have the latest version installed. You can clear the update cache and force a fresh reinstall if needed.")
                                .setPositiveButton("OK", null)
                                .setNeutralButton("Force reinstall", (d, w) -> {
                                    pendingInstallApk = null;
                                    ApkUpdater.clearCache(this);
                                    beginVerifiedApkDownload(asset);
                                })
                                .show();
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("Download " + asset.tag + "?")
                            .setMessage("Installed version: " + installed
                                    + "\nLatest release: " + asset.tag
                                    + "\nAPK file: " + asset.assetName
                                    + "\nDownload size: " + dlMb
                                    + "\nFree device storage: " + freeStr
                                    + "\n\nThe app checks for an already-downloaded verified copy first, then verifies ZIP structure, package name, signing key, and SHA-256 before installing.")
                            .setPositiveButton("Download", (d, w) -> {
                                pendingInstallApk = null;
                                beginVerifiedApkDownload(asset);
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    safeDismiss(progress);
                    if (!isFinishing() && !isDestroyed()) {
                        new AlertDialog.Builder(this)
                                .setTitle("Connection failed")
                                .setMessage(String.valueOf(e.getMessage()))
                                .setPositiveButton("Retry", (d, w) -> startVerifiedApkUpdate())
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                });
            }
        }, "apk-updater-check").start();
    }

    /** AAA dark-card update progress & truthful verification sheet with progressive reveal and blue breathing dot animation. */
    private final class UpdateProgressSheet {
        final AlertDialog dialog;
        final android.widget.ProgressBar bar;
        final View headerDot;
        final TextView tvStatus, tvBytes, tvSummary;
        final LinearLayout[] stepRows = new LinearLayout[4];
        final View[] stepDots = new View[4];
        final boolean[] stepDone = new boolean[4];
        final TextView[] stepLabels = new TextView[4];
        final LinearLayout actionRow;
        final TextView btnPrimary, btnSecondary;
        int currentProgress = 0;

        private android.animation.ObjectAnimator progressAnim;
        private android.animation.ObjectAnimator headerBreatheAnim;
        private android.animation.ObjectAnimator stepBreatheAnim;
        private int breathingIndex = -1;

        private android.graphics.drawable.GradientDrawable makeStatusDot(int fillColor, int ringColor) {
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            d.setColor(fillColor);
            if (ringColor != 0) {
                d.setStroke(dp(2), ringColor);
            }
            return d;
        }

        private android.animation.ObjectAnimator createBreathingAnimator(View target) {
            android.animation.PropertyValuesHolder sx = android.animation.PropertyValuesHolder.ofFloat("scaleX", 0.72f, 1.28f);
            android.animation.PropertyValuesHolder sy = android.animation.PropertyValuesHolder.ofFloat("scaleY", 0.72f, 1.28f);
            android.animation.PropertyValuesHolder a = android.animation.PropertyValuesHolder.ofFloat("alpha", 0.40f, 1.0f);
            android.animation.ObjectAnimator anim = android.animation.ObjectAnimator.ofPropertyValuesHolder(target, sx, sy, a);
            anim.setDuration(900);
            anim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            anim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            anim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            return anim;
        }

        UpdateProgressSheet(String tag, String assetName, boolean allowStop) {
            LinearLayout root = new LinearLayout(MainActivity.this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(20), dp(16), dp(20), dp(16));

            TextView tvTitle = new TextView(MainActivity.this);
            tvTitle.setText("ASoftware Update — " + tag);
            tvTitle.setTextSize(17.5f);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setTextColor(0xfff5f5f7);
            root.addView(tvTitle);

            TextView tvAsset = new TextView(MainActivity.this);
            tvAsset.setText(assetName);
            tvAsset.setTextSize(12);
            tvAsset.setTextColor(0xff98989f);
            tvAsset.setPadding(0, dp(2), 0, dp(12));
            root.addView(tvAsset);

            // Progress card
            LinearLayout progCard = makeCompatCard(0xff19191c, 0xff26262a);
            progCard.setPadding(dp(14), dp(12), dp(14), dp(12));

            LinearLayout progHead = new LinearLayout(MainActivity.this);
            progHead.setOrientation(LinearLayout.HORIZONTAL);
            progHead.setGravity(Gravity.CENTER_VERTICAL);

            headerDot = new View(MainActivity.this);
            headerDot.setBackground(makeStatusDot(0xff0a84ff, 0x440a84ff));
            LinearLayout.LayoutParams hdlp = new LinearLayout.LayoutParams(dp(9), dp(9));
            hdlp.rightMargin = dp(8);
            progHead.addView(headerDot, hdlp);
            headerBreatheAnim = createBreathingAnimator(headerDot);
            headerBreatheAnim.start();

            tvStatus = new TextView(MainActivity.this);
            tvStatus.setText("Preparing…");
            tvStatus.setTextSize(13);
            tvStatus.setTypeface(Typeface.DEFAULT_BOLD);
            tvStatus.setTextColor(0xff8cc4ff);
            tvStatus.setSingleLine(true);
            tvStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tvStatus.setPadding(0, 0, dp(8), 0);
            progHead.addView(tvStatus, new LinearLayout.LayoutParams(0, -2, 1f));

            tvBytes = new TextView(MainActivity.this);
            tvBytes.setText("");
            tvBytes.setTextSize(12);
            tvBytes.setTextColor(0xffa1a1aa);
            progHead.addView(tvBytes, new LinearLayout.LayoutParams(-2, -2));
            progCard.addView(progHead);

            bar = new android.widget.ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgress(0);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff0a84ff));
            bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff2c2c34));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(8));
            blp.topMargin = dp(10);
            progCard.addView(bar, blp);
            root.addView(progCard);

            // 4 Truthful Verification Steps Card — revealed progressively ONLY as each prior step finishes
            LinearLayout stepsCard = makeCompatCard(0xff19191c, 0xff26262a);
            stepsCard.setPadding(dp(14), dp(10), dp(14), dp(10));
            String[] names = {
                    "Check existing APK & SHA-256",
                    "Download release APK",
                    "Verify SHA-256 checksum",
                    "Verify package & signing key"
            };
            for (int i = 0; i < 4; i++) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(6), 0, dp(6));
                row.setVisibility(View.GONE);

                LinearLayout dotBox = new LinearLayout(MainActivity.this);
                dotBox.setGravity(Gravity.CENTER);
                View dot = new View(MainActivity.this);
                dot.setBackground(makeStatusDot(0xff0a84ff, 0x440a84ff));
                dotBox.addView(dot, new LinearLayout.LayoutParams(dp(9), dp(9)));
                row.addView(dotBox, new LinearLayout.LayoutParams(dp(24), dp(20)));

                TextView lbl = new TextView(MainActivity.this);
                lbl.setText(names[i]);
                lbl.setTextSize(13);
                lbl.setTextColor(0xfff5f5f7);
                row.addView(lbl, new LinearLayout.LayoutParams(0, -2, 1f));

                stepsCard.addView(row);
                stepRows[i] = row;
                stepDots[i] = dot;
                stepLabels[i] = lbl;
            }
            LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(-1, -2);
            sclp.topMargin = dp(10);
            root.addView(stepsCard, sclp);

            tvSummary = new TextView(MainActivity.this);
            tvSummary.setTextSize(12);
            tvSummary.setTextColor(0xffc7e6cf);
            tvSummary.setVisibility(View.GONE);
            tvSummary.setPadding(dp(12), dp(10), dp(12), dp(10));
            android.graphics.drawable.GradientDrawable okBg = new android.graphics.drawable.GradientDrawable();
            okBg.setColor(0xff142419);
            okBg.setCornerRadius(dp(12));
            okBg.setStroke(Math.max(1, dp(0.75f)), 0xff2c5e3b);
            tvSummary.setBackground(okBg);
            LinearLayout.LayoutParams sulp = new LinearLayout.LayoutParams(-1, -2);
            sulp.topMargin = dp(10);
            root.addView(tvSummary, sulp);

            actionRow = new LinearLayout(MainActivity.this);
            actionRow.setOrientation(LinearLayout.HORIZONTAL);
            actionRow.setGravity(Gravity.END);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, -2);
            alp.topMargin = dp(14);

            btnSecondary = new TextView(MainActivity.this);
            btnSecondary.setText(allowStop ? "Stop" : "Close");
            btnSecondary.setTextSize(13.5f);
            btnSecondary.setTypeface(Typeface.DEFAULT_BOLD);
            btnSecondary.setTextColor(0xffa1a1aa);
            btnSecondary.setPadding(dp(16), dp(10), dp(16), dp(10));
            actionRow.addView(btnSecondary);

            btnPrimary = new TextView(MainActivity.this);
            btnPrimary.setText("Install update");
            btnPrimary.setTextSize(13.5f);
            btnPrimary.setTypeface(Typeface.DEFAULT_BOLD);
            btnPrimary.setTextColor(0xffffffff);
            btnPrimary.setPadding(dp(18), dp(10), dp(18), dp(10));
            android.graphics.drawable.GradientDrawable priBg = new android.graphics.drawable.GradientDrawable();
            priBg.setColor(0xff0a84ff);
            priBg.setCornerRadius(dp(11));
            btnPrimary.setBackground(priBg);
            btnPrimary.setVisibility(View.GONE);
            LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(-2, -2);
            pblp.leftMargin = dp(10);
            actionRow.addView(btnPrimary, pblp);
            root.addView(actionRow, alp);

            dialog = new AlertDialog.Builder(MainActivity.this)
                    .setView(root)
                    .setCancelable(false)
                    .show();
            dialog.setOnDismissListener(d -> stopAnimators());
        }

        private void stopAnimators() {
            if (progressAnim != null) {
                progressAnim.cancel();
                progressAnim = null;
            }
            if (headerBreatheAnim != null) {
                headerBreatheAnim.cancel();
                headerBreatheAnim = null;
            }
            stopStepBreathing();
        }

        private void stopStepBreathing() {
            if (stepBreatheAnim != null) {
                stepBreatheAnim.cancel();
                stepBreatheAnim = null;
            }
            if (breathingIndex >= 0 && breathingIndex < stepDots.length) {
                stepDots[breathingIndex].setScaleX(1f);
                stepDots[breathingIndex].setScaleY(1f);
                stepDots[breathingIndex].setAlpha(1f);
            }
            breathingIndex = -1;
        }

        private void startStepBreathing(int idx) {
            if (breathingIndex == idx && stepBreatheAnim != null && stepBreatheAnim.isRunning()) {
                return;
            }
            stopStepBreathing();
            breathingIndex = idx;
            stepDots[idx].setBackground(makeStatusDot(0xff0a84ff, 0x440a84ff));
            stepBreatheAnim = createBreathingAnimator(stepDots[idx]);
            stepBreatheAnim.start();
        }

        private void revealRow(int idx) {
            LinearLayout row = stepRows[idx];
            if (row.getVisibility() != View.VISIBLE) {
                row.setVisibility(View.VISIBLE);
                row.setAlpha(0f);
                row.setTranslationY(dp(6));
                row.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(220)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator())
                        .start();
            }
        }

        void animateProgress(int targetPermille) {
            int clamped = Math.max(0, Math.min(1000, targetPermille));
            if (clamped == currentProgress) {
                return;
            }
            int from = bar.getProgress();
            if (progressAnim != null) {
                progressAnim.cancel();
            }
            progressAnim = android.animation.ObjectAnimator.ofInt(bar, "progress", from, clamped);
            progressAnim.setDuration(220);
            progressAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            progressAnim.start();
            currentProgress = clamped;
        }

        private void popGreenDot(View dot) {
            dot.setBackground(makeStatusDot(0xff30d158, 0x3330d158));
            dot.setScaleX(0.45f);
            dot.setScaleY(0.45f);
            dot.setAlpha(0.3f);
            dot.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(260)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(2.2f))
                    .start();
        }

        void setStage(int stage, String detail) {
            if (detail != null && !detail.isEmpty()) {
                tvStatus.setText(detail);
            }
            if (stage >= 4) {
                stopStepBreathing();
                if (headerBreatheAnim != null) {
                    headerBreatheAnim.cancel();
                    headerBreatheAnim = null;
                }
                popGreenDot(headerDot);
            }
            for (int i = 0; i < 4; i++) {
                if (i < stage) {
                    revealRow(i);
                    if (breathingIndex == i) {
                        stopStepBreathing();
                    }
                    if (!stepDone[i]) {
                        stepDone[i] = true;
                        stepLabels[i].setTextColor(0xffe8f5ec);
                        popGreenDot(stepDots[i]);
                    }
                } else if (i == stage && stage < 4) {
                    revealRow(i);
                    stepLabels[i].setTextColor(0xfff5f5f7);
                    startStepBreathing(i);
                }
            }
            if (stage == ApkUpdater.STAGE_READY) {
                animateProgress(1000);
                bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff30d158));
                tvStatus.setTextColor(0xff6be38a);
            }
        }

        private CharSequence formatSummaryWithDots(String raw) {
            android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
            String[] lines = raw.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) sb.append('\n');
                String line = lines[i];
                int dotColor = 0;
                String rest = null;
                if (line.startsWith("[OK] ")) {
                    dotColor = 0xff30d158;
                    rest = line.substring(5);
                } else if (line.startsWith("[WARN] ")) {
                    dotColor = 0xffff9f0a;
                    rest = line.substring(7);
                } else if (line.startsWith("[FAIL] ")) {
                    dotColor = 0xffff453a;
                    rest = line.substring(7);
                }
                if (rest != null) {
                    int start = sb.length();
                    sb.append("● ");
                    sb.setSpan(new android.text.style.ForegroundColorSpan(dotColor),
                            start, start + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.append(rest);
                } else {
                    sb.append(line);
                }
            }
            return sb;
        }

        void showVerifiedReady(String tag, ApkUpdater.VerifyResult res, Runnable onInstall, Runnable onLater) {
            setStage(ApkUpdater.STAGE_READY, res.allGreen() ? "Verified & ready to install" : "Verification check");
            tvSummary.setText(formatSummaryWithDots(res.summaryLines(tag)));
            tvSummary.setAlpha(0f);
            tvSummary.setTranslationY(dp(8));
            tvSummary.setVisibility(View.VISIBLE);
            tvSummary.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(250)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
            btnSecondary.setText("Later");
            btnSecondary.setOnClickListener(v -> {
                safeDismiss(dialog);
                if (onLater != null) onLater.run();
            });
            if (res.error == null) {
                btnPrimary.setText(res.signatureMatch ? "Install update" : "Open installer anyway");
                btnPrimary.setAlpha(0f);
                btnPrimary.setScaleX(0.94f);
                btnPrimary.setScaleY(0.94f);
                btnPrimary.setVisibility(View.VISIBLE);
                btnPrimary.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator())
                        .start();
                btnPrimary.setOnClickListener(v -> {
                    // Keep the Update window open while launching Android's package installer
                    btnPrimary.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80)
                            .withEndAction(() -> btnPrimary.animate().scaleX(1f).scaleY(1f).setDuration(120).start())
                            .start();
                    boolean canInstall = getPackageManager().canRequestPackageInstalls();
                    tvStatus.setText(canInstall
                            ? "Opening Android installer…"
                            : "Grant \"Install unknown apps\", then return here");
                    tvStatus.setTextColor(0xff8cc4ff);
                    btnPrimary.setText("Re-open installer");
                    btnSecondary.setText("Close");
                    if (onInstall != null) onInstall.run();
                });
            }
        }
    }

    /** Re-verifies an already-downloaded ready APK truthfully (real SHA-256 + signature) before installing. */
    private void openVerifiedReadyInstall() {
        ApkUpdater.ReadyUpdate ru = readyUpdate != null ? readyUpdate : ApkUpdater.loadReadyUpdate(this);
        if (ru == null || ru.apkFile == null || !ru.apkFile.isFile()) {
            readyUpdate = null;
            showUpdate();
            startVerifiedApkUpdate();
            return;
        }
        UpdateProgressSheet sheet = new UpdateProgressSheet(ru.tag, ru.assetName, false);
        sheet.btnSecondary.setOnClickListener(v -> safeDismiss(sheet.dialog));
        sheet.setStage(ApkUpdater.STAGE_CHECK_CACHE, "Verifying already-downloaded APK…");
        sheet.animateProgress(250);
        new Thread(() -> {
            try {
                ApkUpdater.VerifyResult res = ApkUpdater.verifyExistingApk(this, ru.apkFile, ru.sha256,
                        (stage, detail) -> runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                sheet.setStage(stage, detail);
                                if (stage == ApkUpdater.STAGE_VERIFY_SHA) sheet.animateProgress(650);
                                else if (stage == ApkUpdater.STAGE_VERIFY_PKG) sheet.animateProgress(900);
                            }
                        }));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (res.error != null || !res.hashMatch) {
                        safeDismiss(sheet.dialog);
                        readyUpdate = null;
                        new Thread(() -> ApkUpdater.clearCache(getApplicationContext()), "update-corrupt-clean").start();
                        showUpdate();
                        new AlertDialog.Builder(this)
                                .setTitle("Downloaded update was damaged")
                                .setMessage("The cached APK failed SHA-256 / integrity verification and was removed.\n\nWould you like to download a fresh copy now?")
                                .setPositiveButton("Download fresh", (d, w) -> startVerifiedApkUpdate())
                                .setNegativeButton("Cancel", null)
                                .show();
                        return;
                    }
                    sheet.tvBytes.setText(String.format(java.util.Locale.US, "%.1f MB", ru.apkFile.length() / (1024.0 * 1024.0)));
                    sheet.showVerifiedReady(ru.tag, res,
                            () -> installOrRequestPermission(res.apkFile),
                            () -> {
                                ApkUpdater.postReadyInstallNotification(getApplicationContext(), ru.tag);
                                showUpdate();
                            });
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    safeDismiss(sheet.dialog);
                    readyUpdate = null;
                    new Thread(() -> ApkUpdater.clearCache(getApplicationContext()), "update-verify-err").start();
                    showUpdate();
                    Toast.makeText(this, "Verification failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "apk-ready-reverify").start();
    }

    private void beginVerifiedApkDownload(ApkUpdater.ReleaseAsset asset) {
        if (ApkUpdater.isDownloadActive()) {
            Toast.makeText(this, "An update download is already in progress.", Toast.LENGTH_SHORT).show();
            return;
        }
        UpdateProgressSheet sheet = new UpdateProgressSheet(asset.tag, asset.assetName, true);
        sheet.btnSecondary.setOnClickListener(v -> ApkUpdater.requestStopDownload(this));
        new Thread(() -> {
            try {
                ApkUpdater.VerifyResult res = ApkUpdater.downloadAndVerify(
                        this,
                        asset,
                        (done, total) -> runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                if (total > 0) {
                                    int permille = (int) Math.min(850, (done * 850L) / total);
                                    sheet.animateProgress(Math.max(50, permille));
                                    sheet.tvBytes.setText(String.format(java.util.Locale.US,
                                            "%d%% · %.1f / %.1f MB",
                                            (int) ((done * 100L) / total),
                                            done / (1024.0 * 1024.0),
                                            total / (1024.0 * 1024.0)));
                                } else {
                                    sheet.tvBytes.setText(String.format(java.util.Locale.US, "%.1f MB", done / (1024.0 * 1024.0)));
                                }
                            }
                        }),
                        (stage, detail) -> runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                sheet.setStage(stage, detail);
                                if (stage == ApkUpdater.STAGE_CHECK_CACHE) sheet.animateProgress(40);
                                else if (stage == ApkUpdater.STAGE_VERIFY_SHA) sheet.animateProgress(900);
                                else if (stage == ApkUpdater.STAGE_VERIFY_PKG) sheet.animateProgress(960);
                            }
                        }));
                readyUpdate = ApkUpdater.loadReadyUpdate(this);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    showUpdate();
                    sheet.showVerifiedReady(asset.tag, res,
                            () -> installOrRequestPermission(res.apkFile),
                            () -> {
                                if (res.error == null) {
                                    ApkUpdater.postReadyInstallNotification(getApplicationContext(), asset.tag);
                                }
                                showUpdate();
                            });
                });
            } catch (ApkUpdater.DownloadStoppedException stopped) {
                runOnUiThread(() -> {
                    safeDismiss(sheet.dialog);
                    if (!isFinishing() && !isDestroyed()) {
                        promptUnfinishedUpdate(asset);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    safeDismiss(sheet.dialog);
                    if (!isFinishing() && !isDestroyed()) {
                        new AlertDialog.Builder(this)
                                .setTitle("Update failed")
                                .setMessage(String.valueOf(e.getMessage()))
                                .setPositiveButton("Retry", (d, w) -> {
                                    ApkUpdater.clearCache(this);
                                    beginVerifiedApkDownload(asset);
                                })
                                .setNegativeButton("Cancel", (d, w) -> {
                                    ApkUpdater.clearPendingDownload(this);
                                    new Thread(() -> ApkUpdater.clearCache(getApplicationContext()), "update-cache-fail").start();
                                })
                                .show();
                    }
                });
            }
        }, "apk-updater").start();
    }

    private void installOrRequestPermission(File apkFile) {
        if (apkFile == null || !apkFile.isFile()) {
            return;
        }
        if (!getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apkFile;
            new AlertDialog.Builder(this)
                    .setTitle("Install permission needed")
                    .setMessage("Your verified APK is saved and ready. Grant \"Install unknown apps\" for ASoftware, then return to this app to continue installation automatically.")
                    .setPositiveButton("Open Settings", (d, w) -> {
                        Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                android.net.Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        ApkUpdater.launchInstaller(this, apkFile);
    }

    private void safeDismiss(AlertDialog d) {
        if (d == null || isFinishing() || isDestroyed()) {
            return;
        }
        try {
            if (d.isShowing()) {
                d.dismiss();
            }
        } catch (IllegalArgumentException ignored) {
            // window already detached
        }
    }

    private void showPowerWarning() {
        String w = PowerCheck.warning(this);
        powerWarn.setText(w == null ? "" : w);
        powerWarn.setVisibility(w == null ? View.GONE : View.VISIBLE);
    }

    /**
     * Runs @go, first asking when power saving is on and iOS is not running yet (a boot or a
     * load then takes several times longer).
     */
    private void whenPowerOk(int os, Runnable start) {
        // (asked once per install, before a start only: not while iOS runs; "Yes" opens the system's dialog and
        // the user taps Start again, since the screen opened next would cover it)
        // (and, when little memory is free, whether to start at all: Android closes the app for low memory, K5)
        Runnable go = Guest.running() ? start : () -> LowMemory.askBeforeStart(this, Guest.osName(os),
                LowMemory.guestNeedBytes(os, Guest.ramMiB(this, os)),
                () -> Battery.askOnce(this, "iOS keeps running while you use other apps", false, start));
        if (Guest.running() || !PowerCheck.saverOn(this)) {
            go.run();
            return;
        }
        String cap = PowerCheck.capped();
        new AlertDialog.Builder(this)
                .setTitle("Power saving is on")
                .setMessage("It slows the CPU" + (cap != null ? " (now " + cap + ")" : "") + ", and iOS runs on "
                        + "the CPU: a boot can take several times longer and apps open slowly. Turn power saving "
                        + "off while you use iOS.")
                .setPositiveButton("Open the setting", (d, w) -> PowerCheck.openSettings(this))
                .setNeutralButton("Start anyway", (d, w) -> go.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    // -- a panel's button and its "more" corner

    private static String systemName(int os) {
        return os == Guest.WATCH ? "watchOS" : os == Guest.IOS26 ? "iOS 26" : "iOS 16";
    }

    private boolean installed(int os) {
        return os == Guest.WATCH ? WatchProfile.available(this) : os == Guest.IOS26 ? Guest.available26(this) : Guest.available(this);
    }

    private void primaryAction(int os) {
        if (os == Guest.IOS16 && (!Guest.available(this) || SetupState.settingUp(this, Guest.IOS16))) {
            startActivity(new Intent(this, SetupActivity.class));
        } else if (os != Guest.IOS16 && !installed(os)) {
            startActivity(new Intent(this, SetupActivity.class).putExtra(SetupActivity.EXTRA_IOS26, true));  // Setup26Screen
        } else if (installed(os)) {
            open(os);
        }
    }

    /** Clean, non-redundant per-OS menu: saves, screen, memory, performance, and grouped reset/remove. */
    private void showMenu(Panel c) {
        int os = c.os;
        if (!installed(os)) {
            return;
        }
        PopupMenu m = new PopupMenu(this, c.menu, Gravity.END);
        m.getMenu().add(0, 8, 0, "Manage saves…");
        if (os == Guest.IOS26) {
            m.getMenu().add(0, 2, 0, "Screen: " + (Guest.scale26(this) == 2 ? "2x (faster)" : "3x (sharp)"));
        }
        m.getMenu().add(0, 3, 0, "Memory: " + Guest.ramMiB(this, os) / 1024 + " GB");
        m.getMenu().add(0, 9, 0, "Advanced performance…");
        CrashReport.Record crash = CrashReport.latestFor(this, os);     // (three small files)
        if (crash != null) {
            m.getMenu().add(0, 6, 0, "Report last crash…");
        }
        m.getMenu().add(0, 4, 0, "Reset or remove…");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 2: chooseScale26(); break;
                case 3: chooseRam(os); break;
                case 4: askResetOrRemove(os); break;
                case 6: CrashReport.show(this, crash); break;
                case 8: askManageSaves(os); break;
                case 9: showPerfDialog(os); break;
                default: break;
            }
            return true;
        });
        m.show();
    }

    /** Clean confirmation chooser separating Factory Reset (keeps OS) from full Removal. */
    private void askResetOrRemove(int os) {
        String name = systemName(os);
        String resetLabel = os == Guest.WATCH
                ? "Factory reset watch (keep watchOS)"
                : "Factory reset iPhone (keep " + name + ")";
        String[] choices = {
                resetLabel,
                "Remove " + name + " from this phone"
        };
        new AlertDialog.Builder(this)
                .setTitle(name + " — Reset or remove")
                .setItems(choices, (d, which) -> {
                    if (which == 0) {
                        askErase(os);
                    } else {
                        askRemove(os);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Advanced QEMU, CPU, disk, display, and touch performance dialog inside the 3-dot OS menu. */
    private void showPerfDialog(int os) {
        final PerfConfig before = PerfConfig.load(this);
        final PerfConfig cur = PerfConfig.load(this);
        final String fastCores = CpuPlan.fastCores();
        final String name = systemName(os);
        final boolean isIos26 = (os == Guest.IOS26);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(22), dp(18), dp(18), dp(8));
        TextView titleTxt = new TextView(this);
        titleTxt.setText("Advanced performance — " + name);
        titleTxt.setTextSize(18);
        titleTxt.setTypeface(Typeface.DEFAULT_BOLD);
        titleTxt.setTextColor(0xfff2f2f7);
        titleRow.addView(titleTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView perfHelp = Ui.link(this, " ? ", Ui.LINK, v -> new AlertDialog.Builder(this)
                .setTitle("About performance settings")
                .setMessage("Presets:\n"
                        + "• Balanced Fast: Best mix of smooth UI and low heat.\n"
                        + "• Max Gaming: Highest JIT cache and responsiveness (best on 12–16 GB RAM).\n"
                        + "• Stock: Original default settings.\n\n"
                        + "Scope badges:\n"
                        + "• LIVE: Applies immediately.\n"
                        + "• NEXT START: Applies next time you start or resume.\n"
                        + "• COLD BOOT: Applies only on a fresh boot (saves keep their vCPUs).")
                .setPositiveButton("OK", null)
                .show());
        perfHelp.setTextSize(17.5f);
        perfHelp.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(perfHelp);

        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(18), dp(6), dp(18), dp(16));

        if (!fastCores.isEmpty()) {
            TextView coreHint = new TextView(this);
            coreHint.setText("Detected fast host CPU cores: " + fastCores);
            coreHint.setTextSize(12);
            coreHint.setTextColor(0xffa1a1aa);
            coreHint.setPadding(dp(4), 0, dp(4), dp(10));
            listBox.addView(coreHint);
        }

        // Segmented dark pill preset bar
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] pNames = {"Balanced Fast", "Max Gaming", "Stock"};
        TextView[] pBtns = new TextView[3];
        for (int pi = 0; pi < 3; pi++) {
            TextView pb = new TextView(this);
            pb.setText(pNames[pi]);
            pb.setTextSize(12);
            pb.setTypeface(Typeface.DEFAULT_BOLD);
            pb.setTextColor(0xfff2f2f7);
            pb.setGravity(Gravity.CENTER);
            pb.setMinimumHeight(dp(44));
            pb.setPadding(dp(6), dp(10), dp(6), dp(10));
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xff1e1e23);
            bg.setCornerRadius(dp(11));
            bg.setStroke(Math.max(1, dp(0.75f)), 0xff34343c);
            pb.setBackground(bg);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (pi > 0) plp.leftMargin = dp(6);
            presetRow.addView(pb, plp);
            pBtns[pi] = pb;
        }
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(-1, -2);
        prlp.bottomMargin = dp(6);
        listBox.addView(presetRow, prlp);

        // Card 1: CPU & Execution
        addCompatSectionHeader(listBox, "CPU & EXECUTION", 10);
        LinearLayout cpuCard = makeCompatCard(0xff19191c, 0xff26262a);

        final int[] vcpuVals = {0, 2, 4, 6, 8};
        final String[] vcpuLabels = {
                "Auto (4 vCPUs — default)",
                "2 vCPUs (less contention)",
                "4 vCPUs (balanced)",
                "6 vCPUs (matches 6 fast cores)",
                "8 vCPUs (experimental, high heat)"
        };
        android.widget.Spinner spVcpus = addPerfCardSpinner(cpuCard, false,
                "vCPU count", "Virtual cores exposed to the guest. Saves keep their saved count.",
                "COLD BOOT", 0xffffc078, vcpuLabels, indexOf(vcpuVals, cur.vcpus));

        android.widget.Switch swPinFast = addPerfCardSwitch(cpuCard, true,
                "Pin to fast cores",
                fastCores.isEmpty()
                        ? "Keeps QEMU vCPU threads and JIT stubs off efficiency cores."
                        : "Pins QEMU vCPU threads and JIT stubs to fast cores (" + fastCores + ").",
                "NEXT START", 0xff7cb8ff, cur.pinFastCores);

        final int[] tbVals = {512, 768, 1024, 1536};
        final String[] tbLabels = {
                "512 MiB (low RAM phones)",
                "768 MiB (default)",
                "1024 MiB (fewer JIT flushes)",
                "1536 MiB (max cache — 12–16 GB RAM)"
        };
        android.widget.Spinner spTb = addPerfCardSpinner(cpuCard, true,
                "JIT translation cache", "Larger cache reduces recompilation stutters using more host RAM.",
                "NEXT START", 0xff7cb8ff, tbLabels, indexOf(tbVals, cur.tbSizeMiB));

        final int[] stubVals = {24, 32, 48};
        final String[] stubLabels = {
                "24 stubs (default)",
                "32 stubs (fewer evictions)",
                "48 stubs (heavy multitasking)"
        };
        final int[] delayVals = {20000, 10000, 5000};
        final String[] delayLabels = {
                "20 s (default — safest early boot)",
                "10 s (faster early boot)",
                "5 s (aggressive — test carefully)"
        };
        final android.widget.Spinner spStubs = isIos26 ? addPerfCardSpinner(cpuCard, true,
                "Native-EL0 stub pool", "Warm native ARM64 user-space stubs for smoother multitasking.",
                "NEXT START", 0xff7cb8ff, stubLabels, indexOf(stubVals, cur.el0Stubs)) : null;
        final android.widget.Spinner spDelay = isIos26 ? addPerfCardSpinner(cpuCard, true,
                "Native-EL0 startup delay", "Wait time after cold boot before native ARM64 execution engages.",
                "NEXT START", 0xff7cb8ff, delayLabels, indexOf(delayVals, cur.el0DelayMs)) : null;
        listBox.addView(cpuCard);

        // Card 2: Storage
        addCompatSectionHeader(listBox, "STORAGE", 14);
        LinearLayout storageCard = makeCompatCard(0xff19191c, 0xff26262a);
        android.widget.Switch swIoThread = addPerfCardSwitch(storageCard, false,
                "Dedicated disk I/O thread", "Moves disk I/O off QEMU's main loop to reduce UI hitches.",
                "NEXT START", 0xff7cb8ff, cur.diskIoThread);
        android.widget.Switch swWriteback = addPerfCardSwitch(storageCard, true,
                "Writeback disk cache", "Faster burst I/O using host RAM (12–16 GB RAM; always shut down cleanly).",
                "CAUTION", 0xffffc078, cur.diskWriteback);
        listBox.addView(storageCard);

        // Card 3: Display & Touch
        addCompatSectionHeader(listBox, "DISPLAY & TOUCH", 14);
        LinearLayout dispCard = makeCompatCard(0xff19191c, 0xff26262a);
        final int[] fpsVals = {0, 60, 30};
        final String[] fpsLabels = {
                "Auto (native display Hz — default)",
                "60 FPS cap (recommended for 120/144 Hz)",
                "30 FPS cap (lowest CPU/heat)"
        };
        android.widget.Spinner spFps = addPerfCardSpinner(dispCard, false,
                "Display frame cap", "Limits host framebuffer uploads to save CPU and heat on high-Hz screens.",
                "LIVE", 0xff6be38a, fpsLabels, indexOf(fpsVals, cur.frameCapFps));

        final int[] touchVals = {PerfConfig.TOUCH_BALANCED, PerfConfig.TOUCH_RESPONSIVE, PerfConfig.TOUCH_LOW_OVERHEAD};
        final String[] touchLabels = {
                "Balanced (16 / 66 ms — default)",
                "Responsive (8 / 33 ms — snappier swipes)",
                "Low-overhead (33 / 100 ms — anti-stutter)"
        };
        android.widget.Spinner spTouch = addPerfCardSpinner(dispCard, true,
                "Touch swipe pacing", "Controls how quickly finger-move events are sent during swipes.",
                "LIVE", 0xff6be38a, touchLabels, indexOf(touchVals, cur.touchPacing));
        listBox.addView(dispCard);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        Runnable syncUi = () -> {
            spVcpus.setSelection(indexOf(vcpuVals, cur.vcpus));
            swPinFast.setChecked(cur.pinFastCores);
            spTb.setSelection(indexOf(tbVals, cur.tbSizeMiB));
            swIoThread.setChecked(cur.diskIoThread);
            swWriteback.setChecked(cur.diskWriteback);
            if (spStubs != null) spStubs.setSelection(indexOf(stubVals, cur.el0Stubs));
            if (spDelay != null) spDelay.setSelection(indexOf(delayVals, cur.el0DelayMs));
            spFps.setSelection(indexOf(fpsVals, cur.frameCapFps));
            spTouch.setSelection(indexOf(touchVals, cur.touchPacing));
        };
        pBtns[0].setOnClickListener(v -> {
            copyPerfTuning(PerfConfig.balancedFast(), cur);
            syncUi.run();
            Toast.makeText(this, "Loaded Balanced Fast preset", Toast.LENGTH_SHORT).show();
        });
        pBtns[1].setOnClickListener(v -> {
            copyPerfTuning(PerfConfig.maxGaming(), cur);
            syncUi.run();
            Toast.makeText(this, "Loaded Max Gaming preset", Toast.LENGTH_SHORT).show();
        });
        pBtns[2].setOnClickListener(v -> {
            copyPerfTuning(PerfConfig.stockDefaults(), cur);
            syncUi.run();
            Toast.makeText(this, "Loaded Stock Defaults", Toast.LENGTH_SHORT).show();
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setScrollbarFadingEnabled(false);
        scroll.addView(listBox);

        LinearLayout dialogBody = new LinearLayout(this);
        dialogBody.setOrientation(LinearLayout.VERTICAL);
        dialogBody.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        View divider = new View(this);
        divider.setBackgroundColor(LINE);
        dialogBody.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f))));

        dlgRef[0] = new AlertDialog.Builder(this)
                .setCustomTitle(titleRow)
                .setView(dialogBody)
                .setPositiveButton("Save", (d, w) -> {
                    PerfConfig latestLogs = PerfConfig.load(this);
                    PerfConfig next = new PerfConfig();
                    next.vcpus = vcpuVals[spVcpus.getSelectedItemPosition()];
                    next.pinFastCores = swPinFast.isChecked();
                    next.tbSizeMiB = tbVals[spTb.getSelectedItemPosition()];
                    next.diskIoThread = swIoThread.isChecked();
                    next.diskWriteback = swWriteback.isChecked();
                    next.el0Stubs = spStubs != null ? stubVals[spStubs.getSelectedItemPosition()] : latestLogs.el0Stubs;
                    next.el0DelayMs = spDelay != null ? delayVals[spDelay.getSelectedItemPosition()] : latestLogs.el0DelayMs;
                    next.frameCapFps = fpsVals[spFps.getSelectedItemPosition()];
                    next.touchPacing = touchVals[spTouch.getSelectedItemPosition()];
                    // Always preserve user's logging choices managed in Settings > Logs
                    next.disableQemuLog = latestLogs.disableQemuLog;
                    next.logInteractionTiming = latestLogs.logInteractionTiming;
                    PerfConfig.save(this, next);
                    notePerfChange(os, before, next);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Copies performance tuning fields from a preset without overwriting logging preferences. */
    private static void copyPerfTuning(PerfConfig src, PerfConfig dst) {
        dst.vcpus = src.vcpus;
        dst.pinFastCores = src.pinFastCores;
        dst.tbSizeMiB = src.tbSizeMiB;
        dst.diskIoThread = src.diskIoThread;
        dst.diskWriteback = src.diskWriteback;
        dst.el0Stubs = src.el0Stubs;
        dst.el0DelayMs = src.el0DelayMs;
        dst.frameCapFps = src.frameCapFps;
        dst.touchPacing = src.touchPacing;
    }

    private static int indexOf(int[] arr, int val) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == val) {
                return i;
            }
        }
        return 0;
    }

    private android.widget.Spinner addPerfCardSpinner(
            LinearLayout card, boolean addTopDivider, String title, String subtitle,
            String badgeText, int badgeColor, String[] labels, int sel) {
        if (addTopDivider) {
            View div = new View(this);
            div.setBackgroundColor(LINE);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
            dlp.leftMargin = dp(14);
            dlp.rightMargin = dp(14);
            card.addView(div, dlp);
        }
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(dp(14), dp(11), dp(14), dp(10));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(14);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(0xfff2f2f7);
        head.addView(tvTitle, new LinearLayout.LayoutParams(-2, -2));
        if (badgeText != null) {
            int bgCol = (badgeColor & 0x00ffffff) | 0x22000000;
            int stCol = (badgeColor & 0x00ffffff) | 0x55000000;
            TextView b = makeCompatBadge(badgeText, badgeColor, bgCol, stCol);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = dp(7);
            head.addView(b, blp);
        }
        block.addView(head);

        TextView tvSub = new TextView(this);
        tvSub.setText(subtitle);
        tvSub.setTextSize(11.5f);
        tvSub.setTextColor(0xffa1a1aa);
        tvSub.setPadding(0, dp(2), 0, dp(6));
        block.addView(tvSub);

        android.widget.Spinner sp = new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(sel);
        sp.setMinimumHeight(dp(42));
        block.addView(sp, new LinearLayout.LayoutParams(-1, -2));
        card.addView(block);
        return sp;
    }

    private android.widget.Switch addPerfCardSwitch(
            LinearLayout card, boolean addTopDivider, String title, String subtitle,
            String badgeText, int badgeColor, boolean checked) {
        if (addTopDivider) {
            View div = new View(this);
            div.setBackgroundColor(LINE);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
            dlp.leftMargin = dp(14);
            dlp.rightMargin = dp(14);
            card.addView(div, dlp);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(54));
        row.setPadding(dp(14), dp(11), dp(12), dp(11));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setPadding(0, 0, dp(10), 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(14);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(0xfff2f2f7);
        head.addView(tvTitle, new LinearLayout.LayoutParams(-2, -2));
        if (badgeText != null) {
            int bgCol = (badgeColor & 0x00ffffff) | 0x22000000;
            int stCol = (badgeColor & 0x00ffffff) | 0x55000000;
            TextView b = makeCompatBadge(badgeText, badgeColor, bgCol, stCol);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.leftMargin = dp(7);
            head.addView(b, blp);
        }
        textCol.addView(head);

        TextView tvSub = new TextView(this);
        tvSub.setText(subtitle);
        tvSub.setTextSize(11.5f);
        tvSub.setTextColor(0xffa1a1aa);
        tvSub.setPadding(0, dp(2), 0, 0);
        textCol.addView(tvSub);

        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(checked);
        sw.setMinHeight(dp(44));

        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(sw, new LinearLayout.LayoutParams(-2, -2));
        card.addView(row);
        return sw;
    }

    /** Explains clearly which performance changes applied live vs. on next start / cold boot (mirrors noteRamChange). */
    private void notePerfChange(int os, PerfConfig before, PerfConfig after) {
        boolean cold = after.needsColdBootComparedTo(before);
        boolean restart = after.needsRestartComparedTo(before);
        boolean live = after.changedLiveComparedTo(before);
        if (!cold && !restart && !live) {
            Toast.makeText(this, "No performance settings changed.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!cold && !restart) {
            Toast.makeText(this, "Live performance settings applied immediately.", Toast.LENGTH_LONG).show();
            return;
        }
        boolean up = Guest.running() && Guest.os(this) == os;
        String name = systemName(os);
        StringBuilder sb = new StringBuilder();
        if (live) {
            sb.append("• Live settings (frame cap / swipe pacing) are active immediately.\n\n");
        }
        if (restart) {
            sb.append("• Engine settings (fast-core pinning, TCG JIT cache, disk I/O, EL0 stubs) take effect on the next start")
                    .append(up ? " (after Save and close or Turn off)" : "")
                    .append(" — including when resuming a save.\n\n");
        }
        if (cold) {
            sb.append("• vCPU count (").append(after.vcpus == 0 ? "Auto / 4" : after.vcpus)
                    .append(") takes effect on the next cold boot (3-dot menu > Boot, not from the save). Existing saves keep the vCPU count they were saved with.");
        }
        new AlertDialog.Builder(this)
                .setTitle("Performance settings saved — " + name)
                .setMessage(sb.toString().trim())
                .setPositiveButton("OK", null)
                .show();
    }

    /** Interactive Save Manager: list every save, select individual saves to rename or delete (with verification), or delete all. */
    private void askManageSaves(int os) {
        if (Guest.saving()) {
            Toast.makeText(this, "A save is currently in progress: wait until it finishes.", Toast.LENGTH_LONG).show();
            return;
        }
        String name = systemName(os);
        new Thread(() -> {
            java.util.List<Guest.Snap> list = Guest.snapshots(this, os);
            File disk = Guest.userDisk(this, os);
            long diskBytes = disk.isFile() ? disk.length() : 0L;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(20), dp(12), dp(20), dp(8));

                LinearLayout headerRow = new LinearLayout(this);
                headerRow.setOrientation(LinearLayout.HORIZONTAL);
                headerRow.setGravity(Gravity.CENTER_VERTICAL);
                TextView info = new TextView(this);
                if (list.isEmpty()) {
                    info.setText("No saved states found for " + name + ".\nUser disk size: " + size(diskBytes) + ".");
                } else {
                    info.setText("Found " + list.size() + " save" + (list.size() == 1 ? "" : "s")
                            + " for " + name + " (user disk: " + size(diskBytes) + ").\n"
                            + "Tap any save below to load it, rename it, or delete it individually.");
                }
                info.setTextSize(13);
                headerRow.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                android.widget.Button btnRefresh = new android.widget.Button(this);
                btnRefresh.setText("↻ Refresh");
                btnRefresh.setAllCaps(false);
                btnRefresh.setTextSize(12);
                headerRow.addView(btnRefresh, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                headerRow.setPadding(0, 0, 0, dp(12));
                box.addView(headerRow);

                final AlertDialog[] dlg = new AlertDialog[1];
                btnRefresh.setOnClickListener(v -> {
                    if (dlg[0] != null) {
                        dlg[0].dismiss();
                    }
                    askManageSaves(os);
                });

                for (Guest.Snap s : list) {
                    String display = Guest.saveDisplayName(this, os, s.tag, s.label());
                    android.widget.Button row = new android.widget.Button(this);
                    row.setAllCaps(false);
                    row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    row.setText(display + "\n" + s.tag + " · " + s.date + " · " + s.size);
                    row.setOnClickListener(v -> {
                        if (dlg[0] != null) {
                            dlg[0].dismiss();
                        }
                        askSingleSaveAction(os, s);
                    });
                    box.addView(row);
                }

                ScrollView scroll = new ScrollView(this);
                scroll.addView(box);
                AlertDialog.Builder b = new AlertDialog.Builder(this)
                        .setTitle("Manage saves — " + name)
                        .setView(scroll)
                        .setNegativeButton("Close", null);
                if (!list.isEmpty()) {
                    b.setPositiveButton("Delete all (" + list.size() + ")", (d, w) ->
                            new AlertDialog.Builder(this)
                                    .setTitle("Delete all " + list.size() + " save(s)?")
                                    .setMessage("All saved states and snapshot metadata for " + name
                                            + " will be permanently deleted from the app's disk. "
                                            + name + " itself stays installed.")
                                    .setPositiveButton("Delete all", (d2, w2) -> new Thread(() -> {
                                        Guest.DeleteAllResult res = Guest.deleteAllSnapshots(this, os);
                                        int remaining = Guest.snapshots(this, os).size();
                                        runOnUiThread(() -> {
                                            if (isFinishing() || isDestroyed()) {
                                                return;
                                            }
                                            Toast.makeText(this, res.error != null
                                                    ? "Deleted " + res.deleted + " of " + res.found
                                                            + " saves (remaining: " + remaining + ", error: " + res.error + ")"
                                                    : "Deleted all " + res.deleted + " save(s) — verified " + remaining + " remaining",
                                                    Toast.LENGTH_LONG).show();
                                            shown = "";
                                            refresh();
                                        });
                                    }, "home-delete-all-saves").start())
                                    .setNegativeButton("Cancel", null)
                                    .show());
                }
                if (!Guest.running()) {
                    b.setNeutralButton("Boot without save", (d, w) -> bootCold(os));
                }
                dlg[0] = b.show();
            });
        }, "home-list-saves").start();
    }

    /** Actions for one selected save in the Save Manager: load, rename or permanently delete (verified). */
    private void askSingleSaveAction(int os, Guest.Snap snap) {
        String display = Guest.saveDisplayName(this, os, snap.tag, snap.label());
        boolean running = Guest.running() && Guest.os(this) == os;
        new AlertDialog.Builder(this)
                .setTitle(display)
                .setMessage("Snapshot tag: " + snap.tag + "\nDate: " + snap.date + "\nSize: " + snap.size
                        + "\n\n" + (running ? "Loading it replaces the iOS running now with this save."
                                : "Loading it starts " + systemName(os) + " directly from this saved state."))
                .setPositiveButton("Load save", (d, w) -> {
                    if (Ipa26.busy()) {
                        Toast.makeText(this, "An .ipa is being installed: wait until it is done.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (Guest.running() && Guest.os(this) != os) {
                        open(os);
                        return;
                    }
                    whenPowerOk(os, () -> {
                        Guest.select(this, os);
                        GuestService.load(this, snap.tag);
                        startActivity(new Intent(this, ScreenActivity.class));
                    });
                })
                .setNeutralButton("Rename…", (d, w) -> askRenameSave(os, snap))
                .setNegativeButton("Delete save", (d, w) -> new AlertDialog.Builder(this)
                        .setTitle("Delete \"" + display + "\"?")
                        .setMessage("Permanently remove snapshot \"" + snap.tag + "\" (" + snap.size
                                + ") and all its metadata files from app storage?")
                        .setPositiveButton("Delete", (d2, w2) -> new Thread(() -> {
                            String err = Guest.deleteSnapshot(this, os, snap.tag);
                            java.util.List<Guest.Snap> after = Guest.snapshots(this, os);
                            boolean stillPresent = false;
                            for (Guest.Snap x : after) {
                                if (snap.tag.equals(x.tag)) {
                                    stillPresent = true;
                                    break;
                                }
                            }
                            final boolean gone = !stillPresent && err == null;
                            final int left = after.size();
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) {
                                    return;
                                }
                                Toast.makeText(this, gone
                                        ? "Deleted \"" + display + "\" (verified gone, " + left + " save(s) left)"
                                        : "Delete issue: " + (err != null ? err : "snapshot still listed"),
                                        Toast.LENGTH_LONG).show();
                                shown = "";
                                refresh();
                                askManageSaves(os);
                            });
                        }, "home-delete-one-save").start())
                        .setNegativeButton("Cancel", null)
                        .show())
                .show();
    }

    /** Renames a save's persistent display name (stored via commit() without rewriting the qcow2 disk). */
    private void askRenameSave(int os, Guest.Snap snap) {
        String current = Guest.saveDisplayName(this, os, snap.tag, snap.label());
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(current);
        input.selectAll();
        LinearLayout pad = new LinearLayout(this);
        pad.setPadding(dp(20), dp(12), dp(20), 0);
        pad.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("Rename save")
                .setMessage("Set a custom display name for snapshot \"" + snap.tag + "\" (leave blank to restore default):")
                .setView(pad)
                .setPositiveButton("Save name", (d, w) -> {
                    String next = input.getText().toString().trim();
                    Guest.setSaveDisplayName(this, os, snap.tag, next);
                    Toast.makeText(this, next.isEmpty() ? "Restored default name" : "Renamed to \"" + next + "\"",
                            Toast.LENGTH_SHORT).show();
                    askManageSaves(os);
                })
                .setNegativeButton("Cancel", (d, w) -> askManageSaves(os))
                .show();
    }

    private void bootCold(int os) {
        if (Ipa26.busy()) {
            Toast.makeText(this, "An .ipa is being installed: wait until it is done.", Toast.LENGTH_LONG).show();
            return;
        }
        if (Guest.running() && Guest.os(this) != os) {
            open(os);       // says to close the other one first
            return;
        }
        whenPowerOk(os, () -> {
            if (!Guest.running()) {
                Guest.select(this, os);
                GuestService.startCold(this);
            }
            startActivity(new Intent(this, ScreenActivity.class));
        });
    }

    private void askErase(int os) {
        boolean watch = os == Guest.WATCH;
        String what = watch ? "watchOS's watch" : os == Guest.IOS26 ? "iOS 26's iPhone" : "iOS 16's iPhone";
        new AlertDialog.Builder(this)
                .setTitle("Factory reset " + what + "?")
                .setMessage(watch ? "The watch's settings, faces and all saves go; it starts as it came. watchOS itself stays installed (no reinstall)."
                        : "Its settings, installed apps and all saves go; iOS starts as new. " + systemName(os) + " itself stays installed (no reinstall).")
                .setPositiveButton("Factory reset", (d, w) -> {
                    if (Guest.running()) {
                        Toast.makeText(this, "Close " + Guest.osName(Guest.os(this)) + " first (side bar > Saves > Save and close)",
                                Toast.LENGTH_LONG).show();
                    } else {
                        Guest.select(this, os);
                        Guest.erase(this, os);
                        shown = "";
                        refresh();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** "12.3 GB", "450 MB": what a removal gives back. */
    private static String size(long bytes) {
        return bytes >= 1e9 ? String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9)
                : String.format(java.util.Locale.ROOT, "%.0f MB", Math.max(1, bytes / 1e6));
    }

    /**
     * Remove from this phone: unlike Erase, @os itself goes, with everything of it (Installer.removal), and its space
     * comes back. The size is measured first (a walk of its files, off the UI thread), then asked.
     */
    private void askRemove(int os) {
        String busy = Installer.cannotRemove(this);
        if (busy != null) {
            Toast.makeText(this, busy, Toast.LENGTH_LONG).show();
            return;
        }
        String name = systemName(os);
        new Thread(() -> {
            Installer.Removal r = Installer.removal(this, os);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                String what = os == Guest.WATCH ? "watchOS itself goes from this phone, with the watch's settings, faces and saves"
                        : name + " itself goes from this phone, with its settings, installed apps and saves";
                new AlertDialog.Builder(this)
                        .setTitle("Remove " + name + " from this phone?")
                        .setMessage(what + (r.shared ? ", and the files it shared with " + (os == Guest.WATCH ? "iOS 26" : "watchOS")
                                + ", which nothing else uses now" : "") + ". That frees about " + size(r.bytes) + ".\n\n"
                                + "To have it again, Set up downloads it from Apple again" + (os == Guest.IOS16 ? " (or your PC sends it)." : "."))
                        .setPositiveButton("Remove", (d, w) -> removeNow(os))
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        }, "remove-size").start();
    }

    private void removeNow(int os) {
        String busy = Installer.cannotRemove(this);
        if (busy != null) {
            Toast.makeText(this, busy, Toast.LENGTH_LONG).show();
            return;
        }
        String name = systemName(os);
        // in front until the files are gone: nothing starts on them meanwhile
        AlertDialog wait = new AlertDialog.Builder(this).setMessage("Removing " + name + "…").setCancelable(false).show();
        new Thread(() -> {
            String said;
            boolean done = false;
            try {
                said = name + " is removed: " + size(Installer.remove(this, os)) + " free again";
                done = true;
            } catch (IOException e) {
                said = e.getMessage();
            }
            String text = said;
            boolean removed = done;
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                wait.dismiss();
                Toast.makeText(this, text, Toast.LENGTH_LONG).show();
                shown = "";
                refresh();
            });
        }, "remove").start();
    }

    // -- an .ipa into iOS 26 (Ipa26), from its device

    private static final int PICK_IPA = 2;

    /**
     * "Install an .ipa…": says why not when iOS runs or iOS 26 is not ready (Ipa26.refusal), else offers the .ipa files
     * waiting in the import folder (adb push) and a picker.
     */
    private void installIpa() {
        String why = Ipa26.refusal(this);
        if (why != null) {
            new AlertDialog.Builder(this).setTitle("Install an .ipa").setMessage(why).setPositiveButton("OK", null).show();
            return;
        }
        File[] waiting = Ipa26.waiting(this);
        if (waiting.length == 0) {
            pickIpa();
            return;
        }
        String[] names = new String[waiting.length + 1];
        for (int i = 0; i < waiting.length; i++) {
            names[i] = String.format(java.util.Locale.ROOT, "%s (%.0f MB)", waiting[i].getName(), waiting[i].length() / 1e6);
        }
        names[waiting.length] = "Choose a file\u2026";
        new AlertDialog.Builder(this)
                .setTitle("Install an .ipa")
                .setItems(names, (d, i) -> {
                    if (i == waiting.length) {
                        pickIpa();
                        return;
                    }
                    try {
                        askIpa(new FileInputStream(waiting[i]), waiting[i].length(), waiting[i].getName(), waiting[i]);
                    } catch (IOException e) {
                        Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void pickIpa() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_IPA);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_IPA || res != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri u = data.getData();
        long size = -1;
        String name = "the .ipa";
        try (Cursor c = getContentResolver().query(u, new String[] {OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                if (!c.isNull(0)) {
                    size = c.getLong(0);
                }
                if (!c.isNull(1)) {
                    name = c.getString(1);
                }
            }
        }
        try {
            askIpa(getContentResolver().openInputStream(u), size, name, null);
        } catch (IOException | RuntimeException e) {
            Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    /** Refuses in plain words, else asks once what an .ipa install does, then installs in the background. */
    private void askIpa(InputStream in, long total, String name, File done) {
        String why = Ipa26.refusal(this);
        if (why != null) {
            closeQuietly(in);
            new AlertDialog.Builder(this).setTitle("Install an .ipa").setMessage(why).setPositiveButton("OK", null).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Install " + name + "?")
                .setMessage("The app goes onto iOS 26's disk while iOS is off, so iOS 26 boots at the next start: the first time takes "
                        + "about 7 minutes to the lock screen. Your newest save stays as a way back, but going back to it removes "
                        + "the app again.\n\nApps made for developers work; apps from the App Store only if they are decrypted.")
                .setPositiveButton("Install", (d, w) -> runIpa(in, total, name, done))
                .setNegativeButton("Cancel", (d, w) -> closeQuietly(in))
                .show();
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // nothing read
        }
    }

    /** The install, in front of a progress box that nothing else can be done behind; its result replaces the box. */
    private void runIpa(InputStream in, long total, String name, File done) {
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(8), dp(24), dp(4));
        TextView what = text(body, "Starting\u2026 keep this screen open.", 15, TEXT);
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setIndeterminate(true);
        body.addView(bar, top(new LinearLayout.LayoutParams(-1, dp(24)), dp(12)));
        AlertDialog box = new AlertDialog.Builder(this).setTitle("Installing " + name).setView(body).setCancelable(false).show();
        AppExit.begin(this, AppExit.IMPORT, "an .ipa install into iOS 26 was running");
        new Thread(() -> {
            String result;
            boolean ok = false;
            try (InputStream s = in) {
                Ipa26.Result r = Ipa26.install(this, new java.io.BufferedInputStream(s, 1 << 20), total, name, (said, pct) -> runOnUiThread(() -> {
                    bar.setIndeterminate(pct < 0);
                    if (pct >= 0) {
                        bar.setProgress(pct * 10);
                    }
                    what.setText(said + "\u2026");
                }), () -> false);
                if (done != null) {
                    done.delete();
                }
                result = Ipa26.summary(r);
                ok = true;
            } catch (IOException | RuntimeException e) {
                result = "Not installed: " + e.getMessage();
                AppLog.note(this, "ipa install stopped: " + e);
            } finally {
                AppExit.end(this, AppExit.IMPORT);
            }
            String text = result;
            boolean good = ok;
            runOnUiThread(() -> {
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (isDestroyed()) {
                    return;
                }
                box.dismiss();
                shown = "";
                refresh();
                new AlertDialog.Builder(this).setTitle(good ? "Installed" : "Not installed").setMessage(text)
                        .setPositiveButton("OK", null).show();
            });
        }, "ipa-install").start();
    }

    private void askTurnOff() {
        if (Guest.setupOwns()) {
            Toast.makeText(this, SetupOwner.BUSY, Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            // the quick save's time for the text (from QEMU: off the UI thread)
            Guest.Snap quick = Guest.newestQuick(Guest.snapshots(this));
            runOnUiThread(() -> {
                if (isFinishing() || !Guest.running()) {
                    return;
                }
                int os = Guest.os(this);
                new AlertDialog.Builder(this)
                        .setTitle("Turn off " + (os == Guest.WATCH ? "watchOS" : "iOS") + "?")
                        .setMessage(ScreenActivity.turnOffText(os, quick))
                        .setPositiveButton("Turn off", (d, w) -> {
                            if (Guest.running() && !Guest.setupOwns()) {
                                GuestService.powerOff(this);
                            }
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        }, "turn-off-ask").start();
    }

    /** "today 23:00", "yesterday 23:00" or "9 Nov, 23:00" of a save's "2026-11-09 23:00:51". */
    static String nice(String date) {
        try {
            java.time.LocalDateTime t = java.time.LocalDateTime.parse(date.substring(0, 16).replace(' ', 'T'));
            java.time.LocalDate today = java.time.LocalDate.now();
            String time = String.format(java.util.Locale.ROOT, "%02d:%02d", t.getHour(), t.getMinute());
            if (t.toLocalDate().equals(today)) {
                return "today " + time;
            }
            if (t.toLocalDate().equals(today.minusDays(1))) {
                return "yesterday " + time;
            }
            return t.getDayOfMonth() + " " + t.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) + ", " + time;
        } catch (RuntimeException e) {
            return date.length() >= 16 ? date.substring(5, 16) : date;
        }
    }

    /** iOS 26's "Install an .ipa…" (only while it is set up) and the line of the apps added that way. */
    private static void showIpa(Panel c, boolean there, String apps) {
        c.ipa.setVisibility(there ? View.VISIBLE : View.GONE);
        c.apps.setText("Added from .ipa files: " + apps);
        c.apps.setVisibility(there && !apps.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** Shows @c's way back @snap (null: hides it). */
    private static void showBack(Panel c, Guest.Snap snap) {
        c.back.setTag(snap);
        c.back.setVisibility(snap == null ? View.GONE : View.VISIBLE);
        if (snap != null) {
            c.back.setText("Go back to the save of " + nice(snap.date));
        }
    }

    /** Shows @c's "Report this crash" for @r (null: hides it). */
    private static void showCrash(Panel c, CrashReport.Record r) {
        c.report.setTag(r);
        c.report.setVisibility(r == null ? View.GONE : View.VISIBLE);
    }

    /** The detail's first line for a system whose last end was its own: "Crashed at 23:10: <short cause>". */
    private static String crashLine(CrashReport.Record r) {
        if (r == null) {
            return "";
        }
        String when = nice(r.time);
        when = when.startsWith("today ") ? "at " + when.substring(6) : when;
        return (r.crash ? "Crashed " : "Stopped by itself ") + when + ": " + CrashText.shortCause(r.cause) + "\n";
    }

    /** The way back after a Turn off: the quick save it kept loads, into the running @os or as its start. */
    private void goBack(int os, Guest.Snap snap) {
        if (snap == null) {
            return;
        }
        if (Guest.running() && Guest.os(this) != os) {
            open(os);       // says to close the other one first
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Go back to the save of " + ScreenActivity.when(snap) + "?")
                .setMessage(ScreenActivity.goBackText(this, os, snap))
                .setPositiveButton("Go back", (d, w) -> whenPowerOk(os, () -> {
                    Guest.select(this, os);
                    Guest.goBack(this, os, snap.tag);
                    if (Guest.running()) {
                        GuestService.load(this, snap.tag);
                    }
                    startActivity(new Intent(this, ScreenActivity.class));
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Opens iOS @os: its screen starts it (quick boot when it was saved). One QEMU at a time. */
    private void open(int os) {
        if (Ipa26.busy()) {
            Toast.makeText(this, "An .ipa is being installed: wait until it is done.", Toast.LENGTH_LONG).show();
            return;
        }
        if (Guest.running() && Guest.os(this) != os) {
            String other = Guest.osName(Guest.os(this));
            new AlertDialog.Builder(this)
                    .setTitle(other + " is running")
                    .setMessage("One at a time: close " + other + " first (side bar > Saves > Save and close, or Turn off).")
                    .setPositiveButton("Open " + other, (d, w) -> startActivity(new Intent(this, ScreenActivity.class)))
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        whenPowerOk(os, () -> {
            Guest.select(this, os);
            startActivity(new Intent(this, ScreenActivity.class));
        });
    }

    /**
     * iOS 26's screen, 3x or 2x (Guest.scale26). 2x: the same layout with 2.25 times fewer pixels, so
     * this phone's CPU, which draws much of iOS, is done sooner after a boot. Each scale is its own
     * iPhone (Guest.diskName), so switching loses nothing.
     */
    private void chooseScale26() {
        if (Guest.running() && Guest.os(this) == Guest.IOS26) {
            Toast.makeText(this, "Close iOS 26 first (side bar > Saves > Save and close)", Toast.LENGTH_SHORT).show();
            return;
        }
        int now = Guest.scale26(this);
        int other = now == 2 ? 3 : 2;
        new AlertDialog.Builder(this)
                .setTitle("iOS 26's screen")
                .setMessage("Now " + (now == 2 ? "2x (faster)" : "3x (sharp, as on an iPhone)") + ".\n\n"
                        + "2x draws 2.25 times fewer pixels: after a boot the home screen and apps come up "
                        + "sooner on this phone; text is a little softer. Its first boot takes longer while "
                        + "iOS makes its caches for 2x.\n\n"
                        + "Each setting is its own iPhone, with its own settings, apps and saves; switching "
                        + "back finds the other one as you left it.")
                .setPositiveButton(other == 2 ? "Use 2x" : "Use 3x", (d, w) -> {
                    Guest.setScale26(this, other);
                    shown = "";
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * The guest's RAM (Guest.ramMiB): less leaves Android more, so it closes iOS less often on a phone with
     * less RAM; more keeps more apps alive inside iOS. A save loads with the size it was made with, so a new
     * size takes effect at the next full start.
     */
    private void chooseRam(int os) {
        int[] ch = Guest.ramChoices(this, os);
        int now = Guest.ramMiB(this, os), def = Guest.ramDefault(this, os);
        String[] names = new String[ch.length];
        int pick = 0;
        for (int i = 0; i < ch.length; i++) {
            names[i] = ch[i] / 1024 + " GB" + (ch[i] == def ? " (default for this phone)"
                    : ch[i] >= 8192 ? " (high-RAM experimental — clean RAM first, ~7 GB saves)"
                    : (os == Guest.IOS16 ? ch[i] > def : ch[i] > Guest.RAM_TIGHT) ? " (Android may close iOS)" : "");
            if (ch[i] == now) {
                pick = i;
            }
        }
        int[] chosen = {pick};
        new AlertDialog.Builder(this)
                // (a message would hide the list: the explanation is in the title and the toast)
                .setTitle(String.format(java.util.Locale.ROOT, "%s's memory (this phone: %.1f GB; less leaves Android more)",
                        systemName(os), GpuCheck.ram(this) / 1e9))
                .setSingleChoiceItems(names, pick, (d, w) -> chosen[0] = w)
                .setPositiveButton("Use", (d, w) -> {
                    Runnable use = () -> {
                        Guest.setRamMiB(this, os, ch[chosen[0]]);
                        shown = "";
                        refresh();
                        if (ch[chosen[0]] != now) {
                            noteRamChange(os);
                        }
                    };
                    if (ch[chosen[0]] > Guest.RAM_TIGHT && ch[chosen[0]] != now) {
                        warnTightRam(ch[chosen[0]], use);
                    } else {
                        use.run();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** The guest's RAM is only part of what it costs: QEMU and the GPU's memory come on top. */
    private void warnTightRam(int mib, Runnable use) {
        new AlertDialog.Builder(this)
                .setTitle("Use " + mib / 1024 + " GB?")
                .setMessage(String.format(java.util.Locale.ROOT, "This phone has %.1f GB, and iOS needs more than the %d GB you give it, "
                        + "for its graphics and the emulator itself. That leaves Android very little: it may close iOS while it runs, "
                        + "and whatever was not saved is lost. If that happens, go back to a smaller size.",
                        GpuCheck.ram(this) / 1e9, mib / 1024))
                .setPositiveButton("Use " + mib / 1024 + " GB", (d, w) -> use.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * After the memory of @os changed: it applies from the next start, a boot; a quick save made with the other
     * size stays as a way back (Guest.otherHardware), nothing is deleted. The snapshot list comes from qemu-img or
     * QEMU: off the UI thread.
     */
    private void noteRamChange(int os) {
        new Thread(() -> {
            boolean up = Guest.running() && Guest.os(this) == os;
            Guest.Snap quick = up || Guest.userDisk(this, os).exists() ? Guest.newestQuick(Guest.snapshots(this, os)) : null;
            String name = systemName(os);
            boolean other = quick != null && Guest.otherHardware(this, os, quick.tag);
            String text = quick != null && !other && !up
                    ? "Your save of " + ScreenActivity.when(quick) + " has this size: the next start goes on from it ("
                    + Guest.hardware(this, os, quick.tag) + "). Boots use the new size."
                    : "This applies from the next start, a boot" + (up ? " (after this run's Save and close or Turn off)" : "")
                    + "." + (other ? " Your save of " + ScreenActivity.when(quick) + " stays as a way back; it opens with "
                    + Guest.hardware(this, os, quick.tag) + "." : "");
            runOnUiThread(() -> {
                if (!isFinishing()) {
                    new AlertDialog.Builder(this)
                            .setTitle(name + "'s memory: " + Guest.ramMiB(this, os) / 1024 + " GB")
                            .setMessage(text)
                            .setPositiveButton("OK", null)
                            .show();
                }
            });
        }, "ram-change-note").start();
    }

    // -- the panels' states

    private static final int OFF = 0, READY = 1, STARTING = 2, RUNNING = 3;

    /** The panel's line: @how colours its dot (none for a system that is not there). */
    private void state(Panel c, int how, String s) {
        c.status.setText(s);
        c.status.setTextColor(how == RUNNING ? GREEN : how == STARTING ? 0xff8cc4ff : DIM);
        c.dot.setVisibility(how == OFF ? View.GONE : View.VISIBLE);
        int dotColor = (how == RUNNING || how == READY) ? GREEN : how == STARTING ? 0xff0a84ff : 0xff48484a;
        c.dot.setBackground(round(dotColor, 4));
        Object tag = c.dot.getTag();
        if (how == STARTING) {
            if (!(tag instanceof android.animation.ObjectAnimator) || !((android.animation.ObjectAnimator) tag).isRunning()) {
                android.animation.PropertyValuesHolder sx = android.animation.PropertyValuesHolder.ofFloat("scaleX", 0.72f, 1.28f);
                android.animation.PropertyValuesHolder sy = android.animation.PropertyValuesHolder.ofFloat("scaleY", 0.72f, 1.28f);
                android.animation.PropertyValuesHolder a = android.animation.PropertyValuesHolder.ofFloat("alpha", 0.40f, 1.0f);
                android.animation.ObjectAnimator anim = android.animation.ObjectAnimator.ofPropertyValuesHolder(c.dot, sx, sy, a);
                anim.setDuration(900);
                anim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
                anim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                anim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                anim.start();
                c.dot.setTag(anim);
            }
        } else if (tag instanceof android.animation.ObjectAnimator) {
            ((android.animation.ObjectAnimator) tag).cancel();
            c.dot.setTag(null);
            c.dot.setScaleX(1f);
            c.dot.setScaleY(1f);
            c.dot.setAlpha(1f);
        }
    }

    private static void detail(Panel c, String s) {
        c.detail.setText(s);
        c.detail.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** The panel's button: @primary, filled for a system that is there; "Turn off" beside it while it is @up. */
    private void buttons(Panel c, String primary, boolean up) {
        boolean there = installed(c.os);
        c.primary.setText(primary);
        fill(c.primary, !there);
        c.secondary.setVisibility(up && !Guest.setupOwns() ? View.VISIBLE : View.GONE);
        c.menu.setVisibility(there ? View.VISIBLE : View.INVISIBLE);
    }

    /** The device's picture: what its screen last showed, read again when the file changed. Not on the UI thread. */
    private Bitmap shot(Panel c) {
        File f = Guest.thumbFile(this, c.os);
        long t = f.lastModified();
        if (t == 0) {
            c.shotTime = 0;
            return null;
        }
        if (t != c.shotTime || c.shot == null) {
            Bitmap b = BitmapFactory.decodeFile(f.getPath());
            if (b != null) {
                c.shot = b;
                c.shotTime = t;
            }
        }
        return c.shot;
    }

    private static Guest.Snap quickOf(List<Guest.Snap> list) {
        Guest.Snap quick = null;
        for (Guest.Snap s : list) {
            if (Guest.isQuick(s.tag)) {
                quick = s;
            }
        }
        return quick;
    }

    private String error(int os, boolean up) {
        String err = Guest.startError;
        return !up && err != null && Guest.selected(this) == os ? "Did not start: " + err + "\n" : "";
    }

    /** @os is on its way up: the step before its QEMU runs (Guest.prepare), or QEMU loads its save. */
    private boolean starting(int os) {
        return "preparing".equals(Guest.state) && Guest.selected(this) == os
                || Guest.running() && Guest.os(this) == os && "resuming".equals(Guest.state);
    }

    /** iOS 26's panel: shown without its files too (its button leads to Set up, which installs it from Apple). */
    private void refresh26() {
        Panel c = p26;
        boolean debug = (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        String missing = Guest.missing26(this);
        boolean twoX = Guest.scale26(this) == 2;
        boolean up = Guest.running() && Guest.os(this) == Guest.IOS26;
        if (missing != null) {
            boolean busy = SetupService.busy() && SetupState.settingUp(this, Guest.IOS26);
            state(c, busy ? STARTING : OFF, busy ? settingUp(Guest.IOS26) : "Not installed");
            detail(c, busy ? SetupService.state.text : "Downloads about 10 GB from Apple and builds it on this phone."
                    + (debug ? " (No " + new File(Guest.dir26(this), missing).getName() + ".)" : ""));
            buttons(c, busy ? "Show" : "Set up", false);
            showIpa(c, false, "");
            showBack(c, null);
            showCrash(c, null);
            c.device.show(null, false, false);
            return;
        }
        if ("preparing".equals(Guest.state) && Guest.selected(this) == Guest.IOS26) {
            String what = Guest.preparing;
            state(c, STARTING, "Starting…");
            detail(c, what == null ? "" : what);
            buttons(c, "Open", false);
            showIpa(c, true, "");
            showBack(c, null);
            showCrash(c, null);
            return;
        }
        boolean starting = starting(Guest.IOS26);
        state(c, starting ? STARTING : up ? RUNNING : READY, starting ? "Starting…" : up ? "Running" : "Ready");
        buttons(c, up ? "Open" : "Start", up);
        new Thread(() -> {
            List<Guest.Snap> list = up || Guest.userDisk(this, Guest.IOS26).exists()
                    ? Guest.snapshots(this, Guest.IOS26) : java.util.Collections.emptyList();
            Guest.Snap quick = quickOf(list);
            Guest.Snap back = !up && Guest.isWayBack(this, Guest.IOS26, quick) ? quick : null;
            String st, info;
            if (up) {
                st = starting ? "Starting…" : "Running";
                info = "";
            } else if (back != null) {
                st = "Turned off";
                info = (Guest.otherHardware(this, Guest.IOS26, back.tag) ? "Boots with " + Guest.ramMiB(this, Guest.IOS26) / 1024
                        + " GB next time" : "Boots next time") + ": about 3 min, then slow for about 15 min while iOS finishes starting.";
            } else if (quick != null) {
                // the last close, or an automatic save (AutoSave: settled after a boot, or before a crash)
                st = "Ready";
                info = "Continues from " + nice(quick.date) + ".";
            } else {
                // measured 2026-11-05 (APK-PLAN §6.20): every vCPU busy for ~13 min after a boot, idle after ~15
                st = "Ready";
                info = "Starts with a boot: about 3 min, then slow for about 15 min while iOS finishes starting.";
            }
            CrashReport.Record crash = up ? null : CrashReport.pendingFor(this, Guest.IOS26);
            String text = (crashLine(crash) + error(Guest.IOS26, up) + info).trim();
            String statusText = st + (twoX && !up ? "  ·  2x screen" : "");
            Bitmap shot = shot(c);
            String apps = Ipa26.apps(this);
            runOnUiThread(() -> {
                state(c, starting ? STARTING : up ? RUNNING : READY, statusText);
                showIpa(c, true, apps);
                detail(c, text);
                showBack(c, back);
                showCrash(c, crash);
                c.device.show(shot, true, up);
            });
        }, "home-refresh26").start();
    }

    /** watchOS's panel: only when its files are on the phone (WatchProfile.dir), in every build. */
    private void refreshWatch() {
        Panel c = pWatch;
        boolean have = WatchProfile.available(this);
        boolean busy = !have && SetupService.busy() && SetupState.settingUp(this, Guest.WATCH);
        c.root.setVisibility(have || busy ? View.VISIBLE : View.GONE);
        if (!have) {
            showCrash(c, null);
            showBack(c, null);
            if (busy) {
                // being set up (from iOS 26's Set up): the device shows it, as iOS 26's and iOS 16's do
                state(c, STARTING, settingUp(Guest.WATCH));
                detail(c, SetupService.state.text);
                buttons(c, "Show", false);
                c.device.show(null, false, false);
            }
            return;
        }
        boolean up = Guest.running() && Guest.os(this) == Guest.WATCH;
        boolean starting = starting(Guest.WATCH);
        state(c, starting ? STARTING : up ? RUNNING : READY, starting ? "Starting…" : up ? "Running" : "Ready");
        buttons(c, up ? "Open" : "Start", up);
        new Thread(() -> {
            List<Guest.Snap> list = up || Guest.userDisk(this, Guest.WATCH).exists()
                    ? Guest.snapshots(this, Guest.WATCH) : java.util.Collections.emptyList();
            Guest.Snap quick = quickOf(list);
            Guest.Snap back = !up && Guest.isWayBack(this, Guest.WATCH, quick) ? quick : null;
            String st, info;
            if (up) {
                st = starting ? "Starting…" : "Running";
                info = "";
            } else if (back != null) {
                st = "Turned off";
                info = (Guest.otherHardware(this, Guest.WATCH, back.tag) ? "Boots with " + Guest.ramMiB(this, Guest.WATCH) / 1024
                        + " GB next time" : "Boots next time") + ": 5 to 7 min to the watch face.";
            } else if (quick != null) {
                st = "Ready";
                info = "Continues from " + nice(quick.date) + ".";
            } else {
                // measured 2026-11-07 (WATCHOS.md §2k): the face 5-7 minutes after a boot on our phone
                st = "Ready";
                info = "Starts with a boot: 5 to 7 min to the watch face.";
            }
            CrashReport.Record crash = up ? null : CrashReport.pendingFor(this, Guest.WATCH);
            String text = (crashLine(crash) + error(Guest.WATCH, up) + info).trim();
            Bitmap shot = shot(c);
            runOnUiThread(() -> {
                state(c, starting ? STARTING : up ? RUNNING : READY, st);
                detail(c, text);
                showBack(c, back);
                showCrash(c, crash);
                c.device.show(shot, true, up);
            });
        }, "home-refresh-watch").start();
    }

    /** "Setting up: step 3 of 12, 42%" for @os's running setup (SetupState). */
    private String settingUp(int os) {
        SetupService.State st = SetupService.state;
        return SetupState.line(false, true, st.paused, SetupState.running(this, os), "", "");
    }

    private void refresh16() {
        Panel c = p16;
        boolean up = Guest.running() && Guest.os(this) == Guest.IOS16;
        // the setup from Apple runs (its last step starts iOS once, in the background): the panel follows it
        if (SetupService.busy() && SetupState.settingUp(this, Guest.IOS16)) {
            state(c, STARTING, settingUp(Guest.IOS16));
            detail(c, SetupService.state.text);
            buttons(c, "Show", false);
            c.menu.setVisibility(View.INVISIBLE);
            showBack(c, null);
            showCrash(c, null);
            c.device.show(null, false, false);
            return;
        }
        if (!Guest.available(this)) {
            state(c, OFF, "Not installed");
            detail(c, "Installs from Apple's servers on this phone (about 1.5 hours), or comes from your PC.");
            buttons(c, "Set up", false);
            showBack(c, null);
            showCrash(c, null);
            c.device.show(null, false, false);
            return;
        }
        boolean starting = starting(Guest.IOS16);
        state(c, starting ? STARTING : up ? RUNNING : READY, starting ? "Starting…" : up ? "Running" : "Ready");
        buttons(c, up ? "Open" : "Start", up);
        new Thread(() -> {
            List<Guest.Snap> list = up || Guest.userDisk(this, Guest.IOS16).exists()
                    ? Guest.snapshots(this, Guest.IOS16) : java.util.Collections.emptyList();
            Guest.Snap quick = quickOf(list);
            Guest.Snap back = !up && Guest.isWayBack(this, Guest.IOS16, quick) ? quick : null;
            String st, info;
            if (up) {
                st = starting ? "Starting…" : "Running";
                info = "";
            } else if (back != null) {
                st = "Turned off";
                info = Guest.otherHardware(this, Guest.IOS16, back.tag)
                        ? "Boots with " + Guest.ramMiB(this, Guest.IOS16) / 1024 + " GB next time: 2 to 4 min."
                        : "Boots next time: 2 to 4 min.";
            } else if (quick != null) {
                st = "Ready";
                info = "Continues from " + nice(quick.date) + ".";
            } else {
                st = "Ready";
                info = "Starts with a boot: 2 to 4 min.";
            }
            int named = list.size() - (quick != null ? 1 : 0);
            if (!up && named > 0) {
                info += " " + named + " named save" + (named == 1 ? "" : "s") + ".";
            }
            if (!Guest.nativeMissing().isEmpty()) {
                info += " This phone's CPU runs iOS in emulation only, much slower (it lacks ARMv8.2's " + Guest.nativeMissing() + ").";
            }
            CrashReport.Record crash = up ? null : CrashReport.pendingFor(this, Guest.IOS16);
            String text = (crashLine(crash) + error(Guest.IOS16, up) + info).trim();
            Bitmap shot = shot(c);
            runOnUiThread(() -> {
                state(c, starting ? STARTING : up ? RUNNING : READY, st);
                detail(c, text);
                showBack(c, back);
                showCrash(c, crash);
                c.device.show(shot, true, up);
            });
        }, "home-refresh").start();
    }

    // -- the app's settings

    private static final String PREF_AUTO_CRASH_ISSUE = "auto-crash-issue";
    private static final String PREF_LAST_REPORTED_CRASH_TS = "last-reported-crash-ts";

    private boolean autoCrashIssueEnabled() {
        return getSharedPreferences("asoft", MODE_PRIVATE).getBoolean(PREF_AUTO_CRASH_ISSUE, false);
    }

    private void toggleAutoCrashIssue() {
        boolean next = !autoCrashIssueEnabled();
        getSharedPreferences("asoft", MODE_PRIVATE).edit().putBoolean(PREF_AUTO_CRASH_ISSUE, next).commit();
        Toast.makeText(this, next
                ? "Auto-open crash issue ON (opens pre-filled GitHub issue after an app crash)"
                : "Auto-open crash issue OFF", Toast.LENGTH_LONG).show();
        showSettings();
    }

    /**
     * When the app crashed on its previous run (files/run/last-app-crash.txt has a newer timestamp)
     * and Auto-open crash issue is enabled (opt-in), opens the pre-filled GitHub issue page
     * on the fork repository once per crash so the user can submit it in one tap.
     */
    private void maybeAutoOpenLastCrashIssue() {
        if (!autoCrashIssueEnabled() || CompatConfig.isAllLoggingDisabled(this)) {
            return;
        }
        File f = new File(Guest.runDir(this), CrashHandler.CRASH_FILE);
        if (!f.isFile() || f.length() == 0) {
            return;
        }
        long mod = f.lastModified();
        android.content.SharedPreferences sp = getSharedPreferences("asoft", MODE_PRIVATE);
        long lastReported = sp.getLong(PREF_LAST_REPORTED_CRASH_TS, 0L);
        if (mod <= lastReported) {
            return;
        }
        sp.edit().putLong(PREF_LAST_REPORTED_CRASH_TS, mod).commit();
        String trace = RunLogs.tail(f, 3500, java.nio.charset.StandardCharsets.UTF_8);
        String ver = UpdateCheck.version(this);
        String title = "App crash report (" + ver + ", " + android.os.Build.MODEL + ")";
        String body = "Automatic crash report opened after previous app crash.\n\n"
                + "```text\n" + trace.replace("```", "'''") + "\n```\n";
        String url = CrashText.issueUrl("JONIMONI09/asoft-ios-android-fork", title, body);
        try {
            Toast.makeText(this, "Previous app crash detected — opening pre-filled GitHub issue…", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (RuntimeException e) {
            AppLog.note(this, "auto crash issue browser failed: " + e);
        }
    }

    /** Dedicated organized Settings hub opened from the top-bar Settings button. */
    private void showSettingsHubDialog() {
        ScrollView sc = new ScrollView(this);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(16), dp(8), dp(16), dp(16));
        sc.addView(container);

        final AlertDialog[] hubRef = new AlertDialog[1];
        Runnable reopen = () -> {
            if (hubRef[0] != null) {
                hubRef[0].dismiss();
            }
        };

        heading(container, "System & Memory");
        LinearLayout sysGroup = group(container, 0);
        freeRamValue = row(sysGroup, "Free memory for iOS", v -> { reopen.run(); toggleFreeRam(); });
        wadbValue = row(sysGroup, "Wireless debugging", v -> { reopen.run(); wirelessDebugging(); });
        ((View) wadbValue.getParent()).setVisibility(WirelessAdb.supported() ? View.VISIBLE : View.GONE);
        setupScreenValue = row(sysGroup, "Keep screen on during setup", v -> { reopen.run(); toggleSetupScreen(); });

        heading(container, "Compatibility & Diagnostics");
        LinearLayout diagGroup = group(container, 0);
        compat26Value = row(diagGroup, "iOS 26 GPU compatibility (#92)", v -> { reopen.run(); showCompat26Dialog(); });
        final TextView[] autoCrashVal = new TextView[1];
        autoCrashVal[0] = row(diagGroup, "Auto-open crash report issue", v -> {
            toggleAutoCrashIssue();
            if (autoCrashVal[0] != null) {
                autoCrashVal[0].setText(autoCrashIssueEnabled() ? "On" : "Off");
            }
        });
        autoCrashVal[0].setText(autoCrashIssueEnabled() ? "On" : "Off");
        logsValue = row(diagGroup, "Logs", v -> { reopen.run(); startActivity(new Intent(this, LogsActivity.class)); });
        row(diagGroup, "Engine test", v -> { reopen.run(); showEngineTestDialog(); });

        heading(container, "Updates & Systems");
        LinearLayout appGroup = group(container, 0);
        updateValue = row(appGroup, "Check for updates", v -> { reopen.run(); showUpdateDialog(); });
        row(appGroup, "Set up or add a system", v -> { reopen.run(); startActivity(new Intent(this, SetupActivity.class)); });

        showSettings();
        showUpdate();

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(22), dp(18), dp(16), dp(8));
        TextView titleTxt = new TextView(this);
        titleTxt.setText("Settings");
        titleTxt.setTextSize(19);
        titleTxt.setTypeface(Typeface.DEFAULT_BOLD);
        titleTxt.setTextColor(0xfff5f5f7);
        titleRow.addView(titleTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView helpBtn = Ui.link(this, " ? ", Ui.LINK, v -> showSettingsHelpDialog());
        helpBtn.setTextSize(18);
        helpBtn.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(helpBtn);

        AlertDialog d = new AlertDialog.Builder(this)
                .setCustomTitle(titleRow)
                .setView(sc)
                .setNegativeButton("Close", null)
                .show();
        d.setOnDismissListener(di -> {
            freeRamValue = null;
            setupScreenValue = null;
            wadbValue = null;
            compat26Value = null;
            updateValue = null;
            logsValue = null;
        });
        hubRef[0] = d;
    }

    private void showSettingsHelpDialog() {
        String msg = "• Free memory for iOS: Ends cached background apps to give iOS more RAM (uses Shizuku or Wireless debugging).\n\n"
                + "• Wireless debugging: Pairs this app with Android's ADB for freeing RAM and keeping QEMU running smoothly.\n\n"
                + "• Keep screen on during setup: Prevents the screen from sleeping while iOS installs.\n\n"
                + "• iOS 26 GPU compatibility (#92): Protects affected Snapdragon GPUs from kernel freezes (4 guards auto-locked ON).\n\n"
                + "• Auto-open crash report issue: Opt-in shortcut to open a pre-filled GitHub issue after an app crash (default OFF).\n\n"
                + "• Logs: Turn logging ON/OFF, manage diagnostic switches, export offline HTML Dossiers, repair damaged logs, or search the Archive.\n\n"
                + "• Engine test: Benchmarks Native-EL0 CPU speed on your device.\n\n"
                + "• Updates: Choose your update channel, manage What's New notes, and download verified APKs.\n\n"
                + "• Set up or add a system: Install or configure iOS 26, iOS 16, or watchOS.";
        new AlertDialog.Builder(this)
                .setTitle("Settings guide")
                .setMessage(msg)
                .setPositiveButton("Got it", null)
                .show();
    }

    private void showEngineTestDialog() {
        File f = new File(getExternalFilesDir(null), EngineService.LOG);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Engine test")
                .setMessage("Runs iOS-style code on this device's CPU the way iOS 16 does here, and reports its speed. "
                        + "The output is saved to el0bench.log and can be viewed or shared in Logs.")
                .setPositiveButton("Run engine test", (d, w) -> {
                    EngineService.start(this, 2, 2, 120);
                    Toast.makeText(this, "Engine test started — open Logs to watch el0bench.log.", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Close", null);
        if (f.isFile() && f.length() > 0) {
            b.setNeutralButton("Open log", (d, w) -> startActivity(new Intent(this, LogsActivity.class)
                    .putExtra(LogsActivity.EXTRA_ITEM, LogsActivity.RUN + "engine")));
        }
        b.show();
    }

    private void showSettings() {
        boolean can = MemoryCleaner.supported(this);
        if (freeRamValue != null) {
            freeRamValue.setText(can ? MemoryCleaner.enabled(this) ? "On" : "Off"
                    : ShizukuBridge.available() ? "Grant Shizuku" : "Pair first");
        }
        if (setupScreenValue != null) {
            setupScreenValue.setText(SetupService.keepScreen(this) ? "On" : "Off");
        }
        if (compat26Value != null) {
            compat26Value.setText(CompatConfig.summary(CompatConfig.load(this)));
        }
        int records = CrashReport.files(this).size();
        if (logsValue != null) {
            if (CompatConfig.isAllLoggingDisabled(this)) {
                logsValue.setText("Off");
            } else {
                logsValue.setText(records == 0 ? "" : records == 1 ? "1 record" : records + " records");
            }
        }
        boolean shizukuOk = ShizukuBridge.granted();
        if (shizukuOk && WadbPairService.running()) {
            WadbPairService.stop(this);
        }
        String pairing = shizukuOk ? null : WadbPairService.state;
        if (wadbValue != null) {
            wadbValue.setText(shizukuOk ? "Shizuku"
                    : pairing != null ? "Pairing…"
                    : !WirelessAdb.paired(this) ? "Not paired"
                    : WirelessAdb.refused(this) ? "Pair again" : WirelessAdb.connected() ? "Connected"
                    : WirelessAdb.switchedOn(this) == 0 ? "Paired, off now" : "Paired");
        }
        showAdbBanner();
    }

    private void showAdbBanner() {
        if (adbWarn == null) {
            return;
        }
        if (!WirelessAdb.supported() || ShizukuBridge.granted() || WirelessAdb.connected()) {
            adbWarn.setVisibility(View.GONE);
            return;
        }
        boolean shizukuRunning = ShizukuBridge.available();
        boolean ramOn = MemoryCleaner.enabled(this);
        if (!shizukuRunning && !ramOn) {
            adbWarn.setVisibility(View.GONE);
            return;
        }
        int adbState = WirelessAdb.switchedOn(this);
        if (shizukuRunning) {
            adbWarn.setText("Shizuku is running — tap here to grant permission for Free memory for iOS.");
        } else if (adbState == 0) {
            adbWarn.setText("Wireless debugging is OFF in Developer options — tap here to open settings and turn it on.");
        } else if (!WirelessAdb.paired(this)) {
            adbWarn.setText("Wireless debugging is not paired — tap here to pair with pairing code (or use Shizuku).");
        } else {
            adbWarn.setText("Wireless debugging is disconnected — tap here to reconnect or pair again.");
        }
        adbWarn.setVisibility(View.VISIBLE);
    }

    private LinearLayout makeCompatCard(int bgColor, int strokeColor) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(14));
        bg.setStroke(Math.max(1, dp(0.75f)), strokeColor);
        card.setBackground(bg);
        return card;
    }

    private TextView makeCompatBadge(String text, int textColor, int bgColor, int strokeColor) {
        TextView badge = new TextView(this);
        badge.setText(text);
        badge.setTextSize(10);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(textColor);
        badge.setPadding(dp(7), dp(2), dp(7), dp(2));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(8));
        bg.setStroke(Math.max(1, dp(0.75f)), strokeColor);
        badge.setBackground(bg);
        return badge;
    }

    private void addCompatSectionHeader(LinearLayout parent, String title, int topMarginDp) {
        TextView hdr = new TextView(this);
        hdr.setText(title);
        hdr.setTextSize(11);
        hdr.setTypeface(Typeface.DEFAULT_BOLD);
        hdr.setTextColor(0xff98989f);
        hdr.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topMarginDp);
        lp.bottomMargin = dp(6);
        lp.leftMargin = dp(4);
        parent.addView(hdr, lp);
    }

    private static final class CompatSwitchRow {
        final android.widget.Switch toggle;
        final TextView titleView;
        final TextView subtitleView;
        final TextView statusBadge;

        CompatSwitchRow(android.widget.Switch toggle, TextView titleView, TextView subtitleView, TextView statusBadge) {
            this.toggle = toggle;
            this.titleView = titleView;
            this.subtitleView = subtitleView;
            this.statusBadge = statusBadge;
        }

        void setLogBlocked(boolean blocked) {
            toggle.setEnabled(!blocked);
            titleView.setTextColor(blocked ? 0xff98989f : 0xfff2f2f7);
            subtitleView.setTextColor(blocked ? 0xff787880 : 0xffa1a1aa);
            statusBadge.setVisibility(blocked ? View.VISIBLE : View.GONE);
        }
    }

    private CompatSwitchRow addCompatSwitchRow(
            LinearLayout card, boolean addTopDivider, String title, String subtitle,
            String staticBadge, int staticBadgeColor, boolean initialChecked, boolean logBlocked,
            android.widget.CompoundButton.OnCheckedChangeListener onToggle, View.OnClickListener onInfo) {
        if (addTopDivider) {
            View div = new View(this);
            div.setBackgroundColor(LINE);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f)));
            dlp.leftMargin = dp(14);
            dlp.rightMargin = dp(14);
            card.addView(div, dlp);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(54));
        row.setPadding(dp(14), dp(11), dp(12), dp(11));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setPadding(0, 0, dp(10), 0);

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(14);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(0xfff2f2f7);
        titleLine.addView(tvTitle, new LinearLayout.LayoutParams(-2, -2));

        if (staticBadge != null) {
            TextView sb = makeCompatBadge(staticBadge, staticBadgeColor, 0x26ff9f0a, 0x66ff9f0a);
            LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(-2, -2);
            sblp.leftMargin = dp(7);
            titleLine.addView(sb, sblp);
        }

        TextView logsOffBadge = makeCompatBadge("LOGS OFF", 0xffffc078, 0x24ff9f0a, 0x55ff9f0a);
        logsOffBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(-2, -2);
        lblp.leftMargin = dp(7);
        titleLine.addView(logsOffBadge, lblp);

        textCol.addView(titleLine);

        TextView tvSub = new TextView(this);
        tvSub.setText(subtitle);
        tvSub.setTextSize(11.5f);
        tvSub.setTextColor(0xffa1a1aa);
        tvSub.setPadding(0, dp(2), 0, 0);
        textCol.addView(tvSub);

        if (onInfo != null) {
            textCol.setOnClickListener(onInfo);
        }

        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(initialChecked);
        sw.setMinHeight(dp(44));
        if (onToggle != null) {
            sw.setOnCheckedChangeListener(onToggle);
        }

        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(sw, new LinearLayout.LayoutParams(-2, -2));
        card.addView(row);

        CompatSwitchRow holder = new CompatSwitchRow(sw, tvTitle, tvSub, logsOffBadge);
        if (logBlocked) {
            holder.setLogBlocked(true);
        }
        return holder;
    }

    private void showCompat26Dialog() {
        final boolean affectedKgsl = CompatConfig.isAffectedKgslGpu(this);
        final boolean hasGpuCheck = CompatConfig.hasGpuCheckResult(this);
        CompatConfig.Config cfg = CompatConfig.load(this).copy();
        final String[] titles = {
                "Vanilla 0.1.7 fallback",
                "KGSL crash trace",
                "Crash-safe O_SYNC logging",
                "Multi-VMA bounce",
                "KGSL cache sync",
                "Compat feature guard",
                "Submit throttle",
                "Disable lazy IOSurface reparking",
                "Bounce ALL host imports",
                "Dedicated KGSL import thread",
                "Turnip safe debug flags",
                "Verbose engine logs",
                "Keep & auto-archive crash logs"
        };
        final String[] subtitles = {
                "Bypasses all shims & overrides (stock 0.1.7 behavior).",
                "Logs GPU submits and KGSL calls to kgsl-trace.txt.",
                "Flushes logs directly to storage so lines survive a reboot.",
                "Shadow-copies multi-VMA host-pointer imports safely.",
                "Batches KGSL cache syncs on submit and completion.",
                "Hides sparse binding & host_image_copy at init time.",
                "Serializes concurrent Vulkan submits cleanly.",
                "Caution: can hit Android's 65,530 map limit during setup.",
                "Shadow-copies even single-VMA host imports (extra RAM).",
                "Forces Turnip to always use a dedicated import thread.",
                "Disables UBWC compression & forces sysmem (slow).",
                "Detailed reims vGPU & metal2vulkan memory logs.",
                "F2FS-safe log flush & automatic reboot log archiving."
        };
        final boolean[] checked = {
                cfg.vanillaFallback,
                cfg.kgslTrace,
                cfg.syncLogging,
                cfg.multiVmaBounce,
                cfg.kgslCacheSync,
                cfg.featureGuard,
                cfg.submitThrottle,
                cfg.lazySurfacesOff,
                cfg.allHostBounce,
                cfg.importThreadAlways,
                cfg.tuDebugSafe,
                cfg.verboseEngineLogs,
                cfg.keepCrashLogs
        };

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(dp(22), dp(18), dp(16), dp(8));
        TextView titleTxt = new TextView(this);
        titleTxt.setText("iOS 26 GPU compatibility (#92)");
        titleTxt.setTextSize(18.5f);
        titleTxt.setTypeface(Typeface.DEFAULT_BOLD);
        titleTxt.setTextColor(0xfff2f2f7);
        titleRow.addView(titleTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView autoBtn = Ui.link(this, "Auto for GPU", Ui.LINK, null);
        autoBtn.setTextSize(13.5f);
        autoBtn.setPadding(dp(6), dp(4), dp(10), dp(4));
        titleRow.addView(autoBtn);
        TextView helpBtn = Ui.link(this, " ? ", Ui.LINK, v -> showCompat26HelpDialog());
        helpBtn.setTextSize(17.5f);
        helpBtn.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(helpBtn);

        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(18), dp(8), dp(18), dp(16));
        final boolean devUnlocked = cfg.devUnlockGuards;
        final boolean enforceLock = affectedKgsl && !devUnlocked;
        final AlertDialog[] dlgRef = new AlertDialog[1];

        // Top Status Card: High-contrast readable protection summary (replaces unreadable grey checkboxes)
        if (enforceLock) {
            GpuCheck.Result r = GpuCheck.dir(this).isDirectory() ? GpuCheck.last(this) : null;
            String gpuName = (r != null && r.gpu != null && !r.gpu.isEmpty()) ? r.gpu : "Snapdragon / KGSL";
            LinearLayout okCard = makeCompatCard(0xff142419, 0xff2c5e3b);
            okCard.setPadding(dp(14), dp(12), dp(14), dp(12));

            LinearLayout okHead = new LinearLayout(this);
            okHead.setOrientation(LinearLayout.HORIZONTAL);
            okHead.setGravity(Gravity.CENTER_VERTICAL);
            TextView okTitle = new TextView(this);
            okTitle.setText("✓ " + gpuName + " — Freeze Protection Active");
            okTitle.setTextSize(13.5f);
            okTitle.setTypeface(Typeface.DEFAULT_BOLD);
            okTitle.setTextColor(0xffe8f5ec);
            okHead.addView(okTitle, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView okBadge = makeCompatBadge("LOCKED ON", 0xff6be38a, 0x2630d158, 0x6630d158);
            LinearLayout.LayoutParams oblp = new LinearLayout.LayoutParams(-2, -2);
            oblp.leftMargin = dp(8);
            okHead.addView(okBadge, oblp);
            okCard.addView(okHead);

            TextView okBody = new TextView(this);
            okBody.setText("Required Issue #92 guards active: Multi-VMA Bounce · KGSL Cache Sync · Compat Feature Guard · Submit Throttle.\n"
                    + "Vanilla 0.1.7 fallback is locked OFF for safety.");
            okBody.setTextSize(12);
            okBody.setTextColor(0xffc7e6cf);
            okBody.setPadding(0, dp(6), 0, 0);
            okCard.addView(okBody);

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.bottomMargin = dp(6);
            listBox.addView(okCard, clp);
        } else if (!hasGpuCheck && !devUnlocked) {
            LinearLayout infoCard = makeCompatCard(0xff181d26, 0xff2c3a4f);
            infoCard.setPadding(dp(14), dp(11), dp(14), dp(11));
            TextView infoTxt = new TextView(this);
            infoTxt.setText("GPU check has not run yet. On affected Snapdragon GPUs, the four Issue #92 freeze protections "
                    + "will automatically activate and lock ON after the first GPU check.");
            infoTxt.setTextSize(12);
            infoTxt.setTextColor(0xffd2e2fa);
            infoCard.addView(infoTxt);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, -2);
            ilp.bottomMargin = dp(6);
            listBox.addView(infoCard, ilp);
        }

        // Developer Mode Card (only when 7-tap unlocked)
        if (devUnlocked) {
            LinearLayout devCard = makeCompatCard(0xff2a1517, 0xff6e3035);
            devCard.setPadding(dp(14), dp(12), dp(14), dp(12));

            LinearLayout devHead = new LinearLayout(this);
            devHead.setOrientation(LinearLayout.HORIZONTAL);
            devHead.setGravity(Gravity.CENTER_VERTICAL);
            TextView devTitle = new TextView(this);
            devTitle.setText("Developer Mode (#92 A/B Testing)");
            devTitle.setTextSize(13.5f);
            devTitle.setTypeface(Typeface.DEFAULT_BOLD);
            devTitle.setTextColor(0xffffd6d2);
            devHead.addView(devTitle, new LinearLayout.LayoutParams(0, -2, 1f));
            devHead.addView(makeCompatBadge("UNLOCKED", 0xffff9e96, 0x33ff453a, 0x88ff453a));
            devCard.addView(devHead);

            TextView devBody = new TextView(this);
            devBody.setText("Disabling required guards on affected Snapdragon GPUs may freeze/reboot the device. "
                    + "Exiting Developer Mode restores all options to safe defaults and re-locks all 4 guards ON.");
            devBody.setTextSize(11.8f);
            devBody.setTextColor(0xffffb4ae);
            devBody.setPadding(0, dp(5), 0, dp(10));
            devCard.addView(devBody);

            LinearLayout presetRow = new LinearLayout(this);
            presetRow.setOrientation(LinearLayout.HORIZONTAL);
            String[] pNames = {"Run 1: 4 OFF", "Run 2: FeatGuard", "Run 3: Multi-VMA"};
            TextView[] pBtns = new TextView[3];
            for (int pi = 0; pi < 3; pi++) {
                TextView pb = new TextView(this);
                pb.setText(pNames[pi]);
                pb.setTextSize(11.5f);
                pb.setTypeface(Typeface.DEFAULT_BOLD);
                pb.setTextColor(0xfff2f2f7);
                pb.setGravity(Gravity.CENTER);
                pb.setPadding(dp(6), dp(9), dp(6), dp(9));
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setColor(0xff232328);
                bg.setCornerRadius(dp(10));
                bg.setStroke(Math.max(1, dp(0.75f)), 0xff44444c);
                pb.setBackground(bg);
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (pi > 0) plp.leftMargin = dp(6);
                presetRow.addView(pb, plp);
                pBtns[pi] = pb;
            }
            devCard.addView(presetRow, new LinearLayout.LayoutParams(-1, -2));

            TextView bRelock = new TextView(this);
            bRelock.setText("Exit Developer Mode & Restore Safe Defaults");
            bRelock.setTextSize(12.5f);
            bRelock.setTypeface(Typeface.DEFAULT_BOLD);
            bRelock.setTextColor(0xffffd6d2);
            bRelock.setGravity(Gravity.CENTER);
            bRelock.setPadding(dp(10), dp(10), dp(10), dp(10));
            android.graphics.drawable.GradientDrawable relBg = new android.graphics.drawable.GradientDrawable();
            relBg.setColor(0xff4a1d21);
            relBg.setCornerRadius(dp(10));
            relBg.setStroke(Math.max(1, dp(0.75f)), 0xff8c3d44);
            bRelock.setBackground(relBg);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.topMargin = dp(8);
            devCard.addView(bRelock, rlp);

            LinearLayout.LayoutParams dclp = new LinearLayout.LayoutParams(-1, -2);
            dclp.bottomMargin = dp(6);
            listBox.addView(devCard, dclp);

            pBtns[0].setOnClickListener(v -> {
                CompatConfig.save(this, CompatConfig.Config.issue92TestRun1AllOff());
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showSettings();
                Toast.makeText(this, "Saved Run 1 (all 4 guards OFF + KGSL trace & O_SYNC ON). Launch iOS 26 to test.", Toast.LENGTH_LONG).show();
            });
            pBtns[1].setOnClickListener(v -> {
                CompatConfig.save(this, CompatConfig.Config.issue92TestRun2FeatureGuardOnly());
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showSettings();
                Toast.makeText(this, "Saved Run 2 (Feature Guard only + KGSL trace & O_SYNC ON). Launch iOS 26 to test.", Toast.LENGTH_LONG).show();
            });
            pBtns[2].setOnClickListener(v -> {
                CompatConfig.save(this, CompatConfig.Config.issue92TestRun3MultiVmaOnly());
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showSettings();
                Toast.makeText(this, "Saved Run 3 (Multi-VMA Bounce only + KGSL trace & O_SYNC ON). Launch iOS 26 to test.", Toast.LENGTH_LONG).show();
            });
            bRelock.setOnClickListener(v -> {
                CompatConfig.exitDevMode(this);
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showSettings();
                Toast.makeText(this, affectedKgsl
                        ? "Developer Mode closed — all options restored and required #92 guards locked ON."
                        : "Developer Mode closed — all options restored to safe defaults.", Toast.LENGTH_LONG).show();
            });
        }

        final CompatSwitchRow[] rows = new CompatSwitchRow[titles.length];

        // Helper to bind GPU compatibility option indices to styled Switch rows inside a card
        final java.util.function.BiConsumer<LinearLayout, int[]> populateCard = (card, indices) -> {
            for (int k = 0; k < indices.length; k++) {
                final int idx = indices[k];
                String staticBadge = (idx == 0 || idx == 7) ? "CAUTION" : null;
                int staticBadgeColor = 0xffffc078;
                rows[idx] = addCompatSwitchRow(
                        card,
                        k > 0,
                        titles[idx],
                        subtitles[idx],
                        staticBadge,
                        staticBadgeColor,
                        checked[idx],
                        false,
                        (btn, isChecked) -> {
                            checked[idx] = isChecked;
                            if (isChecked) {
                                showCompat26OptionInfo(btn, titles[idx], idx, checked);
                            }
                        },
                        v -> showCompat26OptionInfo(rows[idx] != null ? rows[idx].toggle : null, titles[idx], idx, checked));
            }
        };

        // Card 1 (Dev Mode only): Core #92 A/B Switches
        if (devUnlocked) {
            addCompatSectionHeader(listBox, "CORE #92 A/B SWITCHES", 10);
            LinearLayout coreCard = makeCompatCard(0xff19191c, 0xff26262a);
            populateCard.accept(coreCard, new int[] {3, 4, 5, 6, 0});
            listBox.addView(coreCard);
        }

        // Collapsible Section: Experimental Driver Flags (4 options; +5 optional GPU shims on non-affected GPUs)
        final boolean showOptionalShims = !enforceLock && !devUnlocked;
        final int advCount = showOptionalShims ? 9 : 4;
        final String advBaseTitle = showOptionalShims
                ? "Experimental & Optional GPU Shims (" + advCount + ")"
                : "Experimental Driver Flags (" + advCount + ")";

        TextView advToggle = new TextView(this);
        advToggle.setText("▸  " + advBaseTitle);
        advToggle.setTextSize(13.5f);
        advToggle.setTypeface(Typeface.DEFAULT_BOLD);
        advToggle.setTextColor(LINK);
        advToggle.setPadding(dp(14), dp(12), dp(14), dp(12));
        android.graphics.drawable.GradientDrawable advBg = new android.graphics.drawable.GradientDrawable();
        advBg.setColor(0xff19191c);
        advBg.setCornerRadius(dp(12));
        advBg.setStroke(Math.max(1, dp(0.75f)), 0xff2c2c32);
        advToggle.setBackground(advBg);
        LinearLayout.LayoutParams atp = new LinearLayout.LayoutParams(-1, -2);
        atp.topMargin = dp(10);
        listBox.addView(advToggle, atp);

        LinearLayout advBox = new LinearLayout(this);
        advBox.setOrientation(LinearLayout.VERTICAL);
        advBox.setVisibility(View.GONE);
        advBox.setPadding(0, dp(4), 0, 0);

        addCompatSectionHeader(advBox, "EXPERIMENTAL DRIVER FLAGS · CAUTION", 8);
        LinearLayout expCard = makeCompatCard(0xff19191c, 0xff26262a);
        populateCard.accept(expCard, new int[] {7, 8, 9, 10});
        advBox.addView(expCard);

        if (showOptionalShims) {
            addCompatSectionHeader(advBox, "OPTIONAL GPU SHIMS", 12);
            LinearLayout shimCard = makeCompatCard(0xff19191c, 0xff26262a);
            populateCard.accept(shimCard, new int[] {3, 4, 5, 6, 0});
            advBox.addView(shimCard);
        }

        listBox.addView(advBox);

        advToggle.setOnClickListener(v -> {
            boolean open = advBox.getVisibility() != View.VISIBLE;
            advBox.setVisibility(open ? View.VISIBLE : View.GONE);
            advToggle.setText((open ? "▾  " : "▸  ") + advBaseTitle);
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setScrollbarFadingEnabled(false);
        scroll.addView(listBox);

        LinearLayout dialogBody = new LinearLayout(this);
        dialogBody.setOrientation(LinearLayout.VERTICAL);
        dialogBody.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        View divider = new View(this);
        divider.setBackgroundColor(LINE);
        dialogBody.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f))));

        Runnable commitSave = () -> {
            CompatConfig.Config latestLogs = CompatConfig.load(this);
            cfg.devUnlockGuards = devUnlocked;
            // Preserve all logging preferences managed in Settings > Logs
            cfg.disableAllLogging = latestLogs.disableAllLogging;
            cfg.kgslTrace = latestLogs.kgslTrace;
            cfg.syncLogging = latestLogs.syncLogging;
            cfg.verboseEngineLogs = latestLogs.verboseEngineLogs;
            cfg.keepCrashLogs = latestLogs.keepCrashLogs;
            cfg.vanillaFallback = checked[0];
            cfg.multiVmaBounce = checked[3];
            cfg.kgslCacheSync = checked[4];
            cfg.featureGuard = checked[5];
            cfg.submitThrottle = checked[6];
            cfg.lazySurfacesOff = checked[7];
            cfg.allHostBounce = checked[8];
            cfg.importThreadAlways = checked[9];
            cfg.tuDebugSafe = checked[10];
            CompatConfig.save(this, cfg);
            CompatConfig.markGpuPromptHandled(this);
            showSettings();
            Toast.makeText(this, "Applies on next iOS 26 start", Toast.LENGTH_LONG).show();
        };

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setCustomTitle(titleRow)
                .setView(dialogBody)
                .setPositiveButton("Save", (d, w) -> {
                    boolean missingGuard = affectedKgsl && devUnlocked
                            && (checked[0] || !checked[3] || !checked[4] || !checked[5] || !checked[6]);
                    if (missingGuard) {
                        String vanWarn = checked[0]
                                ? "\n\nNote: Vanilla 0.1.7 fallback is ON — this disables ALL shims including KGSL trace and O_SYNC logging!"
                                : "";
                        new AlertDialog.Builder(this)
                                .setTitle("Warning: Kernel freeze risk")
                                .setMessage("One or more required Issue #92 KGSL freeze protections are disabled in Developer Mode.\n\n"
                                        + "Running iOS 26 with this configuration on an affected Snapdragon GPU may freeze and reboot your device."
                                        + vanWarn)
                                .setPositiveButton("Save anyway", (d2, w2) -> commitSave.run())
                                .setNegativeButton("Cancel", null)
                                .show();
                    } else {
                        commitSave.run();
                    }
                })
                .setNeutralButton(affectedKgsl ? "Reset & re-lock" : "Reset (all off)", (d, w) -> {
                    CompatConfig.exitDevMode(this);
                    showSettings();
                    Toast.makeText(this, affectedKgsl
                            ? "All options reset — Developer Mode closed and required #92 KGSL protections locked ON."
                            : "Defaults restored (all optional flags off).", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
        dlgRef[0] = dialog;

        // Hidden Developer Mode trigger: tap dialog title 7 times (like Android Build Number)
        final int[] devTaps = {0};
        titleTxt.setOnClickListener(v -> {
            if (devUnlocked) {
                Toast.makeText(this, "Developer Mode is already active.", Toast.LENGTH_SHORT).show();
                return;
            }
            devTaps[0]++;
            int left = 7 - devTaps[0];
            if (left > 0 && left <= 3) {
                Toast.makeText(this, left + " more tap" + (left == 1 ? "" : "s") + " to unlock Developer Mode…", Toast.LENGTH_SHORT).show();
            } else if (left <= 0) {
                devTaps[0] = 0;
                new AlertDialog.Builder(this)
                        .setTitle("Unlock Developer Mode?")
                        .setMessage("WARNING: Developer Mode unlocks the 4 required Issue #92 KGSL freeze protections "
                                + "and Vanilla 0.1.7 fallback on affected Snapdragon GPUs.\n\n"
                                + "Disabling these protections can cause an immediate Android kernel freeze and full device reboot. "
                                + "Use this ONLY for Issue #92 A/B diagnostic testing.\n\n"
                                + "Exiting Developer Mode (or tapping \"Reset & re-lock\" / \"Auto for GPU\") restores every option to safe defaults and re-locks all 4 guards ON.")
                        .setPositiveButton("Unlock Developer Mode", (d, w) -> {
                            CompatConfig.Config cur = CompatConfig.load(this).copy();
                            cur.devUnlockGuards = true;
                            CompatConfig.save(this, cur);
                            dialog.dismiss();
                            showSettings();
                            showCompat26Dialog();
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            }
        });
        autoBtn.setOnClickListener(v -> {
            boolean compat = CompatConfig.isAffectedKgslGpu(this);
            CompatConfig.exitDevMode(this);
            CompatConfig.markGpuPromptHandled(this);
            dialog.dismiss();
            showSettings();
            GpuCheck.Result r = GpuCheck.dir(this).isDirectory() ? GpuCheck.last(this) : null;
            String gpuName = (r != null && r.gpu != null && !r.gpu.isEmpty()) ? r.gpu
                    : (r != null && r.driver != null && !r.driver.isEmpty()) ? r.driver : "this GPU";
            Toast.makeText(this, compat
                    ? "Auto-selected fast setup-safe Snapdragon preset for " + gpuName
                            + " (4 required protections locked ON, all optional flags OFF)"
                    : "Auto-selected stock defaults (all off) for " + gpuName, Toast.LENGTH_LONG).show();
        });
    }

    private void showCompat26OptionInfo(android.widget.CompoundButton btn, String title, int which, boolean[] checked) {
        String msg = compat26OptionDescription(which)
                + "\n\nIf you are not sure what this setting does, leave it at its default.";
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("OK", null);
        if (btn != null && btn.isEnabled() && checked[which] && which != 12) {
            b.setNegativeButton("Turn OFF", (d, w) -> {
                checked[which] = false;
                btn.setChecked(false);
            });
        }
        b.show();
    }

    private static String compat26OptionDescription(int which) {
        switch (which) {
            case 0:
                return "What it does: Completely disables all GPU shims, traces, and overrides so iOS 26 launches exactly like stock 0.1.7.\n\n"
                        + "When to enable it: Only in Developer Mode when testing stock behavior.\n\n"
                        + "When to leave it OFF: Normal daily use (locked OFF on affected Snapdragon GPUs).";
            case 1:
                return "What it does: Logs GPU submits and KGSL calls to kgsl-trace.txt (sampled after 200 commands unless verbose logging is on; written with O_SYNC only when Crash-safe O_SYNC logging is also enabled).\n\n"
                        + "When to enable it: Your phone hard-reboots during iOS 26 boot or use and you need a trace log to share.\n\n"
                        + "When to leave it OFF: Normal daily use (tracing adds extra I/O and LD_PRELOAD overhead).";
            case 2:
                return "What it does: Flushes serial, QEMU stderr, app logs, and kgsl-trace.txt directly to storage (O_SYNC) during iOS 26 compatibility runs.\n\n"
                        + "When to enable it: Your phone reboots suddenly and the last log lines are missing after restart.\n\n"
                        + "When to leave it OFF: Normal daily use when your device is not rebooting (synchronous flash writes slow down heavy logging and submits).";
            case 3:
                return "What it does: Copies multi-VMA host-pointer GPU imports through a HOST_CACHED 3-way byte-merged shadow buffer (with zero-lock fast path when no buffers are bounced).\n\n"
                        + "When to enable it: Locked ON automatically on affected Snapdragon/Adreno GPUs (Issue #92).\n\n"
                        + "When to leave it OFF: Non-affected GPUs where iOS 26 runs without KGSL kernel panics.";
            case 4:
                return "What it does: Issues a batched KGSL cache sync (IOCTL_KGSL_GPUOBJ_SYNC) on tracked host-imported buffers before GPU submits and after fence/semaphore completion.\n\n"
                        + "When to enable it: Locked ON automatically on affected Snapdragon/Adreno GPUs (Issue #92).\n\n"
                        + "When to leave it OFF: Non-affected GPUs without KGSL cache corruption.";
            case 5:
                return "What it does: Hides sparse binding and host_image_copy Vulkan features from the guest GPU driver (init-time only, zero runtime overhead).\n\n"
                        + "When to enable it: Locked ON automatically on affected Snapdragon/Adreno GPUs (Issue #92).\n\n"
                        + "When to leave it OFF: Non-affected GPUs that support full host-memory sparse binding.";
            case 6:
                return "What it does: Serializes concurrent Vulkan queue submits from the guest (without stalling fence- or timeline-semaphore-synchronized submits).\n\n"
                        + "When to enable it: Locked ON automatically on affected Snapdragon/Adreno GPUs (Issue #92).\n\n"
                        + "When to leave it OFF: Non-affected GPUs without submit-related hangs.";
            case 7:
                return "What it does: Disables lazy IOSurface reparking (REIMS_VGPU_LAZY_MAPPINGS=lists) and maps guest surface pages eagerly.\n\n"
                        + "When to enable it: Only if your driver refuses lazy IOSurface imports during UI rendering.\n\n"
                        + "When to leave it OFF: ALWAYS leave this OFF during iOS 26 setup / DataMigration and normal use — turning it ON can exhaust Android's 65,530 memory mapping limit (vm.max_map_count) and stop QEMU.";
            case 8:
                return "What it does: Forces shadow-buffer bouncing for ALL host-pointer imports, even simple 1-VMA buffers.\n\n"
                        + "When to enable it: Only when diagnosing stubborn KGSL crashes that Multi-VMA bounce did not stop.\n\n"
                        + "When to leave it OFF: Normal use (uses extra RAM and CPU bandwidth).";
            case 9:
                return "What it does: Forces Turnip to always use a dedicated KGSL import thread (TU_KGSL_IMPORT_THREAD=always).\n\n"
                        + "When to enable it: Only when troubleshooting Turnip KGSL import threading issues.\n\n"
                        + "When to leave it OFF: Normal use (default Turnip threading is faster and safer).";
            case 10:
                return "What it does: Sets conservative Turnip debug flags (noubwc,flushall,sysmem) that disable UBWC compression and force system memory.\n\n"
                        + "When to enable it: Only to test whether GPU compression or tiling causes a crash or visual glitches.\n\n"
                        + "When to leave it OFF: Normal use (significantly reduces GPU performance).";
            case 11:
                return "What it does: Enables verbose reims vGPU and metal2vulkan memory debug logging.\n\n"
                        + "When to enable it: Only when a developer asks for detailed GPU memory allocation logs.\n\n"
                        + "When to leave it OFF: Normal use (produces very large log files and slows down execution).";
            case 12:
                return "What it does: Pre-creates log files and fsyncs the parent directory (F2FS-safe) before launching QEMU, and automatically archives surviving logs (kgsl-trace.txt, serial.txt, qemu-stderr.txt, app.txt) into Settings > Logs on next startup if the device hard-reboots.\n\n"
                        + "When to enable it: Recommended ON as a safety setting (negligible overhead; essential for Issue #92 reboot tests).\n\n"
                        + "When to leave it OFF: Automatically turned OFF when \"Disable all logging\" is enabled.";
            default:
                return "What it does: Changes an advanced iOS 26 GPU compatibility option.\n\n"
                        + "When to enable it: Only when troubleshooting a specific iOS 26 GPU crash.\n\n"
                        + "When to leave it OFF: Normal use.";
        }
    }

    private void showCompat26HelpDialog() {
        String help = "On affected Snapdragon/KGSL GPUs (Issue #92), the 4 required freeze protections "
                + "(Multi-VMA bounce, KGSL cache sync, Compat feature guard, and Submit throttle) are automatically "
                + "enabled and locked ON, while Vanilla 0.1.7 fallback is locked OFF. All optional diagnostic and "
                + "experimental flags default to OFF, and Keep & auto-archive crash logs defaults to ON.\n\n"
                + "• Auto for GPU / Reset & re-lock: Exits Developer Mode, restores every optional flag to its safe default, "
                + "and locks the 4 Issue #92 protections ON on affected Snapdragon GPUs (or all OFF on non-affected GPUs).\n\n"
                + "• Logging & Crash Safety: Turn on \"Disable all logging\" to stop all runtime logs and hide the floating Terminal. "
                + "Keep \"Keep & auto-archive crash logs\" ON for F2FS-safe reboot log recovery.\n\n"
                + "• Diagnostics & Experimental: Optional tracing (KGSL trace, O_SYNC, verbose engine logs) and experimental driver flags — "
                + "tap any row title for full details. Leave \"Disable lazy IOSurface reparking\" OFF during setup.\n\n"
                + "• Developer Mode (7-tap title): Unlocks the 4 #92 guards and A/B test presets for isolation testing only. "
                + "Exiting Developer Mode restores all defaults and re-locks the 4 guards ON.";
        new AlertDialog.Builder(this)
                .setTitle("About GPU compatibility settings")
                .setMessage(help)
                .setPositiveButton("OK", null)
                .show();
    }

    private void toggleFreeRam() {
        if (!MemoryCleaner.supported(this)) {
            wirelessDebugging();    // Android 14 and later: only through a pairing
            return;
        }
        if (MemoryCleaner.enabled(this)) {
            MemoryCleaner.setEnabled(this, false);
            showSettings();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Free memory for iOS?")
                .setMessage("What it does: While iOS runs (and once before memory-heavy setup steps or saves), this app "
                        + "ends cached background processes of your other apps every 90 s (using Shizuku first, with "
                        + "automatic fallback to Wireless debugging). Your other apps are not force-stopped (alarms and "
                        + "notifications stay), but background apps reload when reopened.\n\n"
                        + "When to enable it: Devices with 8–12 GB RAM, or whenever Android closes iOS during setup, "
                        + "boot, or saving state (iOS needs 4–8 GB, plus ~3 GB when saving).\n\n"
                        + "When to leave it OFF: Devices with 16 GB+ RAM where iOS already runs and saves reliably "
                        + "without Android killing it.\n\n"
                        + "If you are not sure what this setting does, leave it OFF.")
                .setPositiveButton("Turn on", (d, w) -> {
                    MemoryCleaner.setEnabled(this, true);
                    showSettings();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * The setup's screen wake lock: the display stays on while a setup runs, even with another screen showing,
     * so Android does not move the app to its slow cores when the screen sleeps. Default on; off here.
     */
    private void toggleSetupScreen() {
        if (SetupService.keepScreen(this)) {
            SetupService.setKeepScreen(this, false);
            showSettings();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Keep the screen on during a setup?")
                .setMessage("While a setup runs, the app holds a screen wake lock: the display stays on even if another "
                        + "screen is showing, so Android keeps the boot on its fast cores. It does not change the "
                        + "brightness. The screen and the phone use more power and get warmer: turn the brightness down "
                        + "and keep the phone on its charger. With this off, the setup screen still keeps the display on "
                        + "while it is open.")
                .setPositiveButton("Turn on", (d, w) -> {
                    SetupService.setKeepScreen(this, true);
                    showSettings();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /**
     * The pairing with this phone's Wireless debugging (WirelessAdb): what it is for and how it goes, or, once
     * paired, how it stands, a test and the way out.
     */
    private void wirelessDebugging() {
        if (!WirelessAdb.supported()) {
            return;
        }
        if (ShizukuBridge.granted()) {
            WadbPairService.stop(this);
            new AlertDialog.Builder(this)
                    .setTitle("Connected via Shizuku")
                    .setMessage("ASoftware iOS has Shizuku permission and uses it directly to free background memory "
                            + "while iOS runs — no Wireless debugging pairing code needed.")
                    .setPositiveButton("Test now", (d, w) -> testWirelessAdb())
                    .setNeutralButton("Pair Wireless ADB instead", (d, w) -> startPairing())
                    .setNegativeButton("Close", null)
                    .show();
            return;
        }
        if (WadbPairService.running()) {
            new AlertDialog.Builder(this)
                    .setTitle("Pairing")
                    .setMessage(WadbPairService.state)
                    .setPositiveButton("Use Shizuku", (d, w) -> {
                        if (!ShizukuBridge.available()) {
                            Toast.makeText(this, "Shizuku is not running. Start the Shizuku app first.", Toast.LENGTH_LONG).show();
                            return;
                        }
                        WadbPairService.stop(this);
                        ShizukuBridge.requestPermission();
                    })
                    .setNeutralButton("Stop searching", (d, w) -> {
                        WadbPairService.stop(this);
                        showSettings();
                    })
                    .setNegativeButton("Close", null)
                    .show();
            return;
        }
        if (WirelessAdb.paired(this) && !WirelessAdb.refused(this)) {
            boolean shizukuRunning = ShizukuBridge.available();
            AlertDialog.Builder b = new AlertDialog.Builder(this)
                    .setTitle("Wireless debugging")
                    .setMessage(WirelessAdb.status(this) + ".\n\nWhile iOS runs, the app asks Android through it to end the "
                            + "background processes of other apps (Free memory for iOS).\n\nAfter a restart of the phone "
                            + "Wireless debugging is off until you turn it on again (Developer options, on Wi-Fi); the pairing stays."
                            + (shizukuRunning ? "\n\nShizuku is currently running — you can switch to Shizuku with one tap." : "\n\nTip: You can also start the Shizuku app and use it instead of Wireless debugging."))
                    .setNeutralButton("Unpair", (d, w) -> new Thread(() -> {
                        // closing the adb connection writes to its TLS socket: never on the main thread (A#110,
                        // NetworkOnMainThreadException from AdbConnection.close)
                        WirelessAdb.unpair(this);
                        runOnUiThread(() -> {
                            if (isFinishing()) {
                                return;
                            }
                            showSettings();
                            Toast.makeText(this, "Unpaired. Settings still lists the key under Wireless debugging > Paired devices: "
                                    + "remove it there too.", Toast.LENGTH_LONG).show();
                        });
                    }, "wadb-unpair").start());
            if (shizukuRunning) {
                b.setPositiveButton("Use Shizuku", (d, w) -> {
                    WadbPairService.stop(this);
                    ShizukuBridge.requestPermission();
                });
                b.setNegativeButton("Test now", (d, w) -> testWirelessAdb());
            } else {
                b.setPositiveButton("Test now", (d, w) -> testWirelessAdb());
                b.setNegativeButton("Close", null);
            }
            b.show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Pair with Wireless debugging")
                .setMessage("Android 14 and later let an app end only its own background processes. Paired with this phone's "
                        + "Wireless debugging (or directly via Shizuku if running), the app can ask Android to end those of "
                        + "your other apps while iOS runs, so Android does not close iOS for lack of memory.\n\n"
                        + "1. If Shizuku is already running on this device, tap \"Use Shizuku\" (no pairing code needed).\n"
                        + "2. Otherwise tap Pair > Developer options > Wireless debugging > \"Pair device with pairing code\".")
                .setPositiveButton("Pair", (d, w) -> startPairing())
                .setNeutralButton("Use Shizuku", (d, w) -> {
                    if (!ShizukuBridge.available()) {
                        Toast.makeText(this, "Shizuku is not running. Start the Shizuku app first, then tap Use Shizuku.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    WadbPairService.stop(this);
                    ShizukuBridge.requestPermission();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void startPairing() {
        // the code goes into a notification: Android 13 and later ask the user for those first
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 7);
            return;
        }
        WadbPairService.start(this);
        showSettings();
        openDeveloperOptions();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != 7) {
            return;
        }
        if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startPairing();
        } else {
            Toast.makeText(this, "The pairing code is typed into a notification of this app: allow its notifications first.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openDeveloperOptions() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        } catch (RuntimeException e) {
            Toast.makeText(this, "Developer options are off: Settings > About phone > Software information, tap Build number "
                    + "seven times, then open Developer options.", Toast.LENGTH_LONG).show();
        }
    }

    /** One "am kill-all" through the pairing, with the memory before and after. */
    private void testWirelessAdb() {
        Toast.makeText(this, "Asking Android…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            android.app.ActivityManager am = getSystemService(android.app.ActivityManager.class);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            long before = mi.availMem >> 20;
            String said;
            try {
                MemoryCleaner.ShellResult res = MemoryCleaner.runPrivilegedShell(this, "am kill-all", 30_000);
                if (res == null) {
                    throw new IOException("Neither Shizuku nor Wireless debugging is available");
                }
                Thread.sleep(1500);
                am.getMemoryInfo(mi);
                said = "It works (via " + res.backend + "): available memory " + before + " MB before, "
                        + (mi.availMem >> 20) + " MB after.";
            } catch (IOException e) {
                String msg = e.getMessage() != null ? e.getMessage() : WirelessAdb.lastError;
                said = "It did not work: " + msg + ".";
            } catch (InterruptedException e) {
                return;
            }
            AppLog.note(this, "wireless adb test: " + said);
            String text = said;
            runOnUiThread(() -> {
                showSettings();
                if (!isFinishing()) {
                    new AlertDialog.Builder(this).setTitle("Wireless debugging").setMessage(text).setPositiveButton("OK", null).show();
                }
            });
        }, "wadb-test").start();
    }

    /** The works report's line under each system that has an offer (WorksReport.refresh works them out off the UI thread). */
    private void showWorks() {
        WorksReport.refresh(this, () -> {
            for (Panel c : new Panel[] {p26, pWatch, p16}) {
                c.works.setVisibility(WorksReport.offered(c.os) ? View.VISIBLE : View.GONE);
            }
        });
    }

    /** What each system is doing, and the saves (those come from qemu-img or QEMU: off the UI thread). */
    private void refresh() {
        refresh26();
        refreshWatch();
        refresh16();
        showWorks();
        if (Guest.turningOff()) {
            Panel c = Guest.os(this) == Guest.WATCH ? pWatch : Guest.os(this) == Guest.IOS26 ? p26 : p16;
            state(c, STARTING, "Turning off…");
        }
        showSettings();
        showPowerWarning();
        hint.setVisibility(!Guest.available(this) && !Guest.available26(this) && !WatchProfile.available(this)
                && !SetupService.busy() ? View.VISIBLE : View.GONE);
        footer.setText(String.format(java.util.Locale.ROOT, "ASoftware iOS %s  ·  %.1f GB free on this phone",
                UpdateCheck.version(this), getFilesDir().getUsableSpace() / 1e9));
    }
}
