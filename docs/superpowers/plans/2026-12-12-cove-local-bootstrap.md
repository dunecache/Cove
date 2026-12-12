# Cove Local Bootstrap (File Picker) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Cove accepts a user-picked, prefix-patched bootstrap zip at first launch (bottom-sheet setup UI), falling back to the embedded stock zip, so a patched bootstrap produces a working side-by-side install without rebuilding packages.

**Architecture:** Three independent pieces: (1) a standalone Python patch script that rewrites the stock bootstrap's baked-in prefix and proves no `com.termux` paths remain; (2) installer changes preferring an app-private picked zip with a sanity check, embedded JNI zip unchanged as fallback; (3) a Material bottom-sheet setup UI in `TermuxActivity` gating the existing `setupBootstrapIfNeeded` call, with copy/check/done states handled on a background thread.

**Tech Stack:** Java 8 (AndroidX/Material — `BottomSheetDialog` already available via Material 1.12.0 in `app/build.gradle`), Python 3 stdlib script, Robolectric/JUnit tests, GitHub CI.

**Spec:** `docs/superpowers/specs/2026-12-12-cove-local-bootstrap-design.md`

## Global Constraints

- No local build/test on the Termux device (standing user instruction) — verification is remote GitHub CI plus the manual on-device checklist in Task 4; Python script unit test in Task 1 is exempt (pure stdlib, no device build).
- Picker uses legacy `onActivityResult` idiom (existing codebase pattern); no new dependencies.
- Embedded bootstrap fallback behavior is byte-for-byte unchanged when no local zip exists.
- Extraction/symlink logic in `TermuxInstaller` is untouched; only the zip *source* and a pre-install picker gate change.
- Conventional Commit messages (`Added: ...`, capital first letter).

## Review Focus

- Wrong file picked (random zip): expect inline sheet error, nothing installed, built-in still available — pinned in Task 2 sanity test and Task 4 manual check 3.
- Residual `/data/data/com.termux` strings after patching (would send Cove commands into stock's sandbox): expect patch script to fail loudly — pinned in Task 1 rescan test.
- Picker cancel / Back / scrim tap: expect no accidental install and no way to dismiss into a half-state; built-in button is the only way out without a file — pinned in Task 3 state handling and Task 4 manual check 1.
- Rotation/destruction during the copy thread: expect no crash, no corrupt private zip (atomic temp-file-then-rename), callbacks guarded by `isFinishing()` — pinned in Task 3 implementation step.
- Cleared-data reinstall: expect picker to reappear and the previously copied private zip to be gone with the data (picker offered again) — pinned in Task 4 manual check 4.

---

### Task 1: Bootstrap patch script

**Files:**
- Create: `scripts/patch-cove-bootstrap.py`
- Test: `scripts/test_patch_cove_bootstrap.py`

**Interfaces:**
- CLI: `patch-cove-bootstrap.py <stock-zip> <out-zip> [--sha256 HEX]`; exit 0 on success, non-zero with offending entry names on residual paths or hash mismatch. Prints the output zip's SHA-256 on success.
- Constants inside script: old `b"/data/data/com.termux/files"`, new text `"/data/data/com.cove/files"`, binary replacement padded with `\0` to equal byte length.

- [ ] **Step 1: Write the failing test**

Create `scripts/test_patch_cove_bootstrap.py` (unittest) building a synthetic zip in a temp dir with: a UTF-8 text entry containing `/data/data/com.termux/files/usr/bin/bash`, a binary entry containing the old bytes mid-blob, and a `SYMLINKS.txt` entry; run the script via subprocess; assert exit 0, text entry rewritten without padding bytes, binary entry same length with old bytes gone and `\0` padding present, output SHA printed.
- [ ] **Step 2: Run test to verify it fails**

Run: `python3 scripts/test_patch_cove_bootstrap.py`
Expected: FAIL (script missing / non-zero exit).
- [ ] **Step 3: Implement `scripts/patch-cove-bootstrap.py`**

Stdlib only (`zipfile`, `hashlib`, `sys`, `argparse`). Per entry: try UTF-8 decode → text replacement (no padding); on `UnicodeDecodeError` → binary replacement of old bytes with new bytes padded by `\0` to the same length. Preserve each entry's `ZipInfo` (name, `date_time`, `external_attr`, `compress_type`) via `writestr` with a copied `ZipInfo`. `--sha256` verifies the *input* zip first and aborts on mismatch. After writing, reopen output and scan every entry for `b"/data/data/com.termux"`; if any remain, print entry names and exit 1 (delete output).
- [ ] **Step 4: Run test to verify it passes**

Run: `python3 scripts/test_patch_cove_bootstrap.py`
Expected: PASS (all assertions).
- [ ] **Step 5: Commit**

```bash
git add scripts/patch-cove-bootstrap.py scripts/test_patch_cove_bootstrap.py
git commit -m "Added: Add script to patch stock bootstrap prefix for Cove"
```

---

### Task 2: Installer prefers local bootstrap zip + sanity check

**Files:**
- Modify: `app/src/main/java/com/termux/app/TermuxInstaller.java` (`loadZipBytes` ~line 378, near `setupBootstrapIfNeeded` line 65)
- Test: `app/src/test/java/com/termux/app/TermuxInstallerTest.java` (create)

**Interfaces:**
- Consumes: nothing from Task 1 (script is external to the app).
- Produces:
  - `public static File getLocalBootstrapZipFile(Context context)` → `new File(context.getFilesDir(), "bootstrap-cove.zip")`.
  - `public static boolean isBootstrapArchive(File zipFile)` → true iff a readable zip containing entries `SYMLINKS.txt` and `bin/bash` (accept names ending `/bin/bash` too).
  - `public static byte[] loadZipBytes(Context context)` → bytes of the local file if it exists and `length() > 0`, else existing JNI `getZip()` path. Existing no-arg `loadZipBytes()` is replaced; its only caller is the installer thread.
  - `public static boolean isBootstrapInstallNeeded()` → true when prefix dir is absent, or present-but-empty per `TermuxFileUtils.isTermuxPrefixDirectoryEmpty()` (mirrors lines ~106–116 of `setupBootstrapIfNeeded`).

- [ ] **Step 1: Write the failing tests**

Robolectric test class `TermuxInstallerTest`: (a) synthetic zip bytes/file with `SYMLINKS.txt` + `bin/bash` → `isBootstrapArchive` true; (b) zip without `bin/bash` → false; (c) write dummy bytes to `getLocalBootstrapZipFile(context)` under a temp files dir → `loadZipBytes(context)` returns exactly those bytes without touching JNI.
- [ ] **Step 2: Run test to verify it fails (CI)**

Push test-only commit on the implementation branch and watch PR CI: Expected FAIL — compile errors (`cannot find symbol` for the new methods) in `:app:testDebugUnitTest` / unit-test job. (No local gradle per Global Constraints.)
- [ ] **Step 3: Implement the four methods in `TermuxInstaller`**

`isBootstrapArchive(File)`: open `ZipFile`, iterate entries, set flags on `SYMLINKS.txt` equality and `bin/bash` equality-or-suffix; any `IOException` → false. `loadZipBytes(Context)`: local-file-first as specified. `isBootstrapInstallNeeded()`: delegate to the same `FileUtils.directoryFileExists(TERMUX_PREFIX_DIR_PATH, true)` + `TermuxFileUtils.isTermuxPrefixDirectoryEmpty()` checks already in `setupBootstrapIfNeeded`. Update the single internal call site to `loadZipBytes(activity)`.
- [ ] **Step 4: Run tests to verify they pass (CI)**

Push; Expected: unit tests green in CI with the new test class executed.
- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/termux/app/TermuxInstaller.java app/src/test/java/com/termux/app/TermuxInstallerTest.java
git commit -m "Added: Prefer local bootstrap zip in installer"
```

---

### Task 3: Setup bottom sheet + file picker flow

**Files:**
- Create: `app/src/main/res/layout/sheet_bootstrap_setup.xml`
- Create: `app/src/main/res/drawable/qt_sheet_background.xml` (solid `qt_bg`, only top corners rounded 28dp)
- Modify: `app/src/main/java/com/termux/app/TermuxActivity.java` (gate at the `setupBootstrapIfNeeded` call in `onServiceConnected`, `onActivityResult` ~line 818, new request-code constant)
- Modify: `app/src/main/res/values/strings.xml` (setup title/body/buttons/error/done/checking strings)

**Interfaces:**
- Consumes: Task 2's `TermuxInstaller.isBootstrapInstallNeeded()`, `getLocalBootstrapZipFile(Context)`, `isBootstrapArchive(File)`; existing `setupBootstrapIfNeeded(Activity, Runnable)`.
- Produces: pending-install `Runnable whenDone` retained in a field (`mPendingBootstrapWhenDone`) across the picker round-trip; built-in choice and successful pick both end by calling `TermuxInstaller.setupBootstrapIfNeeded(this, mPendingBootstrapWhenDone)`.

- [ ] **Step 1: Sheet layout + strings**

Layout (vertical, `qt_sheet_background`, padding 18dp sides / 22dp top): title TextView (`@font/qt_plus_jakarta_sans`, 17sp, `qt_ink`), body TextView (Jakarta 14sp, `qt_mute`), primary Button (`qt_leaf` bg via `qt_send_button_background`-style shape, `qt_on_leaf` text, text “Choose patched zip…”), built-in TextButton + caption, mono caption (`@font/qt_jetbrains_mono`, 11sp, `qt_mute`): “bootstrap-aarch64-cove.zip · made by patch-cove-bootstrap.py”, hidden progress bar + hidden done row (leaf check text). Strings added to `app` `strings.xml` with the exact spec copy.
- [ ] **Step 2: Gate the install call with the sheet**

In `onServiceConnected`'s empty-sessions branch, replace the direct `setupBootstrapIfNeeded(...)` call with: if `TermuxInstaller.isBootstrapInstallNeeded()` → store the existing lambda into `mPendingBootstrapWhenDone` and `showBootstrapSetupSheet()`; else call `setupBootstrapIfNeeded` as today. Sheet is a `BottomSheetDialog` with `setCancelable(false)` and `setCanceledOnTouchOutside(false)` (scrim/Back do not dismiss).
- [ ] **Step 3: Picker + copy + states**

“Choose” button: `Intent(ACTION_OPEN_DOCUMENT)` with zip mime types
(`application/zip`, `application/octet-stream` via `setType("*/*")` + `EXTRA_MIME_TYPES`), request code `REQUEST_CODE_SELECT_COVE_BOOTSTRAP = 7919`. In `onActivityResult` for that code: `RESULT_OK` + non-null `data.getData()` → background `Thread`: stream-copy `ContentResolver.openInputStream(uri)` to `bootstrap-cove.zip.tmp` in files dir, `renameTo` `getLocalBootstrapZipFile`, sanity-check via `isBootstrapArchive(File)`; UI thread (guard `isFinishing() || isDestroyed()`): valid → show done state 600ms → dismiss sheet → `setupBootstrapIfNeeded(this, mPendingBootstrapWhenDone)`; invalid → body text becomes the spec error copy in `qt_bad` with leaf check row hidden, buttons re-enabled; open failures (null stream/`IOException`) take the same error state. `RESULT_CANCELED` → sheet unchanged. Built-in button → dismiss sheet → `setupBootstrapIfNeeded(...)` directly.
- [ ] **Step 4: Verify statically + CI**

Run: `grep -rn "ACTION_OPEN_DOCUMENT\|REQUEST_CODE_SELECT_COVE_BOOTSTRAP\|bootstrap-cove.zip" app/src/main/java | head` — Expected: picker, constant, and installer filename each defined once and cross-referenced. Push; Expected CI: Build + Unit tests green.
- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/termux/app/TermuxActivity.java app/src/main/res/layout/sheet_bootstrap_setup.xml app/src/main/res/drawable/qt_sheet_background.xml app/src/main/res/values/strings.xml
git commit -m "Added: Add first-launch bootstrap setup sheet with file picker"
```

---

### Task 4: PR, CI merge, and on-device manual checklist

**Files:**
- No code files (PR body in temp file).

**Interfaces:**
- Consumes: branch with Tasks 1–3 commits off updated `master`.
- Produces: merged PR on `dunecache/termux-app`; manual-check results reported to the user (device steps are the user's, per no-local-build constraint).

- [ ] **Step 1: Push branch and open PR**

Branch `cove-local-bootstrap` off `master`; cherry-pick/branch-include the design doc commit. PR title: `Added: Accept local patched bootstrap at first launch`. Body must disclose: embedded fallback leaves packages broken; patched zip is user-supplied (no in-app checksum pinning in v1); next step is the cove-packages proper rebuild.
- [ ] **Step 1b: CI patched-bootstrap step (added by user)**

In `.github/workflows/debug_build.yml` after the Build APKs step: download the latest `bootstrap-aarch64.zip` release asset from `termux/termux-packages` (GitHub API `repos/termux/termux-packages/releases/latest`, asset name match), run
`python3 scripts/patch-cove-bootstrap.py <stock> bootstrap-aarch64-cove.zip`,
and upload it as artifact `${APK_BASENAME_PREFIX}_bootstrap-cove` next to the APK artifacts. Mirror in `attach_debug_apks_to_release.yml`: patch the same way and attach `bootstrap-aarch64-cove.zip` via the existing `hub release edit -a` list. The patched zip follows the picker flow; the embedded stock zip remains the fallback.
- [ ] **Step 2: CI green, then merge**

Run: `gh pr checks <N> --repo dunecache/termux-app --watch` → all pass, else stop and report first `error:` line. Then `gh pr merge <N> --repo dunecache/termux-app --merge`.
- [ ] **Step 3: Download CI arm64 artifact to `~/storage/downloads/`**

`gh run download <build-run-id> -n <arm64-artifact-name> -D ~/storage/downloads/quiet-termux-apk` (retry once on network abort). Verify with
`aapt2 dump badging <apk> | grep -E "^package:|application-label:"` → Expected: `name='com.cove'`, label `Cove`.
- [ ] **Step 4: Manual on-device checklist (user-run, reported back)**

1. Fresh Cove install: sheet appears; built-in choice installs and opens a shell.
2. Clear data; run patch script in stock Termux; pick the patched zip in Cove: `apt update` and `pkg install -y nano` work side-by-side with stock.
3. Pick a wrong zip: inline error, no install.
4. Clear data again: sheet reappears (private zip gone with data).
- [ ] **Step 5: Ledger + final report**

Record manual-check outcomes when the user reports them; note any `Ruling:` deviations. Do not mark acceptance complete on CI alone.
