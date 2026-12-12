# Build plan: the Quokka app

Goal: build the complete Quokka Android app around the existing engine, exactly as
PRINCIPLES.md describes, with cross-device sync as the only thing left out.

## Done means (checked, not claimed)

1. `./gradlew check :app:assembleRelease` is green: engine and app unit tests and lint.
2. `./gradlew :engine:corpusTest` is green on the full corpus.
3. `scripts/e2e.sh` passes on the emulator. It drives every feature below through the real
   UI with adb and UI Automator, asserts what is on screen, and saves screenshots to
   `build/e2e/`.
4. Scroll smoothness is measured with `dumpsys gfxinfo` during scripted flings, and the number
   is explained. Emulator numbers are not phone numbers; a real-phone check stays open.

## Features (each one is an e2e step)

| # | Feature | Principle |
|---|---|---|
| F1 | Open an EPUB from another app (Files, Telegram) straight into reading | 3 |
| F2 | Launching the app opens the last book at the exact line | 2 |
| F3 | Re-entry mark on the last line read | 2 |
| F4 | One continuous scroll through the whole book, chapters joined seamlessly | 1 |
| F5 | Pinch to resize text; the sentence under the fingers stays put | 5, 11 |
| F6 | Typeface choice (3-4 curated fonts) previewed live; light/dark follows the system | 5 |
| F7 | Select a word: definition sheet first. Select a sentence: highlight, copy, share first | 7 |
| F8 | Tap a footnote: the note opens in a sheet | 7 |
| F9 | Tap an image: fullscreen, pinch to zoom | 11 |
| F10 | Chapter scrubber showing chapter names, which is also the table of contents | 8 |
| F11 | Progress as time: "6 min left in chapter" | 9 |
| F12 | Edge-to-edge text; the status bar hides on scroll down and returns on scroll up; the navigation handle stays for one-swipe back | 8 |
| F13 | Library one back gesture away: covers, continue reading, add and remove books | 3 |
| F14 | Search inside the book | scope |
| F15 | Highlights persist and can be revisited | 7 |
| F16 | Quokka joy at the edges: empty library, finishing a book | 10 |
| F17 | Unsupported or broken books get a kind explanation | scope |
| F18 | TalkBack reads the book text | 11 |
| F19 | Predictive back gesture | 8 |
| F20 | Quokka's own colors on app chrome, the same whatever the wallpaper | 8 |

## Units, riskiest first

Each unit ends in a check before the next starts.

| Unit | What | Check |
|---|---|---|
| U0 | Android SDK, emulator, `app` module, theme, APK installs and launches | app launches on emulator |
| U1 | Reading surface: layout engine, scroll and fling, chapters joined, position save/restore, pinch | e2e scroll + relaunch + pinch screenshots, unit tests on layout math |
| U2 | Library and import: storage, background conversion, open-with intent, library screen | e2e import from intent, relaunch lands in book |
| U3 | Selection and the action sheet, highlights | e2e long-press shows sheet |
| U4 | Dictionary: Open English WordNet compiled into an asset, lemmatizer | unit tests on lookups ("running" finds "run") |
| U5 | Footnote sheet, links, fullscreen images, tables and math blocks | e2e on books with notes and images |
| U6 | Scrubber, time left, system bars, re-entry mark | e2e screenshots |
| U7 | Typography: fonts, live picker, themes | e2e screenshots per font |
| U8 | Search | e2e search finds and jumps |
| U9 | Quokka art and joy moments, app icon | screenshots |
| U10 | Accessibility, predictive back, polish, perf measurement | TalkBack node dump, gfxinfo |

U4 and U9 don't touch the reading surface, so they run in parallel in their own worktrees.
Everything else is sequential on `main`, because each unit builds on the last.

## Decisions made up front

- The reading surface is one custom Android `View` (`StaticLayout`, `OverScroller`,
  `EdgeEffect`, `Magnifier`, `ExploreByTouchHelper`) hosted in Compose. Every other screen is
  Compose. A custom view gives exact control of anchored reflow and the platform's own physics.
- Scrolling is anchored to a block and an offset inside it, never to a pixel position in the
  whole book. Heights far away are never needed, so text on screen can't jump when an estimate
  changes. The scrubber works in reading time (word counts), which is exact.
- Storage is plain SQLite through `SQLiteOpenHelper` for the library, positions and highlights.
  A few small tables don't earn an annotation processor.
- Decision log: `.audit/build-app.tsv`.
