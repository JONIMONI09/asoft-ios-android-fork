package com.asoft.ios;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runtime mitigation and crash-persistent logging controls for iOS 26 compatibility mode
 * on Snapdragon / KGSL devices (Upstream Issue #92).
 *
 * All mitigations are gated exclusively to {@code ios26 && compat26} runs and can be bypassed
 * completely via {@link Config#vanillaFallback} to restore stock 0.1.7 behavior.
 */
final class CompatConfig {
    static final String PREFS = "asoft_compat26";

    static final String KEY_VANILLA_FALLBACK = "vanilla_fallback";
    static final String KEY_KGSL_TRACE = "kgsl_trace";
    static final String KEY_SYNC_LOGGING = "sync_logging";
    static final String KEY_MULTI_VMA_BOUNCE = "multi_vma_bounce";
    static final String KEY_ALL_HOST_BOUNCE = "all_host_bounce";
    static final String KEY_KGSL_CACHE_SYNC = "kgsl_cache_sync";
    static final String KEY_FEATURE_GUARD = "feature_guard";
    static final String KEY_SUBMIT_THROTTLE = "submit_throttle";
    static final String KEY_LAZY_SURFACES_OFF = "lazy_surfaces_off";
    static final String KEY_IMPORT_THREAD_ALWAYS = "import_thread_always";
    static final String KEY_TU_DEBUG_SAFE = "tu_debug_safe";
    static final String KEY_VERBOSE_ENGINE_LOGS = "verbose_engine_logs";
    static final String KEY_DISABLE_ALL_LOGGING = "disable_all_logging";
    static final String KEY_KEEP_CRASH_LOGS = "keep_crash_logs";
    static final String KEY_DEV_UNLOCK_GUARDS = "dev_unlock_guards";
    static final String KEY_GPU_PROMPT_HANDLED = "gpu_prompt_handled";

    static final String TRACE_FILE = "kgsl-trace.txt";
    static final String SHIM_LIB = "libkgslshim.so";
    static final String SAFE_TU_DEBUG = "noubwc,flushall,sysmem";

    /** True only while an iOS 26 / watchOS compat run is active; scopes AppLog fsync strictly to compat runs. */
    private static volatile boolean compatRunActive;
    /** Live-updated master switch: when true, ALL logging (app, QEMU, iOS serial, KGSL, timing, Terminal) is force-disabled. */
    static volatile boolean liveDisableAllLogging;

    private CompatConfig() {}

    static final class Config {
        boolean vanillaFallback;
        // All mitigations and trace toggles default to OFF per maintainer review (#371)
        boolean kgslTrace = false;
        boolean syncLogging = false;
        boolean multiVmaBounce = false;
        boolean kgslCacheSync = false;
        boolean featureGuard = false;
        boolean submitThrottle = false;
        boolean lazySurfacesOff = false;
        boolean allHostBounce = false;
        boolean importThreadAlways = false;
        boolean tuDebugSafe = false;
        boolean verboseEngineLogs = false;
        boolean disableAllLogging = false;
        /** Safety setting: F2FS dir fsync + automatic reboot log archiving on next app startup (default ON). */
        boolean keepCrashLogs = true;
        /** Hidden Developer Mode: unlocks required #92 KGSL protections & Vanilla fallback for A/B testing. */
        boolean devUnlockGuards = false;

        /** Stock defaults: everything off until opted in (keepCrashLogs stays ON as a safety net). */
        static Config safeDefaults() {
            return new Config();
        }

        /** Diagnostic preset: synced KGSL trace + O_SYNC logs only, all mitigations OFF. */
        static Config traceOnly() {
            Config c = new Config();
            c.kgslTrace = true;
            c.syncLogging = true;
            c.keepCrashLogs = true;
            return c;
        }

        /** Issue #92 A/B Run 1: all 4 KGSL guards OFF + KGSL trace & O_SYNC ON (Vanilla fallback OFF). */
        static Config issue92TestRun1AllOff() {
            Config c = traceOnly();
            c.devUnlockGuards = true;
            c.keepCrashLogs = true;
            return c;
        }

        /** Issue #92 A/B Run 2: only Compat feature guard ON + KGSL trace & O_SYNC ON. */
        static Config issue92TestRun2FeatureGuardOnly() {
            Config c = issue92TestRun1AllOff();
            c.featureGuard = true;
            return c;
        }

        /** Issue #92 A/B Run 3: only Multi-VMA host-import bounce ON + KGSL trace & O_SYNC ON. */
        static Config issue92TestRun3MultiVmaOnly() {
            Config c = issue92TestRun1AllOff();
            c.multiVmaBounce = true;
            return c;
        }

        /** Issue #92 A/B Stock 0.1.7: Developer Mode unlocked with Vanilla 0.1.7 fallback (zero shims/LD_PRELOAD). */
        static Config issue92Stock017() {
            Config c = safeDefaults();
            c.devUnlockGuards = true;
            c.vanillaFallback = true;
            c.keepCrashLogs = true;
            return c;
        }

        /**
         * Setup-safe & fast daily preset for known Issue #92 Snapdragon/KGSL GPUs.
         * Keeps lazySurfacesOff = false (prevents 65,530 vm.max_map_count crashes) and keeps
         * kgslTrace / syncLogging = false (avoids per-GPU-submit flash fsync overhead).
         */
        static Config recommendedForKnownKgslBug() {
            Config c = new Config();
            c.kgslTrace = false;
            c.syncLogging = false;
            c.multiVmaBounce = true;
            c.kgslCacheSync = true;
            c.featureGuard = true;
            c.submitThrottle = true;
            c.lazySurfacesOff = false;
            c.keepCrashLogs = true;
            return c;
        }

        /** Intelligently selects the setup-safe preset based on GPU check results. */
        static Config recommendedForGpu(boolean pass, boolean nosparse, boolean systemDriver) {
            return (pass && nosparse && !systemDriver) ? recommendedForKnownKgslBug() : safeDefaults();
        }

        /**
         * Restores every Developer Mode / diagnostic / experimental flag to its safe default,
         * clears {@code devUnlockGuards}, re-enables {@code keepCrashLogs}, and strictly locks
         * the four required Issue #92 KGSL protections ON when {@code affectedKgsl} is true.
         */
        static Config exitDevMode(boolean affectedKgsl) {
            return enforceRequired(safeDefaults(), affectedKgsl);
        }

        Config copy() {
            Config c = new Config();
            c.vanillaFallback = vanillaFallback;
            c.kgslTrace = kgslTrace;
            c.syncLogging = syncLogging;
            c.multiVmaBounce = multiVmaBounce;
            c.kgslCacheSync = kgslCacheSync;
            c.featureGuard = featureGuard;
            c.submitThrottle = submitThrottle;
            c.lazySurfacesOff = lazySurfacesOff;
            c.allHostBounce = allHostBounce;
            c.importThreadAlways = importThreadAlways;
            c.tuDebugSafe = tuDebugSafe;
            c.verboseEngineLogs = verboseEngineLogs;
            c.disableAllLogging = disableAllLogging;
            c.keepCrashLogs = keepCrashLogs;
            c.devUnlockGuards = devUnlockGuards;
            return c;
        }

        boolean needsIcdWrapper() {
            return !vanillaFallback && (kgslTrace || multiVmaBounce || allHostBounce || featureGuard || submitThrottle);
        }

        boolean needsLdPreload() {
            return !vanillaFallback && (kgslTrace || syncLogging || kgslCacheSync);
        }
    }

    /**
     * True when the device has at least one recorded GPU check result (either from the persisted
     * {@link GpuPass} or from the {@code gpucheck/} directory).
     */
    static boolean hasGpuCheckResult(Context c) {
        if (c == null) {
            return false;
        }
        try {
            GpuPass gpu = GpuCheck.forStart(c);
            if (gpu != null && gpu.any) {
                return true;
            }
            return GpuCheck.dir(c).isDirectory() && GpuCheck.last(c) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * True when the device's GPU check identified a Snapdragon/KGSL GPU running Turnip compatibility
     * mode (affected by Upstream Issue #92 kernel freezes when host-pointer mitigations are disabled).
     */
    static boolean isAffectedKgslGpu(Context c) {
        if (c == null) {
            return false;
        }
        try {
            GpuPass gpu = GpuCheck.forStart(c);
            if (gpu != null && gpu.any) {
                return gpu.noSparse && !gpu.system;
            }
            GpuCheck.Result r = GpuCheck.dir(c).isDirectory() ? GpuCheck.last(c) : null;
            return r != null && r.pass && r.nosparse && !r.system && !GpuCheck.systemDriver(c);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Enforces the four core Issue #92 KGSL freeze protections on affected Snapdragon GPUs so users
     * cannot accidentally disable them and trigger an Android kernel freeze / device reboot,
     * unless hidden Developer Mode ({@code devUnlockGuards}) is explicitly active for A/B testing.
     * Also enforces that all logging toggles stay OFF when {@code disableAllLogging} is enabled.
     */
    static Config enforceRequired(Config cfg, boolean affectedKgsl) {
        if (cfg == null) {
            cfg = Config.safeDefaults();
        }
        if (affectedKgsl && !cfg.devUnlockGuards) {
            cfg.vanillaFallback = false;
            cfg.multiVmaBounce = true;
            cfg.kgslCacheSync = true;
            cfg.featureGuard = true;
            cfg.submitThrottle = true;
        }
        if (cfg.disableAllLogging) {
            cfg.kgslTrace = false;
            cfg.syncLogging = false;
            cfg.verboseEngineLogs = false;
            cfg.keepCrashLogs = false;
        }
        return cfg;
    }

    static Config load(Context c) {
        if (c == null) {
            return Config.safeDefaults();
        }
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Config cfg = new Config();
        cfg.vanillaFallback = p.getBoolean(KEY_VANILLA_FALLBACK, false);
        cfg.kgslTrace = p.getBoolean(KEY_KGSL_TRACE, false);
        cfg.syncLogging = p.getBoolean(KEY_SYNC_LOGGING, false);
        cfg.multiVmaBounce = p.getBoolean(KEY_MULTI_VMA_BOUNCE, false);
        cfg.kgslCacheSync = p.getBoolean(KEY_KGSL_CACHE_SYNC, false);
        cfg.featureGuard = p.getBoolean(KEY_FEATURE_GUARD, false);
        cfg.submitThrottle = p.getBoolean(KEY_SUBMIT_THROTTLE, false);
        cfg.lazySurfacesOff = p.getBoolean(KEY_LAZY_SURFACES_OFF, false);
        cfg.allHostBounce = p.getBoolean(KEY_ALL_HOST_BOUNCE, false);
        cfg.importThreadAlways = p.getBoolean(KEY_IMPORT_THREAD_ALWAYS, false);
        cfg.tuDebugSafe = p.getBoolean(KEY_TU_DEBUG_SAFE, false);
        cfg.verboseEngineLogs = p.getBoolean(KEY_VERBOSE_ENGINE_LOGS, false);
        cfg.disableAllLogging = p.getBoolean(KEY_DISABLE_ALL_LOGGING, false);
        cfg.keepCrashLogs = p.getBoolean(KEY_KEEP_CRASH_LOGS, true);
        cfg.devUnlockGuards = p.getBoolean(KEY_DEV_UNLOCK_GUARDS, false);
        Config safe = enforceRequired(cfg, isAffectedKgslGpu(c));
        liveDisableAllLogging = safe.disableAllLogging;
        return safe;
    }

    static void save(Context c, Config cfg) {
        if (c == null || cfg == null) {
            return;
        }
        Config safe = enforceRequired(cfg.copy(), isAffectedKgslGpu(c));
        liveDisableAllLogging = safe.disableAllLogging;
        if (safe.disableAllLogging) {
            PerfConfig.liveLogInteractionTiming = false;
            AppLog.stopPeriodicFlush();
            FreezeWatchdog.stop();
        } else {
            if (!safe.keepCrashLogs) {
                AppLog.stopPeriodicFlush();
            }
            FreezeWatchdog.install(c);
        }
        SharedPreferences.Editor ed = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_VANILLA_FALLBACK, safe.vanillaFallback)
                .putBoolean(KEY_MULTI_VMA_BOUNCE, safe.multiVmaBounce)
                .putBoolean(KEY_KGSL_CACHE_SYNC, safe.kgslCacheSync)
                .putBoolean(KEY_FEATURE_GUARD, safe.featureGuard)
                .putBoolean(KEY_SUBMIT_THROTTLE, safe.submitThrottle)
                .putBoolean(KEY_LAZY_SURFACES_OFF, safe.lazySurfacesOff)
                .putBoolean(KEY_ALL_HOST_BOUNCE, safe.allHostBounce)
                .putBoolean(KEY_IMPORT_THREAD_ALWAYS, safe.importThreadAlways)
                .putBoolean(KEY_TU_DEBUG_SAFE, safe.tuDebugSafe)
                .putBoolean(KEY_DISABLE_ALL_LOGGING, safe.disableAllLogging)
                .putBoolean(KEY_DEV_UNLOCK_GUARDS, safe.devUnlockGuards);
        // Preserve individual logging preferences while master logging is OFF so re-enabling restores them
        if (!safe.disableAllLogging) {
            ed.putBoolean(KEY_KGSL_TRACE, safe.kgslTrace)
                    .putBoolean(KEY_SYNC_LOGGING, safe.syncLogging)
                    .putBoolean(KEY_VERBOSE_ENGINE_LOGS, safe.verboseEngineLogs)
                    .putBoolean(KEY_KEEP_CRASH_LOGS, safe.keepCrashLogs);
        }
        ed.commit();
        SettingsStore.saveAll(c);
    }

    /**
     * Atomically exits Developer Mode, restores every diagnostic/experimental/logging flag to its
     * safe default, and enforces the four required Issue #92 KGSL protections ON on affected GPUs.
     */
    static Config exitDevMode(Context c) {
        boolean affected = isAffectedKgslGpu(c);
        Config safe = Config.exitDevMode(affected);
        save(c, safe);
        return safe;
    }

    static void resetDefaults(Context c) {
        exitDevMode(c);
    }

    static boolean isAllLoggingDisabled(Context c) {
        if (c == null) {
            return liveDisableAllLogging;
        }
        return load(c).disableAllLogging;
    }

    static void setAllLoggingDisabled(Context c, boolean disabled) {
        if (c == null) {
            return;
        }
        Config cfg = load(c).copy();
        cfg.disableAllLogging = disabled;
        save(c, cfg);
        PerfConfig.applyLive(PerfConfig.load(c));
    }

    static boolean needsGpuPrompt(Context c) {
        if (c == null) {
            return false;
        }
        return !c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_GPU_PROMPT_HANDLED, false);
    }

    static void markGpuPromptHandled(Context c) {
        if (c == null) {
            return;
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_GPU_PROMPT_HANDLED, true)
                .commit();
        SettingsStore.saveAll(c);
    }

    static void setCompatRunActive(boolean active) {
        compatRunActive = active;
    }

    static boolean syncLogging(Context c) {
        Config cfg = load(c);
        return !cfg.vanillaFallback && cfg.syncLogging;
    }

    /** True only while a compat run is active AND syncLogging is enabled (prevents fsync on normal guests). */
    static boolean isSyncLogActive(Context c) {
        return compatRunActive && syncLogging(c);
    }

    static boolean shouldUseIcdShim(boolean compat26, boolean sysDriver, Config cfg) {
        return compat26 && !sysDriver && cfg != null && cfg.needsIcdWrapper();
    }

    /**
     * Computes environment additions for an iOS 26 compatibility-mode launch.
     * Explicit {@code env.<NAME>} entries from {@code overrides} (ios26.txt) always win.
     */
    static Map<String, String> envAdditions(
            boolean compat26,
            boolean sysDriver,
            Config cfg,
            File nativeLibDir,
            File linksDir,
            File runDir,
            Map<String, String> overrides) {
        Map<String, String> add = new LinkedHashMap<>();
        if (!compat26 || cfg == null || cfg.vanillaFallback) {
            return add;
        }
        Map<String, String> ov = overrides != null ? overrides : java.util.Collections.emptyMap();

        if (cfg.syncLogging) {
            putIfNotOverridden(add, ov, "ASOFT_SYNC_LOG", "1");
            putIfNotOverridden(add, ov, "ASOFT_SYNC_SERIAL", "1");
        }
        if (cfg.kgslTrace && runDir != null) {
            putIfNotOverridden(add, ov, "ASOFT_KGSL_TRACE_FILE", new File(runDir, TRACE_FILE).getPath());
        }
        if (cfg.multiVmaBounce) {
            putIfNotOverridden(add, ov, "ASOFT_SHIM_MULTI_VMA_BOUNCE", "1");
        }
        if (cfg.allHostBounce) {
            putIfNotOverridden(add, ov, "ASOFT_SHIM_ALL_HOST_BOUNCE", "1");
        }
        if (cfg.kgslCacheSync) {
            putIfNotOverridden(add, ov, "ASOFT_SHIM_CACHE_SYNC", "1");
        }
        if (cfg.featureGuard) {
            putIfNotOverridden(add, ov, "ASOFT_SHIM_FEATURE_GUARD", "1");
        }
        if (cfg.submitThrottle) {
            putIfNotOverridden(add, ov, "ASOFT_SHIM_SUBMIT_THROTTLE", "1");
        }
        if (cfg.lazySurfacesOff) {
            putIfNotOverridden(add, ov, ImportMode.LAZY_MAPPINGS, ImportMode.LISTS);
        }
        if (cfg.importThreadAlways) {
            putIfNotOverridden(add, ov, "TU_KGSL_IMPORT_THREAD", "always");
        }
        if (cfg.tuDebugSafe) {
            putIfNotOverridden(add, ov, "TU_DEBUG", SAFE_TU_DEBUG);
        }
        if (cfg.verboseEngineLogs) {
            putIfNotOverridden(add, ov, "REIMS_VGPU_LOG", "debug");
            putIfNotOverridden(add, ov, "METAL2VULKAN_LOG_MEMORY", "1");
        }
        if (!sysDriver && linksDir != null && cfg.needsIcdWrapper()) {
            putIfNotOverridden(add, ov, "ASOFT_REAL_TURNIP_PATH", new File(linksDir, "libvulkan_freedreno.so").getPath());
        }
        if (nativeLibDir != null && cfg.needsLdPreload()) {
            File shim = new File(nativeLibDir, SHIM_LIB);
            putIfNotOverridden(add, ov, "LD_PRELOAD", shim.getPath());
        }
        return add;
    }

    private static void putIfNotOverridden(Map<String, String> out, Map<String, String> ov, String key, String value) {
        if (!ov.containsKey("env." + key)) {
            out.put(key, value);
        }
    }

    /** Short one-line summary for the Settings row subtitle. */
    static String summary(Config cfg) {
        if (cfg == null) {
            return "Off (defaults)";
        }
        String devTag = cfg.devUnlockGuards ? " [DEV UNLOCKED]" : "";
        if (cfg.vanillaFallback) {
            return "Off (Vanilla 0.1.7)" + devTag;
        }
        int on = countActive(cfg);
        if (on == 0) {
            return "Off (defaults)" + devTag;
        }
        if (cfg.kgslTrace && cfg.syncLogging && on == 2) {
            return "KGSL trace + sync logs" + devTag;
        }
        int guardsOn = countGuards(cfg.multiVmaBounce, cfg.kgslCacheSync, cfg.featureGuard, cfg.submitThrottle);
        String guardDetail = (guardsOn > 0 && guardsOn < 4)
                ? " — " + formatGuards(cfg.multiVmaBounce, cfg.kgslCacheSync, cfg.featureGuard, cfg.submitThrottle)
                : (guardsOn == 4 ? " (4/4 guards)" : "");
        return on + " active" + guardDetail + (cfg.disableAllLogging ? " (all logs off)" : "") + devTag;
    }

    static int countActive(Config cfg) {
        if (cfg == null || cfg.vanillaFallback) {
            return 0;
        }
        int n = 0;
        if (cfg.kgslTrace) n++;
        if (cfg.syncLogging) n++;
        if (cfg.multiVmaBounce) n++;
        if (cfg.kgslCacheSync) n++;
        if (cfg.featureGuard) n++;
        if (cfg.submitThrottle) n++;
        if (cfg.lazySurfacesOff) n++;
        if (cfg.allHostBounce) n++;
        if (cfg.importThreadAlways) n++;
        if (cfg.tuDebugSafe) n++;
        if (cfg.verboseEngineLogs) n++;
        if (cfg.disableAllLogging) n++;
        return n;
    }

    static int countGuards(boolean bounce, boolean cacheSync, boolean featureGuard, boolean submitThrottle) {
        return (bounce ? 1 : 0) + (cacheSync ? 1 : 0) + (featureGuard ? 1 : 0) + (submitThrottle ? 1 : 0);
    }

    static String formatGuards(boolean bounce, boolean cacheSync, boolean featureGuard, boolean submitThrottle) {
        int n = countGuards(bounce, cacheSync, featureGuard, submitThrottle);
        return "guards=" + n + "/4 (bounce=" + (bounce ? "1" : "0")
                + " sync=" + (cacheSync ? "1" : "0")
                + " guard=" + (featureGuard ? "1" : "0")
                + " throttle=" + (submitThrottle ? "1" : "0") + ")";
    }

    private static boolean isEnvOn(Map<String, String> env, String key) {
        if (env == null) {
            return false;
        }
        String v = env.get(key);
        return v != null && !v.isEmpty() && !"0".equals(v)
                && !"off".equalsIgnoreCase(v) && !"false".equalsIgnoreCase(v);
    }

    /** Human-readable log line recorded in app.txt and reboot-watch.txt before each iOS 26 compat launch. */
    static String describe(Config cfg, boolean icdShimmed) {
        return describe(cfg, icdShimmed, null);
    }

    /**
     * Human-readable log line reflecting the effective launch environment (including any ios26.txt
     * overrides). Only reports {@code vanilla fallback (all shims/overrides disabled)} when all 4
     * Issue #92 guards and every shim/override are actually OFF.
     */
    static String describe(Config cfg, boolean icdShimmed, Map<String, String> effectiveEnv) {
        boolean hasEnv = effectiveEnv != null;
        boolean cfgVanilla = cfg != null && cfg.vanillaFallback;
        boolean effIcdShim = hasEnv
                ? (icdShimmed || isEnvOn(effectiveEnv, "ASOFT_REAL_TURNIP_PATH"))
                : icdShimmed;
        boolean effTrace = hasEnv
                ? isEnvOn(effectiveEnv, "ASOFT_KGSL_TRACE_FILE")
                : (cfg != null && !cfgVanilla && cfg.kgslTrace);
        boolean effSyncLog = hasEnv
                ? isEnvOn(effectiveEnv, "ASOFT_SYNC_LOG")
                : (cfg != null && !cfgVanilla && cfg.syncLogging);
        boolean effBounce = hasEnv
                ? isEnvOn(effectiveEnv, "ASOFT_SHIM_MULTI_VMA_BOUNCE")
                : (cfg != null && !cfgVanilla && cfg.multiVmaBounce);
        boolean effAllHostBounce = hasEnv
                ? isEnvOn(effectiveEnv, "ASOFT_SHIM_ALL_HOST_BOUNCE")
                : (cfg != null && !cfgVanilla && cfg.allHostBounce);
        boolean effCacheSync = hasEnv
                ? isEnvOn(effectiveEnv, "ASOFT_SHIM_CACHE_SYNC")
                : (cfg != null && !cfgVanilla && cfg.kgslCacheSync);
        boolean effFeatureGuard = hasEnv
                ? isEnvOn(effectiveEnv, "ASOFT_SHIM_FEATURE_GUARD")
                : (cfg != null && !cfgVanilla && cfg.featureGuard);
        boolean effThrottle = hasEnv
                ? isEnvOn(effectiveEnv, "ASOFT_SHIM_SUBMIT_THROTTLE")
                : (cfg != null && !cfgVanilla && cfg.submitThrottle);
        boolean effLdPreload = hasEnv
                ? isEnvOn(effectiveEnv, "LD_PRELOAD")
                : (cfg != null && cfg.needsLdPreload());
        boolean effLazyOff = hasEnv
                ? ImportMode.LISTS.equals(effectiveEnv.get(ImportMode.LAZY_MAPPINGS))
                : (cfg != null && !cfgVanilla && cfg.lazySurfacesOff);
        boolean effImportThread = hasEnv
                ? "always".equals(effectiveEnv.get("TU_KGSL_IMPORT_THREAD"))
                : (cfg != null && !cfgVanilla && cfg.importThreadAlways);
        String effTuDebug = hasEnv
                ? (isEnvOn(effectiveEnv, "TU_DEBUG") ? effectiveEnv.get("TU_DEBUG") : "off")
                : (cfg != null && !cfgVanilla && cfg.tuDebugSafe ? SAFE_TU_DEBUG : "off");
        boolean effVerbose = hasEnv
                ? ("debug".equals(effectiveEnv.get("REIMS_VGPU_LOG")) || isEnvOn(effectiveEnv, "METAL2VULKAN_LOG_MEMORY"))
                : (cfg != null && !cfgVanilla && cfg.verboseEngineLogs);

        int guardsOn = countGuards(effBounce, effCacheSync, effFeatureGuard, effThrottle);
        boolean anyShimActive = effIcdShim || effLdPreload || effTrace || effSyncLog
                || effAllHostBounce || guardsOn > 0;
        String guardSummary = formatGuards(effBounce, effCacheSync, effFeatureGuard, effThrottle);

        if ((cfg == null || cfgVanilla) && !anyShimActive) {
            return "gpu compat #92: vanilla fallback (all shims/overrides disabled), " + guardSummary
                    + (cfg != null && cfg.devUnlockGuards ? ", devUnlock=on" : "");
        }
        return "gpu compat #92: " + guardSummary
                + ", icdShim=" + b(effIcdShim)
                + ", kgslTrace=" + b(effTrace)
                + ", syncLog=" + b(effSyncLog)
                + ", multiVmaBounce=" + b(effBounce)
                + ", allHostBounce=" + b(effAllHostBounce)
                + ", kgslCacheSync=" + b(effCacheSync)
                + ", featureGuard=" + b(effFeatureGuard)
                + ", submitThrottle=" + b(effThrottle)
                + ", lazyViews=" + (effLazyOff ? "lists" : "default")
                + ", tuThread=" + (effImportThread ? "always" : "default")
                + ", tuDebug=" + effTuDebug
                + ", verboseLog=" + b(effVerbose)
                + ", disableAllLogs=" + b(cfg != null && cfg.disableAllLogging)
                + ", keepLogs=" + b(cfg != null && cfg.keepCrashLogs)
                + ", devUnlock=" + b(cfg != null && cfg.devUnlockGuards);
    }

    private static String b(boolean v) {
        return v ? "on" : "off";
    }
}
