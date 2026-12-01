# Repository Agent Guidelines (`asoft-ios-android-fork`)

## 1. Structural Code Intelligence & Static Analysis (`codegraph` + Android `fallow` Equivalents)
- **MANDATORY — Use CodeGraph FIRST** (`@colbymchenry/codegraph`) for EVERY bug investigation, symbol lookup, caller/callee trace, dependency mapping, and impact analysis before modifying Java or C/C++ files:
  - Keep the local index out of Git: `codegraph init --local-only` (`.codegraph/` is gitignored).
  - Always check index freshness with `codegraph status` and update after edits with `codegraph sync`.
  - Use `codegraph query <symbol>`, `codegraph callers <symbol>`, `codegraph callees <symbol>`, `codegraph impact <symbol>`, `codegraph affected <files>`, and `codegraph cycles` (must always report 0 circular imports).
  - Always verify exact line numbers and code directly in source files after querying the graph — never hallucinate symbols or APIs.
- **Android / Java / NDK C equivalents of `npm run fallow`:**
  - **Duplication / Copy-Paste:** `npx jscpd app/src/main/` (Java + C + Python token-based clone detection).
  - **Dead Code / Unused Resources & APIs:** `./gradlew lintDebug` (`UnusedResources`, `UnusedIds`, `NewApi`, `DrawAllocation`) and `javac -Xlint:all`.
  - **Deep Static Analysis (optional):** PMD / SpotBugs (Java bytecode) and `clang-tidy` / `cppcheck` (NDK C).

## 2. Branch & Fork Discipline
- **Work ONLY on `JONIMONI09/asoft-ios-android-fork`** (`advanced-stuff`, `main`, `work-ci-branch`).
- **NEVER push to or modify upstream PRs or upstream PR branches** (`alpersamur3/asoft-ios-android`) unless explicitly instructed.
- **NEVER commit `.github/` workflows or `.apk` artifacts** into `main` or `advanced-stuff`.
- Always sync `advanced-stuff` → `main` → `work-ci-branch` after verified commits.

## 3. Stability & Safety Rules
- **Issue #92 (`kgsl_shim.c`):** Do NOT modify `app/src/main/cpp/kgsl_shim.c` during ongoing hardware A/B isolation testing unless explicitly requested.
- **CompatConfig Guard Enforcement:** Always route Developer Mode exit, reset, and `Auto for GPU` through `CompatConfig.exitDevMode()` and `CompatConfig.isAffectedKgslGpu()` (`GpuCheck.forStart()` + `!r.system`), ensuring all 4 required Issue #92 guards lock ON whenever `devUnlockGuards == false` on affected Snapdragon GPUs (covered by `CompatConfigTest`).
- **Crash & Logging Integrity:**
  - Never overwrite `AppExit`'s uncaught exception handler without calling `AppExit.shouldIsolateOemHookCrash()` and `AppExit.recordUncaughtCrash()` so upstream `CrashReport` records and `RecordNotice` ("The app crashed") always work when logging is ON.
  - When master logging (`CompatConfig.liveDisableAllLogging`) is OFF, zero log writes, zero crash-record writes, and zero background exit checks may run, and every UI surface (`LogsActivity`, `LiveTerminalDialog`, `MainActivity` Settings) must clearly show that logging is OFF.
  - Deduplicate all log lists (`LogsActivity`, `LiveTerminalDialog`, `LogHtmlExporter`) by canonical `File` path so no file (`app.txt`, `last-*.txt`, etc.) is ever shown twice.
  - Health check / repair (`AppLog.repairDamagedLogs`) must scan active logs, `last-*.txt`, AND `reboot-*` archives for both raw NUL bytes and dead `[Damaged log: ...]` placeholders.
- **Main Thread / Performance:** Never perform synchronous flash I/O or acquire heavy global locks (`synchronized (Guest.class)`) on the Android UI thread (`ScreenActivity.doFrame()`, touch handlers).
- **Single Source of Truth for Logs (`LogCatalog.java`):** Register every new static log file ONLY in `LogCatalog.java` (never duplicate hardcoded log lists in `RunLogs`, `LiveTerminalDialog`, `AppLog`, or `LogHtmlExporter`). `LogCatalogConsistencyTest` enforces 0 duplicates and 100% coverage.
- **Logging Self-Healing:** Any log reader must use `RunLogs.sanitizeAndRecover()` to handle F2FS zero-filled (`0x00`) extents after hard reboots, and never allow raw log text to be injected as unescaped HTML.

## 4. Verification & Documentation Checklist (Required Before Every Commit)
1. **Java Unit Tests & Compiler Warnings:**
   ```bash
   bash gradlew -Dorg.gradle.java.home="$(dirname "$(dirname "$(readlink -f "$(which javac)")")")" testDebugUnitTest --warning-mode=all
   ```
2. **NDK C Build** (whenever `app/src/main/cpp/*` is touched):
   ```bash
   bash gradlew -Dorg.gradle.java.home="$(dirname "$(dirname "$(readlink -f "$(which javac)")")")" buildCMakeDebug --warning-mode=all
   ```
3. **Android Lint & CodeGraph:** Confirm 0 new lint errors/warnings in modified files (`lintDebug`), 0 circular imports (`codegraph cycles`), and synced graph (`codegraph sync`).
4. **Commit Messages & Docs:**
   - Write clear, multi-line commit descriptions (subject + bullet body explaining what changed and why).
   - Document every user-facing feature, fix, and hardware finding in `docs/CHANGES.md`.
