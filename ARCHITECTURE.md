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
| Dictionary | Open English WordNet 2025+ (CC BY 4.0), Stanford GloVe 6B word vectors and context models trained on SemCor 3.0 and the Princeton WordNet Gloss Corpus, compiled at build time into one asset the app memory-maps | Principle 7 needs English definitions offline and at once. OEWN is the maintained successor to Princeton WordNet. A lookup reads only the senses it returns, so nothing loads at startup. |
| Typefaces | Literata (default), Fira Sans and Andika, all SIL Open Font License 1.1, bundled with each family's OFL.txt and built by `fonts/build.py` from pinned google/fonts files | Three real choices: a book serif made for screens, a clean humanist sans, a face made to be legible. Each has real italics, bolds and small capitals in Latin and Cyrillic; Literata and Fira Sans have Greek too. Atkinson Hyperlegible Next was the legible candidate but has no Cyrillic. Each face is sized so its lowercase is as tall as Literata's. |
| Third-party notices | Each license's text ships in the APK: the fonts' OFL.txt files, the Open English WordNet and Princeton WordNet licenses, and the SemCor and Gloss Corpus notices in `assets/licenses/`. The libraries' license files ship in `META-INF/`. The only notice on screen is one line under a definition's full meanings: "Adapted from Open English WordNet · CC BY 4.0", each name a link | That is what the licenses require. The OFL, Apache 2.0, MIT and Princeton WordNet licenses ask for their texts to travel with the app, not for a screen. CC BY asks for credit where the work is used, in any reasonable manner, so the dictionary is credited with its definitions and links to the rest. |
| SVG pictures | AndroidSVG 1.4 (Apache 2.0), the decoder Coil's SVG support is built on | Drawings, formulas most of all, must draw; the reader never sees the parser. Drawings take the text's color where they use the color around them, are sized in em or ex when the book sizes them that way, and open as vectors that stay sharp at any zoom. The last release is from 2019; fixes still land on its repository. |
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
  For one selected word, the reader takes up to 128 characters on either side
  within its sentence. When a sentence boundary falls inside that window, it
  also keeps up to 128 characters from the adjacent sentence on that side.
  Neither window crosses a paragraph break, tab or semicolon. All text stays
  on the device. A build-time trainer learns part of speech across words and
  sense preferences per headword from SemCor. It estimates each neighboring
  word’s usual grammatical and semantic class from training documents alone.
  The reader uses the same estimates. For headwords with fewer than 50 examples
  the sparse sense model uses just the words and their forms, since broad classes can
  drown out the specific evidence. For common words, training gives less weight
  to patterns with little support.

  A small bidirectional neural language model learns from the same training
  documents. It hides the selected word, pools 48-dimensional embeddings from
  both sides, and applies a tanh activation. During training it predicts the
  missing headword among seven sampled alternatives and distinguishes that
  headword’s senses. Only the context embeddings and sense vectors ship, as
  signed bytes in the mapped dictionary. With fewer than 50 examples, the
  compiler requires at least two uses each of two different meanings, scales
  down the learned vectors and omits unseen senses. A missing vector contributes
  no masked evidence. Each sparse row records its training count in the seven
  spare bits of the vector flag. Counts saturate at 127.
  A second encoder learns from manually annotated WordNet glosses, then
  fine-tunes on SemCor training prose. The compiler excludes gloss passages
  that duplicate SemCor sentences across any split. It reads gloss archives
  in filename order to keep vector initialization reproducible across builds.
  Synonyms share a vector for each meaning, and related meanings share
  a lexical category vector.
  The compiler folds the category into the meaning before quantization.

  A bidirectional GRU reads up to eight tokens from each side towards the
  selection. Each direction has 24 hidden values. The directions share
  token projections and diagonal recurrent weights. Unknown tokens are
  skipped. The compiler trains the GRU against a second representation
  of each competing definition. It combines a sense-specific vector,
  embeddings of the definition’s content words, and contributions from
  WordNet hypernyms and topics. Synonyms use the same sense vector.
  Cross-entropy training contrasts all senses of the same headword and
  part of speech, first on annotated glosses and then on training prose.
  The prose stage includes a smoothed frequency prior during training
  so the reader can use its existing word frequencies at lookup.

  The compiler precomputes the definition vectors and stores them and the
  GRU parameters as signed bytes. The reader runs the GRU once per eligible
  lookup and scores definitions by dot product. On development documents
  withheld from training, verb choices benefited more from word order.
  When picking the first definition, only verb candidates receive a GRU
  score, weighted by 0.5. When picking the two alternatives, the weight
  is 0.3 for verbs and 0.2 for other parts of speech. With fewer than 50 total observations,
  a direct match or no known context tokens, the previous ranking applies.
  Missing definition vectors contribute zero. The training corpus and
  optimizer never ship.

  The sentence model compares competing meanings within the chosen headword
  and part of speech. The compiler centers and quantizes 100-dimensional
  GloVe vectors for 72,000 content words. For each ambiguous word it builds
  an initial vector for each meaning using the definition, examples, synonyms,
  parent and child concepts and topics. Training contrasts the target with
  every other meaning of the same word and part of speech. Each update pulls
  the vector back toward its initial value to preserve evidence on rare senses.
  All synonyms use the same learned vector. SemCor passages are excluded from
  the dictionary examples by normalized text before constructing the vectors.

  The reader takes the content words in the bounded sentence window, omits
  the selection and its candidate headwords, and gives closer words more
  weight. It compares the normalized sum against signed-byte sense vectors.
  A direct construction or a neighboring sentence that supplies a topic
  takes priority. For a noun, a large similarity advantage can overcome a
  frequency prior. A smaller advantage needs support from the relative
  frequency and dictionary order and cannot override specific local evidence.
  Other parts of speech require a larger advantage than the minimum for nouns.
  Missing or empty vectors preserve the earlier choice.

  A direct construction or strong lexical clue keeps its original priority.
  Two distinct clues can reinforce a noun sense when one is adjacent to
  the selected word. Punctuation separates constructions such as direct
  objects and determiners from other clauses. The whole sentence still
  contributes to usage and topic. A strong grammatical preference can
  outweigh a conflicting part of speech unless a phrase supports it.
  For other selections, the reader combines usage, masked and shared concept
  scores with grammar and WordNet order. With fewer than 50 observations
  across the candidate senses, it discounts the sparse classifier's frequency
  bias and gives more weight to WordNet order. Specific noun clues in that
  group keep the earlier blend of local usage and shared concepts. For
  common verbs, nearby word patterns receive more weight when choosing the
  two alternatives. The leading meaning stays first in the expanded entry.
  When several headwords can produce the selected spelling, the reader also
  considers how often that spelling appeared with each meaning in training.
  This lets “better” in “She felt better today” compete with the senses of “good”.
  Within a sentence, an exact capitalized headword gets extra weight when
  several entries compete. Capitals at the start of a sentence or quoted
  speech after a reporting clause get no such preference. When a possessive
  resolves to the base spelling, the reader uses that spelling for scoring
  and preserves the selected text in the result.
  For verbs with at least 50 headword observations, the compiler counts
  patterns following the verb. It groups interchangeable pronouns, distinguishes
  location prepositions and recognizes separated particles (“turned it off”).
  Punctuation ends a pattern. The compiler compares each sense’s observed
  count in a pattern with its expected count from the verb’s overall distribution.
  The log ratio, smoothed by adding two to each count, fits in the existing
  sparse table.
  Patterns seen fewer than four times contribute no weight. A positive
  match can support a verb even when the only clues are function words.
  The compiler indexes WordNet’s compounds, derivations, irregular forms, examples
  and related concepts. A two-word compound can also match a synonymous
  modifier (“car trunk” for “automobile trunk”) if both modifiers share
  their primary noun sense and the alternate phrase has no entry of its own.
  It follows noun hypernyms to index direct objects for verbs of music,
  sport, travel and management. For example, “played the
  piano” and “played football” supply different evidence. An article can
  introduce one modifier before the object, as in “took the afternoon train”.
  The reader probes those indexes in place and combines the
  matches with quantized model scores and WordNet order. The model uses up to
  eight words per side in the selected sentence. In the reader and both
  benchmarks, initials inside a phrase such as “U.S. bank” keep the surrounding
  words together. The last period still ends the window before a new sentence
  starting with a capital. Training retains the original period boundaries
  to keep vocabulary and learned weights stable across reader changes.
  If local clues leave a noun ambiguous, a distinctive category clue in an adjacent sentence can separate
  meanings of that noun. Conflicting sentences cancel out. Ranking runs off the
  UI thread and only a clear gain replaces the first meaning.
  The sheet marks the first definition “Likely here” only for a single headword
  when both the learned scores and final ranking put it well ahead of every
  alternative. When two meanings share a part of speech, the required margin is
  higher. Agreement between the neural and sparse predictions allows a smaller
  margin when both models cover the competing senses.
  The compact sheet can still suggest two alternatives, keeping a mix of parts of
  speech on ties with limited evidence. With enough observations it can
  rank alternatives even if the first two scores are close. Expanding the
  sheet always shows every meaning.
- `app/`: the Android app. Layers 3 and 4, library, search, and the dictionary sheet.

### 1. Unpacker (`engine/…/epub`)

Reads the ZIP container, `META-INF/container.xml`, the OPF package (metadata,
manifest, spine, cover) and the table of contents (EPUB 3 nav document, falling
back to the EPUB 2 NCX, falling back to the chapter headings).

It is forgiving: wrong letter case in paths, percent-encoded paths, missing
optional files and malformed XML must not stop a book from opening. It rejects
only what Quokka deliberately doesn't support: fixed-layout and DRM-encrypted
books, each with its own error type so the app can explain it kindly.

### 2. Book model (`engine/…/model`, `engine/…/convert`)

Every book is converted once, when it is added, into Quokka's own format:

- **A flat list of blocks per chapter.** Paragraphs, headings, images, scene
  breaks, tables, preformatted text and fallback content. Nesting (quotes,
  lists) is an attribute of a block, not a tree. A flat list is what a
  virtualized scroll renderer needs.
- **Styled text** is a plain string plus style ranges (emphasis, strong, small
  caps, links, note references, superscript, and so on). It maps directly to
  Android's styled text.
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

### 3. Layout engine (`app`)

Positions blocks; Android's text system draws the letters. Only content near the
screen is laid out, in the background. The rest of the book has estimated
heights, and when an estimate is corrected the text on screen never moves.

### 4. Reading surface (`app`)

A custom scroll surface using Android's own fling and overscroll physics, not a
standard list, because a list cannot keep a sentence anchored during pinch and
reflow. It owns pinch-to-resize, text selection, the selection's action bar and
sheet, footnote sheets, fullscreen images, the chapter scrubber, the contents
sheet, the re-entry mark, hiding system bars on scroll, and accessibility
(TalkBack must read our text, since we draw it ourselves).

## Quality gates

- **Dictionary accuracy** with `./gradlew :dictionary:contextBenchmark`. Reserve
  32 entire SemCor brown1 and brown2 documents (even-numbered K, L, M, N, P and
  R files) and separately 30 brownv documents (numbers ending in 0 or 5). The
  remaining brownv documents contribute examples to sense and language model
  training. They do not train the part-of-speech classifier.
  Compare the first definition and compact sheet using the word alone, its
  sentence and its paragraph. Measure ambiguous single words whose annotated
  sense maps to one unique definition.
  Report unmatched labels separately. Require first-definition gains above 11.7
  percentage points on fiction and 6.7 on verbs, compact gains above 7.3 and 5.4
  points respectively, and improvement when all meanings share a part of speech.
  Check the exact eligible and unmatched counts on each pinned split so losing
  difficult examples cannot look like an accuracy gain. Require the full
  ranking to improve on sparse scoring in first-definition accuracy, compact
  accuracy and label coverage. Compare masked scoring against sparse scoring,
  the semantic encoder against masked scoring, calibration against the
  semantic encoder, the GRU against calibration and the sentence model against
  the GRU. Each step must improve first-definition and compact accuracy on both
  splits. Report first-definition accuracy by part of speech and require the
  sentence model to improve noun accuracy in fiction.
  Check the “Likely here” label separately. Require at least 95%
  correct among marked selections and at least 3% of ambiguous selections marked.
  Report both numbers alongside accuracy across all eligible selections. Sentence
  and paragraph runs test the same selections. The overall result pools the
  paragraph counts from both splits and reports how many more correct first
  definitions would bring accuracy to 95%.
- **External dictionary check** with `./gradlew :dictionary:independentBenchmark`.
  The five Senseval and SemEval sets in the unified WSD evaluation use
  sentence context. Skip exact matches to normalized training sentences,
  multiword selections and labels with multiple accepted senses. Score
  ambiguous selections with one matching definition. Verify that the pinned
  datasets still yield 5,634 eligible selections. Report first and compact
  accuracy and “Likely here” precision and coverage separately from SemCor.
  The datasets are only fetched by the evaluation task.
- **Reading examples** with `./gradlew :dictionary:readerBenchmark`. Compare
  two different contexts for each of twelve ambiguous words. Use explicit
  groups of acceptable definitions for broad meanings. Report misses and
  keep this diagnostic separate from exact matches on the two corpus tests.
- **Contextual encoder comparison** in [dictionary/encoder](dictionary/encoder/README.md).
  An explicit Gradle property selects an isolated app build with one quantized
  bidirectional encoder and precomputed definition vectors. The standard app
  packages neither the encoder assets nor the native runtime. Both builds
  use the same selection offsets, dictionary parser and reading sheet.
- **Installed dictionary** with `DictionaryDeviceTest`. Check the label on “sky”, five occurrences of “bank”
  in one EPUB paragraph, direct objects and calibrated predictions, and warm
  lookup latency from the installed dictionary.

- **A corpus of real EPUBs**: clean (Standard Ebooks), messy (Project Gutenberg,
  calibre conversions) and deliberately broken. Every book must convert, and the
  results are checked by tests. Run `./gradlew :engine:corpusTest` after
  `scripts/fetch-corpus.sh`.
- **Synthetic EPUBs built in tests** for every edge case the corpus doesn't
  cover.
- **Measured on real phones** (once the app exists): zero dropped frames while
  scrolling, including at 120 Hz, and opening a book to the exact line in under
  about 300 ms.
