# Quokka

**Quokka reads like your phone works. Scroll, pinch, done.**

Quokka is an EPUB reader for Android 13 and newer. It has no pages: a book is one continuous
scroll, chapters joined seamlessly. Opening the app takes you straight back to your line. You set
your text size by pinching and pick one of three typefaces, and every book reads in your style, not
the publisher's. Progress is time left in the chapter, not page numbers. Select a word to see its
meaning from a built-in offline dictionary. There is no store, and books open straight from Files
or a messenger.

It reads reflowable, DRM-free EPUB 2 and EPUB 3. Fixed-layout and DRM-locked books get a kind
explanation instead. [PRINCIPLES.md](PRINCIPLES.md) says what Quokka is and why;
[ARCHITECTURE.md](ARCHITECTURE.md) says how it is built. Read both before changing anything.

## Build

The toolchain (JDK 21, Gradle) is pinned in `mise.toml`. Run every command through
`mise exec --` or with [mise](https://mise.jdx.dev) activated. The Android SDK goes in
`~/Android/Sdk` (`mise.toml` sets `ANDROID_HOME`), with platform 37.2, build-tools and
platform-tools.

```sh
mise exec -- ./gradlew :app:assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
mise exec -- ./gradlew :app:assembleRelease    # minified, signed with the debug key for checks
```

The first build downloads the pinned Open English WordNet release once and compiles it into the
dictionary the app maps from its assets.

## Test

```sh
mise exec -- ./gradlew ktlintCheck :engine:test :dictionary:test :app:testDebugUnitTest :app:lint
scripts/fetch-corpus.sh                         # the real-EPUB corpus, not committed
mise exec -- ./gradlew :engine:corpusTest       # convert every corpus book and check it
mise exec -- ./gradlew :engine:dump --args="corpus/gutenberg/pg84.epub3.epub 3"   # read a converted chapter
mise exec -- ./gradlew :dictionary:define --args="running geese 'ice cream'"      # what a selection finds
```

`ktlintCheck` reports `<file>:<line>:<column> Unused import` for Kotlin sources. Open the
reported line and delete the named import. If Android Studio's Optimize Imports keeps a symbol
used only in KDoc, link to it as `[Name]` so ktlint sees the reference.

## Run on an emulator

The checks use an Android 16 emulator image (`system-images;android-36;google_apis;x86_64`),
on a Pixel 8 profile (1080 x 2400 at 420 dpi):

```sh
~/Android/Sdk/cmdline-tools/latest/bin/avdmanager create avd -n quokka -d pixel_8 \
  -k "system-images;android-36;google_apis;x86_64"
~/Android/Sdk/emulator/emulator -avd quokka -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect &
~/Android/Sdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk
```

With more than one device attached, set `ANDROID_SERIAL` for the scripts below.

```sh
scripts/ci.sh                  # fast, resource-bounded local CI: Gradle checks + diff-aware E2E
scripts/ci.sh --acceptance     # Gradle checks + all 20 AcceptanceTest features (F1-F20)
scripts/ci.sh --all            # Gradle checks + all functional E2E tests (no visual galleries)
scripts/ci.sh --full           # release gate: adds assembleRelease, visual tours and all screenshots
scripts/e2e.sh                 # fast device checks through the real UI (--acceptance, --classes, --screenshots, --full)
scripts/scroll-perf.sh         # scroll smoothness: frame times while flinging through War and Peace
scripts/start-times.sh         # starting to your line, and opening War and Peace for the first time
scripts/search-times.sh        # search times on the device's runtime
```

`scripts/e2e.sh` sets the emulator up as a phone comes (light, gesture navigation), puts the test
books in Downloads and runs every device test. It ends with `AcceptanceTest`, which checks each
feature of the plan, F1 to F20, and writes `build/e2e/acceptance.md`: a table of the features,
each with its outcome and screenshots.

## Modules

| Path | What |
|---|---|
| `engine/` | Pure Kotlin, no Android: unpacking EPUBs, converting them into Quokka's book model, positions, word counts and search. |
| `dictionary/` | Pure Kotlin: compiles Open English WordNet at build time, and looks words up in the compiled file in place. |
| `app/` | The Android app: the reading surface, layout, selection, notes, pictures, chrome, library, search and style. |
| `fonts/` | `build.py` builds the bundled typefaces (Literata, Fira Sans, Andika) from pinned upstream files. |
| `art/` | Transparent PNG paintings and the themed icon SVG. Run `mise exec -- python3 art/build.py` to build and check Android drawables and review them in `art/renders/`. |
| `scripts/` | The corpus download, the end-to-end check and the device measurements. |
| `.audit/` | The build plan, the decision log and the polish list. |
