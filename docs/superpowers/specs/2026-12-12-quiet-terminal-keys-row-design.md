# Quiet Terminal keys row (revision) — design

Status: approved concept, awaiting doc approval to build. Date: 2026-12-12.
Source prototype: `terminal (1).html` in `~/storage/downloads/`.
Supersedes: the keys-row layout in
`2026-12-12-quiet-termux-composer-design.md` (composer, tokens, and
long-press send sections of that doc are unchanged).

## Intent

Replace the shipped expandable 7-column keys row with the refined
8×2 always-visible row from `terminal (1).html`, extended with a
flick-fan for crucial symbol keys that a fixed row cannot show
(`|`, `` ` ``, `~`, `^`, `\`, `_`), and a `≡` sessions key with
tap/hold actions.

## Layout (final, with end/↑ swap)

```
esc   /    -   home  end   ↑   pgup   ≡
tab  ctrl alt shift  ←    ↓    →   pgdn
```

- 8 equal columns × 2 rows, always visible (no expand/collapse).
- `↑`/`↓` share column 6; `home`/`end` adjacent at columns 4–5.
- Size/style per prototype, token-mapped: 42dp tall keys, 8dp radius,
  JetBrains Mono 11.5sp, flat transparent at rest in `qt_mute`,
  pressed = `qt_raise`/`qt_ink` clipped ripple, latched =
  `qt_leaf`/`qt_on_leaf` + underline (non-colour cue retained).
  2dp gaps between keys; `qt_line` divider above the row.

## Flick fan (long-press variants)

- Tap = base key (unchanged dispatch).
- Hold (~300ms, haptic tick) on a variant key opens two ghost pills
  (min 56dp, raised `qt_raise`+`qt_line` style, `qt_leaf` when
  selected) above and below the key, connected by a stem:
  slide up selects the top variant, slide down the bottom,
  back to centre selects nothing, release on centre fires the
  base key, sliding far sideways cancels.
- Zone crossings fire haptic ticks; release on a variant fires it
  with a stronger tick. Reduced-motion/switch access: fan opens
  persistently and ghosts are tapped directly.
- Variant keys carry a tiny stacked-dots mark (top-right corner).
  Hint line rotates in “Hold a key, slide for variants” until the
  first successful flick (session-scoped, like the send hint).

Variant map (only keys with a memorable pairing get a fan):

| Base | Flick up | Flick down |
|---|---|---|
| `esc` | `` ` `` | `~` |
| `/` | `\|` | `\` |
| `-` | `^` | `_` |

## Other hold behaviours

- Arrows and `pgup`/`pgdn`: hold auto-repeats (after the same hold
  threshold), like a physical key.
- `≡`: tap opens the existing sessions drawer
  (`openDrawer(Gravity.LEFT)`); hold creates a new session.
  Neither consumes an active latch.

## Latches and dispatch (unchanged plumbing)

- `ctrl`/`alt`/`shift` latch (tap toggles, combinable), consumed by
  the next tap or flick, composing with the existing send-latch
  handling (modified first character on composer send).
- Focus rules unchanged: composer focused → tap/flick inserts text
  at the cursor (with `shift` transforming `/`→`|` and `-`→`_` as in
  the prototype); terminal focused → dispatched to the session via
  the existing extra-keys handling. `shift` now also reads through
  `readSpecialButton` for hardware-key users like ctrl/alt.
- `esc` is a plain Escape dispatch; the prototype's
  esc-clears-composer behaviour does not port.

## Approaches considered

1. **Adopt terminal (1) 8×2 + flick fan (chosen).** Every key
   visible/tappable, missing symbols one flick away, sessions in
   the thumb zone. Costs a permanently taller footer (~86dp).
2. **Keep #3 expandable row, add missing keys as third row.**
   Preserves collapsed height but buries crucial keys behind `•••`
   and keeps two competing layouts.
3. **Keep #3 row, add only flick fans.** Smaller change, but the
   user explicitly preferred the (1) placement/order.

## Non-goals

- No `TerminalView`/emulator changes; no block/OSC 133 work.
- Web-only refinements from the prototype (`#lower` strip,
  Keys higher/lower nudges, visualViewport estimation) not ported —
  the Android footer already sits above the IME.
- Custom `extra-keys` config rewiring remains the deferred
  post-v1 follow-up.

## Acceptance checks

1. Row matches the final order above, including `end` before `↑`.
2. Hold `/`, slide up, release → `|` reaches composer/session;
   slide down → `\`; release on centre → `/`.
3. Hold `esc` → `` ` `` / `~`; hold `-` → `^` / `_`.
4. Hold `↑` auto-repeats; tap `≡` opens sessions drawer;
   hold `≡` creates a new session.
5. Latch ctrl, then flick `/` up → Ctrl+`|` path dispatched and
   latch cleared (visual + underline reset).
6. Shift-latch + `/` tap with composer focused inserts `|`.
7. Reduced-motion: fan opens persistently, ghosts tappable.
