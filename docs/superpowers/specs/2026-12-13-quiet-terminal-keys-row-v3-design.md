# Quiet Terminal keys row v3 — design

Status: implemented 2026-12-13. Source prototype: `terminal (2).html`
(downloaded 2026-12-13, `~/storage/downloads/`).
Supersedes: the keys-row layout and behaviours in
`2026-12-12-quiet-terminal-keys-row-design.md` (8×2 always-visible row,
latch plumbing, and custom `extra-keys` deferral are unchanged).

## Intent

Match the new prototype's keys row exactly, and remove Cove's separate
composer input component from the footer: keys now always dispatch
straight to the terminal session (the terminal itself is the input, as
in the prototype's inline prompt). The footer is divider + keys only.

## Layout

Same 8×2 order as before, 48dp-tall keys (prototype's final `.keys
button{height:48px}`), each key a three-line stack: up variant (9sp,
55% mute), base label (11.5sp), down variant (9sp, 55% mute). Latched
keys keep `qt_leaf`/`qt_on_leaf` + underline, smalls at 80%.

```
esc   /    -   home  ↑    end  pgup   ≡
tab  ctrl alt shift  ←    ↓    →    pgdn
```

## Flick fan (all 16 keys)

Every key has variants (prototype `MORE` map):

| Key | Up | Down | | Key | Up | Down |
|---|---|---|---|---|---|---|
| `esc` | `~` | `` ` `` | | `tab` | `*` | `!` |
| `/` | `\|` | `\` | | `ctrl` | `^C` | `^L` |
| `-` | `_` | `=` | | `alt` | `$` | `#` |
| `home` | `"` | `'` | | `shift` | `(` | `)` |
| `↑` | `^R` | `!!` | | `←` | `{` | `}` |
| `end` | `&` | `;` | | `↓` | `[` | `]` |
| `pgup` | `>` | `<` | | `→` | `&&` | `~/` |
| `≡` | `new` | `theme` | | `pgdn` | `..` | `./` |

Interaction mirrors the prototype JS: hold 280ms or slide >18dp opens
the single `#pop` (52dp wide, `qt_raise`/`qt_line`, 14dp radius, three
36dp rows, leaf-selected) above the key, clamped to the screen edges;
release on centre after opening does nothing; a never-opened tap fires
the base key; `perform(variant)` semantics: `^X` → Ctrl+X, `new` →
new session, `theme` → night-mode toggle, else literal dispatch —
always clearing latches. The previous ghost-above/below fan,
auto-repeat, `≡` long-press, and persistent reduced-motion fan are
removed.

## Non-goals / unchanged

- No `TerminalView`/emulator changes; dispatch still reuses the
  extra-keys handling (`TermuxTerminalExtraKeys`).
- `theme` toggles night mode for the session only (properties value
  still wins on process restart / settings reload path via
  `TermuxActivity`'s override).
- Custom `extra-keys` config rewiring remains deferred.
- Web-only prototype bits (`#lower`, visualViewport nudges, multiline
  prompt/`#runlines`) not ported.
