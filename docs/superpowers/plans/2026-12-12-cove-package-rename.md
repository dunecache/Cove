# Cove Package Rename Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Land the identity-only rename of the app to Cove (`com.cove`) on the fork's `master` via a merged PR, after fixing PR #6's compile error and merging it green.

**Architecture:** Two sequential PRs on `dunecache/termux-app`. First a one-line compile fix on the existing `quiet-composer-1` branch so PR #6 goes green and merges. Then a fresh `cove-package-rename` branch off updated `master` changing only identity touchpoints (`applicationId`, manifest placeholders, `TermuxConstants`, strings entities, shortcut targets) — Java packages, artifact names, signing, and stock bootstrap downloads are untouched by design.

**Tech Stack:** Android/Gradle (AGP 8.13.2, Java 17 in CI), GitHub CLI (`gh`) for push/PR/merge/checks, `aapt2` for post-merge APK badging verification.

**Spec:** `docs/superpowers/specs/2026-12-12-cove-package-rename-design.md`

## Global Constraints

- `applicationId` is exactly `com.cove`; app label exactly `Cove`.
- `namespace "com.termux"` in `app/build.gradle` does NOT change; no Java package, class, or directory renames.
- No local build/test on the Termux device (standing user instruction) — all compile/test verification is GitHub CI on the PRs.
- Conventional Commit messages per repo convention (`Fixed: ...`, `Changed: ...`, first letter capital, description present tense).
- Bootstrap zip downloads, signing config (public test key), APK artifact filenames (`termux-app_*`), plugin placeholder names, fastlane, and workflow files are unchanged in this plan.
- Accepted breakage (spec-disclosed, must appear in the rename PR body): stock bootstrap binaries hardcode `/data/data/com.termux/files/usr`, so packages/apt are broken in Cove until the bootstrap-rebuild follow-up; existing `com.termux` plugins/automations do not interoperate.

## Review Focus

- Stock Termux installed alongside: Cove must not touch its data — expect a separate data dir via its own `sharedUserId="com.cove"`; pinned by Task 3 badging/xmltree check.
- `TERMUX_PACKAGE_NAME` ≠ `applicationId` would make the app start in an invalid state (package-context prefs lookup returns null) — expect exact equality; pinned by Task 2 grep assertion.
- Launcher failsafe shortcut: its extra key must match the `EXTRA_FAILSAFE_SESSION` constant or failsafe launch silently does nothing; pinned by Task 2 shortcuts step.
- First launch in Cove: installer extracts the stock bootstrap under the new prefix and the shell starts while `apt` paths point at the old prefix — expect degraded-but-installable, disclosed in PR body; pinned by Task 3 PR-body checklist.
- Merge sequencing: renaming before PR #6 merges would conflict across the new composer files — expect rename branch cut only from a `master` already containing PR #6; pinned by Task 2 prerequisite check.

---

### Task 1: Fix PR #6 compile error and merge it

**Files:**
- Modify: `app/src/main/java/com/termux/app/terminal/io/ComposerKeysController.java:213`

**Interfaces:**
- Consumes: existing `TermuxActivity.getTermuxTerminalSessionClient()` returning `TermuxTerminalSessionActivityClient` (`TermuxActivity.java:892`).
- Produces: green CI on PR #6; `master` containing the composer stack (head commit `392fde39` lineage) for Task 2 to branch from.

- [ ] **Step 1: Confirm the failure is exactly the wrong getter name**

Run: `gh run view 49010901032 --repo dunecache/termux-app --log-failed | grep -A2 "cannot find symbol"`
Expected: `ComposerKeysController.java:213` … `method getTermuxTerminalSessionActivityClient()` not found (already observed; re-run only if CI state is unknown).

- [ ] **Step 2: Fix the call site**

In `ComposerKeysController.java:213`, replace
`mActivity.getTermuxTerminalSessionActivityClient().addNewSession(false, null)`
with
`mActivity.getTermuxTerminalSessionClient().addNewSession(false, null)`.
No other changes in this task.

- [ ] **Step 3: Static check (no local build)**

Run: `grep -rn "getTermuxTerminalSessionActivityClient" app/src/main/java || echo NONE`
Expected: `NONE` (the wrong name appears nowhere else).

- [ ] **Step 4: Commit and push**

```bash
git add app/src/main/java/com/termux/app/terminal/io/ComposerKeysController.java
git commit -m "Fixed: Fix session client getter name in keys controller"
git push origin quiet-composer-1
```

- [ ] **Step 5: Wait for PR #6 CI to go green**

Run: `gh pr checks 6 --repo dunecache/termux-app --watch`
Expected: Build (apt-android-7), Build (apt-android-5), Unit tests, and Validate Gradle Wrapper all pass. If a different error appears, stop and report its first `error:` line — do not proceed to merge.

- [ ] **Step 6: Merge PR #6**

Run: `gh pr merge 6 --repo dunecache/termux-app --merge`
Expected: PR #6 merged into `master` with history preserved; verify `gh pr view 6 --repo dunecache/termux-app --json state,mergedAt` shows `MERGED`.

---

### Task 2: Cove identity rename on a fresh branch

**Files:**
- Modify: `app/build.gradle:16,43-61` (add `applicationId`, placeholders at lines 54–55)
- Modify: `termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java:15,282-285,350,352`
- Modify: `app/src/main/res/values/strings.xml:4-5`
- Modify: `termux-shared/src/main/res/values/strings.xml:4-5,12`
- Modify: `app/src/main/res/xml/shortcuts.xml:21,34,37,49`

**Interfaces:**
- Consumes: updated `master` containing PR #6 (Task 1); design doc commit `f52ca947` cherry-picked for spec traceability.
- Produces: branch `cove-package-rename` whose APK identity is `com.cove` / label `Cove`, with `namespace`, Java packages, artifact names, signing, and bootstrap downloads unchanged.

- [ ] **Step 1: Create the branch from updated master**

```bash
git fetch origin
git checkout master && git pull --ff-only origin master
git checkout -b cove-package-rename
git cherry-pick f52ca947   # design doc only
git log --oneline -2       # expect design doc on top of PR #6 merge
```
Expected: branch point contains `392fde39` lineage (composer stack present).

- [ ] **Step 2: `app/build.gradle` — applicationId and placeholders**

Add `applicationId "com.cove"` inside `defaultConfig` (next to `versionCode`). Change line 54 to
`manifestPlaceholders.TERMUX_PACKAGE_NAME = "com.cove"` and line 55 to
`manifestPlaceholders.TERMUX_APP_NAME = "Cove"`.
Leave `namespace "com.termux"` (line 16) and all other placeholders untouched.

- [ ] **Step 3: `TermuxConstants.java` — package/app name + changelog**

- `TERMUX_APP_NAME = "Cove"` (line 350), `TERMUX_PACKAGE_NAME = "com.cove"` (line 352).
- Header `Version: v0.54.0` (line 15) and append after the 0.53.0 entry (line 282):
  `- 0.54.0 (2026-12-12)` with sub-bullet `- Changed \`TERMUX_PACKAGE_NAME\` and \`TERMUX_APP_NAME\` to \`com.cove\` / \`Cove\` for the fork's identity rename.`

- [ ] **Step 4: strings entities (app + shared)**

In both `strings.xml` files: `<!ENTITY TERMUX_PACKAGE_NAME "com.cove">`,
`<!ENTITY TERMUX_APP_NAME "Cove">`. In termux-shared only:
`<!ENTITY TERMUX_PREFIX_DIR_PATH "/data/data/com.cove/files/usr">` (line 12).
Plugin-name entities (`TERMUX_API_APP_NAME` etc.) unchanged.

- [ ] **Step 5: `shortcuts.xml` — targetPackage and failsafe extra**

Replace all three `android:targetPackage="com.termux"` with `android:targetPackage="com.cove"`, and line 37's extra name with `com.cove.app.failsafe_session`. `targetClass` values stay `com.termux.*`.

- [ ] **Step 6: Verify identity consistency (static)**

Run:
```bash
grep -n 'applicationId\|TERMUX_PACKAGE_NAME\|TERMUX_APP_NAME' app/build.gradle termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java | grep -v "^\s*//"
grep -n "com.cove" app/src/main/res/values/strings.xml termux-shared/src/main/res/values/strings.xml app/src/main/res/xml/shortcuts.xml
grep -n 'namespace' app/build.gradle
```
Expected: every identity value reads `com.cove`/`Cove`; `namespace "com.termux"` unchanged; no `targetPackage="com.termux"` remains.

- [ ] **Step 7: Commit**

```bash
git add app/build.gradle termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java app/src/main/res/values/strings.xml termux-shared/src/main/res/values/strings.xml app/src/main/res/xml/shortcuts.xml
git commit -m "Changed: Rename app identity to Cove (com.cove)"
```

---

### Task 3: Rename PR, CI, merge, and post-merge badging check

**Files:**
- Create: PR body file (temp, e.g. `/data/data/com.termux/files/usr/tmp/opencode/cove-pr-body.md`)
- No code files.

**Interfaces:**
- Consumes: `cove-package-rename` branch from Task 2; green-CI requirement from Task 1 pattern.
- Produces: merged `master` whose APK identity is `com.cove`; verified via downloaded CI artifact badging.

- [ ] **Step 1: Write the PR body with mandatory disclosures**

Body must contain, verbatim in substance:
- Summary: identity-only rename to Cove (`com.cove`), touchpoints list, Java packages unchanged.
- `Accepted breakage: stock bootstrap binaries hardcode /data/data/com.termux/files/usr — packages/apt broken in Cove until the bootstrap-rebuild follow-up; existing com.termux plugins/automations do not interoperate; signing still uses the public test key.`
- `Next: rebuild bootstrap for PREFIX=/data/data/com.cove/files/usr in termux-packages.`
- `Refs:` link to the design doc path in this repo.

- [ ] **Step 2: Push and open the PR**

```bash
git push -u origin cove-package-rename
gh pr create --repo dunecache/termux-app --base master --head cove-package-rename \
  --title "Changed: Rename app identity to Cove (com.cove)" \
  --body-file /data/data/com.termux/files/usr/tmp/opencode/cove-pr-body.md
```

- [ ] **Step 3: Wait for CI green**

Run: `gh pr checks <N> --repo dunecache/termux-app --watch`
Expected: Build (both variants), Unit tests, Validate Gradle Wrapper all pass. On failure: stop, report first `error:` line, do not merge.

- [ ] **Step 4: Merge the PR**

Run: `gh pr merge <N> --repo dunecache/termux-app --merge`
Expected: merged into `master`; `gh pr view <N> --json state` shows `MERGED`.

- [ ] **Step 5: Post-merge APK identity verification**

```bash
gh run download <build-run-id> --repo dunecache/termux-app
aapt2 dump badging <universal-apk-path> | grep -E "^package:|application-label:"
aapt2 dump xmltree <universal-apk-path> AndroidManifest.xml | grep sharedUserId
```
Expected: `package: name='com.cove'`, label `Cove`, `sharedUserId="com.cove"`. (Downloading a CI artifact and inspecting it is not a local build.)

- [ ] **Step 6: Sync local master**

```bash
git checkout master && git pull --ff-only origin master
git log --oneline -3
```
Expected: rename merge commit at/near HEAD.
