# Cove package rename (identity-only) — design

Status: awaiting approval. Date: 2026-12-12.
Approach chosen: **A — identity-only rename now**, bootstrap rebuild as
the immediate follow-up project. (Rejected: B — full detach including
bootstrap rebuild in this PR, too large to gate the rename on;
C — renaming Java packages too, against upstream guidance in
`TermuxConstants` javadoc and breakage-prone for `termux-*` packages.)

## Intent

Detach the fork's app identity from stock Termux: install as **Cove**
(`com.cove`) side-by-side with stock Termux, as step 1 of full
detachment. Runtime packages remain broken until step 2 (bootstrap
rebuilt for the new prefix) — accepted explicitly for this PR.

## Prerequisite

PR #6 (composer stack) CI is red: `ComposerKeysController.java:213`
calls `getTermuxTerminalSessionActivityClient()`; the actual getter
is `getTermuxTerminalSessionClient()` (`TermuxActivity.java:892`).
One-line fix lands first; #6 merges only after CI goes green.
The rename branch is then cut from updated `master`.

## Changes (identity touchpoints only)

1. `app/build.gradle`
   - Add `applicationId "com.cove"` (`namespace "com.termux"` unchanged,
     so Java packages/R/BuildConfig stay `com.termux.*`).
   - `manifestPlaceholders.TERMUX_PACKAGE_NAME = "com.cove"`,
     `TERMUX_APP_NAME = "Cove"` (plugin placeholders untouched).
2. `TermuxConstants.java` — `TERMUX_PACKAGE_NAME = "com.cove"`,
   `TERMUX_APP_NAME = "Cove"`; version bump + changelog entry per
   the file's own instructions. All derived paths, `sharedUserId`,
   permissions, and intent contracts follow automatically.
3. `strings.xml` entities in app and termux-shared:
   `TERMUX_PACKAGE_NAME "com.cove"`, `TERMUX_APP_NAME "Cove"`, and
   shared `TERMUX_PREFIX_DIR_PATH "/data/data/com.cove/files/usr"`.
4. `res/xml/shortcuts.xml` — `targetPackage="com.cove"` (×3) and the
   failsafe extra name `com.cove.app.failsafe_session` to match the
   `EXTRA_FAILSAFE_SESSION` constant. `targetClass` values stay
   `com.termux.*` (Java packages unchanged).

`AndroidManifest.xml` needs no edits: `sharedUserId`, authorities,
and permission names all flow from the placeholders.

## Explicit non-changes

- Java package names, class names, module names, directory layout.
- APK artifact filenames (`termux-app_*`) — CI expects them.
- Signing (still the public test key; own keystore is step 2+).
- Bootstrap zips (still stock downloads in `app/build.gradle`) —
  accepted breakage, see below.
- Plugin apps/names, fastlane metadata, docs, workflow files.

## Accepted consequences (disclosed in PR)

- Installs side-by-side with stock Termux (own data dir + sharedUserId).
- Stock bootstrap binaries hardcode `/data/data/com.termux/files/usr`,
  so shell packages/apt are **broken in Cove until the bootstrap
  rebuild project** (termux-packages with `PREFIX=/data/data/com.cove/files/usr`).
- Existing `com.termux.*` plugins and RUN_COMMAND automations do not
  interoperate with Cove (different uid/permission/intent namespace).

## Acceptance checks

1. PR CI green: Build (both package variants) + Unit tests + wrapper validation.
2. Merged APK badging shows `package: name='com.cove'`, label `Cove`.
3. Shortcuts target `com.cove`; `grep` shows no remaining
   `applicationId`-identity references to `com.termux` outside the
   explicit non-change list (Java packages, artifacts, comments).

## Sequencing

Fix #6 compile line → merge #6 (CI green) → rename branch off
`master` → PR (refs this doc) → merge.
