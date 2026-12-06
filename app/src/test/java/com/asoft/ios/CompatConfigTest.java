package com.asoft.ios;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class CompatConfigTest {
    private static final File NATIVE_DIR = new File("/app/lib/arm64");
    private static final File LINKS_DIR = new File("/app/files/lib");
    private static final File RUN_DIR = new File("/app/files/run");
    private static final Map<String, String> NO_OVERRIDES = Collections.emptyMap();

    @Test
    public void defaultsAreAllOffUntilOptedIn() {
        CompatConfig.Config cfg = CompatConfig.Config.safeDefaults();
        assertFalse(cfg.vanillaFallback);
        assertFalse(cfg.kgslTrace);
        assertFalse(cfg.syncLogging);
        assertFalse(cfg.multiVmaBounce);
        assertFalse(cfg.kgslCacheSync);
        assertFalse(cfg.featureGuard);
        assertFalse(cfg.submitThrottle);
        assertFalse(cfg.lazySurfacesOff);
        assertFalse(cfg.allHostBounce);
        assertFalse(cfg.importThreadAlways);
        assertFalse(cfg.tuDebugSafe);
        assertFalse(cfg.verboseEngineLogs);
        assertEquals("Off (defaults)", CompatConfig.summary(cfg));
        assertFalse(CompatConfig.shouldUseIcdShim(true, false, cfg));
        assertTrue(CompatConfig.envAdditions(true, false, cfg, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES).isEmpty());
    }

    @Test
    public void kgslTraceIsIndependentFromSyncLogging() {
        CompatConfig.Config cfg = CompatConfig.Config.safeDefaults();
        cfg.kgslTrace = true;
        Map<String, String> env = CompatConfig.envAdditions(
                true, false, cfg, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);
        assertEquals(new File(RUN_DIR, CompatConfig.TRACE_FILE).getPath(), env.get("ASOFT_KGSL_TRACE_FILE"));
        assertFalse(env.containsKey("ASOFT_SYNC_LOG"));
        assertFalse(env.containsKey("ASOFT_SYNC_SERIAL"));
        assertTrue(CompatConfig.shouldUseIcdShim(true, false, cfg));

        CompatConfig.Config traceOnly = CompatConfig.Config.traceOnly();
        assertEquals("KGSL trace + sync logs", CompatConfig.summary(traceOnly));
    }

    @Test
    public void vanillaFallbackDisablesAllOverridesAndIcdShim() {
        CompatConfig.Config cfg = CompatConfig.Config.recommendedForKnownKgslBug();
        cfg.vanillaFallback = true;
        cfg.allHostBounce = true;
        assertEquals("Off (Vanilla 0.1.7)", CompatConfig.summary(cfg));
        assertFalse(CompatConfig.shouldUseIcdShim(true, false, cfg));
        assertTrue(CompatConfig.envAdditions(true, false, cfg, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES).isEmpty());
    }

    @Test
    public void nonCompatOrWatchRunsReceiveNoAdditions() {
        CompatConfig.Config cfg = CompatConfig.Config.recommendedForKnownKgslBug();
        assertTrue(CompatConfig.envAdditions(false, false, cfg, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES).isEmpty());
    }

    @Test
    public void recommendedPresetPopulatesIcdAndPreloadAndSyncVars() {
        CompatConfig.Config cfg = CompatConfig.Config.recommendedForKnownKgslBug();
        Map<String, String> env = CompatConfig.envAdditions(
                true, false, cfg, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);

        assertFalse(env.containsKey("ASOFT_SYNC_LOG"));
        assertFalse(env.containsKey("ASOFT_SYNC_SERIAL"));
        assertFalse(env.containsKey("ASOFT_KGSL_TRACE_FILE"));
        assertEquals("1", env.get("ASOFT_SHIM_MULTI_VMA_BOUNCE"));
        assertEquals("1", env.get("ASOFT_SHIM_CACHE_SYNC"));
        assertEquals("1", env.get("ASOFT_SHIM_FEATURE_GUARD"));
        assertEquals("1", env.get("ASOFT_SHIM_SUBMIT_THROTTLE"));
        assertFalse(env.containsKey(ImportMode.LAZY_MAPPINGS));
        assertEquals(new File(LINKS_DIR, "libvulkan_freedreno.so").getPath(), env.get("ASOFT_REAL_TURNIP_PATH"));
        assertEquals(new File(NATIVE_DIR, CompatConfig.SHIM_LIB).getPath(), env.get("LD_PRELOAD"));
        assertFalse(env.containsKey("ASOFT_SHIM_ALL_HOST_BOUNCE"));
        assertFalse(env.containsKey("TU_KGSL_IMPORT_THREAD"));
        assertFalse(env.containsKey("TU_DEBUG"));
        assertFalse(env.containsKey("METAL2VULKAN_LOG_MEMORY"));
    }

    @Test
    public void recommendedForGpuSelectsSafelyByDriver() {
        CompatConfig.Config snapdragon = CompatConfig.Config.recommendedForGpu(true, true, false);
        assertTrue(snapdragon.multiVmaBounce);
        assertFalse(snapdragon.lazySurfacesOff);
        assertFalse(snapdragon.kgslTrace);
        assertFalse(snapdragon.syncLogging);

        CompatConfig.Config systemDriver = CompatConfig.Config.recommendedForGpu(true, true, true);
        assertFalse(systemDriver.multiVmaBounce);

        CompatConfig.Config fullSparse = CompatConfig.Config.recommendedForGpu(true, false, false);
        assertFalse(fullSparse.multiVmaBounce);
    }

    @Test
    public void icdOnlySwitchesDoNotInjectLdPreload() {
        CompatConfig.Config cfg = CompatConfig.Config.safeDefaults();
        cfg.multiVmaBounce = true;
        cfg.featureGuard = true;
        cfg.submitThrottle = true;
        Map<String, String> env = CompatConfig.envAdditions(
                true, false, cfg, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);
        assertTrue(CompatConfig.shouldUseIcdShim(true, false, cfg));
        assertFalse(cfg.needsLdPreload());
        assertFalse(env.containsKey("LD_PRELOAD"));
        assertEquals("1", env.get("ASOFT_SHIM_MULTI_VMA_BOUNCE"));
        assertEquals("1", env.get("ASOFT_SHIM_FEATURE_GUARD"));
        assertEquals("1", env.get("ASOFT_SHIM_SUBMIT_THROTTLE"));
    }

    @Test
    public void optInTogglesAndIos26TxtOverridesRespected() {
        CompatConfig.Config cfg = CompatConfig.Config.recommendedForKnownKgslBug();
        cfg.kgslTrace = true;
        cfg.allHostBounce = true;
        cfg.importThreadAlways = true;
        cfg.tuDebugSafe = true;
        cfg.verboseEngineLogs = true;

        Map<String, String> ov = new HashMap<>();
        ov.put("env.REIMS_VGPU_LAZY_MAPPINGS", "on");
        ov.put("env.TU_DEBUG", "noubwc");

        Map<String, String> env = CompatConfig.envAdditions(
                true, false, cfg, NATIVE_DIR, LINKS_DIR, RUN_DIR, ov);

        assertEquals("1", env.get("ASOFT_SHIM_ALL_HOST_BOUNCE"));
        assertEquals("always", env.get("TU_KGSL_IMPORT_THREAD"));
        assertEquals("debug", env.get("REIMS_VGPU_LOG"));
        assertEquals("1", env.get("METAL2VULKAN_LOG_MEMORY"));
        // Explicit ios26.txt env.* wins
        assertFalse(env.containsKey("REIMS_VGPU_LAZY_MAPPINGS"));
        assertFalse(env.containsKey("TU_DEBUG"));
        assertTrue(CompatConfig.describe(cfg, true).contains("allHostBounce=on"));
        assertTrue(CompatConfig.describe(cfg, true).contains("kgslTrace=on"));
    }

    @Test
    public void appLogSyncIsInactiveOutsideCompatRun() {
        CompatConfig.setCompatRunActive(false);
        assertFalse(CompatConfig.isSyncLogActive(null));
    }

    @Test
    public void enforceRequiredLocksProtectionsOnAffectedKgslGpu() {
        CompatConfig.Config allOff = CompatConfig.Config.safeDefaults();
        allOff.vanillaFallback = true;
        CompatConfig.enforceRequired(allOff, true);
        assertFalse(allOff.vanillaFallback);
        assertTrue(allOff.multiVmaBounce);
        assertTrue(allOff.kgslCacheSync);
        assertTrue(allOff.featureGuard);
        assertTrue(allOff.submitThrottle);
        assertFalse(allOff.kgslTrace);
        assertFalse(allOff.syncLogging);
        assertFalse(allOff.lazySurfacesOff);

        CompatConfig.Config unaffected = CompatConfig.Config.safeDefaults();
        unaffected.vanillaFallback = true;
        CompatConfig.enforceRequired(unaffected, false);
        assertTrue(unaffected.vanillaFallback);
        assertFalse(unaffected.multiVmaBounce);
    }

    @Test
    public void disableAllLoggingForcesLoggingOffWhileKeepingKgslProtections() {
        CompatConfig.Config cfg = CompatConfig.Config.safeDefaults();
        cfg.kgslTrace = true;
        cfg.syncLogging = true;
        cfg.verboseEngineLogs = true;
        cfg.disableAllLogging = true;
        CompatConfig.enforceRequired(cfg, true);
        assertTrue(cfg.disableAllLogging);
        assertFalse(cfg.kgslTrace);
        assertFalse(cfg.syncLogging);
        assertFalse(cfg.verboseEngineLogs);
        // Core Issue #92 protections stay locked ON
        assertTrue(cfg.multiVmaBounce);
        assertTrue(cfg.kgslCacheSync);
        assertTrue(cfg.featureGuard);
        assertTrue(cfg.submitThrottle);
        assertTrue(CompatConfig.summary(cfg).contains("all logs off"));
    }

    @Test
    public void devUnlockGuardsAllowsIsolationAndIssue92PresetsGenerateExpectedEnv() {
        File nativeLib = new File("/app/lib/arm64");
        File links = new File("/app/files/lib");
        File run = new File("/app/files/run");

        // Run 1: all 4 guards OFF, trace + O_SYNC ON, vanillaFallback OFF
        CompatConfig.Config r1 = CompatConfig.Config.issue92TestRun1AllOff();
        CompatConfig.enforceRequired(r1, true);
        assertTrue(r1.devUnlockGuards);
        assertFalse(r1.vanillaFallback);
        assertFalse(r1.multiVmaBounce);
        assertFalse(r1.kgslCacheSync);
        assertFalse(r1.featureGuard);
        assertFalse(r1.submitThrottle);
        assertTrue(r1.kgslTrace);
        assertTrue(r1.syncLogging);
        assertTrue(CompatConfig.summary(r1).contains("DEV UNLOCKED"));
        Map<String, String> env1 = CompatConfig.envAdditions(true, false, r1, nativeLib, links, run, null);
        assertEquals("1", env1.get("ASOFT_SYNC_LOG"));
        assertEquals("1", env1.get("ASOFT_SYNC_SERIAL"));
        assertTrue(env1.get("ASOFT_KGSL_TRACE_FILE").endsWith(CompatConfig.TRACE_FILE));
        assertTrue(env1.containsKey("LD_PRELOAD"));
        assertTrue(env1.containsKey("ASOFT_REAL_TURNIP_PATH"));
        assertFalse(env1.containsKey("ASOFT_SHIM_MULTI_VMA_BOUNCE"));
        assertFalse(env1.containsKey("ASOFT_SHIM_FEATURE_GUARD"));
        assertFalse(env1.containsKey("ASOFT_SHIM_CACHE_SYNC"));
        assertFalse(env1.containsKey("ASOFT_SHIM_SUBMIT_THROTTLE"));

        // Run 2: only featureGuard ON + trace/O_SYNC
        CompatConfig.Config r2 = CompatConfig.Config.issue92TestRun2FeatureGuardOnly();
        CompatConfig.enforceRequired(r2, true);
        Map<String, String> env2 = CompatConfig.envAdditions(true, false, r2, nativeLib, links, run, null);
        assertEquals("1", env2.get("ASOFT_SHIM_FEATURE_GUARD"));
        assertFalse(env2.containsKey("ASOFT_SHIM_MULTI_VMA_BOUNCE"));
        assertTrue(env2.containsKey("ASOFT_KGSL_TRACE_FILE"));

        // Run 3: only multiVmaBounce ON + trace/O_SYNC
        CompatConfig.Config r3 = CompatConfig.Config.issue92TestRun3MultiVmaOnly();
        CompatConfig.enforceRequired(r3, true);
        Map<String, String> env3 = CompatConfig.envAdditions(true, false, r3, nativeLib, links, run, null);
        assertEquals("1", env3.get("ASOFT_SHIM_MULTI_VMA_BOUNCE"));
        assertFalse(env3.containsKey("ASOFT_SHIM_FEATURE_GUARD"));
        assertTrue(env3.containsKey("ASOFT_KGSL_TRACE_FILE"));

        // Vanilla fallback in dev mode bypasses everything (true stock 0.1.7)
        CompatConfig.Config van = CompatConfig.Config.safeDefaults();
        van.devUnlockGuards = true;
        van.vanillaFallback = true;
        CompatConfig.enforceRequired(van, true);
        assertTrue(van.vanillaFallback);
        assertTrue(CompatConfig.envAdditions(true, false, van, nativeLib, links, run, null).isEmpty());

        // keepCrashLogs safety setting defaults ON, stays ON in Issue #92 presets, forced OFF only when disableAllLogging=true
        assertTrue(CompatConfig.Config.safeDefaults().keepCrashLogs);
        assertTrue(r1.keepCrashLogs);
        assertTrue(r2.keepCrashLogs);
        assertTrue(r3.keepCrashLogs);
        assertTrue(CompatConfig.describe(r2, true).contains("keepLogs=on"));
        CompatConfig.Config noLogs = CompatConfig.Config.safeDefaults();
        noLogs.disableAllLogging = true;
        CompatConfig.enforceRequired(noLogs, true);
        assertFalse(noLogs.keepCrashLogs);

        // Stock 0.1.7 Dev preset disables ICD wrapper and LD_PRELOAD completely
        CompatConfig.Config stock017 = CompatConfig.Config.issue92Stock017();
        CompatConfig.enforceRequired(stock017, true);
        assertTrue(stock017.devUnlockGuards);
        assertTrue(stock017.vanillaFallback);
        assertFalse(CompatConfig.shouldUseIcdShim(true, false, stock017));
        assertTrue(CompatConfig.envAdditions(true, false, stock017, nativeLib, links, run, null).isEmpty());
    }

    @Test
    public void exitDevModeRestoresAllOptionsAndLocksRequiredGuards() {
        CompatConfig.Config affected = CompatConfig.Config.exitDevMode(true);
        assertFalse(affected.devUnlockGuards);
        assertFalse(affected.vanillaFallback);
        assertFalse(affected.kgslTrace);
        assertFalse(affected.syncLogging);
        assertFalse(affected.lazySurfacesOff);
        assertFalse(affected.allHostBounce);
        assertFalse(affected.importThreadAlways);
        assertFalse(affected.tuDebugSafe);
        assertFalse(affected.verboseEngineLogs);
        assertFalse(affected.disableAllLogging);
        assertTrue(affected.keepCrashLogs);
        // All 4 Issue #92 guards strictly enforced ON
        assertTrue(affected.multiVmaBounce);
        assertTrue(affected.kgslCacheSync);
        assertTrue(affected.featureGuard);
        assertTrue(affected.submitThrottle);

        CompatConfig.Config unaffected = CompatConfig.Config.exitDevMode(false);
        assertFalse(unaffected.devUnlockGuards);
        assertFalse(unaffected.vanillaFallback);
        assertFalse(unaffected.multiVmaBounce);
        assertFalse(unaffected.kgslCacheSync);
        assertFalse(unaffected.featureGuard);
        assertFalse(unaffected.submitThrottle);
        assertFalse(unaffected.kgslTrace);
        assertFalse(unaffected.syncLogging);
        assertFalse(unaffected.lazySurfacesOff);
        assertFalse(unaffected.allHostBounce);
        assertFalse(unaffected.importThreadAlways);
        assertFalse(unaffected.tuDebugSafe);
        assertFalse(unaffected.verboseEngineLogs);
        assertFalse(unaffected.disableAllLogging);
        assertTrue(unaffected.keepCrashLogs);
    }

    @Test
    public void enforceRequiredHandlesNullConfigSafely() {
        CompatConfig.Config safe = CompatConfig.enforceRequired(null, true);
        assertFalse(safe.devUnlockGuards);
        assertFalse(safe.vanillaFallback);
        assertTrue(safe.multiVmaBounce);
        assertTrue(safe.kgslCacheSync);
        assertTrue(safe.featureGuard);
        assertTrue(safe.submitThrottle);
        assertTrue(safe.keepCrashLogs);
    }

    @Test
    public void describeAndSummaryAccuratelyReportAllGuardCombinations() {
        // 1. All 4 guards ON
        CompatConfig.Config allFour = CompatConfig.Config.recommendedForKnownKgslBug();
        Map<String, String> envAllFour = CompatConfig.envAdditions(
                true, false, allFour, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);
        String dAllFour = CompatConfig.describe(allFour, true, envAllFour);
        assertFalse(dAllFour.contains("vanilla fallback"));
        assertTrue(dAllFour.contains("guards=4/4 (bounce=1 sync=1 guard=1 throttle=1)"));
        assertTrue(dAllFour.contains("multiVmaBounce=on"));
        assertTrue(dAllFour.contains("kgslCacheSync=on"));
        assertTrue(dAllFour.contains("featureGuard=on"));
        assertTrue(dAllFour.contains("submitThrottle=on"));
        assertTrue(CompatConfig.summary(allFour).contains("4/4 guards"));

        // 2. All 4 guards OFF + Vanilla Fallback (true 0/4 with zero shims)
        CompatConfig.Config stock = CompatConfig.Config.issue92Stock017();
        Map<String, String> envStock = CompatConfig.envAdditions(
                true, false, stock, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);
        String dStock = CompatConfig.describe(stock, false, envStock);
        assertTrue(dStock.contains("vanilla fallback (all shims/overrides disabled)"));
        assertTrue(dStock.contains("guards=0/4 (bounce=0 sync=0 guard=0 throttle=0)"));
        assertTrue(dStock.contains("devUnlock=on"));

        // 3. All 4 guards OFF + KGSL trace/O_SYNC ON (Run 1 — shims active, NOT vanilla fallback)
        CompatConfig.Config run1 = CompatConfig.Config.issue92TestRun1AllOff();
        Map<String, String> envRun1 = CompatConfig.envAdditions(
                true, false, run1, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);
        String dRun1 = CompatConfig.describe(run1, true, envRun1);
        assertFalse(dRun1.contains("vanilla fallback"));
        assertTrue(dRun1.contains("guards=0/4 (bounce=0 sync=0 guard=0 throttle=0)"));
        assertTrue(dRun1.contains("kgslTrace=on"));
        assertTrue(dRun1.contains("syncLog=on"));

        // 4. guard=0 with bounce/sync/throttle ON (3/4 partial)
        CompatConfig.Config guardOffThreeOn = CompatConfig.Config.recommendedForKnownKgslBug();
        guardOffThreeOn.devUnlockGuards = true;
        guardOffThreeOn.featureGuard = false;
        guardOffThreeOn.kgslTrace = true;
        guardOffThreeOn.syncLogging = true;
        Map<String, String> envGuardOff = CompatConfig.envAdditions(
                true, false, guardOffThreeOn, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);
        String dGuardOff = CompatConfig.describe(guardOffThreeOn, true, envGuardOff);
        assertFalse(dGuardOff.contains("vanilla fallback"));
        assertTrue(dGuardOff.contains("guards=3/4 (bounce=1 sync=1 guard=0 throttle=1)"));
        assertTrue(dGuardOff.contains("multiVmaBounce=on"));
        assertTrue(dGuardOff.contains("kgslCacheSync=on"));
        assertTrue(dGuardOff.contains("featureGuard=off"));
        assertTrue(dGuardOff.contains("submitThrottle=on"));
        assertTrue(CompatConfig.summary(guardOffThreeOn).contains("guards=3/4 (bounce=1 sync=1 guard=0 throttle=1)"));

        // 5. guard=1 with other 3 OFF (1/4 partial — Run 2 isolation test)
        CompatConfig.Config guardOnly = CompatConfig.Config.issue92TestRun2FeatureGuardOnly();
        Map<String, String> envGuardOnly = CompatConfig.envAdditions(
                true, false, guardOnly, NATIVE_DIR, LINKS_DIR, RUN_DIR, NO_OVERRIDES);
        String dGuardOnly = CompatConfig.describe(guardOnly, true, envGuardOnly);
        assertFalse(dGuardOnly.contains("vanilla fallback"));
        assertTrue(dGuardOnly.contains("guards=1/4 (bounce=0 sync=0 guard=1 throttle=0)"));
        assertTrue(dGuardOnly.contains("multiVmaBounce=off"));
        assertTrue(dGuardOnly.contains("kgslCacheSync=off"));
        assertTrue(dGuardOnly.contains("featureGuard=on"));
        assertTrue(dGuardOnly.contains("submitThrottle=off"));
        assertTrue(CompatConfig.summary(guardOnly).contains("guards=1/4 (bounce=0 sync=0 guard=1 throttle=0)"));

        // 6. vanillaFallback=true overridden by env (e.g. ios26.txt) MUST NOT claim vanilla fallback
        CompatConfig.Config overriddenVanilla = CompatConfig.Config.issue92Stock017();
        Map<String, String> overriddenEnv = new HashMap<>();
        overriddenEnv.put("ASOFT_SHIM_MULTI_VMA_BOUNCE", "1");
        overriddenEnv.put("ASOFT_SHIM_CACHE_SYNC", "1");
        overriddenEnv.put("ASOFT_SHIM_FEATURE_GUARD", "0");
        overriddenEnv.put("ASOFT_SHIM_SUBMIT_THROTTLE", "1");
        overriddenEnv.put("ASOFT_REAL_TURNIP_PATH", "/app/files/lib/libvulkan_freedreno.so");
        String dOverridden = CompatConfig.describe(overriddenVanilla, true, overriddenEnv);
        assertFalse(dOverridden.contains("vanilla fallback"));
        assertTrue(dOverridden.contains("guards=3/4 (bounce=1 sync=1 guard=0 throttle=1)"));
        assertTrue(dOverridden.contains("featureGuard=off"));
        assertTrue(dOverridden.contains("multiVmaBounce=on"));
    }
}
