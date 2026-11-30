# Repository Agent Guidelines (`asoft-ios-android-fork`)

## 1. Structural Code Intelligence (`codegraph`)
- **Use CodeGraph first** (`@colbymchenry/codegraph`) for symbol lookups, callers/callees, dependency mapping, and impact analysis before refactoring across Java and C/C++ files:
  - Keep the local index out of Git: `codegraph init --local-only` (`.codegraph/` is gitignored).
  - Check index freshness with `codegraph status` (and `codegraph sync` when running headless).
  - Always verify exact line numbers and code directly in source files after querying the graph — never hallucinate symbols or APIs.

## 2. Branch & Fork Discipline
- **Work ONLY on `JONIMONI09/asoft-ios-android-fork`** (`advanced-stuff`, `main`, `work-ci-branch`).
- **NEVER push to or modify upstream PRs or upstream PR branches** (`alpersamur3/asoft-ios-android`) unless explicitly instructed.
- **NEVER commit `.github/` workflows or `.apk` artifacts** into `main` or `advanced-stuff`.
- Always sync `advanced-stuff` → `main` → `work-ci-branch` after verified commits.

## 3. Stability & Safety Rules
- **Issue #92 (`kgsl_shim.c`):** Do NOT modify `app/src/main/cpp/kgsl_shim.c` during ongoing hardware A/B isolation testing unless explicitly requested.
- **Main Thread / Performance:** Never perform synchronous flash I/O or acquire heavy global locks (`synchronized (Guest.class)`) on the Android UI thread (`ScreenActivity.doFrame()`, touch handlers).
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
3. **Android Lint:** Confirm 0 new lint errors/warnings in modified files (`lintDebug`).
4. **Commit Messages & Docs:**
   - Write clear, multi-line commit descriptions (subject + bullet body explaining what changed and why).
   - Document every user-facing feature, fix, and hardware finding in `docs/CHANGES.md`.
