# xrnkey for Android

The keyboard: Telex through the shared core (`../core`), with accent restoration and the
English/Vietnamese choice from the language models, an English keyboard, and a Japanese one
(romaji or the 12-key flick pad to kana, kana to kanji with Mozc's dictionary). It asks for no
permissions, and has no network. The feature spec is [docs/feature-spec.md](docs/feature-spec.md).

<table>
  <tr>
    <td><img src="docs/screenshots/letters.png" width="270" alt="The letters with a number row. duoc is typed after không, and the strip offers dược, được in the middle and duoc"></td>
    <td><img src="docs/screenshots/japanese.png" width="270" alt="The Japanese flick pad with a finger on か: き to its left, く above, け to its right and こ below"></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/clipboard.png" width="270" alt="The clipboard panel: six made-up clips in two columns, the first pinned, and a bin at the top right"></td>
    <td><img src="docs/screenshots/emoji.png" width="270" alt="The emoji panel: tabs for emoji, emoticons, symbols and styled letters, a page of faces, a search button and the categories along the bottom"></td>
  </tr>
</table>

*Drawn by the tests from the keyboard's own views, in the dark theme, with made-up text.*

## What it does

- **Vietnamese typed without marks** gets them from the words before: `duoc` after `không` is `được`.
  Space takes the strip's middle word, and Backspace right after puts back what was typed. Telex and
  VNI work as on the laptop, and English words mixed in stay English.
- **Fixes** for a letter or two typed wrong, also in a word already written: tap inside it and pick.
- **Languages**: hold the comma for English, Japanese on QWERTY or the flick pad.
- **Clipboard**: clips are pasted on a tap, and can be pinned, or corrected first. Clearing them can be
  undone for five seconds.
- **Emoji**, 1,586 text faces, symbols and styled letters, with search in Vietnamese and English.
- **Editing**: a panel with arrows, Select, Copy, Cut and Paste; slide the space bar to move the
  cursor; swipe left from ⌫, or hold it for two seconds, to delete whole words.
- **Shortcuts** (`ko` → `không`), one-handed mode, and dark and light themes.

## Build and test

`local.properties` needs the SDK and the system CMake (the core needs CMake 3.27 or newer):

```
sdk.dir=/path/to/Android/Sdk
cmake.dir=/usr
```

```bash
./gradlew :app:testDebugUnitTest      # JVM tests, against the engine built for this machine
./gradlew :app:assembleDebug          # arm64-v8a
./gradlew :app:assembleRelease        # needs the trained models and the Japanese dictionary
```

- **Models.** The trained models (`vi-phone.xklm`, `en.xklm`; `../data/lm/README.md`) are
  bundled into the APK from `~/.cache/xrnkey-lm/models`, or from `-Pxrnkey.models=<dir>`.
  - A debug build without them bundles the small test models.
  - A release build without them fails.
  - They are stored uncompressed and memory-mapped in place.
- **Japanese dictionary.** `ja.xkdic` (`../data/ja/README.md`) comes from the same folder, the
  same way: a debug build without it bundles the made-up test dictionary, a release build fails.
- **Tests.** The JVM tests run the real core through the JNI bridge, built for this machine by
  `host/CMakeLists.txt` (the `buildHost` task, which needs a C++ compiler, CMake, Ninja, Python 3
  and a JDK).
- **Screenshots.** `-Pxrnkey.shots=<dir>` saves the keyboard's screenshots there (Robolectric,
  native graphics).
- **Signing.** A release build is signed with the key that `../../xrn-signing.properties`
  describes, when that file is there. A worktree's release build comes out unsigned.

## Releases and the hub app

The keyboard can't update itself, so the owner's hub app does it: `scripts/release.py` publishes a
release to the hub's server, and the hub app shows **Keyboard update ready** and installs it on a
tap (docs/feature-spec.md, "Updates").

```bash
python3 scripts/release.py --check   # build and check, upload nothing
python3 scripts/release.py           # build, check and publish
python3 scripts/test_release.py      # what stops it
```

It runs from the main checkout, on `main`, with nothing uncommitted, and bumps nothing: bump
`versionCode` and `versionName` in `app/build.gradle.kts` in a commit of their own first. It reads
`~/.config/xrnkey/release.json`:

```json
{ "server": "https://<host>/<hub path>", "ssh": ["<ssh host>"], "signer": "<SHA-256>" }
```

`signer` is the installed keyboard's signing certificate, as `apksigner verify --print-certs` prints
it; an APK signed any other way stops there. `"dir"` names the folder on the server, under the ssh
login's home, if it isn't `xrnhub/data/update/xrnkey`.

The hub app also syncs the personal words with the laptop, while Settings → Personal words →
**Sync through xrnhub** is on (off at first). It reads and patches them through
`sync/WordsProvider.kt`, behind the keyboard's own signature permission (docs/feature-spec.md, "Sync").

The owner's flashcards app (xrnlrn) reads the words learned, to offer cards of them, while Settings →
Personal words → **Share with xrnlrn** is on (off at first): `sync/LearnedProvider.kt`
(docs/feature-spec.md, "Words for cards").

## Credits

MiSans (Xiaomi) for every label: `app/src/main/res/font/misans_vf.ttf`. The Japanese dictionary
is derived from Mozc's (BSD 3-Clause, with the IPAdic notices): `../data/ja/NOTICE`.
