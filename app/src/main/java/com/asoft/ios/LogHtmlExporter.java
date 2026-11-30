package com.asoft.ios;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Exports all available ASoftware logs (iOS serial, App log, QEMU stderr/guest errors, KGSL trace,
 * GPU check, crash records, and archived hard-reboot bundles) into a single self-contained, offline,
 * responsive English HTML report ("Diagnostic Dossier") styled after ASoftware's native dark UI
 * and saved directly to the device's Downloads folder.
 */
final class LogHtmlExporter {
    private static final int MAX_BYTES_PER_LOG = 350_000;

    static final class LogEntry {
        final String id;
        final String title;
        final String category;
        final String meta;
        final long bytes;
        final String modified;
        final String content;
        final int lineCount;
        final int errorCount;
        final int warnCount;

        LogEntry(String id, String title, String category, String meta, long bytes, String modified, String content) {
            this.id = id;
            this.title = title;
            this.category = category;
            this.meta = meta;
            this.bytes = bytes;
            this.modified = modified;
            this.content = content == null ? "" : content;
            int[] stats = analyze(this.content);
            this.lineCount = stats[0];
            this.errorCount = stats[1];
            this.warnCount = stats[2];
        }
    }

    static final class ReportData {
        final String generatedAt;
        final String appVersion;
        final String deviceModel;
        final String androidVersion;
        final String gpuSummary;
        final String compatSummary;
        final String perfSummary;
        final String loggingSummary;
        final List<LogEntry> entries;

        ReportData(String generatedAt, String appVersion, String deviceModel, String androidVersion,
                   String gpuSummary, String compatSummary, String perfSummary, List<LogEntry> entries) {
            this(generatedAt, appVersion, deviceModel, androidVersion, gpuSummary, compatSummary, perfSummary, "", entries);
        }

        ReportData(String generatedAt, String appVersion, String deviceModel, String androidVersion,
                   String gpuSummary, String compatSummary, String perfSummary, String loggingSummary,
                   List<LogEntry> entries) {
            this.generatedAt = generatedAt;
            this.appVersion = appVersion;
            this.deviceModel = deviceModel;
            this.androidVersion = androidVersion;
            this.gpuSummary = gpuSummary;
            this.compatSummary = compatSummary;
            this.perfSummary = perfSummary;
            this.loggingSummary = loggingSummary == null ? "" : loggingSummary;
            this.entries = entries;
        }
    }

    static final class ExportResult {
        final String fileName;
        final String displayPath;
        final Uri uri;
        final File legacyFile;
        final int logCount;
        final long htmlBytes;

        ExportResult(String fileName, String displayPath, Uri uri, File legacyFile, int logCount, long htmlBytes) {
            this.fileName = fileName;
            this.displayPath = displayPath;
            this.uri = uri;
            this.legacyFile = legacyFile;
            this.logCount = logCount;
            this.htmlBytes = htmlBytes;
        }
    }

    private LogHtmlExporter() {}

    /** Counts [lines, error/panic lines, warning lines] in @text. */
    static int[] analyze(String text) {
        if (text == null || text.isEmpty()) {
            return new int[] {0, 0, 0};
        }
        int lines = 0, errors = 0, warns = 0;
        int start = 0;
        int n = text.length();
        while (start < n) {
            int nl = text.indexOf('\n', start);
            int end = nl < 0 ? n : nl;
            String line = text.substring(start, end).toLowerCase(Locale.ROOT);
            lines++;
            if (line.contains("panic") || line.contains("fatal") || line.contains("segv")
                    || line.contains("abort") || line.contains("error") || line.contains("crash")
                    || line.contains("exception") || line.contains("failed")) {
                errors++;
            } else if (line.contains("warn") || line.contains("timeout") || line.contains("refused")
                    || line.contains("dropped") || line.contains("damaged log") || line.contains("recovered log")) {
                warns++;
            }
            start = nl < 0 ? n : nl + 1;
        }
        return new int[] {lines, errors, warns};
    }

    static ReportData collect(Context c) {
        Map<String, String> pre = CrashReport.prefixes(c);
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        List<LogEntry> entries = new ArrayList<>();
        File run = Guest.runDir(c);

        // 1. All RunLogs (includes serial.txt, app.txt, qemu-stderr.txt, qemu.log, kgsl-trace.txt, reboot-* archives, etc.)
        for (RunLogs.Item it : RunLogs.all(c)) {
            String raw = RunLogs.tail(it.file, MAX_BYTES_PER_LOG, it.charset);
            String scrubbed = CrashText.scrub(raw, pre);
            String cat = it.key.startsWith("reboot:") ? "Reboot Archive"
                    : it.key.startsWith("last-") ? "Previous Run"
                    : it.key.startsWith("setup:") ? "Setup"
                    : "System";
            String mod = it.file.lastModified() > 0 ? fmt.format(new Date(it.file.lastModified())) : "";
            entries.add(new LogEntry(it.key, it.title, cat, it.meta, it.length(), mod, scrubbed));
        }

        // 2. UI Freeze / ANR watchdog log & optional touch latency log
        File uiFreeze = new File(run, FreezeWatchdog.FILE_NAME);
        if (uiFreeze.isFile() && uiFreeze.length() > 0) {
            String raw = RunLogs.tail(uiFreeze, MAX_BYTES_PER_LOG, StandardCharsets.UTF_8);
            entries.add(new LogEntry("ui-freeze", "UI Freeze / ANR Watchdog", "Crash Record",
                    "Main-thread stall snapshot", uiFreeze.length(),
                    fmt.format(new Date(uiFreeze.lastModified())), CrashText.scrub(raw, pre)));
        }
        File touchLog = new File(run, "touch.txt");
        if (touchLog.isFile() && touchLog.length() > 0) {
            String raw = RunLogs.tail(touchLog, MAX_BYTES_PER_LOG, StandardCharsets.UTF_8);
            entries.add(new LogEntry("touch-log", "Touch Diagnostics (touch.txt)", "Input",
                    "Optional touchlog capture", touchLog.length(),
                    fmt.format(new Date(touchLog.lastModified())), CrashText.scrub(raw, pre)));
        }

        // 3. GPU Check report
        GpuCheck.Result gpu = GpuCheck.last(c);
        String gpuSum = "Not run";
        if (gpu != null) {
            gpuSum = gpu.summary != null ? gpu.summary : "Available";
            if (gpu.report != null && !gpu.report.isEmpty()) {
                entries.add(new LogEntry("gpu-check", "GPU Check Report", "Hardware",
                        gpuSum, gpu.report.length(), "", CrashText.scrub(gpu.report, pre)));
            }
        }

        // 4. Recent CrashReport records (up to 10 newest)
        List<File> recFiles = CrashReport.files(c);
        int cap = Math.min(recFiles.size(), 10);
        for (int i = 0; i < cap; i++) {
            CrashReport.Record r = CrashReport.parse(recFiles.get(i), true);
            if (r == null) {
                continue;
            }
            String txt = CrashReport.shareText(c, r);
            entries.add(new LogEntry("crash-" + r.id, "Crash: " + r.summary(), "Crash Record",
                    r.time + " · " + r.kind, txt.length(), r.time, txt));
        }

        // 5. Uncaught app crash file (if present)
        File appCrash = new File(run, CrashHandler.CRASH_FILE);
        if (appCrash.isFile() && appCrash.length() > 0) {
            String raw = RunLogs.tail(appCrash, MAX_BYTES_PER_LOG, StandardCharsets.UTF_8);
            entries.add(new LogEntry("last-app-crash", "Last App Crash (Java/ANR)", "Crash Record",
                    "Captured by global CrashHandler", appCrash.length(),
                    fmt.format(new Date(appCrash.lastModified())), CrashText.scrub(raw, pre)));
        }

        CompatConfig.Config compat = CompatConfig.load(c);
        PerfConfig perf = PerfConfig.load(c);
        String logStatus = (compat.disableAllLogging ? "ALL OFF" : "Active")
                + " · keepCrash=" + (compat.keepCrashLogs ? "ON" : "OFF")
                + " · O_SYNC=" + (compat.syncLogging ? "ON" : "OFF")
                + " · kgslTrace=" + (compat.kgslTrace ? "ON" : "OFF")
                + " · qemu.log=" + (perf.disableQemuLog ? "OFF" : "ON")
                + " · touchTiming=" + (perf.logInteractionTiming ? "ON" : "OFF");
        return new ReportData(
                fmt.format(new Date()),
                UpdateCheck.version(c),
                Build.MANUFACTURER + " " + Build.MODEL,
                "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
                gpuSum,
                CompatConfig.summary(compat),
                perf.summaryLine(),
                logStatus,
                entries);
    }

    /** Writes the self-contained HTML Diagnostic Dossier directly into the device's Downloads folder. */
    static ExportResult exportToDownloads(Context c) throws IOException {
        ReportData data = collect(c);
        String html = buildHtml(data);
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String fileName = "ASoftware-Dossier-" + stamp + ".html";

        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = c.getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "text/html");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri != null) {
                try (OutputStream os = cr.openOutputStream(uri)) {
                    if (os == null) {
                        throw new IOException("Could not open Downloads output stream");
                    }
                    os.write(bytes);
                    os.flush();
                } catch (IOException e) {
                    cr.delete(uri, null, null);
                    throw e;
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                AppLog.note(c, "dossier: exported " + fileName + " (" + bytes.length + " B, " + data.entries.size() + " logs) to Downloads");
                return new ExportResult(fileName, "Downloads/" + fileName, uri, null, data.entries.size(), bytes.length);
            }
        }

        // Legacy fallback (API < 29 or MediaStore unavailable)
        File dlDir = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dlDir == null) {
            dlDir = ShareProvider.dir(c);
        }
        dlDir.mkdirs();
        File out = new File(dlDir, fileName);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(bytes);
            fos.flush();
        }
        Uri uri = ShareProvider.uri(c, out);
        AppLog.note(c, "dossier: exported " + out.getPath() + " (" + bytes.length + " B, " + data.entries.size() + " logs)");
        return new ExportResult(fileName, out.getPath(), uri, out, data.entries.size(), bytes.length);
    }

    /** Escapes a Java String as a JSON string literal safe for embedding inside an HTML <script> tag. */
    static String jsonStr(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '<': sb.append("\\u003c"); break; // prevents </script> breakout
                case '>': sb.append("\\u003e"); break;
                case '&': sb.append("\\u0026"); break;
                case '\u2028': sb.append("\\u2028"); break;
                case '\u2029': sb.append("\\u2029"); break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    static String htmlEsc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Pure, JVM-testable offline English HTML report builder matching ASoftware's native dark UI. */
    static String buildHtml(ReportData d) {
        int totalLines = 0, totalErrors = 0, totalWarns = 0;
        long totalBytes = 0;
        StringBuilder json = new StringBuilder();
        json.append('[');
        for (int i = 0; i < d.entries.size(); i++) {
            LogEntry e = d.entries.get(i);
            totalLines += e.lineCount;
            totalErrors += e.errorCount;
            totalWarns += e.warnCount;
            totalBytes += e.bytes;
            if (i > 0) json.append(',');
            json.append('{')
                    .append("\"id\":").append(jsonStr(e.id)).append(',')
                    .append("\"title\":").append(jsonStr(e.title)).append(',')
                    .append("\"cat\":").append(jsonStr(e.category)).append(',')
                    .append("\"meta\":").append(jsonStr(e.meta)).append(',')
                    .append("\"bytes\":").append(e.bytes).append(',')
                    .append("\"mod\":").append(jsonStr(e.modified)).append(',')
                    .append("\"lines\":").append(e.lineCount).append(',')
                    .append("\"err\":").append(e.errorCount).append(',')
                    .append("\"warn\":").append(e.warnCount).append(',')
                    .append("\"text\":").append(jsonStr(e.content))
                    .append('}');
        }
        json.append(']');

        StringBuilder h = new StringBuilder(32768);
        h.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n")
                .append("<title>ASoftware Diagnostic Dossier — ").append(htmlEsc(d.generatedAt)).append("</title>\n")
                .append("<style>\n")
                .append(":root{--bg:#000000;--surf:#111113;--surf2:#19191c;--line:#26262a;--text:#f5f5f7;--dim:#8e8e93;--faint:#636366;--blue:#6cb2ff;--green:#30d158;--orange:#ff9f0a;--red:#ff5a50;--mono:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;--sans:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;}\n")
                .append("body.light{--bg:#f2f2f7;--surf:#ffffff;--surf2:#f8f8fa;--line:#d1d1d6;--text:#1c1c1e;--dim:#636366;--faint:#8e8e93;--blue:#007aff;--green:#248a3d;--orange:#c93400;--red:#d70015;}\n")
                .append("*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font-family:var(--sans);font-size:14px;line-height:1.45}\n")
                .append(".wrap{max-width:1260px;margin:0 auto;padding:18px 14px 40px}\n")
                .append(".top{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:12px;margin-bottom:16px}\n")
                .append(".brand{display:flex;align-items:center;gap:10px}.brand h1{margin:0;font-size:21px;font-weight:700;letter-spacing:-0.01em}\n")
                .append(".brand .sub{color:var(--dim);font-size:12.5px}\n")
                .append(".btn{background:var(--surf2);color:var(--text);border:1px solid var(--line);border-radius:10px;padding:7px 12px;font-size:12.5px;cursor:pointer}\n")
                .append(".btn:hover{border-color:var(--blue);color:var(--blue)}.btn.on{background:var(--blue);color:#000;border-color:var(--blue);font-weight:600}\n")
                .append(".card{background:var(--surf);border:1px solid var(--line);border-radius:16px;padding:14px 16px;margin-bottom:12px}\n")
                .append(".grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:10px;margin-bottom:12px}\n")
                .append(".kpi{background:var(--surf);border:1px solid var(--line);border-radius:14px;padding:12px 14px}\n")
                .append(".kpi .k{font-size:11.5px;color:var(--dim);text-transform:uppercase;letter-spacing:.04em}.kpi .v{font-size:22px;font-weight:700;margin-top:2px}\n")
                .append(".meta-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(220px,1fr));gap:8px 16px;font-size:12.5px}\n")
                .append(".meta-grid span{color:var(--dim)}\n")
                .append(".charts{display:grid;grid-template-columns:repeat(auto-fit,minmax(300px,1fr));gap:12px;margin-bottom:12px}\n")
                .append(".chart-title{font-size:12.5px;font-weight:600;color:var(--dim);margin:0 0 8px;display:flex;justify-content:space-between}\n")
                .append(".pills{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:10px}\n")
                .append(".pill{background:var(--surf2);border:1px solid var(--line);color:var(--text);border-radius:999px;padding:5px 11px;font-size:12px;cursor:pointer;display:inline-flex;align-items:center;gap:6px}\n")
                .append(".pill.active{background:var(--blue);color:#000;border-color:var(--blue);font-weight:600}\n")
                .append(".badge{font-size:10.5px;padding:1px 6px;border-radius:999px;background:rgba(255,90,80,.18);color:var(--red);font-weight:600}\n")
                .append(".pill.active .badge{background:rgba(0,0,0,.22);color:#000}\n")
                .append(".controls{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin-bottom:10px}\n")
                .append("input[type=text]{background:var(--surf2);color:var(--text);border:1px solid var(--line);border-radius:10px;padding:8px 11px;font-size:13px;outline:none}\n")
                .append("input[type=text]:focus{border-color:var(--blue)}.search{flex:1 1 220px}.timein{width:150px}\n")
                .append(".chips{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:10px}\n")
                .append(".chip{background:transparent;border:1px solid var(--line);color:var(--dim);border-radius:8px;padding:4px 9px;font-size:11.5px;cursor:pointer}\n")
                .append(".chip.on{border-color:var(--blue);color:var(--blue);background:rgba(108,178,255,.12)}\n")
                .append(".logbox{background:#09090b;border:1px solid var(--line);border-radius:12px;overflow:auto;max-height:66vh;font-family:var(--mono);font-size:12px;line-height:1.5}\n")
                .append("body.light .logbox{background:#fafafa}\n")
                .append(".row{display:flex;gap:10px;padding:1px 10px;border-bottom:1px solid rgba(255,255,255,.03)}\n")
                .append(".ln{color:var(--faint);min-width:44px;text-align:right;user-select:none;flex-shrink:0}\n")
                .append(".src{color:var(--blue);min-width:92px;max-width:120px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;flex-shrink:0}\n")
                .append(".txt{white-space:pre;flex:1}.wraplines .txt{white-space:pre-wrap;word-break:break-word}\n")
                .append(".row.err{background:rgba(255,90,80,.09);color:var(--red)}.row.warn{background:rgba(255,159,10,.08);color:var(--orange)}\n")
                .append("mark{background:rgba(108,178,255,.35);color:inherit;border-radius:3px;padding:0 2px}\n")
                .append(".status{font-size:12px;color:var(--dim);margin-bottom:8px;display:flex;justify-content:space-between;flex-wrap:wrap;gap:8px}\n")
                .append("svg{width:100%;display:block}.bar-hit{cursor:pointer}.bar-hit:hover{opacity:.85}\n")
                .append("</style>\n</head>\n<body>\n<div class=\"wrap\">\n")
                .append("<div class=\"top\"><div class=\"brand\"><div><h1>ASoftware Diagnostic Dossier</h1>")
                .append("<div class=\"sub\">Offline interactive log analyzer · Exported ").append(htmlEsc(d.generatedAt)).append("</div></div></div>")
                .append("<div style=\"display:flex;flex-wrap:wrap;gap:8px\"><button class=\"btn\" id=\"btnTheme\">Light / Dark</button>")
                .append("<button class=\"btn\" id=\"btnCopy\">Copy visible</button>")
                .append("<button class=\"btn\" id=\"btnDlTxt\">Download .txt</button></div></div>\n")
                .append("<div class=\"grid\">")
                .append("<div class=\"kpi\"><div class=\"k\">Collected Logs</div><div class=\"v\">").append(d.entries.size()).append("</div></div>")
                .append("<div class=\"kpi\"><div class=\"k\">Total Lines</div><div class=\"v\">").append(totalLines).append("</div></div>")
                .append("<div class=\"kpi\"><div class=\"k\">Errors / Panics</div><div class=\"v\" style=\"color:var(--red)\">").append(totalErrors).append("</div></div>")
                .append("<div class=\"kpi\"><div class=\"k\">Warnings</div><div class=\"v\" style=\"color:var(--orange)\">").append(totalWarns).append("</div></div>")
                .append("<div class=\"kpi\"><div class=\"k\">Total Size</div><div class=\"v\">").append(htmlEsc(RunLogs.size(totalBytes))).append("</div></div>")
                .append("</div>\n")
                .append("<div class=\"card\"><div class=\"meta-grid\">")
                .append("<div><span>App:</span> ").append(htmlEsc(d.appVersion)).append("</div>")
                .append("<div><span>Device:</span> ").append(htmlEsc(d.deviceModel)).append("</div>")
                .append("<div><span>OS:</span> ").append(htmlEsc(d.androidVersion)).append("</div>")
                .append("<div><span>GPU Check:</span> ").append(htmlEsc(d.gpuSummary)).append("</div>")
                .append("<div><span>GPU Compat (#92):</span> ").append(htmlEsc(d.compatSummary)).append("</div>")
                .append("<div><span>Performance:</span> ").append(htmlEsc(d.perfSummary)).append("</div>")
                .append(d.loggingSummary.isEmpty() ? "" : "<div><span>Logging:</span> " + htmlEsc(d.loggingSummary) + "</div>")
                .append("</div></div>\n")
                .append("<div class=\"charts\">")
                .append("<div class=\"card\"><div class=\"chart-title\"><span>Severity &amp; Signal Breakdown</span><span id=\"sevMeta\"></span></div><div id=\"sevChart\"></div></div>")
                .append("<div class=\"card\"><div class=\"chart-title\"><span>Activity Timeline (click bar to filter time)</span><span id=\"tlMeta\"></span></div><div id=\"tlChart\"></div></div>")
                .append("</div>\n")
                .append("<div class=\"card\"><div class=\"chart-title\"><span>Select Log Source</span><span id=\"selMeta\"></span></div>")
                .append("<div class=\"pills\" id=\"pills\"></div>")
                .append("<div class=\"controls\">")
                .append("<input class=\"search\" type=\"text\" id=\"q\" placeholder=\"Search symbols, keywords or regex (e.g. panic, vkAllocHost, IOCTL, launchd)\">")
                .append("<input class=\"timein\" type=\"text\" id=\"tfilter\" placeholder=\"Time (e.g. 17:22)\">")
                .append("<button class=\"btn\" id=\"btnRegex\">Regex</button>")
                .append("<button class=\"btn on\" id=\"btnWrap\">Wrap</button>")
                .append("<button class=\"btn\" id=\"btnFirstErr\">First Error</button>")
                .append("<button class=\"btn\" id=\"btnLatest\">Latest</button>")
                .append("<button class=\"btn\" id=\"btnClear\">Reset</button>")
                .append("</div>")
                .append("<div class=\"chips\" id=\"chips\"></div>")
                .append("<div class=\"status\"><span id=\"stCount\"></span><span id=\"stHint\"></span></div>")
                .append("<div class=\"logbox wraplines\" id=\"logbox\"></div>")
                .append("</div></div>\n")
                .append("<script>\n")
                .append("const LOGS = ").append(json).append(";\n")
                .append("const CHIPS = [\n")
                .append("  {id:'err', label:'Errors / Panics', rx:/panic|fatal|segv|abort|error|crash|exception|failed/i},\n")
                .append("  {id:'warn', label:'Warnings', rx:/warn|timeout|refused|dropped|damaged log|recovered log/i},\n")
                .append("  {id:'gpu', label:'KGSL / Vulkan', rx:/kgsl|vkqueue|vkalloc|turnip|reims|ioctl|vgpu|sparse|bounce/i},\n")
                .append("  {id:'touch', label:'Touch / Input', rx:/input:|touch|swipe|hid|qmp|finger/i},\n")
                .append("  {id:'mem', label:'Memory / OOM', rx:/mem|oom|lmkd|ram|kill-all|shizuku/i},\n")
                .append("  {id:'boot', label:'Boot / Launchd', rx:/launchd|fipspost|hfs:|mount|boot|springboard|amfi/i},\n")
                .append("  {id:'qemu', label:'QEMU / EL0', rx:/qemu|el0|tcg|vcpu|savevm|loadvm|snapshot/i}\n")
                .append("];\n")
                .append("let activeId='__ALL__', activeChip=null, useRegex=false, wrap=true, currentShown=[];\n")
                .append("const esc=s=>s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');\n")
                .append("function classify(l){const x=l.toLowerCase();if(/panic|fatal|segv|abort|error|crash|exception|failed/.test(x))return 'err';if(/warn|timeout|refused|dropped|damaged log|recovered log/.test(x))return 'warn';return 'ok';}\n")
                .append("function extractTime(l){let m=l.match(/\\b(\\d{2}:\\d{2})(?::\\d{2})?\\b/);if(m)return m[1];m=l.match(/^\\[(\\d+)\\.\\d+/);if(m)return 'T+'+Math.floor(+m[1]/10)*10+'s';return null;}\n")
                .append("function getLines(){const out=[];const src=activeId==='__ALL__'?LOGS:LOGS.filter(x=>x.id===activeId);for(const g of src){const arr=g.text.split(/\\r?\\n/);for(let i=0;i<arr.length;i++){if(i===arr.length-1&&arr[i]==='')continue;out.push({src:g.title,ln:i+1,raw:arr[i],cls:classify(arr[i]),ts:extractTime(arr[i])});}}return out;}\n")
                .append("function appendHighlighted(parent,raw,rx,qv){if(!rx||!qv){parent.appendChild(document.createTextNode(raw));return;}rx.lastIndex=0;let last=0,m;while((m=rx.exec(raw))!==null){if(m[0].length===0){rx.lastIndex++;continue;}if(m.index>last)parent.appendChild(document.createTextNode(raw.slice(last,m.index)));const mk=document.createElement('mark');mk.textContent=m[0];parent.appendChild(mk);last=m.index+m[0].length;}if(last<raw.length)parent.appendChild(document.createTextNode(raw.slice(last)));}\n")
                .append("function renderPills(){const el=document.getElementById('pills');el.textContent='';const allBtn=document.createElement('button');allBtn.className='pill'+(activeId==='__ALL__'?' active':'');allBtn.textContent='All Logs ('+LOGS.length+')';allBtn.onclick=()=>{activeId='__ALL__';render();};el.appendChild(allBtn);for(const g of LOGS){const b=document.createElement('button');b.className='pill'+(activeId===g.id?' active':'');b.appendChild(document.createTextNode(g.title+' '));const sz=document.createElement('span');sz.style.opacity='.7';sz.textContent='('+(g.bytes>=1e6?(g.bytes/1e6).toFixed(1)+'MB':Math.max(1,Math.round(g.bytes/1000))+'KB')+')';b.appendChild(sz);if(g.err>0){const bd=document.createElement('span');bd.className='badge';bd.textContent=String(g.err);b.appendChild(document.createTextNode(' '));b.appendChild(bd);}b.onclick=()=>{activeId=g.id;render();};el.appendChild(b);}}\n")
                .append("function renderChips(){const el=document.getElementById('chips');el.textContent='';for(const c of CHIPS){const b=document.createElement('button');b.className='chip'+(activeChip===c.id?' on':'');b.textContent=c.label;b.onclick=()=>{activeChip=activeChip===c.id?null:c.id;render();};el.appendChild(b);}}\n")
                .append("function renderCharts(rows){let err=0,warn=0,gpu=0,ok=0;const buckets=new Map();for(const r of rows){if(r.cls==='err')err++;else if(r.cls==='warn')warn++;else ok++;if(/kgsl|vkqueue|vkalloc|turnip|reims|ioctl/i.test(r.raw))gpu++;if(r.ts){const b=buckets.get(r.ts)||{t:0,e:0};b.t++;if(r.cls==='err')b.e++;buckets.set(r.ts,b);}}\n")
                .append("const tot=Math.max(1,rows.length);const items=[{l:'Errors / Panics',v:err,c:'var(--red)'},{l:'Warnings',v:warn,c:'var(--orange)'},{l:'KGSL / GPU',v:gpu,c:'var(--blue)'},{l:'Normal / Info',v:ok,c:'var(--green)'}];\n")
                .append("let s='<svg viewBox=\"0 0 360 112\" height=\"112\">';items.forEach((it,i)=>{const y=6+i*26;const w=Math.max(2,Math.round((it.v/tot)*200));s+='<text x=\"0\" y=\"'+(y+13)+'\" fill=\"var(--dim)\" font-size=\"11\">'+it.l+'</text><rect x=\"110\" y=\"'+(y+2)+'\" width=\"200\" height=\"14\" rx=\"4\" fill=\"var(--surf2)\"/><rect x=\"110\" y=\"'+(y+2)+'\" width=\"'+w+'\" height=\"14\" rx=\"4\" fill=\"'+it.c+'\"/><text x=\"318\" y=\"'+(y+13)+'\" fill=\"var(--text)\" font-size=\"11\" font-weight=\"600\">'+it.v+'</text>';});s+='</svg>';document.getElementById('sevChart').innerHTML=s;document.getElementById('sevMeta').textContent=rows.length+' lines';\n")
                .append("const keys=Array.from(buckets.keys()).slice(-24);document.getElementById('tlMeta').textContent=keys.length?keys[0]+' → '+keys[keys.length-1]:'No timestamps';\n")
                .append("if(!keys.length){document.getElementById('tlChart').innerHTML='<div style=\"color:var(--dim);font-size:12px;padding:24px 0;text-align:center\">No HH:mm timestamps detected in selected log</div>';return;}\n")
                .append("const maxV=Math.max(1,...keys.map(k=>buckets.get(k).t));const bw=Math.floor(340/keys.length);let tl='<svg viewBox=\"0 0 360 112\" height=\"112\">';keys.forEach((k,i)=>{const b=buckets.get(k);const bh=Math.max(4,Math.round((b.t/maxV)*76));const eh=b.e?Math.max(3,Math.round((b.e/maxV)*76)):0;const x=10+i*bw;const y=86-bh;tl+='<g class=\"bar-hit\" data-ts=\"'+esc(k)+'\"><title>'+esc(k)+': '+b.t+' lines ('+b.e+' errors)</title><rect x=\"'+x+'\" y=\"'+y+'\" width=\"'+Math.max(4,bw-3)+'\" height=\"'+bh+'\" rx=\"2\" fill=\"var(--blue)\"/>'+(eh?'<rect x=\"'+x+'\" y=\"'+(86-eh)+'\" width=\"'+Math.max(4,bw-3)+'\" height=\"'+eh+'\" rx=\"2\" fill=\"var(--red)\"/>':'')+'</g>';if(i===0||i===keys.length-1||i===Math.floor(keys.length/2)){tl+='<text x=\"'+(x+2)+'\" y=\"104\" fill=\"var(--dim)\" font-size=\"9.5\">'+esc(k)+'</text>';}});tl+='</svg>';const tlEl=document.getElementById('tlChart');tlEl.innerHTML=tl;tlEl.querySelectorAll('.bar-hit').forEach(g=>g.onclick=()=>{document.getElementById('tfilter').value=g.dataset.ts;render();});}\n")
                .append("function render(){renderPills();renderChips();const all=getLines();renderCharts(all);const qv=document.getElementById('q').value.trim();const tv=document.getElementById('tfilter').value.trim().toLowerCase();const chip=CHIPS.find(c=>c.id===activeChip);let rx=null;if(qv){try{rx=useRegex?new RegExp(qv,'gi'):new RegExp(qv.replace(/[.*+?^${}()|[\\]\\\\]/g,'\\\\$&'),'gi');}catch(e){rx=null;}}\n")
                .append("const out=[];for(const r of all){if(chip&&!chip.rx.test(r.raw))continue;if(tv&&r.raw.toLowerCase().indexOf(tv)<0)continue;if(qv){if(rx){rx.lastIndex=0;if(!rx.test(r.raw))continue;}else if(r.raw.toLowerCase().indexOf(qv.toLowerCase())<0)continue;}out.push(r);}currentShown=out;\n")
                .append("const limit=2500;const slice=out.length>limit?out.slice(out.length-limit):out;const box=document.getElementById('logbox');box.textContent='';\n")
                .append("if(!slice.length){const emp=document.createElement('div');emp.style.cssText='padding:24px;color:var(--dim);text-align:center';emp.textContent='No log lines match the current filter.';box.appendChild(emp);}else{const frag=document.createDocumentFragment();for(const r of slice){const row=document.createElement('div');row.className='row '+r.cls;const ln=document.createElement('span');ln.className='ln';ln.textContent=String(r.ln);row.appendChild(ln);if(activeId==='__ALL__'){const sp=document.createElement('span');sp.className='src';sp.title=r.src;sp.textContent=r.src;row.appendChild(sp);}const tx=document.createElement('span');tx.className='txt';appendHighlighted(tx,r.raw,rx,qv);row.appendChild(tx);frag.appendChild(row);}box.appendChild(frag);}\n")
                .append("document.getElementById('stCount').textContent='Showing '+slice.length+' of '+out.length+' matching lines (total '+all.length+')';\n")
                .append("document.getElementById('stHint').textContent=out.length>limit?'Showing newest '+limit+' matching lines for smooth scrolling':'';\n")
                .append("document.getElementById('selMeta').textContent=activeId==='__ALL__'?'Combined view':(LOGS.find(x=>x.id===activeId)||{}).meta||'';}\n")
                .append("document.getElementById('q').oninput=render;document.getElementById('tfilter').oninput=render;\n")
                .append("document.getElementById('btnRegex').onclick=e=>{useRegex=!useRegex;e.target.classList.toggle('on',useRegex);render();};\n")
                .append("document.getElementById('btnWrap').onclick=e=>{wrap=!wrap;e.target.classList.toggle('on',wrap);document.getElementById('logbox').classList.toggle('wraplines',wrap);};\n")
                .append("document.getElementById('btnFirstErr').onclick=()=>{const el=document.querySelector('#logbox .row.err');if(el)el.scrollIntoView({behavior:'smooth',block:'center'});};\n")
                .append("document.getElementById('btnLatest').onclick=()=>{const b=document.getElementById('logbox');b.scrollTop=b.scrollHeight;};\n")
                .append("document.getElementById('btnClear').onclick=()=>{document.getElementById('q').value='';document.getElementById('tfilter').value='';activeChip=null;useRegex=false;document.getElementById('btnRegex').classList.remove('on');render();};\n")
                .append("document.getElementById('btnTheme').onclick=()=>document.body.classList.toggle('light');\n")
                .append("document.getElementById('btnCopy').onclick=()=>{const txt=currentShown.map(r=>r.raw).join('\\n');if(navigator.clipboard)navigator.clipboard.writeText(txt).then(()=>alert('Copied '+currentShown.length+' lines'));};\n")
                .append("document.getElementById('btnDlTxt').onclick=()=>{const txt=currentShown.map(r=>(activeId==='__ALL__'?'['+r.src+'] ':'')+r.raw).join('\\n');const blob=new Blob([txt],{type:'text/plain;charset=utf-8'});const a=document.createElement('a');a.href=URL.createObjectURL(blob);a.download='ASoftware-Logs-Filtered.txt';a.click();setTimeout(()=>URL.revokeObjectURL(a.href),1500);};\n")
                .append("render();\n</script>\n</body>\n</html>\n");
        return h.toString();
    }
}
