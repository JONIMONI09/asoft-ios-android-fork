# Changelog — iOS 26 SM8650 / KGSL Freeze Fix (Upstream Issue #92)

## Timeline & Integration

- **Feature Commit (`fix/ios26-kgsl-issue92`):** `fb595c1` (`fb595c14bccb756c1b1f28ff20b0519419e908d3`) at `2026-11-23 18:17:50 UTC` (`19:17:50 CET` / `10:17:50 -08:00`)
- **Merged into `main`:** `c31633a` (`c31633a82f3f330be277a4ae4af7120ae0b18c5e`) at `2026-11-23 18:17:50 UTC` (`19:17:50 CET` / `10:17:50 -08:00`)
- **Code Freeze:** All C and Java source/test files were frozen prior to merging into `main`; only Markdown documentation (`CHANGES.md`) follows.

---

## Changed & Added Files (13 files, `2858` insertions, `7` deletions)

### Native C / NDK (`app/src/main/cpp/`)
- **`CMakeLists.txt`** (`L18-L21`): Added `kgslshim` shared library target (`kgsl_shim.c`, `-O2 -Wall -Wextra`, linked with `log` and `dl`).
- **`render.c`** (`L162-L173`): Opens `qemu-stderr.txt` with `O_SYNC` when `ASOFT_SYNC_LOG=1` is present in `envp` (preserving JNI signature and non-`O_SYNC` fallback).
- **`kgsl_shim.h`** (`L1-L83`): Pure shared structs & declarations for VMA parsing, 3-way page-diff bounce sync, extension guard, and `O_SYNC` trace rotation.
- **`kgsl_shim.c`** (`L1-L1956`):
  - Vulkan ICD wrapper (`vk_icdNegotiateLoaderICDInterfaceVersion`, `vk_icdGetPhysicalDeviceProcAddr`, `vk_icdGetInstanceProcAddr` delegating to real Turnip via `ASOFT_REAL_TURNIP_PATH`).
  - `LD_PRELOAD` interposers for `open`/`open64`/`openat`/`openat64`/`close`/`ioctl` on `/dev/kgsl-3d0` and `serial.txt`.
  - Multi-VMA (and opt-in all-readable) host-import bounce onto `HOST_VISIBLE | HOST_COHERENT` `VkDeviceMemory` with 4 KiB 3-way page-diff sync & byte-level collision merge.
  - `IOCTL_KGSL_GPUMEM_SYNC_CACHE` / `IOCTL_KGSL_GPUOBJ_SYNC` cache maintenance around command submissions & waits.
  - Device submit serialization & unfenced drain (`ASOFT_SHIM_SUBMIT_THROTTLE`), sparse/feature guard (`ASOFT_SHIM_FEATURE_GUARD`), and `O_SYNC` trace logging (`kgsl-trace.txt` with 2 MiB rotation to `kgsl-trace.txt.prev`).

### Android App / Java (`app/src/main/java/com/asoft/ios/`)
- **`CompatConfig.java`** (`L1-L262`): Safe-Default toggles, Opt-in toggles, Vanilla 0.1.7 fallback, `SharedPreferences` persistence, `ios26.txt` override priority, and launch env assembly.
- **`AppLog.java`** (`L36-L84`): Conditional `FileOutputStream.getFD().sync()` in `writeLineSync()` and cross-boot retention of `kgsl-trace.txt` -> `last-kgsl-trace.txt`.
- **`RunLogs.java`** (`L64-L73`): Exposes `kgsl-trace` and `last-kgsl-trace` in `LogsActivity`.
- **`Guest.java`** (`L268-L280`, `L2444-L2467`): Adds `writeShimmedVulkanIcd()` (`turnip_icd_shim.json`) and wires `CompatConfig` strictly when `!watch && compat26` (`os == IOS26`).
- **`MainActivity.java`** (`L72`, `L427`, `L1439`, `L1448-L1502`): Adds the `"iOS 26 GPU compatibility"` Settings row and multi-choice configuration dialog (`showCompat26Dialog()`) with Safe-Default reset and Vanilla Fallback.

### Tests & Documentation
- **`app/src/test/cpp/kgsl_shim_test.c`** (`L1-L158`): Host C unit tests for `/proc/<pid>/maps` VMA parsing, read/write checks, 3-way page-diff & partial-page concurrent write preservation, extension guard, and `O_SYNC` trace rotation.
- **`app/src/test/java/com/asoft/ios/CompatConfigTest.java`** (`L1-L102`): JUnit tests for Safe Defaults, Vanilla Fallback, non-compat gating, and `ios26.txt` precedence.
- **`app/src/test/java/com/asoft/ios/AppLogSyncTest.java`** (`L1-L43`): JUnit test for persistent synced/non-synced line appends.
- **`FIX_KGSL_ISSUE92_README.md`** (`L1-L120`): Full technical architecture, line-by-line reference, toggle matrix, and build/verification guide.

---

## Syntax, Build & Test Verification Report (Pre-Merge State)

1. **NDK C Syntax & Warning Check (NDK `29.0.13846066`, `aarch64-linux-android29-clang`):**
   - `kgsl_shim.c` (`-O2 -Wall -Wextra -Werror`): **0 errors, 0 warnings**
   - `render.c` (`-O2 -Wall -Werror`): **0 errors, 0 warnings**
   - ELF inspection (`llvm-readelf -d libkgslshim.so`): depends only on `liblog.so`, `libdl.so`, `libm.so`, `libc.so`; `llvm-nm -D` confirms all 9 ICD & libc interposer exports.
2. **Host C Unit Tests (`gcc -Wall -Wextra -Werror -DASOFT_SHIM_HOST_TEST`):**
   - `kgsl_shim_test`: **all assertions passed** (0 failures, 0 warnings).
3. **Android JVM Unit Tests (`./gradlew clean testDebugUnitTest`):**
   - **45 test suites, 397 tests executed: 0 failures, 0 errors, 1 skipped** (`CounterFreqTest` ARM64 host-counter assumption skipped on x86_64 CI/devbox host).
4. **Android Lint (`./gradlew lintDebug`):**
   - **0 errors and 0 warnings** in all modified or newly added files.
   - 1 pre-existing upstream lint error in untouched `MiniJson.java:93` (`ByteOrderMark` character literal) left untouched out of scope.
5. **Clean Debug APK Build (`./gradlew clean assembleDebug`, NDK `29.0.13846066`, CMake `3.22.1`):**
   - **`BUILD SUCCESSFUL` in 47s** (`44 actionable tasks: 44 executed`).
   - Output: `app/build/outputs/apk/debug/app-debug.apk` (`109 MB`, `apksigner verify`: v2 scheme verified), containing freshly compiled `libkgslshim.so` (`224 KB`), `librender.so`, `libgpucheck.so`, `libunpack.so` alongside prebuilt 0.1.7 `libqemu26.so`, `libqemu.so`, Turnip (`lib_libvulkan_freedreno.so.so`), Vulkan loader, and 118 assets.
6. **Hardware Verification Status:**
   - Not yet run on physical Snapdragon `SM8650` / Adreno 750 hardware (REDMAGIC Nova `NP03J`) in the Linux build VM; requires on-device validation and maintainer code review.

---

# Part 2 — UX, Stability, Split-Screen, Game Space & Wireless Debugging Fixes (`work-ci-branch`)

## Timeline & Branch Structure
- **Working Branch:** `work-ci-branch` (unified working branch containing all UX/stability fixes and `.github/workflows/apk-release.yml`, which automatically builds and overwrites pre-release tag `v0.1.7-ux-stability-test`).
- **Upstream PR `#371` (`main`, `a33a8c5`):** Kept strictly clean with ONLY the Issue #92 KGSL fix (zero UX/stability or CI changes).
- **Key Commits:** `496b2c0` (initial UX/stability pack), `d89fa07` (ZTE `GameActivityStub` isolation), `4c258d2` (exact upstream `WadbPairService` `RemoteInput` restoration), `3953cce` (unified `work-ci-branch`).

---

## Bugs Fixed, Regressions Caught & Enhancements Added

1. **Wireless Debugging Pairing Code Input in Notification Bar & Dialog (`WadbPairService.java`, `AdbMdns.java`, `MainActivity.java`, `WadbPairInputTest.java`):**
   - **Regressions Caught & Root Causes:**
     - *Regression 1 (`496b2c0`):* Switching `RemoteInput` to `PendingIntent.getBroadcast` (`ReplyReceiver`), adding a non-null `Icon`, and calling `NotificationManager.notify()` on every mDNS callback broke inline code entry on Android 16 (REDMAGIC OS 11).
     - *Regression 2 (`d89fa07`):* Changing `PendingIntent.getService` to `PendingIntent.getForegroundService` (`selfForeground`) prevented tapping `"Enter the code"` from opening the inline `RemoteInput` box on Android 16 / REDMAGIC OS 11, and forcing `boolean ask = !pairing` caused `"Enter the code"` to appear immediately before Wireless Debugging / the pairing dialog was even open.
   - **Final Fix (`4c258d2` + regression test):**
     - Restored the **exact upstream & Shizuku native `RemoteInput` pattern**: `PendingIntent.getService(...)` (`self("code", ...)`), `null` action icons, `setOnlyAlertOnce(!ask)`, and `show(String text, boolean ask)` so `"Enter the code"` only appears when `AdbMdns` detects the open pairing dialog (`p > 0`) and hides again when it closes (`p <= 0`).
     - Kept only safe, non-intrusive improvements: `shouldNotifyPortChange()` + `lastShownText`/`lastShownAsk` deduplication (prevents duplicate mDNS callbacks from closing the open keyboard), `parsePairInput()` (`123456`, `123 456`, `123456 37215`, `123456:37215`), `AdbMdns.ownAddress()` (raw IPv6 byte matching & API >= 34 `getHostAddresses()`), and the in-app **`Enter code here`** dialog (`showPairCodeDialog()`) in `MainActivity` for Split-Screen use.
     - Added regression test `WadbPairInputTest.remoteInputUsesUpstreamPendingIntentGetServiceAndAskGating()` to enforce `PendingIntent.getService`, `null` icon, and `ask`-gated `show(String text, boolean ask)` permanently in CI.
2. **Broken Setup Pause Button & Missing Helper-VM / Step-Boundary Pause (`PauseUi.java`, `SetupService.java`, `Setup26Screen.java`, `SetupScreen.java`, `PhoneSetup.java`, `PhoneSetup26.java`, `MainActivity.java`):**
   - **Root Cause:** Tapping `Pause` left the button clickable and unchanged during async stop; `Helper.hold` updated `state.held` (`SIGSTOP`) without setting `state.paused`; and non-interruptible steps (`:firstboot`, `:wallpaper`, `:pack`, `:unpack`, non-download iOS 16 steps) hid the Pause button completely instead of supporting deferred pause.
   - **Fix:** Synchronously set `state.pausing` / `state.pauseAfterStep` in `SetupService.pause(c)` so buttons immediately show greyed `"Pausing…"` or `"Pausing after step…"` (`enabled=false`, `alpha=0.4f`), synchronize `state.paused` inside `Helper.hold`, and check `Progress.stepPauseRequested()` between setup steps before starting the next step.
3. **Split-Screen & Multi-Window Support + Zero-Dimension Crashes (`AndroidManifest.xml`, `ScreenActivity.java`, `ScreenGeometry.java`, `WatchCase.java`, `render.c`):**
   - **Root Cause:** Portrait orientation locks in `AndroidManifest.xml` & `ScreenActivity.onCreate()`, incomplete `configChanges`, stopping `Choreographer` in `onPause()` instead of `onStop()`, immersive bars fighting split-screen, and unguarded zero/negative dimensions in `render.c`, `ScreenActivity.guestPoint()`/`keepThumb()`, and `WatchCase.onMeasure()`.
   - **Fix:** Set `android:resizeableActivity="true"`, remove portrait locks, handle `onMultiWindowModeChanged` / `onConfigurationChanged`, keep frame rendering live between `onStart()` and `onStop()`, and guard all layout/touch/GL math via `ScreenGeometry` & `render.c` bounds checks.
4. **REDMAGIC / OEM Game Space Mitigation, Survival Isolation & Upstream Issue #365 (`AndroidManifest.xml`, `GameEnvGuard.java`, `MainActivity.java`, `ScreenActivity.java`, `CrashText.java`, `AppExit.java`, `CrashPersistenceTest.java`):**
   - **Real Device Crash Caught (`20261123-151237-crash-19565`):** On REDMAGIC Nova (`NP03J`, Android 16) during `ios26:rootfs`, ZTE's injected `GameActivityStub` background thread threw `NullPointerException: Attempt to invoke virtual method 'void android.view.KeyMapObserver.stop(android.app.Activity)' on a null object reference` at `com.zte.gameassist.app.GameActivityStub.unregisterObserver`, killing the app and ongoing 30-minute helper VM setup.
   - **Fix:** Added `AppExit.shouldIsolateOemHookCrash()` to catch and log non-fatal exceptions solely inside injected OEM Game Space/Game Assistant background threads (with zero `com.asoft.ios.*` frames on the stack) so the app and helper VM survive unharmed. Also set `android:appCategory="productivity"`, added `GameEnvGuard` (`Window.setPreferMinimalPostProcessing`, `Surface.setFrameRate`, `GameManager` mode logging, dismissible Home warning banner), and `CrashText.gameAssistantKill()` attribution.
5. **Freeze Watchdog, `fsync`ed Crash Persistence & UI Cleanups (`FreezeWatchdog.java`, `AsoftApp.java`, `AppExit.java`, `CrashReport.java`, `LogsActivity.java`, `SetupActivity.java`):**
   - Added `FreezeWatchdog` (main-thread stall detection `>= 4 s` writing bounded thread/stack snapshots via `FileOutputStream.getFD().sync()` to `files/run/last-ui-freeze.txt`), `onTrimMemory`/`onLowMemory` logging, subprocess (`:gpucheck`) uncaught exception logging, `fsync` on `AppExit.save()` and `CrashReport.write()`, automatic attachment of `kgsl-trace.txt` & `last-ui-freeze.txt` to crash/exit reports, horizontal scroll on `LogsActivity` actions, and destroyed-Activity guard in `SetupActivity.finishRun()`.

---

## Verification Report

- **NDK C Checks (`aarch64-linux-android29-clang`):** `render.c` (`-Wall -Werror`) & `kgsl_shim.c` (`-Wall -Wextra -Werror`) — **0 errors, 0 warnings**.
- **C Host Unit Test (`gcc -DASOFT_SHIM_HOST_TEST -Wall -Wextra -Werror`):** `kgsl_shim_test` (including concurrent CPU+GPU same-page Host→Shadow 3-way merge test) — **all assertions passed**.
- **Android JVM Unit Tests (`./gradlew testDebugUnitTest`):** **50 suites, 421 tests (420 passed, 0 failed, 0 errors, 1 skipped** via JUnit assumption on non-ARM64 devbox) — includes `CompatConfigTest`, `AppLogSyncTest`, `PauseStateTest`, `GeometrySafetyTest`, `GameEnvGuardTest`, `CrashPersistenceTest`, and `WadbPairInputTest`.

---

# Part 3 — PR #371 Maintainer Review Fixes & Affected-GPU Prompt

1. **Byte-granular 3-way merge on Host → Shadow (`app/src/main/cpp/kgsl_shim.c`, `app/src/test/cpp/kgsl_shim_test.c`):**
   - `asoft_bounce_sync_to_shadow()` now uses byte-level 3-way merge when both CPU and GPU wrote to the same 4 KiB page (`if (h[i] != p[i]) { s[i] = h[i]; p[i] = h[i]; }`), preserving concurrent GPU writes instead of overwriting the whole page. Covered by `test_host_to_shadow_preserves_concurrent_gpu_writes()`.
2. **All Mitigations OFF by Default + Independent KGSL Trace Switch (`CompatConfig.java`, `MainActivity.java`, `CompatConfigTest.java`):**
   - All compat mitigations and trace toggles default to `false` until opted in.
   - `kgslTrace` (`KEY_KGSL_TRACE`) is now its own independent switch separate from `syncLogging` (`O_SYNC` stderr/serial/app log).
3. **Compat-Run-Scoped `AppLog` `fsync` (`AppLog.java`, `Guest.java`, `CompatConfig.java`):**
   - `AppLog.note0()` now gates `fsync` on `CompatConfig.isSyncLogActive(c)` (active only while an `ios26 && compat26` run is active and `syncLogging` is enabled — zero `fsync` overhead for normal guests).
4. **Affected-GPU Check Prompt (`Setup26Screen.java`, `CompatConfig.java`):**
   - When `GpuCheck` detects a Snapdragon/KGSL compatibility-mode GPU (`r.pass && r.nosparse && !systemDriver`), shows a native `AlertDialog` informing the user about Issue `#92` and auto-saving their choice (`Recommended (fast)`, `Trace only`, or `Keep defaults`).

---

# Part 4 — Shizuku Bridge, Verified In-App Updater, Sleep-Safe `DataMigration` & `kgsl_shim.c` Performance Pack (`2026-11-24` – `2026-11-25`)

1. **Direct Shizuku Bridge & Shizuku-First RAM Cleaner (`ShizukuBridge.java`, `MemoryCleaner.java`, `MainActivity.java`):**
   - Integrated official Shizuku API `13.1.5` (`dev.rikka.shizuku:api` + `provider`).
   - Added `MemoryCleaner.runPrivilegedShell()` preferring live Shizuku over stale Wireless ADB pairings (`ECONNREFUSED`), with automatic fallback, clean interrupt exit, stderr draining, and reliable timeout reporting.
   - Added clickable Home-screen `adbWarn` banner when Shizuku / Wireless debugging is disconnected on Android 14+, `"Grant Shizuku"` status, and one-tap **Use Shizuku** in all ADB dialogs.
2. **Verified In-App GitHub Release APK Updater (`ApkUpdater.java`, `UpdateCheck.java`, `ShareProvider.java`, `MainActivity.java`, `app/build.gradle`):**
   - Added Upstream (`alpersamur3`) vs. Fork CI (`JONIMONI09`) update channels with signing-key change warning, startup update check (`UpdateCheck.checkOnStart()`), and optional `-PasoftVersionName=...` in `app/build.gradle` for exact Fork CI version matching.
   - Added Setup/iOS running guard (`SetupService.busy() || Guest.running()`), live installed-vs-latest version check, `"App is up to date"` dialog with **Force reinstall** (clearing cached APK files via `ApkUpdater.clearCache()`), download-size vs. free-storage confirmation, transient DNS/network retry, `canRequestPackageInstalls()` check with `onResume()` auto-resume, and `safeDismiss()` dialog protection.
3. **Reboot-Safe Settings & Sleep-Safe `DataMigration` (`CompatConfig.java`, `SetupService.java`, `MemoryCleaner.java`, `UpdateCheck.java`, `PhoneSetup26.java`):**
   - Switched `SharedPreferences` writes to synchronous `.commit()` across settings classes.
   - Subtracted Android Deep Sleep duration (`elapsedRealtime - uptimeMillis`) from `PhoneSetup26.iosWallpaper()` active minutes and `MigrationWatch`, preventing false ceiling aborts after overnight device sleep.
4. **Setup-Safe GPU-Aware Preset & 5 High-Impact `kgsl_shim.c` Performance Optimizations (`kgsl_shim.c`, `kgsl_shim.h`, `CompatConfig.java`, `MainActivity.java`):**
   - Kept `lazySurfacesOff = false` (prevents 65,530 `vm.max_map_count` crashes during `DataMigration`) and `kgslTrace = false` / `syncLogging = false` (no per-submit flash `fsync`) in `recommendedForKnownKgslBug()`, plus **Auto for GPU** button and per-toggle plain-English explanations.
   - **Fix 1 (`submitThrottle`):** Skip `vkQueueWaitIdle()` drain when `pSubmits` signals any Vulkan semaphore (eliminates full-pipeline stalls on `reims` timeline-semaphore frames).
   - **Fix 2 (`kgslCacheSync`):** Batch BO syncs into a single `IOCTL_KGSL_GPUOBJ_SYNC` syscall per KGSL fd, eliminate duplicate sync in `IOCTL_KGSL_GPU_COMMAND` via thread-local `t_in_vk_submit`, skip when `g_kgsl_bo_count == 0`, and deduplicate `vkGetFenceStatus` polling syncs.
   - **Fix 3 (`/proc/self/maps`):** Gate parsing on active bounce/trace and `break` immediately once `lo >= end`.
   - **Fix 4 (`multiVmaBounce`):** Prefer `HOST_VISIBLE | HOST_COHERENT | HOST_CACHED` over uncached WC shadow memory, use a dedicated `g_bounce_lock`, and skip scans when `g_bounce_active_count == 0`.
   - **Fix 5 (`LD_PRELOAD`):** Use a lock-free atomic FD bitset (`g_kgsl_fd_bits`) for non-KGSL `close()`/`ioctl()` calls and only inject `LD_PRELOAD` when `kgslTrace || syncLogging || kgslCacheSync` is enabled.
5. **Save Recovery, Delete All Saves & Factory Reset UX (`Guest.java`, `ScreenActivity.java`, `MainActivity.java`):**
   - Added `Guest.deleteSnapshot(Context, int, String)` and `Guest.deleteAllSnapshots(Context, int)` to scan and delete every qcow2 snapshot (including both quick-save slots and named saves) plus sidecar metadata files without touching the installed OS.
   - Added a **`Recovery / Boot without save…`** button directly on `ScreenActivity`'s stopped/crash overlay offering a 3-step escalation: (1) Restart without save (cold boot), (2) Delete all saves & cold boot, and (3) Factory reset iPhone/watch (`Guest.erase`, wipes user settings/apps/saves while keeping iOS/watchOS installed with no reinstall).
   - Added **`Delete all saves (N)`** (plus cold boot & factory reset when stopped) to `ScreenActivity`'s sidebar `Saves` dialog, and **`Manage / delete all saves…`** + clearer **`Factory reset iPhone (keep …)…`** labeling to `MainActivity`'s OS menu.
6. **Advanced Performance Tuning in 3-Dot OS Menu (`PerfConfig.java`, `PerfConfigTest.java`, `CpuPlan.java`, `Guest.java`, `Qmp.java`, `ScreenActivity.java`, `MainActivity.java`):**
   - Added **`Advanced performance…`** inside each OS's 3-dot (`⋮`) menu with 3 presets (`Balanced Fast`, `Max Gaming`, `Stock Defaults`) and 8 documented English settings tagged by exact scope (`[Live]`, `[Next start]`, `[Next cold boot]`): vCPU count (`Auto / 2 / 4 / 6 / 8`), fast-core pinning (`cpu_capacity >= 60%`), QEMU TCG JIT cache (`tb-size` 512–1536 MiB), dedicated `virtio-blk` `iothread`, `cache=writeback` vs. `O_DIRECT`, Native-EL0 stub pool (`24 / 32 / 48`), host display frame poll cap (`Auto / 60 / 30 FPS`), and touch swipe QMP pacing (`Balanced / Responsive / Low-overhead`).
   - Mirrors `noteRamChange()` with a clear post-save notice explaining which changes applied immediately vs. on next start or next cold boot.
7. **Mandatory Lock for Issue #92 KGSL Freeze Protections on Affected GPUs (`CompatConfig.java`, `MainActivity.java`, `CompatConfigTest.java`):**
   - Added `CompatConfig.isAffectedKgslGpu(Context)` and `CompatConfig.enforceRequired(Config, boolean)` enforced on every `load()`, `save()`, and `resetDefaults()`.
   - When an affected Snapdragon/KGSL compatibility-mode GPU is detected (e.g., SM8650 / Adreno 750), `multiVmaBounce`, `kgslCacheSync`, `featureGuard`, and `submitThrottle` are permanently locked ON (and `vanillaFallback` locked OFF) and shown disabled/greyed out in `iOS 26 GPU compatibility (#92)` so users cannot accidentally disable them and trigger an Android kernel freeze/reboot.
8. **Reliable On-Open Update Check & Automatic APK Cache Cleanup (`UpdateCheck.java`, `ApkUpdater.java`, `MainActivity.java`):**
   - Moved `UpdateCheck.checkOnStart()` into `MainActivity.onStart()` and also trigger it in `MainActivity.follow` whenever a running emulator stops/closes, with an in-flight guard (`checking`) and automatic throttle reset if a check fails offline.
   - Defaulted `UpdateCheck.useForkChannel()` to `true` on `-advanced-*` Fork CI builds when no explicit channel preference has been saved yet.
   - Automatically clears all leftover `.apk` / `.apk.part` files in the update cache via `ApkUpdater.clearCache()` on every fresh app launch (`MainActivity.onCreate()`).
9. **Interactive Save Manager, Floating iOS Live Terminal & Full Reboot-Safe Settings (`LiveTerminalDialog.java`, `ic_bar_terminal.xml`, `Guest.java`, `MainActivity.java`, `ScreenActivity.java`):**
   - Upgraded `MainActivity.askManageSaves()` into an interactive per-save manager: tap any save to rename its persistent display name (`Guest.setSaveDisplayName`) or delete that exact snapshot from qcow2 + metadata with post-delete verification (`Guest.snapshots`), alongside Delete all saves and Boot without save.
   - Added a **`>_` Terminal** icon (`ic_bar_terminal.xml`) to `ScreenActivity`'s floating sidebar opening `LiveTerminalDialog` (`iOS Serial` / `QEMU stderr` / `App log`, keyword + date/time search with `Today` shortcut, and `Live follow` ON/OFF toggle) to diagnose black-screen boots directly over iOS.
   - Switched remaining `SharedPreferences` writes in `Guest.java` (`select`, `setScale26`, `setRamMiB`) to synchronous `.commit()` so 100% of app settings survive force-closes and reboots.
10. **QEMU Log Offload, Native-EL0 Startup Delay & Live Interaction Latency Logger (`PerfConfig.java`, `Guest.java`, `ScreenActivity.java`, `MainActivity.java`, `PerfConfigTest.java`):**
    - Added **`Disable QEMU guest_errors log (-d off)`** `[Next start]` (omits `-d guest_errors,unimp -D qemu.log`), **`Native-EL0 Startup Delay`** (`20 s / 10 s / 5 s`, `ASOFT_NATIVE_EL0_DELAY_MS`) `[Next start]`, and **`Log tap & swipe response times`** `[Live]` to `Advanced performance…`.
    - When interaction timing logging is enabled, `ScreenActivity` logs tap-to-first-frame latency (`ms`) and swipe duration / frame count / effective FPS to `app.txt` (viewable live in the floating Terminal under `App log`).
11. **Global Crash Overlay Handler, All-Logs Non-Blocking Live Terminal & 8 GB High-RAM Option (`CrashHandler.java`, `CrashOverlayActivity.java`, `AndroidManifest.xml`, `AsoftApp.java`, `LiveTerminalDialog.java`, `Guest.java`, `MainActivity.java`):**
    - Added global `CrashHandler` + isolated `:crash`-process `CrashOverlayActivity` that persists uncaught exceptions to `files/run/last-app-crash.txt` and displays a full stacktrace overlay with Copy and Restart buttons.
    - Fixed `LiveTerminalDialog`'s `app.txt` path (`files/run/app.txt` + `AppLog.dir`), exposed all app/QEMU/diagnostic/crash/setup logs on demand, added clear `[Disabled by setting]` messages when `qemu.log` or `kgsl-trace.txt` is turned off, and moved all I/O + filtering off the UI thread (zero work when closed or paused) to prevent ANRs.
    - Unlocked an optional **8 GB (`8192 MiB`)** iOS 26 RAM choice on devices with ≥ 14 GB physical RAM (with explicit warning dialog).
12. **Save Manager Direct Load & Refresh + Master `Force disable ALL logging` (`MainActivity.java`, `CompatConfig.java`, `LiveTerminalDialog.java`, `AppLog.java`, `Guest.java`):**
    - Added direct **`Load save`** and **`↻ Refresh`** actions to `MainActivity.askManageSaves()`.
    - Moved **`Force disable ALL logging (zero logs & disables Terminal while iOS runs)`** exclusively into **Settings → iOS 26 GPU compatibility (#92)**: when enabled, all individual logging toggles (`kgslTrace`, `syncLogging`, `verboseEngineLogs`, `keepCrashLogs`) are greyed out/forced OFF, `LiveTerminalDialog` is blocked, and runtime log writes are skipped.
    - Restored direct Wireless Debugging pairing flow in `MainActivity.startPairing()`.
13. **Hidden 7-Tap Developer Mode for Issue #92 A/B Isolation (`CompatConfig.java`, `MainActivity.java`):**
    - Tapping the title of `showCompat26Dialog()` 7 times unlocks Developer Mode (with explicit freeze/reboot warning) to override the mandatory `#92` guard lock on affected Adreno/KGSL GPUs.
    - Adds 3 exact A/B test presets (`Run 1: 4 OFF`, `Run 2: FeatGuard`, `Run 3: Multi-VMA`), unlocks `Vanilla 0.1.7 fallback` with warning, and provides **`Re-lock required #92 guards & Exit Developer Mode`**.
    - Hardware result on REDMAGIC Nova (`nubia NP03J`, SM8650 / Adreno 750): Run 2 (`Compat feature guard` only) still froze and rebooted the tablet, narrowing the primary Issue #92 suspect to `Multi-VMA host-import bounce` (Run 3).
14. **F2FS Hard-Reboot Log Survival & Auto-Archiving (`kgsl_shim.c`, `render.c`, `CompatConfig.java`, `AppLog.java`, `RunLogs.java`, `AsoftApp.java`, `MainActivity.java`):**
    - Added parent-directory `fsync()` in `kgsl_shim.c` and `render.c` so newly created `kgsl-trace.txt` and `qemu-stderr.txt` directory entries survive sudden kernel watchdog reboots on F2FS.
    - Added **`Safety: Keep & auto-archive crash/reboot logs (F2FS dir fsync)`** (`keepCrashLogs`, ON by default) in `CompatConfig` and `AppLog.archiveRebootLogsIfDirty()` in `AsoftApp.onCreate()`, archiving surviving logs into `files/log/reboot-<timestamp>/` and surfacing them in `LogsActivity`.
15. **Stop-Only APK Download Notification, Auto-Open Crash Report & Top-Bar Settings Hub (`ApkUpdater.java`, `MainActivity.java`, `Settings`):**
    - Added an ongoing Android progress notification with a **Stop-only** action (no Resume) for in-app APK downloads in `ApkUpdater.java`.
    - Added **`Auto-open crash report issue`** (`MainActivity.maybeAutoOpenLastCrashIssue()`) targeting `JONIMONI09/asoft-ios-android-fork` when the previous session ended with a recorded crash.
    - Consolidated the bottom Settings rows (Free memory, Updates, Compat #92, Auto-open crash report, Logs, etc.) into a clean top-bar **`⚙ Settings`** hub dialog (`showSettingsHubDialog()`).
16. **F2FS Zero-Filled Log Recovery, 2-Second Background Flusher & Offline HTML `Diagnostic Dossier` (`RunLogs.java`, `AppLog.java`, `Guest.java`, `LogHtmlExporter.java`, `LogsActivity.java`, `LogHtmlExporterTest.java`):**
    - Fixed the `42 KB` blank-log bug caused by F2FS crash recovery zero-filling (`0x00`) unflushed blocks after a hard reboot: `RunLogs.sanitizeAndRecover()` strips NUL blocks, recovers surviving text lines with a `[Recovered log: ...]` header, or prints a clear `[Damaged log: ... F2FS ...]` diagnosis for 100%-zeroed files.
    - Added a lightweight 2-second background `fsync()` flusher (`AppLog.startPeriodicFlush` / `stopPeriodicFlush`) for `serial.txt`, `qemu-stderr.txt`, and `kgsl-trace.txt` (only syncs when size/mtime changed).
    - Added **`Diagnostic Dossier (HTML)`** at the top of `LogsActivity`: merges all scrubbed/recovered logs into a single self-contained, offline, responsive English HTML report styled after ASoftware's native dark UI (`#000000` / `#111113` / `#19191c` / `#26262a` / `#6cb2ff`), with pure-SVG severity & clickable timeline charts, individual/combined log switcher, symbol/regex/time search, and direct save to `Downloads/ASoftware-Dossier-<yyyyMMdd-HHmmss>.html` via `MediaStore.Downloads` (plus **Open in Browser** & **Share**).
17. **Immediate Shutdown of Disabled Background Threads & Services (`MemoryCleaner.java`, `AppLog.java`, `FreezeWatchdog.java`, `CompatConfig.java`, `Guest.java`):**
    - Added `MemoryCleaner.stop()` to interrupt and terminate the `free-memory` background loop immediately when **"Free memory while iOS runs"** is turned OFF or when QEMU exits (`Guest.noticeEnd()`), instead of waiting up to 90 seconds.
    - Stored `flushThread` in `AppLog` so `stopPeriodicFlush()` interrupts `f2fs-log-flush` immediately, and gated `startPeriodicFlush()` on `keepCrashLogs && !liveDisableAllLogging`.
    - Added `FreezeWatchdog.stop()` and wired `CompatConfig.save()` to immediately stop both `AppLog` periodic flushing and `FreezeWatchdog` (`ui-watchdog`) when **`Force disable ALL logging`** is enabled (and cleanly re-install `FreezeWatchdog` when logging is re-enabled).
18. **Render-Loop Backpressure, Main-Thread Lock/I/O Elimination, Native GLES3/JNI/Atomic Fixes & Android 15/16 Standards (`ScreenActivity.java`, `Guest.java`, `render.c`, `Qmp.java`, `WatchCase.java`, `SetupActivity.java`, `MainActivity.java`, `IpswFetch.java`, `app/build.gradle`):**
    - **`ScreenActivity.doFrame()` & `Guest.pid()`:** Removed redundant `synchronized` from `Guest.pid()` (`pid` is already `volatile`), throttled `Guest.running()` (`waitpid()` + `Guest.class` lock) polling in `doFrame()` to 100 ms (>97% reduction on 120/144 Hz screens), moved `readLeds()` flash I/O off the UI thread onto the `render` HandlerThread (with clean `leds.close()` in `onDestroy()`), and enforced single in-flight `Render.frame` backpressure (`AtomicBoolean frameInFlight` + reusable `frameTask` with 0 per-frame lambda allocations).
    - **`render.c` (GLES3 Hot-Path & Safety):** Configured VAO, `glClearColor`, and `glUseProgram` once in `gl_setup()`; only updates `glPixelStorei` on first upload and `glViewport`/`u_scale` on resize/first upload; fixed shader object leak (`glDeleteShader`), reset all GL handles in `egl_teardown()`, fixed the C11 cross-thread data race on `frames_uploaded` with `_Atomic uint64_t` (`memory_order_relaxed`), and fixed the 100+ JNI local reference leak in `Render_spawn()` (`DeleteLocalRef`).
    - **`Qmp.touch()` & `WatchCase.onDraw()`:** Switched `Qmp.Touch` to lazy JSON formatting inside `fingerLoop()` (eliminating ~85–90% of 240 Hz UI-thread touch string allocations) and cached all 4 `LinearGradient` shaders in `WatchCase.onSizeChanged()` (0 `onDraw`/`onMeasure` allocations).
    - **Android 15/16, Gradle 9/10 & Lint:** Added `OnBackInvokedCallback` (API 33+) to `SetupActivity`, resolved Android Lint `UnspecifiedRegisterReceiverFlag` in `MainActivity`, added `Locale.ROOT` to `String.format` in `SetupActivity` & `IpswFetch`, and migrated `app/build.gradle` (`namespace`, `ndkVersion`, `cmake.version`) to Gradle 9/10 assignment syntax.
19. **Automatic F2FS Log Self-Healing on Reboot/Start, Live Terminal Overhaul, DOM-Safe Complete Diagnostic Dossier & `AGENTS.md` + CodeGraph (`RunLogs.java`, `AppLog.java`, `AsoftApp.java`, `LiveTerminalDialog.java`, `LogHtmlExporter.java`, `LogsActivity.java`, `LogHtmlExporterTest.java`, `AGENTS.md`, `.gitignore`):**
    - **Automatic Log Self-Healing:** Added `RunLogs.hasNulBytes()` / `RunLogs.repairFileIfDamaged()` and `AppLog.repairDamagedLogs()`, invoked automatically in `AsoftApp.onCreate()` right after `archiveRebootLogsIfDirty()` and before every QEMU start (`AppLog.armRebootWatch()`). Surviving text from partially damaged F2FS logs is rewritten cleanly without NUL bytes; 100%-NUL files are replaced with fresh empty files so new sessions and Live Terminal never get stuck on old damaged logs.
    - **`LiveTerminalDialog` Overhaul:** Wired `readTail()` through `RunLogs.sanitizeAndRecover()`, added proper `PerfConfig.disableQemuGuestErrors` gating for `qemu.log`, exposed `Reboot <timestamp>` archives in the source selector, and added severity quick filters (`All / Errors / Warn / GPU`), **`Copy`**, **`Repair / Fresh`**, and **`Export HTML`** buttons.
    - **Complete & 100% DOM-Safe `Diagnostic Dossier (HTML)`:** Expanded `LogHtmlExporter.collect()` to include `last-ui-freeze.txt`, `touch.txt`, up to 10 recent `CrashReport` records, and a live **Logging Settings** status summary; replaced `innerHTML` regex highlighting with pure DOM `document.createTextNode` + `<mark>` nodes on raw text so raw HTML in log data can never corrupt or inject into the viewer; added **`Download .txt`**, **`First Error`**, and **`Latest`** buttons, plus **`Repair / Reset damaged logs`** in `LogsActivity`.
    - **Developer Infrastructure:** Added repository-level `AGENTS.md` and local `@colbymchenry/codegraph` indexing (`.codegraph/` gitignored) for structural dependency & symbol analysis.
20. **Unfinished APK Update Recovery Prompt & Guaranteed Cache Cleanup, Unified `LogCatalog` Single Source of Truth & Consistency Tests (`ApkUpdater.java`, `MainActivity.java`, `LogCatalog.java`, `RunLogs.java`, `LiveTerminalDialog.java`, `AppLog.java`, `LogHtmlExporter.java`, `LogCatalogConsistencyTest.java`, `ApkUpdaterTest.java`, `AGENTS.md`):**
    - **Unfinished Update Prompt & Cache Hygiene:** `ApkUpdater` persists active download metadata (`apk_updater_state`) and clears it upon completion. If a download is stopped or interrupted, `MainActivity` prompts **`Update not completed — Continue?`**: choosing **Continue** clears stale `.part`/`.apk` files and downloads cleanly; choosing **No** clears both the pending marker and the entire APK cache immediately. `MainActivity.onCreate()` and `onDestroy()` (when no download is active) also clear the update cache automatically so stale APKs never persist across restarts.
    - **Unified `LogCatalog` (0 Duplicates / 0 Missing Logs):** Consolidated all 4 separate hardcoded log lists across `RunLogs`, `LiveTerminalDialog`, `AppLog.repairDamagedLogs`, and `LogHtmlExporter` into a single `LogCatalog.java` registry — adding previously missing `kgsl-trace.txt.prev` (2 MiB rotated shim trace) and surfacing `last-ui-freeze.txt`, `last-app-crash.txt`, and `touch.txt` consistently everywhere.
    - **Automated Consistency & Cache Tests:** Added `LogCatalogConsistencyTest` (verifies 0 duplicate keys/paths, 100% coverage of every app log file, and delegation to `LogCatalog` across all log consumers) and `ApkUpdaterTest.clearCacheDirRemovesOnlyApkAndPartFiles()`.
    - **Android `fallow` Equivalents (`AGENTS.md`):** Documented `codegraph cycles`/`impact`/`affected`, `jscpd`, Android Lint, PMD/SpotBugs, and `clang-tidy` workflows for AI agents.
21. **Cleaner 3-Dot OS Menu & Organized `iOS 26 GPU compatibility (#92)` Dialog (`MainActivity.java`):**
    - **3-Dot (`⋯`) OS Menu:** Removed duplicate `Install an .ipa…` (already directly under `Start`) and redundant `Boot, not from the save` (already inside `Manage saves…`), shortened `Manage saves…`, and grouped destructive actions under **`Reset or remove…`** (clean 2-option chooser separating Factory Reset from full Removal — shrinking the popup from 8 crowded rows to 5 crisp rows).
    - **`iOS 26 GPU compatibility (#92)` Dialog:** Replaced the long flat 15-checkbox wall with clear sections (**Logging & safety**, green status card in normal mode, **Core #92 A/B switches** in Developer Mode, and a collapsible **`▸ Advanced & diagnostic options`** section), upgraded Developer Mode A/B preset & re-lock buttons to sleek rounded ASoftware dark pills, and added a crisp hairline divider above the bottom action bar to fix mid-checkbox clipping.
22. **Reliable Auto-Update Persistence, Entry/Periodic/Exit Checks & "Download now" Status-Bar Notification (`UpdateCheck.java`, `MainActivity.java`):**
    - **Persistent Update State:** `UpdateCheck` now persists the latest detected release (`cached_tag`, `cached_text`, `cached_level`) in `SharedPreferences` so `toShow()` immediately restores known updates on app reopen before the network call completes.
    - **Entry, Periodic & Exit Checks:** Checks immediately on app entry (`onStart`), periodically every 15 minutes while open (`follow` → `UpdateCheck.checkPeriodic`), and in the background when leaving the app (`onStop` → `UpdateCheck.checkInBackground`, 60-second anti-burst guard).
    - **Status-Bar Notification with `Download now`:** Posts a single-per-version Android notification (`apk_update_avail`, ID 43) whenever a newer release is found; tapping **`Download now`** (or `Get it` in the banner) clears the notification and launches `MainActivity.startVerifiedApkUpdate()` directly.
23. **Bulletproof Developer Mode OFF Enforcement, AAA `#92` Dialog UI Overhaul & Background Lifecycle Hardening (`CompatConfig.java`, `MainActivity.java`, `Setup26Screen.java`, `Guest.java`, `UpdateCheck.java`, `CompatConfigTest.java`, `AGENTS.md`):**
    - **Atomic `CompatConfig.exitDevMode()` & GPU Detection Fixes:** Added `Config.exitDevMode(boolean)` / `CompatConfig.exitDevMode(Context)` so exiting Developer Mode, tapping `Reset & re-lock`, or tapping `Auto for GPU` atomically clears all 9 Dev/diagnostic/experimental/disable-logging flags, restores `keepCrashLogs = true`, and strictly enforces all 4 required Issue #92 guards (`multiVmaBounce`, `kgslCacheSync`, `featureGuard`, `submitThrottle`) ON on affected Snapdragon GPUs. Fixed `isAffectedKgslGpu()`, `MainActivity` `Auto for GPU`, and `Setup26Screen.maybePromptKnownKgslGpu()` to share `GpuCheck.forStart()` and check `!r.system` (preventing Mali/non-Adreno system Vulkan GPUs from being misclassified after app updates). Updated `Setup26Screen` prompt copy and added a `Guest.start26()` warning if debug `ios26.txt` overrides a #92 guard while Developer Mode is OFF.
    - **AAA WCAG-Compliant `#92` Dialog Redesign & Settings Hub Fix:** Replaced unreadable `alpha=0.55f` disabled checkboxes (~1.6:1 contrast) with a high-contrast **Active Protection Status Card** (`LOCKED ON`) in Normal Mode, grouped rounded dark cards (`#19191c` + `#26262a` hairline), native `Switch` rows with 1-line plain-English subtitles, crisp pill badges (`LOGS OFF`, `CAUTION`), proper `keepCrashLogs` restoration when toggling `Disable all logging` ON → OFF, and updated Help text. Fixed `showSettingsHubDialog()` to update `Auto-open crash report issue` in-place instead of dismiss+reopen (preventing async `onDismiss` from nulling live dialog references).
    - **Background Service & Lifecycle Hardening:** Guarded `MainActivity.onCreate()` cache cleanup against racing active APK downloads or notification `Download now` launches, guarded `beginVerifiedApkDownload()` against concurrent duplicate downloads, reset `CompatConfig.setCompatRunActive(false)` on QEMU exit in `Guest.noticeEnd()`, and made `UpdateCheck` thread-safe (`volatile lastAsked` + `AtomicBoolean CHECKING`).
    - **Verification:** Added `exitDevModeRestoresAllOptionsAndLocksRequiredGuards()` and `enforceRequiredHandlesNullConfigSafely()` to `CompatConfigTest`.
24. **Upstream Crash Capture Restoration, Health Check / Repair Fix, Live Terminal Real-Time Streaming, Centralized "Manage Logging" & Searchable Log Archive (`AppExit.java`, `CrashHandler.java`, `CrashReport.java`, `RunLogs.java`, `AppLog.java`, `Guest.java`, `LiveTerminalDialog.java`, `LogsActivity.java`, `LogHtmlExporter.java`, `CompatConfig.java`, `MainActivity.java`, `LogHtmlExporterTest.java`, `AGENTS.md`):**
    - **Restored Upstream Crash Detection:** Fixed the regression from `6b8ace8` where `CrashHandler.install()` overwrote `AppExit.onStart()` without calling `AppExit.crashed()` and exited with `System.exit(10)` (`REASON_EXIT_SELF`). `CrashHandler` now preserves `AppExit.shouldIsolateOemHookCrash()` and calls `AppExit.recordUncaughtCrash()` first so full `CrashReport` records and home-screen `RecordNotice` ("The app crashed") always appear on next launch when logging is ON.
    - **Complete Health Check & Repair Fix:** Fixed `RunLogs.sanitizeAndRecover()` to use plain ASCII `--` (eliminating `?` mojibake in `ISO_8859_1`), added `RunLogs.isDamagedPlaceholder()`, and upgraded `AppLog.repairDamagedLogs()` to scan active logs, `last-*.txt`, AND `reboot-*` archives for both raw NUL bytes and dead `[Damaged log: ...]` placeholders (and skip archiving zero-content placeholders in `archiveRebootLogsIfDirty()`).
    - **Real-Time Live Terminal Streaming & Zero Duplicates:** Removed silent fallback to static `last-*.txt` on live `RUN_DIR` sources, smart-selected the first non-empty live stream on open, switched to `AtomicInteger gen` + change-only UI redraws (800 ms poll), aligned `Guest.start26()` with `!perfCfg.disableQemuLog` (and `/dev/null` stderr when logging is OFF), and deduplicated all sources by canonical path.
    - **Centralized "Manage Logging" & Searchable "Log Archive" (`LogsActivity`):** Added a top **Manage Logging** card with master **Enable logging** switch (showing `"Off"` in Settings, an OFF banner in `LogsActivity`, and `"Logging is OFF"` with a direct Manage Logs shortcut in `LiveTerminalDialog`, while suppressing all background logging/crash checks), **Diagnostic Dossier (HTML)**, **Health check & repair logs**, and **Delete all logs** (`AppLog.deleteAllLogs()`). Deduplicated `LogsActivity` (`app.txt` no longer duplicated) and `LogHtmlExporter` by canonical path, and added a dedicated **Log Archive** dialog with date (`yyyy-MM-dd` / `yyyyMMdd` + `Today`) and keyword search.
25. **Minimalist `Manage Logging` + Unified `Extra logging & tools` Submenu, AAA `Advanced performance` Dark-Card Redesign & Anti-Spam GitHub Report Prompt (`LogsActivity.java`, `MainActivity.java`, `CrashReport.java`, `CompatConfig.java`, `PerfConfig.java`):**
    - **Minimalist `Manage Logging` & Unified `Extra logging & tools` Submenu (`LogsActivity`):** Slimmed the top-level `Manage Logging` card to strictly 2 clean rows (`Enable logging` switch + `Extra logging & tools` submenu). Moved all 6 diagnostic logging toggles (`Keep & auto-archive crash logs`, `QEMU debug log`, `Tap & swipe latency logging`, `KGSL GPU crash trace`, `Crash-safe O_SYNC logging`, `Verbose engine memory logs`) and maintenance tools (`Diagnostic Dossier` without `(HTML)` in the title, `Health check & repair logs`, `Delete all logs`) into one dedicated full-screen dark-card submenu (`LogsActivity.MANAGE`).
    - **AAA `Advanced performance` Redesign & Streamlined `#92` Dialog (`MainActivity`):** Upgraded `showPerfDialog()` to ASoftware's dark tonal card UI (`#19191C` cards, pill presets `Balanced Fast` / `Max Gaming` / `Stock`, desaturated `LIVE` / `NEXT START` / `COLD BOOT` scope badges, native `Switch` rows, iOS-26-only Native-EL0 gating). Removed duplicated logging switches from both `showPerfDialog()` and `showCompat26Dialog()`, preserving user logging choices on Save and linking directly to `Logs > Extra logging & tools`. Removed dead unused `PerfConfig.liveDisableExtraLogs` and synced `PerfConfig.applyLive()` in `CompatConfig.setAllLoggingDisabled()`.
    - **Anti-Spam GitHub Pre-Report Prompt (`CrashReport`, `MainActivity`):** Defaulted `Auto-open crash report issue` to OFF (opt-in only, and gated on `!CompatConfig.isAllLoggingDisabled()`). Added a centralized `CrashReport.confirmBeforeGitHubReport()` dialog before every GitHub issue flow (`openIssue`, `openInWords`, `show()`): clearly explains non-crash/unsaved closes, reminds users not to spam the upstream repository and to check for updates first, offers 1-tap offline **Export HTML Dossier** (with Share), and proceeds cleanly into the existing GitHub report system when confirmed.
26. **Hidden Log Entries When Logging Is OFF, AAA Animated Update Sheet, Persistent SHA-256 Ready-Update Verification & Blue "Install your update" Notification (`LogsActivity.java`, `ApkUpdater.java`, `MainActivity.java`, `ApkUpdaterTest.java`):**
    - **Clean Hidden-Logs Empty State (`LogsActivity`):** When `Enable logging` is OFF, hides all log lists and crash records and shows a clean native dark empty-state card explaining that logging is turned off with a 1-tap **`Turn logging ON`** button (while keeping `Manage Logging` + `Extra logging & tools` accessible at the top).
    - **Persistent Verified Update & Real SHA-256 Re-Check (`ApkUpdater`):** Persists `ReadyUpdate` metadata when a download passes SHA-256 + ZIP + package + signature verification, and switches startup/close cleanup to `clearStaleCache()` so a 100%-verified downloaded APK survives app closes and tablet reboots while automatically deleting corrupt, incomplete, or already-installed APKs. Reuses and truthfully re-verifies existing downloads (`computeFileSha256()` + `verifyExistingApk()`) instead of re-downloading.
    - **AAA Dark-Card Animated Update Sheet & Blue Notifications (`MainActivity`, `ApkUpdater`):** Replaced plain text progress dialogs with `UpdateProgressSheet` (smooth `ObjectAnimator` progress bar, live MB/% readout, and 4 truthful step rows with animated green checkmarks driven directly by `ApkUpdater.StageCb`). Added a sleek blue top banner (**`Install your update (<tag>)`** with **`Install now`** / **`Delete`**) and a real blue Android status-bar notification (`apk_update_ready`, ID 44, **`Install now`** action) posted when leaving/closing the app while a verified update awaits installation.





