# Quiet Termux: composer + keys row — design

Status: awaiting approval. Date: 2026-12-12.
Companion material (not in this repo): `quiet-termux-spec.md` and
`termux.html` prototype in `~/storage/downloads/`.

## Intent

First increment of the Quiet Termux redesign: a bottom composer and a
one-row expandable keys row that feed the **existing** terminal. The
actual `TerminalView` rendering is not redesigned in this increment.

## Why this order

- Lowest-risk slice: app-module UI only, no emulator parsing changes.
- Proves the new input model (composer as primary typing surface) while
  the plain terminal remains fully underneath.
- Blocks/OSC 133, suggestions, and sheets are later components that
  build on the input behavior settled here.

## Goals (v1)

1. Always-visible composer at the bottom with a send button.
2. One-row keys row below it, expandable via `•••`.
3. Send semantics (below) covering execute, type-only, and empty-enter.
4. Tapping the terminal keeps today's behavior unchanged.

## Non-goals (v1)

- No changes to `TerminalView`, `TerminalRenderer`, or
  `terminal-emulator` (no OSC 133 parsing, no block model).
- No ghost suggestions, history sheet/search, or suggestion chips.
- No honoring of custom `extra-keys` from `termux.properties` — v1 uses
  the prototype's fixed key rows. Rewiring existing config is a later
  increment (known, accepted v1 regression risk).
- No detection of full-screen apps or password prompts; staged text
  goes to whatever is at the terminal prompt, exactly as typing would.

## Behavior spec

| Composer state | Action | Result |
|---|---|---|
| Has text | Tap send (↑) or keyboard Enter | Text + Enter written to current session; command executes; composer clears |
| Has text | Long-press send (~400 ms) | Text only written to session, **no Enter**; composer clears; haptic tick confirms staging |
| Empty | Tap or long-press send | Enter only (`\r`) written to session — submits staged text or an empty line, as pressing Enter in the terminal today |
| Empty after staging | Tap send | Submits the staged line |

- Composer is single-line; keyboard Enter acts as tap-send.
- After a type-only send, typing more in the composer and sending again
  appends more text to the same terminal line. Enter only goes out on a
  send from an empty composer (or tap-send with text, which appends
  Enter immediately).
- Long-press discoverability: the composer's context line shows
  "hold ↑ to type only" until the first long-press, then drops the hint.

## Keys row (v1)

Fixed prototype rows; `•••` toggles the expanded rows.

- Collapsed: `esc` `tab` `ctrl` `/` `↑` `↓` `•••`
- Expanded: `alt` `-` `|` `~` `←` `→` `$` `home` `end` `pgup` `pgdn` `>` `&` `"`

Semantics:

- Keys dispatch through the same session/key handling the current
  extra-keys buttons use (escape sequences via the existing key-code
  path), so shell and full-screen apps behave as today.
- `ctrl` (and `alt`) latch: the next character-producing key or send is
  sent modified (e.g. latched Ctrl + `c` interrupts the foreground
  process), then the latch clears. Latch visual state must be obvious.
- Printable keys insert at the composer cursor when the composer is
  focused, otherwise go to the session.
  (Builder to confirm against current extra-keys wiring during planning.)

## Layout

```
┌──────────────────────────────┐
│                              │
│        TerminalView          │  unchanged; shrinks to fit footer
│                              │
├──────────────────────────────┤
│ ❯  type a command…        ↑  │  composer + send
│ esc tab ctrl /  ↑   ↓   •••  │  keys row (expandable)
└──────────────────────────────┘
```

- The footer replaces the current swipeable toolbar pager in the app's
  terminal layout; closing/opening with swipes is not retained in v1.
- Footer sits inside the existing root layout so IME/fullscreen
  workarounds in the activity keep applying.

## Focus behavior

- Composer focused: soft keyboard types into the composer.
- Terminal tapped: focus returns to the terminal as today; soft
  keyboard types directly into the session.
- No behavior loss vs. stock: every path that works today still works.

## Implementation boundaries

- App module only (`app/`): terminal layout, activity/view-client
  wiring, new composer/keys views. Existing session-write and
  key-dispatch APIs are reused; `terminal-view` and
  `terminal-emulator` modules are untouched.
- Exact file-level wiring is settled in the implementation plan, not
  here, but it must stay inside these boundaries.

## Approaches considered

1. **Tap executes; long-press types only (chosen).** Fast default path
   (one tap per command), staging available as an explicit exception.
   Needs a hint + haptic so the long-press is discoverable.
2. **Tap always executes (text + Enter).** Simplest and fastest, but no
   way to stage text into the terminal line for review or for programs
   waiting on input.
3. **Two taps execute (text, then Enter).** Adds a review step in the
   terminal line, but taxes every command with an extra tap, creates an
   invisible "pending" state, and risks stray empty Enters. Rejected
   for v1; long-press still offers its staging benefit on demand.

## Risks and mitigations

- Long-press is hidden: hint text until first use + haptic tick.
- Fixed keys regress custom `extra-keys` configs: accepted for v1,
  tracked as a follow-up increment.
- Footer permanently shrinks terminal height: accepted per prototype;
  can revisit with a hide/show toggle later.
- Staging text while a full-screen app runs: same as typing blind
  today; no detection in v1 (raw-mode handling is a later component).

## Acceptance checks

1. Type a command in the composer, tap send: it runs in the terminal.
2. Type, long-press: text appears on the terminal line, does not run;
   tap send on the now-empty composer: it runs.
3. Empty composer, tap send: an Enter reaches the terminal.
4. Latched Ctrl + `c` interrupts a running process (e.g. `sleep`).
5. Tap terminal, type on soft keyboard: goes to the session as today.
6. `vim` (or similar full-screen app) still works via the untouched
   terminal when text is not staged.
7. `•••` expands/collapses the extra keys; latch state visibly clears
   after use.

## Deferred components (from the full spec, later increments)

Block model + OSC 133 parsing, ghost suggestions, history sheet,
sessions sheet, running strip, fix suggestions, first-launch polish,
`extra-keys` config rewiring.
