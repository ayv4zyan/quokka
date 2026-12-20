# Offline contextual dictionary

The standard build continues to use the existing Kotlin ranker. The encoder
build installs separately as `app.quokka.reader.encoder`. It needs no network,
account or reader setting. Opening a book warms up the dictionary off the UI
thread. Only the encoder build depends on ONNX Runtime.

## Build and check

From the project root on Linux, install `uv`, `curl` and the project's mise tools.
The training script fetches the pinned model, creates a Python 3.12 environment
and builds the five runtime files under `dictionary/build/encoder/bundle`.
Use that directory as a unit. The row numbers in the lexicon refer to the
sense table from the same training run.

```sh
mise exec -- dictionary/encoder/build.sh
bundle=dictionary/build/encoder/bundle
mise exec -- ./gradlew -PencoderBundle="$bundle" :dictionary:test :dictionary:evaluateEncoder
mise exec -- ./gradlew -PencoderBundle="$bundle" :app:assembleDebug
mise exec -- ./gradlew -PencoderBundle="$bundle" :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=app.quokka.EncoderDeviceTest
```

To compare an existing bundle, skip the first command. Omit the Gradle
property to build the standard app again. The build copies only the five
named assets, so training text and intermediate features stay on the host.

## Training and inference

1. The Kotlin exporter uses the same headwords, inflections and definitions
   as the standard dictionary. It writes a synset row number in the lexicon's
   clue field in place of the standard ranking data. It exports the full
   candidate set for each eligible selection, including other parts of speech.
2. Training uses SemCor's training documents and tagged Princeton glosses
   after excluding passages that match SemCor. A sentence hash reserves
   roughly one sixteenth of the SemCor training sentences for validation.
   The external evaluation data and held-out SemCor labels never enter training.
3. The frozen [ELECTRA-small discriminator](https://huggingface.co/Xenova/electra-small-discriminator/tree/bf42955d025fcc8d2a29daf0019a616a307e3bf4)
   supplies three layers of contextual features. The trainer learns a context
   projection, part-of-speech scores and a definition projection with a
   per-sense adjustment. A meaning with no positive training examples keeps
   its projected definition. The best validation checkpoint exports all
   120,564 normalized sense vectors as 128 signed bytes apiece, plus one byte
   for a frequency prior. The context projection stays in float32.
4. For an ambiguous selection the Kotlin runtime preserves its precise span,
   truncates distant clues between repeated occurrences, and runs the INT8
   encoder once on at most 48 tokens including both delimiters. It ranks
   every meaning together using cosine similarity, part of speech, prior and
   dictionary order. The first entry supplies the compact definitions.
   “Likely here” requires a training observation and a score margin calibrated
   on validation examples. Lookups without context retain dictionary order.

## Decision record

The same Kotlin inference path ran against the original dictionary on both
corpus benchmarks. Results are development comparisons because earlier
benchmark runs informed design changes. The external set contains 5,634
eligible selections across five Senseval and SemEval datasets. SemCor
contains 29,910 eligible selections in the held-out fiction and verb splits.

| Check | Standard | Encoder | Required for replacement |
| --- | ---: | ---: | ---: |
| External first | 61.16% | 68.37% | gain ≥6 points |
| External compact | 86.83% | 91.60% | ≥90% |
| SemCor first | 68.64% | 70.38% | — |
| SemCor with zero training examples for the headword and sense | 48.19% | 44.73% | gain ≥10 points |
| SemCor with at least 50 examples | 83.71% | 86.06% | ≥84% |
| Reading examples | 16/24 | 15/24 | ≥21/24 |
| Stress examples | 8/32 | 18/32 | ≥24/32 |

The external confidence label was correct on 703 of 728 marked selections
(96.57% precision at 12.92% coverage). The minimums are 95% and 8%.
The stress test preserves its original substring rules. These can reject a
reasonable definition when it uses different wording.

The five uncompressed assets total 43,556,456 bytes against a 45 MB limit.
The Android runtime is separate and adds about 19.45 MB of native code on
arm64. The Android 16 x86-64 emulator measured 6.33 ms warm p95 across 160
lookups against a 30 ms limit. This excludes startup and rendering and
does not establish physical phone performance.

Keep the standard build as the default. Unseen SemCor senses, paired reading
examples and stress examples missed their thresholds. The evaluator prints
failed checks separately from test failures. Run the installed test for latency.
