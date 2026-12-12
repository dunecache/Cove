# Cove local bootstrap via file picker — design

Status: Approved (sheet UI approved 2026-12-12). Date: 2026-12-12.
Builds on: `2026-12-12-cove-package-rename-design.md` (Cove identity,
`com.cove`). Shipping the patched bootstrap *into* the app is replaced
by the user supplying it at first launch.

## Intent

Make Cove usable side-by-side with stock Termux without rebuilding
bootstrap packages. The user downloads the stock bootstrap zip,
patches its baked-in prefix (`com.termux` → `com.cove`) with a small
script (runnable inside stock Termux on the same device), and Cove's
installer picks that file at first launch instead of the embedded
stock zip whose binaries point into stock's sandbox.

## Picker-first install flow (sheet UI)

Trigger: `TermuxInstaller.setupBootstrapIfNeeded` finds `$PREFIX`
empty/absent (fresh install or cleared data) — i.e. exactly when an
install is about to happen. Before extraction, `TermuxActivity`
shows a **bottom sheet** over the empty terminal (Quiet Termux sheet
language: `qt_bg` surface, 28dp top radius, 300ms slide-up,
reduced-motion respected), never a stock alert dialog:

- Header: “Set up Cove” (Jakarta 17/600, ink). Body (Jakarta, mute):
  “Cove needs a Linux environment to start. Choose the patched
  bootstrap you prepared — bin/bash, apt and tools then live in
  Cove's own folder.”
- **Choose patched zip…** — full-width leaf pill (`qt_leaf` bg,
  `qt_on_leaf` text). Launches `ACTION_OPEN_DOCUMENT`
  (zip mime types) through the existing legacy `onActivityResult`
  idiom in `TermuxActivity` (new request-code constant; no new
  dependencies). Picker cancel returns to the sheet unchanged.
- **Use built-in instead** — plain text button with caption
  “Built-in uses stock paths — apt won't work with it.” Proceeds
  with today's embedded JNI zip. This is the way out; the app never
  hard-blocks on the picker.
- Caption line (JetBrains Mono, mute): the patched archive identity
  — “bootstrap-aarch64-cove.zip · made by patch-cove-bootstrap.py”.
- Scrim tap does nothing (persistent until a choice); the built-in
  button is the only dismissal-with-install path.
- Sheet states, all inside the same sheet:
  - *Wrong file:* body swaps to clay/bad-accented plain words —
    “That file isn't a bootstrap archive. Pick another, or use the
    built-in” — buttons stay; nothing installs. (Sanity check:
    non-empty; contains `SYMLINKS.txt` and `bin/bash` entries.)
  - *Copying/checking:* primary button becomes a leaf progress bar
    with mono filename, “Checking…”, then extraction progress.
  - *Done:* leaf check + “Bootstrap installed”, brief beat, sheet
    slides away to the greeting shell.
- Sheet is shown only while an install is pending; after a
  successful install it never appears again (prefix exists).
  On result: stream-copy the picked file to the app-private
  `files/bootstrap-cove.zip` (overwriting any previous copy), then
  proceed with the normal install.

## Installer preference order

`TermuxInstaller.loadZipBytes()` gains a first source:

1. App-private `files/bootstrap-cove.zip` if present and non-empty
   (the picker-copied file) — returned as bytes like today's JNI path.
2. Embedded JNI zip (unchanged byte array) as fallback.

All downstream extraction, `SYMLINKS.txt` handling, permissions, and
the atomic rename stay byte-for-byte identical. Clearing app data
removes the private zip, so the picker appears again on next fresh
install — accepted (it also serves as the "reinstall bootstrap" path).

## Patch script (deliverable alongside this feature)

`scripts/patch-cove-bootstrap.py`, run in stock Termux on the device:

1. Downloads (or takes a path to) stock `bootstrap-aarch64.zip` for
   the version pinned in `app/build.gradle`; verifies its SHA-256
   against the pinned value and aborts on mismatch.
2. Rewrites `/data/data/com.termux/files` → `/data/data/com.cove/files`
   in every entry: plain replacement in UTF-8-decodable (text)
   entries; length-preserving replacement padded with `\0` in binary
   entries so ELF offsets/strings stay valid.
3. Rescans the output; fails loudly listing any entry still
   containing `/data/data/com.termux`.
4. Writes `~/Downloads/bootstrap-aarch64-cove.zip` and prints its
   SHA-256 (for the user's record; the app does not pin it in v1).

## Approaches considered

1. **File picker at install, asked via bottom sheet (chosen).** No
   storage permission needed (SAF grants per-file access), works on
   any Android version, bootstrap is swappable by clearing data — no
   app rebuild to iterate. Sheet (not stock dialog, not a wizard
   screen) matches the one-screen + sheets information architecture.
2. **Fixed Downloads path.** Simpler code, but needs storage
   permission before first-launch install and breaks under scoped
   storage on modern Android. Rejected by user.
3. **Proper bootstrap rebuild (cove-packages, approach B).**
   Correct long-term; deferred until the picker flow proves the
   patched bootstrap viable (or exposes why it isn't).

## Non-goals

- No runtime bootstrap swapping after install; no apt-repo hosting;
  no app-side checksum pinning of the patched zip (sidecar later if wanted).
- No changes to extraction logic, `SYMLINKS.txt` semantics, or the
  embedded fallback.

## Acceptance checks

1. Fresh Cove install with no file chosen: setup sheet appears;
   embedded path still installs and opens a shell (degraded packages, as today).
2. Pick the patched zip: sheet shows checking → installing → done,
   installer extracts it, `apt update` and `pkg install -y nano`
   work inside Cove side-by-side with stock.
3. Pick a non-bootstrap zip: sheet shows the inline wrong-file
   message, install does not proceed with garbage.
4. Clear data → dialog appears again; second install reuses the
   picker-copied private zip without re-picking within same data.
5. PR CI green (Build + Unit tests) on the fork.
