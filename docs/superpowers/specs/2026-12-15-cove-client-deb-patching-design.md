# Cove client-side deb patching (apt v1) — design

Status: Approved 2026-12-15 (approach 1 picked in conversation; builder
check done, four builder calls settled by the author — see
“Builder-check calls”).
Date: 2026-12-15.
Builds on: `2026-12-12-cove-package-rename-design.md` (identity `com.cove`) and
`2026-12-12-cove-local-bootstrap-design.md` (prefix-patched bootstrap via
picker). This design is the follow-up those docs deferred ("Approach B"):
make downloaded packages work without rebuilding them.

## Intent

Make `pkg install` / `apt install` work in Cove against stock Termux
repositories, by patching `.deb` archives **on-device, before `dpkg`
unpacks them**. Today's patched bootstrap gives a shell and working
bootstrap tools, but every package downloaded afterwards is built for
stock's prefix: its tar members are `./data/data/com.termux/files/usr/...`
(verified on stock `nano`/`bash`/`libandroid-support` debs), so `dpkg`
extracts into stock Termux's sandbox — unwritable by Cove's uid — and
the ELF interpreter/RUNPATH, script shebangs, `conffiles`, maintainer
scripts, and `.pc`/config files inside still reference
`/data/data/com.termux/...`. Patching contents after extraction is too
late; the archive must be rewritten first.

## Why this shape

- **apt-only v1.** `pkg` already dispatches on
  `TERMUX_APP_PACKAGE_MANAGER` (exported at
  `TermuxAppShellEnvironment.java:126`), and Cove ships the
  `apt-android-7` variant only. Pacman has no pre-extraction hook and
  no published bootstrap the app can download (upstream generates one
  with `generate-bootstraps.sh --pm pacman` from
  `service.termux-pacman.dev`); it is a separate follow-up project
  reusing this patcher core for `.pkg.tar.xz`.
- **Client patching, not a rebuilt repo.** Rebuilding
  `termux-packages` for `com.cove` and hosting apt/pacman repos is the
  clean end state but needs a build farm and continuous mirroring —
  deferred when the picker flow was chosen, still deferred here.
- **Shell patcher, delivered by the APK.** A fresh bootstrap contains
  `bash`, GNU `sed`/`tar`/`grep`, `findutils`, `coreutils`, `xz`/`gzip`,
  and `dpkg` (incl. `dpkg-deb`) — but **no** `python3`, `perl`, or `ar`
  (`dpkg` Depends verified on-device; bootstrap package list from
  upstream `generate-bootstraps.sh`). The patcher therefore uses only
  those tools. Spike-verified 2026-12-15: GNU sed 4.10 applies the
  length-preserving substitution from `scripts/patch-cove-bootstrap.py:42`
  (`/data/data/com.termux/` → `/data/data/com.cove/./`, then bare
  `/data/data/com.termux` → `/data/data/com.cove/.`) to a synthetic
  NUL-containing binary and a real 1.3 MB ELF with length preserved,
  NULs and missing trailing newline intact, zero residual occurrences.

## Goals

1. `pkg install -y nano` and upgrades work in Cove from `termux-main`;
   the same mechanism covers `x11`/`root`/`tur` repo debs (not separate
   acceptance criteria in v1).
2. `apt full-upgrade` survives upgrades of `apt`, `dpkg`, `sed`, `tar`,
   `termux-tools` themselves, and the patcher keeps working afterwards.
3. Installed files contain no residual `/data/data/com.termux`
   references in package payloads (binaries, scripts, configs,
   symlink targets); `dpkg -V` stays clean.
4. Existing Cove installs gain the feature on APK update — no clearing
   app data, no regenerating the patched bootstrap.
5. Failure is safe: any patcher error aborts the apt transaction
   before `dpkg` unpacks anything, leaving the original `.deb`
   byte-identical.

## Non-goals

- Pacman variant (follow-up; apt and pacman `$PREFIX` databases cannot
  coexist, and switching managers means a wipe + different bootstrap).
- Hosted Cove package repositories / rebuilt packages.
- Automatic patching of manual `dpkg -i foo.deb` (bypasses apt). A
  manual `cove-patch-deb` command is shipped for that path instead.
- Making the embedded-stock-bootstrap fallback fully apt-capable: the
  hook files will be present, but stock `apt`/`dpkg` binaries
  themselves hardcode `com.termux` paths, so packages remain broken
  there, exactly as the picker sheet already warns.
- Special handling for the glibc repo (same path rewrite applies;
  `.../usr/glibc/...` members rename with the tree; untested in v1).

## Constraints (verified facts)

- **Hook semantics** (apt source `apt-pkg/deb/dpkgpm.cc`,
  `RunScriptsWithPkgs`, called before the dpkg install recursion):
  `DPkg::Pre-Install-Pkgs` commands run via `/bin/sh -c`, receive
  absolute `.deb` paths on stdin (default protocol v1: one per line,
  `APT_HOOK_INFO_FD` set), and a non-zero exit aborts the transaction
  (`return false`) before unpacking. Hook working directory on Termux
  apt to be confirmed by spike (see Builder verifications).
- **Deb anatomy on Termux:** `ar` members `debian-binary`,
  `control.tar.xz`, `data.tar.xz`; data members
  `./data/data/com.termux/files/usr/...`; `control.tar` carries
  `control`, `conffiles` (absolute old-prefix paths), `postinst`/`prerm`
  (shebang `#!/data/data/com.termux/files/usr/bin/sh`) — and **no
  `md5sums`** in the samples verified (`bash`, `nano`,
  `libandroid-support`); all Termux repos are built by the same build
  system, but the patcher treats a shipped `md5sums` as a special
  case and regenerates it over the patched tree instead of
  sed-patching hashes (builder-check call, step 6). Installed
  `var/lib/dpkg/info/*.md5sums` are generated by `dpkg` at install
  time, so a repacked tar otherwise yields consistent
  `.list`/`.md5sums` with no manual regeneration.
- **No `ar` in a fresh bootstrap:** rebuilds go through
  `dpkg-deb --build`; extraction via `dpkg-deb -e` / `--fsys-tarfile`.
- Patcher and hook config live outside dpkg-owned files
  (`$PREFIX/libexec/cove/`, `$PREFIX/etc/apt/apt.conf.d/`), so package
  upgrades never delete or overwrite them; `dpkg` only removes files
  it owns.
- The patcher runs with the *currently installed* tools (hook fires
  before any unpack in the transaction), so upgrading `sed`/`tar`/
  `dpkg` in the same transaction cannot break the in-flight patch.
- Standing repo constraints from earlier plans: no local Gradle build
  on the Termux device (verification is GitHub CI + on-device manual
  checklist); Conventional Commits; arm64-only.

## Approaches considered

Scope was picked first (conversation, 2026-12-15):

- **A — apt-only v1 with client repacking (chosen)**, pacman later.
- B — both managers in v1: rejected, pacman has no clean
  pre-extraction hook and no app-downloadable bootstrap; doubles the
  bootstrap CI work.
- C — rebuilt `cove-packages` repo: rejected for now, build-farm and
  hosting cost; remains the long-term replacement (this patcher
  no-ops on already-Cove debs, so it stays harmless if C lands).

Patcher runtime for A (conversation, 2026-12-15):

1. **Bash + bootstrap tools, shipped as an APK asset (chosen).** See
   spike result above. Edge cases (`-print0` filename handling,
   symlink retargeting, same-inode rewriting) are handled
   by fixture tests.
2. Python patcher with `python3` embedded in the patched bootstrap:
   cleanest code (streaming `tarfile`), but the bootstrap must grow a
   Python dependency chain via two supply paths (CI deb extraction
   and the local picker script copying stock's tree, which may not
   have Python) — rejected for v1.
3. Java patcher in the APK behind a localhost-socket bash stub:
   byte-exact and APK-updatable, but adds a listener lifecycle, a
   local auth token, a dead-process failure policy, and a
   commons-compress dependency — rejected as most machinery.
4. Native C patcher binary: dropped — new NDK module plus hand-rolled
   tar/xz is strictly more work than (3) for the same result.

## Design

### Components

1. **`app/src/main/assets/cove/cove-patch-deb.sh`** (new) — the
   patcher. Pure bash over bootstrap tools (`bash`, `sed`, `tar`,
   `xz`, `grep`, `find`, `xargs`, `coreutils`, `dpkg-deb`). First-line
   version marker comment (`# COVE_PATCHER_VERSION=<n>`) is the
   staleness signal for component 2. Modes:
   - `--apt-hook`: read absolute deb paths from stdin (one per line).
   - Otherwise: treat arguments as deb paths (manual use).
   Internal constants `OLD_PREFIX=/data/data/com.termux`,
   `NEW_PREFIX=/data/data/com.cove` at the top of the script (single
   place to change if the identity ever changes; test fixture
   overrides them via environment for host CI).
2. **APK-asset delivery into `$PREFIX`** (`TermuxInstaller` +
   `TermuxApplication`):
   - After a successful bootstrap extraction (post `renameTo` in
     `TermuxInstaller.setupBootstrapIfNeeded`), install:
     - `$PREFIX/libexec/cove/cove-patch-deb.sh` (mode `0700`),
     - `$PREFIX/etc/apt/apt.conf.d/99-cove-prefix-patch` (mode `0644`)
       containing one line:
       `DPkg::Pre-Install-Pkgs { "/data/data/com.cove/files/usr/bin/bash /data/data/com.cove/files/usr/libexec/cove/cove-patch-deb.sh --apt-hook"; };`
       The hook file is generated in Java from
       `TermuxConstants.TERMUX_PREFIX_DIR_PATH` so it cannot drift
       from the compile-time prefix; the script is copied verbatim
       from assets.
     - `$PREFIX/bin/cove-patch-deb` as a symlink to
       `../libexec/cove/cove-patch-deb.sh` for manual use.
   - At app startup (`TermuxApplication.onCreate`, background thread,
     after `TermuxBootstrap` init): if any of the three files is
     missing, or the installed script's version marker differs from
     the asset's, rewrite them (temp file + atomic rename). This is
     what upgrades existing installs and self-heals deletions. It is
     a no-op in the common case (one small read/compare).
   - Writes never fail app startup: errors are logged, not fatal —
     a missing hook degrades to today's behaviour (broken packages),
     which the log and docs must make visible.
3. **Repack algorithm** (per deb, in the patcher):
   1. *Skip already-patched:* if the data member names
      (`dpkg-deb --fsys-tarfile <deb> | tar tf -`) **and** the control
      contents (`dpkg-deb --ctrl-tarfile <deb> | tar -xO -`) are both
      free of `OLD_PREFIX`, exit 0 for this deb. (Covers Cove-built
      local debs and any future hosted repo, and makes no assumption
      that a clean payload implies clean maintainer scripts:
      meta-packages with only a `postinst` still get patched.
      Builder-check call.)
   2. `mktemp -d` under `$TMPDIR`; `trap` cleanup on exit. Extract:
      `dpkg-deb -e <deb> <work>/DEBIAN` and
      `dpkg-deb --fsys-tarfile <deb> | tar -xpf - -C <work>`
      (preserves modes; yields `<work>/data/data/com.termux/...`).
   3. Rename the payload tree if present:
      `mv <work>/data/data/com.termux <work>/data/data/com.cove`
      (absent for meta-packages; payloads in Termux-built debs are
      always under this tree, `usr/glibc/...` included).
   4. Patch contents of every regular file under `<work>/data`:
      select with `grep -rlZ -- "$OLD_PREFIX"` (binary-aware). Rewrite
      each hit *in place through its existing inode* — `sed` the two
      length-preserving expressions (with-slash first) into a temp
      file at the work root, then `cat` it back over the original —
      instead of `sed -i`. Same expressions for text and binary — no
      branch — so `.pc` files, configs, scripts, and ELFs all take
      the proven path. Same-inode rewriting preserves mode and
      hardlinks (patching one ex-hardlink patches the shared inode;
      the other selected path then re-runs as a no-op) and never
      needs a writable directory. For a read-only file, record its
      mode, `chmod u+w`, patch, restore. Recorded mtime (epoch
      seconds) is likewise restored after patching, so `.pyc`
      source-mtime validation and build-system timestamps behave as
      in stock. (Builder-check calls.)
   5. Retarget symlinks under `<work>/data` whose targets contain
      `OLD_PREFIX`: same two substitutions applied to the target
      string, `ln -sfn`, recorded mtime restored with `touch -h`.
      Relative symlinks untouched.
   6. Patch every regular file in `<work>/DEBIAN` the same way
      (maintainer-script shebangs/bodies, `conffiles` paths,
      `control` if present) — *except* a shipped `md5sums`, whose
      hashes a sed pass would stale: if present, regenerate it over
      the renamed, patched tree (`md5sum` per regular payload file,
      paths in the `data/data/com.cove/...` form `dpkg` writes to
      `info/*.md5sums`) instead of rewriting it. Maintainer-script
      modes after `dpkg-deb -e`/`--build` are a builder verification
      (below).
   7. Residual scan: `grep -rl "$OLD_PREFIX"` over `<work>/data` and
      `<work>/DEBIAN` contents, plus member-name scan of the tree.
      Any hit aborts the whole hook run (step 9).
   8. Rebuild: `dpkg-deb --build -Zxz <work> <deb>.cove-tmp` in the
      deb's own directory, verify with `dpkg-deb -I` and a member
      listing scan (contains `com.cove`, never `com.termux`), then
      atomic `mv` over the original deb. Original is untouched until
      this rename.
   9. Any failure: print `cove-patch-deb: <deb>: <reason>` to stderr,
      exit non-zero. Apt then aborts before `dpkg` unpacks; other
      debs already repacked in this run are valid Cove debs and are
      harmless leftovers in the cache.
   Logging on success is one quiet line per deb on stderr; the hook
   must never consume stdin beyond the deb list.
4. **Direct-`dpkg -i` path:** documented, not hooked. README/manual
   note (small docs addition is a builder call): run
   `cove-patch-deb foo.deb && dpkg -i foo.deb`.

### Files changed

- Create: `app/src/main/assets/cove/cove-patch-deb.sh`
- Modify: `app/src/main/java/com/termux/app/TermuxInstaller.java`
  (install-after-extract; factored helper taking target dirs so it is
  testable without the real `/data/data/...` paths)
- Modify: `app/src/main/java/com/termux/app/TermuxApplication.java`
  (startup re-assert on a background thread)
- Create: `scripts/test_cove_patch_deb.py` — host-side unittest in
  the style of `scripts/test_patch_cove_bootstrap.py`: builds fixture
  debs with `dpkg-deb --build` (text+binary+symlink+hardlink+
  read-only-file payload, spaced filename, postinst+conffiles, a
  meta-package with only a postinst, a deb shipping control
  `md5sums`, `data.tar.xz` and `data.tar.gz` variants, very long
  single-line file; asserts mode, hardlink identity, and mtime
  preservation on patched files), runs the
  patcher with env-overridden prefixes/tool paths, asserts member
  names, byte-level binary patch correctness, script/`conffiles`
  rewriting, `dpkg-deb -I` parses, idempotent second run, and
  original-untouched on induced failure.
- Modify: `.github/workflows/run_tests.yml` — run the Python fixture
  test alongside `./gradlew test` (ubuntu runners have bash, GNU
  sed/tar/xz, and `dpkg-deb`).
- Java unit test for the installer helper is a builder call (only if
  the temp-dir factoring makes it cheap); the shell fixture tests are
  the required coverage.

`scripts/patch-cove-bootstrap.py` is **unchanged**: bootstrap patching
and deb patching are independent; the picker/CI bootstrap flow needs
no new steps.

### Accepted limitations

- Payloads containing device nodes or hardlinks fail tar extraction
  as the app uid (`mknod`/`link` are denied sandbox-wide on Android —
  verified on-device 2026-12-15, and stock `dpkg` fails identically)
  and abort the transaction safely. No such payload is known in
  Termux repos (bash/busybox sampled: zero hardlink members);
  regular files, dirs, fifos, and symlinks are covered (fifos are
  excluded from content patching by `-type f` selection).
- Byte-scan patching cannot see old-prefix strings inside compressed
  or encoded payloads nested in a file (e.g. a jar/zip embedded in a
  package). The installed-tree grep in acceptance checks is how such
  a package would surface; v1 accepts it.
- A token `/data/data/com.termux` immediately followed by `[A-Za-z0-9_]`
  (not a path separator) would be rewritten to `com.cove/.<rest>` —
  no such token is known in package payloads (occurrences are paths
  followed by `/`, NUL, quote, space, `:`, or newline); residual scan
  cannot detect this, noted as a known theoretical corruption.
- Embedded self-hashes (binaries hashing their own resources) could
  break; none known in termux-main payloads. `.pyc` validation is
  preserved by the mtime restore in step 4 (source mtime/size are
  both unchanged by length-preserving edits).
- xz recompression per package adds install time proportional to
  package size (builder measures a Python-sized deb; level/threading
  tuning is a builder call within `dpkg-deb --build` limits).

### Builder-check calls

Settled by the author after the builder check (2026-12-15); each is
an implementation strengthening, not a scope change:

1. **`md5sums` if shipped** — regenerate over the patched tree
   (step 6), never sed-rewrite hashes; without this, Goal 3
   (`dpkg -V` clean) silently breaks on any repo that ships one.
2. **Clean payload ≠ clean package** — the skip check (step 1)
   covers control contents too, and steps 2–3 tolerate a missing
   payload tree (meta-packages with old-prefix maintainer scripts).
3. **Read-only payloads** — same-inode rewrite (step 4) needs no
   writable directory and preserves hardlinks; a read-only file is
   `chmod u+w` only for the write, mode restored. Device-node
   payloads abort safely (accepted limitation).
4. **mtimes preserved** (epoch seconds, steps 4–5) so `.pyc`
   validation and build timestamps match stock behaviour.

## Acceptance checks

CI:
1. `scripts/test_cove_patch_deb.py` passes in the Unit tests workflow
   (fixture cases listed under Files changed), and existing Gradle
   unit tests stay green.

On-device manual (Cove with patched bootstrap, side-by-side stock):
2. `pkg update && pkg install -y nano` succeeds; `nano` runs;
   `update-alternatives --display editor` shows `com.cove` paths;
   no `com.termux` bytes in the installed `nano` binary.
3. `pkg install -y python3`; `python3 -c 'import sysconfig;
   print(sysconfig.get_path("stdlib"))'` prints a `com.cove` path;
   a `.pc` file (`pkg-config --variable=prefix python3`) reports
   `com.cove`.
4. `apt full-upgrade` including `apt`/`dpkg`/`sed`/`tar`/
   `termux-tools` completes; a subsequent `pkg install -y wget`
   still works (hook and patcher survived).
5. `dpkg -V nano` is clean; a grep for `com.termux` over
   `$PREFIX/{bin,lib,libexec,etc,share}` (excluding `var/`, `tmp/`,
   cache, and `$HOME`) finds nothing installed from packages.
6. Failure injection: truncate a downloaded deb in the apt cache;
   `cove-patch-deb` on it exits non-zero and leaves the file
   unchanged; a hook-aborting scenario shows apt stopping before
   any unpack.
7. Upgrade path: previous-APK Cove install (bootstrap already
   extracted) + new APK → hook files present, `pkg install` works,
   without clearing data. Stock Termux `pkg install` still works
   throughout (no cross-sandbox leakage).

## Builder verifications (spike list for the plan)

Settle each with a small on-device or host experiment during
implementation; none changes the design unless the answer is
surprising, in which case stop and re-open it:

1. Hook runtime environment on Termux apt 2.8.1: working directory,
   env (`APT_HOOK_INFO_FD`, `DPKG_FRONTEND_LOCKED`), and confirmation
   that hook stderr reaches the user and non-zero exit aborts.
2. `apt install ./local.deb` also triggers the hook with an absolute
   path (else the manual command is the only local-deb path).
3. `dpkg-deb --build` output equivalence vs a stock deb beyond the
   intended changes: maintainer-script modes in `control.tar`,
   `control.tar` member set/order, `Installed-Size` handling.
4. `data.tar.gz` (and any `.zst`) payloads extract/rebuild cleanly
   through `--fsys-tarfile` + `-Zxz` rebuild.
5. Large-package timing: patch `python3`/`nodejs`-sized deb on
   device; if xz level dominates, evaluate `XZ_DEFAULTS` or
   `-Zgzip` trade-off and record the choice.
6. Same-inode rewrite of a multi-MB single-line file (minified JS
   fixture in tests) — memory/time sanity.

## Follow-ups

- Pacman variant project: CI-generated pacman bootstrap (patched like
  today's apt bootstrap), `TERMUX_PACKAGE_VARIANT=pacman-android-7`
  build, and a `.pkg.tar.xz` mode in the patcher driven by a `pkg`
  wrapper (`pacman -Sw` → patch cache → `pacman -U`), including
  `.MTREE` regeneration. Separate design.
- Hosted rebuilt Cove repos (Approach C) replace client patching
  long-term; the patcher's skip-if-already-Cove check makes the
  transition a no-op rather than a migration.
