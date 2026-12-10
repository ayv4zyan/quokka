# Working on Quokka

Read [PRINCIPLES.md](PRINCIPLES.md) and [ARCHITECTURE.md](ARCHITECTURE.md) before
changing anything. They are short and they decide most questions.

## Rules

- **Quokka is a finished app, never an MVP or a prototype.** Don't write
  "for now", "simple version", "TODO later" or placeholder behavior. If a feature
  is in scope, build it completely. If it isn't, don't build it. The only thing
  deferred is cross-device sync.
- **Scroll is the only reading UI.** Never add pagination, a page mode or a
  toggle for one.
- **Every setting is a decision we didn't make.** Don't add settings. Pick the
  best behavior.
- **Do the most likely thing without an extra tap.**
- **Build what the reader sees or touches ourselves; use proven libraries for the
  rest.**
- **The engine stays pure Kotlin.** No Android imports in `engine/`.
- **Every converter behavior has a test.** Add a synthetic EPUB case for each
  edge case you handle, and run the corpus test when you change the converter.

## Commands

The toolchain is pinned in `mise.toml` (JDK 21, Gradle). Run commands through
`mise exec --` or with mise activated.

```sh
./gradlew :engine:test          # unit tests
scripts/fetch-corpus.sh         # download the real-EPUB corpus (not committed)
./gradlew :engine:corpusTest    # convert every corpus book and check it
./gradlew :engine:dump --args="corpus/gutenberg/pg84.epub3.epub 3"   # read a converted chapter
./gradlew :dictionary:test      # dictionary tests against the compiled Open English WordNet
./gradlew :dictionary:define --args="running geese 'ice cream'"   # what selections find
```

Structural checks passing doesn't mean a book reads well. After changing the converter, dump a
few corpus chapters and read them.
