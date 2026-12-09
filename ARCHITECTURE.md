# xrnkey Architecture

## Subsystem Overview

```
┌─────────────────────────────────────────────────────────────┐
│                     User Application                         │
│              (GTK/Qt/Electron/Terminal)                        │
└──────────┬──────────────────────────────┬───────────────────┘
           │ XIM / text-input-v3            │ IBus D-Bus
           ▼                                ▼
┌──────────────────────┐         ┌──────────────────────┐
│   Fcitx5 Framework   │         │    IBus Daemon       │
│  (xrnkey addon)      │         │  (xrnkey_engine.py,  │
│                      │         │   old, not packaged) │
└──────────┬───────────┘         └──────────┬───────────┘
           │ linked (C API)                  │ ctypes
           ▼                                ▼
┌─────────────────────────────────────────────────────────────┐
│                      libxrnkey.so                            │
│  ┌─────────┐ ┌────────┐ ┌──────┐ ┌────────┐ ┌───────────┐  │
│  │ Telex/  │ │ Tone   │ │ Dict │ │ N-gram │ │ Autocorrect│  │
│  │ VNI FSM │ │ Place  │ │ Trie │ │ Model  │ │ Engine     │  │
│  └─────────┘ └────────┘ └──────┘ └────────┘ └───────────┘  │
└─────────────────────────────────────────────────────────────┘
```

## Keypress Data Flow

1. **Kernel** delivers key event via evdev to the compositor (Wayland) or X server (X11)
2. **Fcitx5** receives the key through `input-method-v2` (Wayland apps), its D-Bus frontend (the
   GTK/Qt IM modules) or XIM (X11 apps), and hands it to the addon (`fcitx5-addon/xrnkey_addon.cpp`)
3. **The addon** decides what the key is: a pick from the suggestion window (Ctrl+1–9), a key in a
   password or sensitive field (passed through untouched), a key that ends the word (Return, Tab,
   arrows, shortcuts: the word is finished, then the key goes to the app), or a key for the core
4. **xrnkey core** (`xk_process_key(state, keysym, modifiers)`) runs the Telex/VNI state machine:
   - Vowel modification (aa→â, dd→đ)
   - Tone mark application (s→sắc)
   - Auto-restore: the word's raw keystrokes are kept, and it is shown as typed when it
     cannot be Vietnamese, or committed as typed when it is a common English word that is
     not an attested Vietnamese syllable
5. **Tone placement** puts the tone on the vowel Vietnamese spelling picks (`hòa`, or `hoà` with
   `ModernStyle`), and the word comes out as precomposed (NFC) characters
6. **Suggestions**: a word typed without marks first gets its accented readings from the
   language models (`xk_state_restore_suggestions`, with the words before typed bare read with it;
   `RestoreSuggestion`); then the candidate provider queries dictionary + n-gram + autocorrect
   (when suggestions are on)
7. **Output**, chosen per word:
   - *preedit*: the word is shown inline (underlined) and committed when it ends;
   - *instant commit*: each result goes into the field at once; a correction deletes what the
     addon typed for the word (`deleteSurroundingText`) and types the new form. The addon only does
     this where the app reports surrounding text, and keeps a model of what should be before the
     cursor (its own edits, which the app reports back late when typing is fast). When a report
     does not match — a click elsewhere, the app changing or selecting text — it stops editing
     that word in place. On Wayland, Fcitx5 converts the deletion to bytes from its copy of the
     surrounding text, so the addon hands it exactly the characters it typed.

## Core Library (libxrnkey)

Pure C ABI (`xrnkey.h`) — no C++ in public headers. Internal implementation in C++20.

| Module | File | Purpose |
|--------|------|---------|
| Word model | `word.cpp` | Raw keystrokes of the word, replayed into the composition; display and auto-restore |
| Telex FSM | `telex.cpp` | Telex input encoding |
| VNI FSM | `vni.cpp` | VNI digit-based encoding |
| Tone placement | `tone_placement.cpp` | Vietnamese orthographic tone rules |
| Syllable validator | `syllable_validator.cpp` | Onset/rime/tone tables: valid syllable, valid prefix |
| Lexicon | `lexicon.cpp`, `data/` | Common English words, attested Vietnamese syllables (compiled in) |
| Dictionary | `dict.cpp` | Memory-mapped double-array trie |
| N-gram | `ngram.cpp` | ARPA trigram model with 4-bit quantization |
| Autocorrect | `autocorrect.cpp` | Damerau-Levenshtein + phonetic scoring |
| Bilingual | `bilingual_switch.cpp` | Keys that spell an English word and a syllable (`list`, `lít`): the language models decide in context |
| Language models | `lm.cpp`, `lm_format.h` | Memory-mapped `.xklm` n-gram models (Vietnamese syllables, English words) |
| Scoring | `score.cpp` | The models' mixture, with the personal words' pairs on top |
| Accent restoration | `restore.cpp` | Words typed without marks, by ASCII shape, ranked in context, with look-back |
| Completion, next word | `complete.cpp`, `predict.cpp` | The phone strip's completions and next-word suggestions |
| Plain words | `plain.cpp` | What Space may change on the phone: a word that is no word gets a confident fix |
| Typo fixes | `typos.cpp`, `keys.cpp` | Space's fixes from where each finger landed on the keys |
| Personal words | `learn.cpp` | Words and word pairs learned on the phone; on the laptop, `user-dict.txt`'s words and `word-pairs.txt` merged (`xk_user_merge`) |
| Shortcuts | `shortcuts.cpp` | Abbreviations (`macros.txt`), for the addon and the phone |
| Emoji | `emoji.cpp` | Emoji search by keyword (Vietnamese or English, with or without accents) and the strip's emoji |

## Memory

The language models are memory-mapped where they lie (on the phone, inside the APK), so they cost
no copy and only the pages in use take RAM: `vi.xklm` is about 81 MB (the laptop's),
`vi-phone.xklm` about 23 MB, `en.xklm` about 6.5 MB (`data/lm/README.md`). The seed dictionary
(`vi.dict`, a double-array trie) is memory-mapped too. The sample ARPA model behind the laptop's
suggestions (`vi.arpa`) is read into hash tables, its scores quantized to 4 bits.

## Configuration Persistence

- `~/.config/fcitx5/conf/xrnkey.conf` — Fcitx5 addon settings (re-read on "Reload Config")
- `~/.local/share/xrnkey/user-dict.txt` — user dictionary (re-read on "Reload Config", and when a
  field gets the input method after it changed); its words are also the personal words
- `~/.local/share/xrnkey/word-pairs.txt` — the phone's word pairs, written by `xk-sync`, read with
  `user-dict.txt` into the models' personal words (a pair counts while its word is in
  `user-dict.txt`)
- `~/.local/share/xrnkey/macros.txt` — abbreviations (re-read when the file changes)
- `/usr/share/xrnkey/lm/vi.xklm`, `en.xklm` — the language models, when installed
  (`-DXRNKEY_LM_DIR`); read once, when Fcitx5 loads the addon
- `~/.config/xrnkey/sync.json`, `~/.local/state/xrnkey/words-sync.json` — `xk-sync`'s login and
  what it last synced

## Tests

- `tests/` — Catch2 tests of the core's C API.
- `fcitx5-addon/tests/test_fcitx5_addon.cpp` — the built addon inside an in-process
  `fcitx::Instance`, typed into by a fake client (D-Bus, Wayland input-method-v2 or XIM style, with
  optional late surrounding-text reports) that applies commits, deletions and unhandled keys to a
  text buffer.
- `fcitx5-addon/tests/dbus_session.sh` — the real `fcitx5` binary on a private D-Bus, driven over
  `org.fcitx.Fcitx.InputContext1` by `dbus_driver.py`.
