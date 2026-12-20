# Quokka

**Quokka reads like your phone works. Scroll, pinch, done.**

Quokka is an EPUB reader for Android 13 and newer. It has no pages: a book is one continuous
scroll, chapters joined seamlessly. Opening the app takes you straight back to your line. You set
your text size by pinching and pick one of three typefaces, and every book reads in your style, not
the publisher's. Progress is time left in the chapter, not page numbers. Select a word to see its
most likely meaning in the sentence. If a noun is ambiguous, the dictionary can also
use clues from the sentences on either side. “Likely here” marks a particularly
strong match. The dictionary works offline and keeps every meaning available.
There is no store, and books open straight from Files or a messenger.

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

The first build downloads pinned copies of Open English WordNet, SemCor 3.0, the
[Princeton WordNet Gloss Corpus](https://wordnetcode.princeton.edu/glosstag.shtml)
and [Stanford GloVe 6B](https://nlp.stanford.edu/projects/glove/) word vectors
(134 MB compressed, cached by Gradle). The compiler learns from annotated prose
and definitions, sharing evidence across synonyms. It packs a four-bit subset of
the word vectors, the learned models and definitions into one memory-mapped asset.
All lookups run offline on the device. The reader uses the number of training
examples to balance local context against WordNet order. It also uses the object
of a verb to distinguish meanings such as playing music and playing a sport.
For common verbs, the words that follow can distinguish an instruction
(“told her to go”) from a report (“told him the news”). The reader also
compares the surrounding sentence with competing meanings. In “The farmer
herded the sheep back into the pen”, it can identify a livestock enclosure
even when the exact word “livestock” is absent.

## Test

```sh
mise exec -- ./gradlew ktlintCheck :engine:test :dictionary:test :app:testDebugUnitTest :app:lint
mise exec -- ./gradlew :dictionary:contextBenchmark  # compare first and compact definitions on held-out fiction and verbs
mise exec -- ./gradlew :dictionary:independentBenchmark  # separate Senseval and SemEval comparison
mise exec -- ./gradlew :dictionary:readerBenchmark  # paired sentences with broad intended meanings
scripts/fetch-corpus.sh                         # the real-EPUB corpus, not committed
mise exec -- ./gradlew :engine:corpusTest       # convert every corpus book and check it
mise exec -- ./gradlew :engine:dump --args="corpus/gutenberg/pg84.epub3.epub 3"   # read a converted chapter
mise exec -- ./gradlew :dictionary:define --args="running geese 'ice cream'"      # what a selection finds
```

The [optional contextual encoder](dictionary/encoder/README.md) has a
separate Android package, training instructions and a comparison against
the standard dictionary.

The optional independent benchmark downloads the [unified WSD evaluation
data](https://github.com/akranlu/wsd-data/tree/697cb66cf7ba874c276c863f2e9e2ea32b6c52d9/data/ALL)
from [Raganato et al.](https://aclanthology.org/E17-1010/). It compares the
previous and current rankings on the same ambiguous single-word selections.
These test texts and keys stay outside training and the APK.

The reading examples check whether the first or compact definitions convey an
intended meaning. They are hand-written diagnostics with explicit acceptable
definitions, separate from both corpus scores and from reader feedback.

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
