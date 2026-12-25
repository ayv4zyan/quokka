# Quokka — Architecture

This document records how Quokka is built and why. Product decisions live in
[PRINCIPLES.md](PRINCIPLES.md); when the two seem to disagree, the principles win
and this document gets fixed.

## Decisions

| Decision | Choice | Why |
|---|---|---|
| Platform | Android only | Sync is the second release; nothing else needs another platform. |
| Language and UI | Kotlin + Jetpack Compose | Native scroll physics, predictive back, edge-to-edge, Material components and motion come directly from the platform. Colors are Quokka's own fixed palette (`art/palette.py`), never the wallpaper's. |
| Book rendering | Our own engine; no WebView | Scrolling, pinch, selection and motion must feel 100% native. Principle 4 (meaning, not publisher styling) keeps the scope finite. |
| Glyphs, line breaking, hyphenation | Android's text system | It is what every native app uses and it is excellent. A homemade replacement would look less native. |
| Justification | Ours, line by line, on Android's line breaks | Android puts all of a line's slack into its word spaces, squeezing them by up to a third and stretching them without limit, so on a phone's forty-character line one line runs its words together and the next opens holes. Quokka sets each line on its own with native word and letter spacing (directly for plain lines, and as a one-line layout when a line carries inline styles or mixed directions): word spaces stretch until they are an ordinary space, then letters are spaced by up to 2%, then spaces stretch on to 0.55 em; squeezed lines shrink their spaces a little, then draw their letters together by up to 1%. A line still too loose ends a few pixels short, about one in a hundred. Each line measures exactly what it draws, so selection, taps and TalkBack follow the text. |
| HTML parsing | jsoup | Publisher HTML is often broken; a forgiving, proven parser. A custom one would add nothing the reader can see. |
| Minimum Android version | Android 13 (API 33) | Modern text APIs, predictive back. Raise it whenever a newer API makes the reading experience better. |
| Supported books | Reflowable, DRM-free EPUB 2 and EPUB 3 | Fixed-layout books are inherently paged, and DRM books are not the reader's own files. Both get a friendly message, never a crash or a broken view. |
| Dictionary | Open English WordNet 2025+ (CC BY 4.0), compiled at build time into one asset the app memory-maps | Principle 7 needs English definitions offline and at once. OEWN is the maintained successor to Princeton WordNet. A lookup reads only the senses it returns, so nothing loads at startup. |
| Typefaces | Literata (default), Fira Sans and Andika, all SIL Open Font License 1.1, bundled with each family's OFL.txt and built by `fonts/build.py` from pinned google/fonts files | Three real choices: a book serif made for screens, a clean humanist sans, a face made to be legible. Each has real italics, bolds and small capitals in Latin and Cyrillic; Literata and Fira Sans have Greek too. Atkinson Hyperlegible Next was the legible candidate but has no Cyrillic. Each face is sized so its lowercase is as tall as Literata's. |
| Third-party notices | Each license's text ships in the APK: the fonts' OFL.txt files and Open English WordNet's license files (its own and Princeton WordNet's) in `assets/licenses/`, and the libraries' own license files in `META-INF/`. The only notice on screen is one line under a definition's full meanings: "Adapted from Open English WordNet · CC BY 4.0", each name a link | That is what the licenses require. The OFL, Apache 2.0, MIT and Princeton WordNet licenses ask for their texts to travel with the app, not for a screen. CC BY asks for credit where the work is used, in any reasonable manner, so the dictionary is credited with its definitions and links to the rest. |
| SVG pictures | AndroidSVG 1.4 (Apache 2.0), the decoder Coil's SVG support is built on | Drawings, formulas most of all, must draw; the reader never sees the parser. Drawings take the text's color where they use the color around them, are sized in em or ex when the book sizes them that way, and open as vectors that stay sharp at any zoom. The last release is from 2019; fixes still land on its repository. |
| Formulas (MathML) | Our own layout, by TeX's rules, in the reader's typeface; no math font and no WebView | A formula belongs to its sentence: same face, size and color, bold in a heading, dark on a dark page. A text face has no tall fences, braces or radicals, so those are drawn as shapes in the weight of its strokes; glyphs it lacks come from the phone's fonts, and a letter from an alphabet the phone lacks is shown plain. |
| TalkBack | The reading surface lists each block's readables as virtual views through `ExploreByTouchHelper` (androidx.customview) | Quokka draws its own text, so it describes it: paragraphs, headings, pictures, tables cell by cell, links as clickable spans. Scrolling forward lands what follows TalkBack's focus on the reading line, so reading on follows the voice. While TalkBack explores by touch, the chrome stays shown. |
| Light and dark | The reader's theme is the app's night mode, set with `UiModeManager.setApplicationNightMode`; the activity handles `uiMode` changes itself | The system then draws the splash screen and the window in the reader's theme, and a change re-sets the page in place, at the same line. |

## The rule for what we build ourselves

Build from scratch everything the reader sees or touches. Use proven building
blocks for everything they don't. Effort that doesn't reach the reader is wasted.

## Layers

```
EPUB file
  → 1. Unpacker         engine   (ours)
  → 2. Book model       engine   (ours: the heart)
  → 3. Layout engine    app      (ours, on top of Android's text system)
  → 4. Reading surface  app      (ours: scroll, pinch, selection, motion)
```

### Modules

- `engine/`: pure Kotlin (JVM), no Android dependency. Layers 1 and 2 plus
  positions. Fast to test, portable to other platforms later through Kotlin
  Multiplatform.
- `dictionary/`: pure Kotlin (JVM). The offline English dictionary: the build-time
  compiler from Open English WordNet, and lookups that read the compiled file in place.
- `app/`: the Android app. Layers 3 and 4, library, search, and the dictionary sheet.

### 1. Unpacker (`engine/…/epub`)

Reads the ZIP container, `META-INF/container.xml`, the OPF package (metadata,
manifest, spine, cover) and the table of contents (EPUB 3 nav document, falling
back to the EPUB 2 NCX, falling back to the chapter headings).

It is forgiving: wrong letter case in paths, percent-encoded paths, missing
optional files and malformed XML must not stop a book from opening. A damaged
stylesheet or table of contents counts as missing. A damaged chapter stops the
import, because its words would otherwise be lost without a sign. It rejects
only what Quokka deliberately doesn't support: fixed-layout and DRM-encrypted
books, each with its own error type so the app can explain it kindly.

### 2. Book model (`engine/…/model`, `engine/…/convert`)

Every book is converted once, when it is added, into Quokka's own format:

- **A flat list of blocks per chapter.** Paragraphs, headings, images, formulas,
  scene breaks, tables, preformatted text and fallback content. Nesting (quotes,
  lists) is an attribute of a block, not a tree. A flat list is what a
  virtualized scroll renderer needs.
- **Styled text** is a plain string plus style ranges (emphasis, strong, small
  caps, links, note references, superscript, and so on). It maps directly to
  Android's styled text.
- **Readings stay beside their characters.** Ruby (Japanese furigana, Chinese pinyin) is a style
  over the characters it reads, not part of the text, so search, selection, copying and positions
  see only the words. The app draws readings above ordinary text at half its size, spaces the
  characters apart when the reading is wider, and gives every line of such a block room for them.
- **Formulas** (`engine/…/math`) are read from MathML into a small tree in which
  everything that depends on mathematics is settled: which operators grow, how much
  room each takes, what is an accent. Their text is the formula written on one line
  ("x² + 1", "(a + b)/2"), so search, copying, positions and TalkBack work on
  characters. A long inline formula is cut where a line may end, after a relation, an
  operator or a comma. The book's own description is what TalkBack says, unless it is
  TeX or filler.
- **Meaning, not looks.** The converter reads just enough of the publisher's CSS
  to recover meaning (italic, bold, small caps, centered, hidden, large text
  that is really a heading) and throws everything else away.
- **Element ids** map to block ranges, so links, table-of-contents entries and
  footnotes resolve to exact places.

The converted book is saved, so opening a book only loads it, with no parsing.
Converted books carry the engine's format version, and a book is converted again
whenever the converter improves.

### Positions (`engine/…/position`)

A position is a chapter, a block, a character offset **and a short quote of the
surrounding text**. The numbers make it fast; the quote makes it survive
re-conversion with a newer engine and, in the second release, other devices.
Positions never depend on font, text size or screen.

The app saves the reading line's pixel offset below the system bars alongside its
locator. Reopening restores the same view. After reflow, the line containing the
saved character keeps that offset wherever the new layout allows it.
Automatic resume also restores whether the controls were visible. Choosing a
book explicitly brings the controls up.

Each jump remembers the same information for Back. Consecutive search results
share one return until the reader scrolls, and a scrub counts as one jump.
Predictive Back draws the return passage in a second viewport sharing the same
layout cache. Only committing the gesture moves the reading position and marks
the line. The library saves the latest 256 returns with the current place in one
write for automatic resume. Explicitly choosing a book starts a new history.

### Reading time

The word index is independent of layout. Release builds use 230 words per
minute until reader validation establishes that personalization improves both
chapter and book estimates. Debug builds exercise the adaptive estimator on
books with a declared language and word-based counts. Books that count individual
characters keep the default. There is no speed control or reading log.

Only a touch scroll that comes to rest inside the previous screen's prose can
contribute. A jump, overlay, focus loss or reflow breaks the observation. A
backward correction and the scroll back over it earn no credit. Looking back
or returning to the scrubber dot preserves the last displayed answers. The view
captures positions and monotonic time, then a worker resolves word counts.
Completed fragments combine across visits into groups of at least 45 seconds.
A fragment can take at most 90 seconds and at most two seconds per word plus
ten seconds of hesitation. A completed group must average 30–600 words per
minute. Faster traversal and slower near-idle groups are discarded. These
bounds need reader validation. After three groups the target is the median
time per word of up to five groups.

The two displayed rates change only with the controls hidden. The chapter
follows the median. For the book, when some groups are faster and others slower
than the last displayed rate and the median differs by less than 10%, the
target stays at that displayed rate. Consistent small changes still count.
Each step is at most 5% of the previous rate, with a further limit of five
minutes per step on the book estimate. Between glances the chapter can rise by
at most one minute and the book normally by five. If four of the last five
groups take at least 10% more time per word than the last shown book rate,
or four take at least 10% less, the book limit can grow to 4% of the last
displayed minutes, rounded down and capped at twelve. The same limits bound
extra decreases beyond forward progress. Weaker evidence can bring an earlier
correction back toward the ordinary limit without forcing a jump.
The bar and current contents row agree, as do the contents total and library.
The final section uses the book estimate throughout.

The shelf indexes file names at startup. Only the book opening and tiles
requested by the library grid need their records read. A tile reserves the
time label's space until it has the saved answer. The shelf serializes changes
to an atomic file per book in `noBackupFilesDir`. It holds the aggregate rates,
incomplete group totals and last displayed references. Deleting the book deletes its record. No timestamps or text enter
these files, and a missing or unreadable record leaves position restore intact.

The highlights sheet shares all of a book's highlights at once as plain text: the book, then each
passage under the title of its place in the contents. Text too long for Android to pass between
apps goes as a text file from the cache instead, so none is left out.

Removing a book takes it off the shelf at once and offers Undo in a snackbar. Its
files, place and highlights are deleted only when the snackbar goes, another book is
removed or opened, or the reader leaves the app. If the process dies first, the book
stays in the library.

### 3. Layout engine (`app`)

Positions blocks; Android's text system draws the letters. Only content near the
screen is laid out, in the background. The rest of the book has estimated
heights, and when an estimate is corrected the text on screen never moves.

Formulas are laid out as boxes by `MathLayout`, which knows no Android, and drawn by
`FormulaDrawing`. In a line of text the first character of a formula stands for the
drawing and the rest take no room, so offsets in the layout stay offsets in the
block's text. A formula wider than its line is drawn smaller, and a tap opens it at
reading size.

### 4. Reading surface (`app`)

A custom scroll surface using Android's own fling and overscroll physics, not a
standard list, because a list cannot keep a sentence anchored during pinch and
reflow. It owns pinch-to-resize, text selection, the selection's action bar and
sheet, footnote sheets, fullscreen images, the chapter scrubber, the contents
sheet, the re-entry mark, hiding system bars on scroll, and accessibility
(TalkBack must read our text, since we draw it ourselves).

## Quality gates

- **A corpus of real EPUBs**: clean (Standard Ebooks), messy (Project Gutenberg,
  calibre conversions) and deliberately broken. Every book must convert, and the
  results are checked by tests. Run `./gradlew :engine:corpusTest` after
  `scripts/fetch-corpus.sh`.
- **Synthetic EPUBs built in tests** for every edge case the corpus doesn't
  cover.
- **Measured on real phones** (once the app exists): zero dropped frames while
  scrolling, including at 120 Hz, and opening a book to the exact line in under
  about 300 ms.
