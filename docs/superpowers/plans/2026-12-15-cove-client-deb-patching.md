# Cove Client-Side Deb Patching Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make `pkg`/`apt` installs work in Cove by repacking downloaded stock `.deb`s on-device (via the apt `DPkg::Pre-Install-Pkgs` hook) before `dpkg` unpacks them.

**Architecture:** A bash patcher using only fresh-bootstrap tools rewrites each deb in place (rename tar payload tree `com.termux` → `com.cove`, length-preserving content/symlink/`DEBIAN` patch, `dpkg-deb --build` rebuild, atomic replace, abort-on-error). The APK ships the script as an asset; `TermuxInstaller` installs it plus the apt hook config into `$PREFIX` after bootstrap extraction, and `TermuxApplication` re-asserts them at startup so existing installs upgrade in place.

**Tech Stack:** Bash (GNU sed/tar/grep/findutils/coreutils, `xz`, `dpkg-deb`), Java 8/AndroidX (Robolectric tests), Python 3 stdlib host-side fixture tests, GitHub Actions CI.

**Spec:** `docs/superpowers/specs/2026-12-15-cove-client-deb-patching-design.md`

## Global Constraints

- No local Gradle build/test on the Termux device — verification is remote GitHub CI plus the manual on-device checklist (Task 4). The Python fixture test in Task 1 is exempt (host-side, stdlib + `dpkg-deb`).
- Conventional Commit messages (`Added: ...`, capital first letter, space after colon).
- apt variant only (`apt-android-7`); arm64-only builds unchanged. No pacman, no hosted-repo work (spec non-goals).
- Patcher may use only tools present in a fresh bootstrap: `bash`, `sed`, `tar`, `xz`, `gzip`, `bzip2`, `zstd`, `grep`, `gawk`, `find`, `xargs`, `coreutils`, `dpkg-deb`. No `python3`, `perl`, or `ar` assumptions.
- Prefix constants: `OLD_PREFIX=/data/data/com.termux`, `NEW_PREFIX=/data/data/com.cove` (script defaults; env-overridable for tests).
- Length-preserving substitution, in this order: `/data/data/com.termux/` → `/data/data/com.cove/./`, then bare `/data/data/com.termux` → `/data/data/com.cove/.` (generalised over the env prefixes).
- `scripts/patch-cove-bootstrap.py` is unchanged by this work.

## Review Focus

- Truncated/corrupt deb in the apt cache: reasonable expectation is the transaction aborts before anything unpacks and the corrupt file is left byte-identical — pinned by Task 1 `test_corrupt_deb_fails_and_preserves_original` and Task 4 failure check.
- Meta-package with clean payload but old-prefix `postinst`: expectation is the `DEBIAN` scripts still get patched (clean payload must not skip the package) — pinned by Task 1 `test_meta_package_postinst_only`.
- Read-only files and hardlinked payloads: expectation is modes, hardlink identity, and mtimes survive patching and the upgrade does not wedge — pinned by Task 1 `test_patches_payload_and_control`.
- Upgrading the patcher's own toolchain (`apt`/`dpkg`/`sed`/`tar`/`termux-tools`) in a full upgrade: expectation is the hook still runs pre-unpack with the old tools and keeps working afterwards — exercised by Task 4 full-upgrade check (no host fixture can cover this).
- Already-Cove or foreign debs (no old prefix anywhere): expectation is a true no-op (byte-identical file, exit 0) — pinned by Task 1 `test_already_patched_deb_skipped_unchanged` and `test_foreign_deb_skipped_unchanged`.

---

## File Structure

- Create: `app/src/main/assets/cove/cove-patch-deb.sh` — the on-device patcher (single source; APK asset, copied into `$PREFIX` at runtime).
- Create: `app/src/main/java/com/termux/app/CoveDebPatcherInstaller.java` — installs/re-asserts patcher + hook config + `bin` symlink into `$PREFIX`; pure helpers (`hookConfigContent`, `isPatcherCurrent`) kept asset-free for unit tests.
- Modify: `app/src/main/java/com/termux/app/TermuxInstaller.java` — call the installer after successful bootstrap extraction (after `TermuxShellEnvironment.writeEnvironmentToFile(activity)`, ~line 229).
- Modify: `app/src/main/java/com/termux/app/TermuxApplication.java` — background-thread re-assert inside the `isTermuxFilesDirectoryAccessible` branch (~lines 71–73).
- Create: `scripts/test_cove_patch_deb.py` — host fixture tests (style of `scripts/test_patch_cove_bootstrap.py`).
- Create: `app/src/test/java/com/termux/app/CoveDebPatcherInstallerTest.java` — Robolectric tests for the installer helper.
- Modify: `.github/workflows/run_tests.yml` — run the Python fixture tests in the Unit tests job.

---

### Task 1: `cove-patch-deb.sh` patcher + host fixture tests

**Files:**
- Create: `app/src/main/assets/cove/cove-patch-deb.sh`
- Test: `scripts/test_cove_patch_deb.py`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - Script at `app/src/main/assets/cove/cove-patch-deb.sh`, line 1 shebang `#!/data/data/com.cove/files/usr/bin/bash`, line 2 exactly `# COVE_PATCHER_VERSION=1`.
  - CLI: `--apt-hook` reads absolute deb paths from stdin (one per line); otherwise arguments are deb paths. Exit `0` iff every deb patched or legitimately skipped; non-zero on first failure with stderr line `cove-patch-deb: <deb>: <reason>`.
  - Env overrides: `COVE_OLD_PREFIX` (default `/data/data/com.termux`), `COVE_NEW_PREFIX` (default `/data/data/com.cove`), `COVE_TOOL_PATH` (if set, prepended to `PATH`; if unset, script prepends `<prefix>/bin` derived from its own realpath `../../bin`).
  - Bash functions: `patch_one_deb <deb>`, `rewrite_file_in_place <path> <workdir>`, `patch_regular_tree <root> <workdir>`, `retarget_symlinks <root>`, `regenerate_md5sums <workdir>`, `deb_needs_patch <deb>`.

- [ ] **Step 1: Spike the apt hook interface on this host (stock Termux)**

apt source (`dpkgpm.cc:RunScriptsWithPkgs`) already establishes stdin-v1 + abort-on-failure; confirm empirically on Termux apt. Create a throwaway logger hook script that writes its cwd, `env | grep -E 'APT_HOOK|DPKG_FRONTEND'`, and stdin to `$HOME/hook-spike.log`, then:

Run: `apt-get -o 'DPkg::Pre-Install-Pkgs={"/data/data/com.termux/files/home/hook-logger.sh";}' install --reinstall -y libandroid-support`
Expected: log shows an absolute `.deb` path on stdin; note cwd + `APT_HOOK_INFO_FD` value. Repeat with the logger exiting 3: expected apt aborts with a script-failure error and `dpkg -V libandroid-support` stays clean. Record cwd/env/abort outcome in the Task 1 PR description. Delete the spike files afterwards. (If cwd is not `/`, the implementation below is unaffected — it uses absolute paths only — but note it.)

- [ ] **Step 2: Write the failing tests**

Create `scripts/test_cove_patch_deb.py` (unittest, `SCRIPT` = asset path resolved relative to repo root from `__file__`; env for subprocess: `COVE_TOOL_PATH` unset is fine on host since `/usr/bin`/`$PREFIX/bin` is already on `PATH`). Fixture builder helper: assemble `DEBIAN/control` (`Package`, `Version: 1.0`, `Architecture: aarch64`, `Maintainer`, `Description`) + payload tree under `data/data/com.termux/files/usr/...`, then `dpkg-deb --build [-Zgzip] <tree> <deb>`. Test methods and their key assertions:

- `test_patches_payload_and_control`: payload = `bin/tool` (binary bytes containing `OLD+"/usr/lib/libx.so\x00"` and bare `OLD+"\x00"`), `bin/tool-copy` (hardlink to `bin/tool`), `bin/tool-link` (symlink → `OLD+"/usr/bin/tool"`), `etc/tool.conf` (text with `prefix=OLD+"/usr"` and bare `OLD` line), `etc/ro.conf` mode `0444`, `etc/my file.conf` (spaced name, old prefix), fixed mtimes via `os.utime` (epoch 1700000000); `DEBIAN/postinst` (shebang `#!OLD/bin/sh`, body referencing `OLD/bin/tool`), `DEBIAN/conffiles` (`OLD+"/usr/etc/tool.conf"`). Build with `-Zxz`. Run patcher (arg mode). Assert: rc 0; `dpkg-deb -c` members all contain `com.cove`, none `com.termux`; extracted `bin/tool` same length as fixture, no `b"com.termux"`, contains `b"/data/data/com.cove/./files/usr/lib"`; `bin/tool` and `bin/tool-copy` same inode; `ro.conf` mode still `0o444`; patched files' `st_mtime == 1700000000`; symlink target starts with `/data/data/com.cove/`; `postinst` first line is `#!/data/data/com.cove/files/usr/bin/sh` and `postinst` extracted from the rebuilt deb (`dpkg-deb -e`) is executable; `conffiles` contains the new path.
- `test_meta_package_postinst_only`: payload dirs only, `DEBIAN/postinst` with old-prefix shebang/body. Assert rc 0 and patched postinst in rebuilt deb.
- `test_shipped_md5sums_regenerated`: fixture with a correct `DEBIAN/md5sums` over the old tree (paths `data/data/com.termux/...`). After patching, extract control+data and assert every `md5sums` line hashes match the patched contents and paths use `com.cove`.
- `test_already_patched_deb_skipped_unchanged`: fixture built with `NEW` paths; sha256 of deb identical before/after, rc 0.
- `test_foreign_deb_skipped_unchanged`: fixture payload `./usr/bin/x` (no prefix anywhere, control clean); sha256 identical, rc 0.
- `test_corrupt_deb_fails_and_preserves_original`: truncate a valid deb to half; rc != 0, stderr contains `cove-patch-deb:`, file bytes unchanged.
- `test_gz_data_tar_variant`: fixture built `-Zgzip`; rc 0, members use `com.cove`.
- `test_long_line_file`: payload text file with a 2 MB single line containing `OLD+"/x"`; after patch same length, prefix rewritten.
- `test_apt_hook_stdin_mode`: run with `--apt-hook`, deb path on stdin; patched as in arg mode.
- Assert the asset's line 2 equals `# COVE_PATCHER_VERSION=1` (cross-pin with Task 2's constant) in `test_patches_payload_and_control` setup.

- [ ] **Step 3: Run tests to verify they fail**

Run: `python3 scripts/test_cove_patch_deb.py`
Expected: FAIL (script file missing).

- [ ] **Step 4: Implement `app/src/main/assets/cove/cove-patch-deb.sh`**

Bash script implementing spec “Repack algorithm” steps 1–9. Before coding step 6, settle one host fact and follow it: build a minimal fixture with `dpkg-deb --build` *without* `DEBIAN/md5sums` and list the resulting `control.tar` — if `dpkg-deb --build` auto-generates `md5sums`, the shipped-`md5sums` regeneration in `regenerate_md5sums` must still run when the source deb ships one (so output is correct either way); if it does not, regeneration is the only source. Either way implement `regenerate_md5sums` as specified. Also try a `-Zzstd` fixture build + `dpkg-deb --fsys-tarfile | tar tf -` listing and record whether tar reads it; if not, note zstd payloads unsupported (none known in Termux repos) in the PR description.

Required behaviour, in order:

1. `deb_needs_patch`: payload member names (`dpkg-deb --fsys-tarfile "$deb" | tar tf -`) **and** control contents (`dpkg-deb --ctrl-tarfile "$deb" | tar -xO -`) both grepped for fixed-string `COVE_OLD_PREFIX`; patch only if either matches.
2. Work area `mktemp -d "${TMPDIR:-/tmp}/cove-patch-deb.XXXXXX"` with `trap` cleanup; extract `dpkg-deb -e "$deb" "$work/DEBIAN"` and `dpkg-deb --fsys-tarfile "$deb" | tar -xpf - -C "$work"`.
3. `mv "$work/data/data/com.termux" "$work/data/data/com.cove"` only if the old tree exists (derive the two components from env prefixes by stripping the `/data/data/` lead — fixtures keep the real prefixes, so hardcoding the segment split is acceptable; keep it derived from `COVE_OLD_PREFIX`/`COVE_NEW_PREFIX` for clarity).
4. `patch_regular_tree`: `grep -rlZ -- "$COVE_OLD_PREFIX" <root>` (`-type f` only, `-print0`/`-z` throughout), each hit → `rewrite_file_in_place`: record mode (`stat -c %a`) and mtime (`stat -c %Y`); if owner-write absent, `chmod u+w`; `sed -e "s|$OLD/|$NEW/./|g" -e "s|$OLD|$NEW/.|g" "$file" > "$work/.rewrite-tmp"`; `cat "$work/.rewrite-tmp" > "$file"`; restore mode (`chmod`) and mtime (`touch -d "@$epoch" -- "$file"`).
5. `retarget_symlinks`: `find <root> -type l -print0`; for each, `readlink`, skip if no `OLD` substring; apply both substitutions in bash (`${target//$OLD\//...}` equivalent — implement with the same two-step replace as sed), `ln -sfn`, restore mtime via recorded epoch + `touch -h -d "@$epoch"`.
6. `DEBIAN` regular files: same `patch_regular_tree`, except `md5sums` → `regenerate_md5sums` (per regular payload file: `md5sum`, path relative to work root in `data/data/com.cove/...` form) when present.
7. Residual scan: `grep -rl -- "$COVE_OLD_PREFIX" "$work/data" "$work/DEBIAN"` (when those dirs exist) must be empty, else fail this deb.
8. Rebuild into the deb's directory: `TMPDEB=$(mktemp "$(dirname "$deb")/.cove-patch.XXXXXX")`; `rm -f "$TMPDEB"`; `dpkg-deb --build -Zxz "$work" "$TMPDEB"`; verify `dpkg-deb -I "$TMPDEB"` parses and member scan contains `NEW`, never `OLD`; `mv -f "$TMPDEB" "$deb"`.
9. Any failure anywhere: stderr `cove-patch-deb: <deb>: <reason>`, exit non-zero immediately; `--apt-hook` mode exits on first failing deb (already-repacked earlier debs are valid and left alone).

- [ ] **Step 5: Run tests to verify they pass**

Run: `python3 scripts/test_cove_patch_deb.py` — Expected: PASS (all methods).
Run: `python3 scripts/test_patch_cove_bootstrap.py` — Expected: PASS (unchanged behaviour).

- [ ] **Step 6: Commit**

```bash
git add app/src/main/assets/cove/cove-patch-deb.sh scripts/test_cove_patch_deb.py
git commit -m "Added: Add shell deb patcher for Cove client-side package patching"
```

---

### Task 2: APK delivery — installer helper, bootstrap + startup install, Robolectric tests

**Files:**
- Create: `app/src/main/java/com/termux/app/CoveDebPatcherInstaller.java`
- Modify: `app/src/main/java/com/termux/app/TermuxInstaller.java` (call site after line 229)
- Modify: `app/src/main/java/com/termux/app/TermuxApplication.java` (startup thread in the accessible-files branch)
- Test: `app/src/test/java/com/termux/app/CoveDebPatcherInstallerTest.java`

**Interfaces:**
- Consumes: Task 1 asset `cove/cove-patch-deb.sh` with marker line 2 `# COVE_PATCHER_VERSION=1`.
- Produces:
  - `CoveDebPatcherInstaller.PATCHER_VERSION` (`public static final int`, value `1` — must match the script marker).
  - `public static String hookConfigContent(String prefixPath)` → exactly `DPkg::Pre-Install-Pkgs { "<prefixPath>/bin/bash <prefixPath>/libexec/cove/cove-patch-deb.sh --apt-hook"; };\n` (single line + newline).
  - `public static boolean isPatcherCurrent(File scriptFile, int expectedVersion)` — scans the first 5 lines for `COVE_PATCHER_VERSION=`; true iff parsed int equals expected; false on missing/unparseable/IO error.
  - `public static void install(byte[] scriptBytes, int version, File prefixDir) throws IOException` — writes `<prefix>/libexec/cove/cove-patch-deb.sh` (bytes verbatim; owner-executable `0700` via `Os.chmod` following the `TermuxInstaller.java:207` pattern — if Robolectric cannot shadow `Os.chmod`, fall back to `File.setExecutable(true, true)` and note it), `<prefix>/etc/apt/apt.conf.d/99-cove-prefix-patch` (`hookConfigContent(prefixDir.getAbsolutePath())`), and symlink `<prefix>/bin/cove-patch-deb` → `../libexec/cove/cove-patch-deb.sh` (delete existing file/symlink at that path first). Creates parent dirs.
  - `public static void installIfNeeded(Context context)` — reads asset `cove/cove-patch-deb.sh`; if script current **and** hook file content equals `hookConfigContent(...)` **and** bin symlink exists, returns; else delegates to `install(...)` with `new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH)`. Never throws: catch `IOException | RuntimeException`, log via `Logger.logErrorExtended`.
  - `TermuxInstaller`: after bootstrap rename + `writeEnvironmentToFile` succeeds, call `CoveDebPatcherInstaller.installIfNeeded(activity);`.
  - `TermuxApplication.onCreate`: inside `if (isTermuxFilesDirectoryAccessible)` (near lines 71–73), start `new Thread(() -> CoveDebPatcherInstaller.installIfNeeded(this)).start();`.

- [ ] **Step 1: Write the failing tests**

Create `CoveDebPatcherInstallerTest` (Robolectric, style of `TermuxInstallerTest`) with:
- `hookConfigContentIsExact`: assert exact string for prefix `/data/data/com.cove/files/usr`.
- `isPatcherCurrentAcceptsMatchingMarker`: temp file with `# COVE_PATCHER_VERSION=1` on line 2 → true for `1`.
- `isPatcherCurrentRejectsStaleOrMissing`: marker `=0` → false for `1`; nonexistent file → false.
- `installWritesPatcherHookAndSymlink`: `Files.createTempDirectory` prefix; synthetic script bytes; assert script exists + executable, hook file content equals `hookConfigContent(prefix.getAbsolutePath())`, `bin/cove-patch-deb` is a symlink with target `../libexec/cove/cove-patch-deb.sh`.
- `installIsIdempotent`: run `install` twice; contents unchanged, no exception.

- [ ] **Step 2: Run tests to verify they fail (CI)**

Standing constraint: no local Gradle on device. Push a test-only commit on the implementation branch and watch the Unit tests workflow.
Expected: FAIL with `cannot find symbol: CoveDebPatcherInstaller` in `:app:testDebugUnitTest`.

- [ ] **Step 3: Implement `CoveDebPatcherInstaller` + both call sites**

Per Interfaces above. In `TermuxInstaller`, place the call immediately after `TermuxShellEnvironment.writeEnvironmentToFile(activity);` (line 229), still inside the success path before `activity.runOnUiThread(whenDone);`. In `TermuxApplication`, place the thread start inside the final `if (isTermuxFilesDirectoryAccessible)` block (lines 71–73).

- [ ] **Step 4: Run tests to verify they pass (CI)**

Push; Expected: Unit tests workflow green (new test class executed) and Build workflow green (APK builds with the new asset).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/termux/app/CoveDebPatcherInstaller.java app/src/main/java/com/termux/app/TermuxInstaller.java app/src/main/java/com/termux/app/TermuxApplication.java app/src/test/java/com/termux/app/CoveDebPatcherInstallerTest.java
git commit -m "Added: Install client deb patcher into Cove prefix at bootstrap and startup"
```

---

### Task 3: CI wiring for the fixture tests

**Files:**
- Modify: `.github/workflows/run_tests.yml`

**Interfaces:**
- Consumes: Task 1 `scripts/test_cove_patch_deb.py` (needs `python3` + `dpkg-deb` on the runner; both ship with `ubuntu-latest`).
- Produces: the Unit tests job fails if the patcher regresses.

- [ ] **Step 1: Add the step**

After the `Execute tests` step add:

```yaml
    - name: Test Cove deb patcher (host fixtures)
      run: |
        python3 scripts/test_cove_patch_deb.py
```

- [ ] **Step 2: Verify in CI**

Push; Expected: Unit tests workflow green with the new step's output showing `OK` (unittest summary). If the step fails with `dpkg-deb: command not found`, add `sudo apt-get update && sudo apt-get install -y dpkg-dev` before it and re-push.

- [ ] **Step 3: Commit**

```bash
git add .github/workflows/run_tests.yml
git commit -m "Added: Run Cove deb patcher fixture tests in CI"
```

---

### Task 4: On-device acceptance + builder-verification closure

**Files:** none (manual checklist; record outcomes in the PR description).

**Interfaces:**
- Consumes: APK + patched bootstrap from CI artefacts of Tasks 1–3.
- Produces: recorded pass/fail per check below; any failure goes back to the owning task (Task 1 script / Task 2 delivery) before re-testing.

- [ ] **Step 1: Fresh-install path**

Install CI APK in Cove alongside stock Termux; complete the patched-bootstrap picker; open a session. Confirm `$PREFIX/libexec/cove/cove-patch-deb.sh`, `$PREFIX/etc/apt/apt.conf.d/99-cove-prefix-patch`, and `$PREFIX/bin/cove-patch-deb` exist before any `pkg` use.

- [ ] **Step 2: Spec acceptance checks 2–7 (verbatim run)**

1. `pkg update && pkg install -y nano` succeeds; `nano --version` runs; `update-alternatives --display editor` shows `com.cove` paths; `grep -a com.termux $PREFIX/bin/nano` finds nothing.
2. `pkg install -y python3`; `python3 -c 'import sysconfig; print(sysconfig.get_path("stdlib"))'` prints a `com.cove` path; `pkg-config --variable=prefix python3` prints the `com.cove` prefix.
3. `apt full-upgrade` (including `apt`/`dpkg`/`sed`/`tar`/`termux-tools`) completes; then `pkg install -y wget` still works.
4. `dpkg -V nano` clean; `grep -rl com.termux $PREFIX/bin $PREFIX/lib $PREFIX/libexec $PREFIX/etc $PREFIX/share` finds nothing from packages (`var/`, cache, `$HOME` excluded).
5. Failure injection: corrupt a deb (`head -c 1000 deb > deb.bad`) and run `cove-patch-deb deb.bad` → non-zero exit, file unchanged. Also confirm a failing hook aborts an apt transaction before unpack (use `-o DPkg::Pre-Install-Pkgs` override with a failing script on a reinstall).
6. Local-deb hook check (builder verification 2): `apt install -y ./some-downloaded.deb` (a stock deb) triggers the hook and installs patched; record pass/fail — if apt does not hook local debs, record that the manual `cove-patch-deb` path is the documented route and stop.
7. Upgrade path: install the previous-APK Cove (already bootstrapped), then install the new APK over it without clearing data; hook files present and `pkg install -y <new pkg>` works.
8. Stock Termux on the same device: `pkg install -y nano` (reinstall) still works; no `com.cove` leakage into stock's prefix.

- [ ] **Step 3: Builder-verification closure**

Record in the PR description: Task 1 spike results (hook cwd/env); `dpkg-deb --build` `md5sums` behaviour found in Task 1 Step 4; timing of `pkg install -y python3` (large-deb xz cost) and whether `XZ_DEFAULTS=-1` tuning is needed — if install of `python3` takes over ~2 minutes of pure repacking, file a follow-up issue rather than tuning blindly here.

- [ ] **Step 4: No commit**

Checklist outcomes go in the PR description. If a check fails, fix in Task 1/2 scope, re-run `python3 scripts/test_cove_patch_deb.py` and CI, then repeat the failed device check.
