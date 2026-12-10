#!/usr/bin/env bash
# Downloads the real-EPUB corpus used by `./gradlew :engine:corpusTest`.
#
# - Project Gutenberg: machine-generated books, both EPUB 3 and EPUB 2, many languages.
# - IDPF EPUB 3 samples: hand-made books that exercise the spec (math, footnotes, fixed
#   layout, right-to-left, vertical Japanese, obfuscated fonts).
#
# Books are not committed. Drop any other EPUB into corpus/ (for example messy calibre
# conversions, or Standard Ebooks downloaded by hand) and the corpus test picks it up.
# Standard Ebooks is not fetched here: its site bans automated downloads.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
corpus="$root/corpus"
agent="Mozilla/5.0 (X11; Linux x86_64) epub-test-corpus"
mkdir -p "$corpus/gutenberg" "$corpus/idpf"

fetch() {
  local url="$1" out="$2"
  if [[ -s "$out" ]]; then return; fi
  echo "fetch $(basename "$out")"
  curl -fsSL -A "$agent" -o "$out.part" "$url" && mv "$out.part" "$out" || { rm -f "$out.part"; echo "  failed: $url" >&2; }
  sleep 2 # Gutenberg asks automated clients to go slowly.
}

# Gutenberg ids, chosen for variety: novels, poetry, drama, footnotes, tables, very long
# books, and books in French, Spanish, German, Russian, Chinese and Japanese.
gutenberg=(
  1342 84 2701 11 1661 98 2600 4300 1232 5200 76 1497 2554 345 132 8800 1228 33283 1524 1322
  17489 2000 22367 13437 23962 1982 3207 10
)
for id in "${gutenberg[@]}"; do
  fetch "https://www.gutenberg.org/cache/epub/$id/pg$id-images-3.epub" "$corpus/gutenberg/pg$id.epub3.epub"
done
# EPUB 2 variants of a few, to cover the NCX path.
for id in 1342 1497 8800 2000; do
  fetch "https://www.gutenberg.org/cache/epub/$id/pg$id.epub" "$corpus/gutenberg/pg$id.epub2.epub"
done

release="https://github.com/IDPF/epub3-samples/releases/download/20230704"
idpf=(
  accessible_epub_3 cc-shared-culture childrens-literature cole-voyage-of-life epub30-spec
  figure-gallery-bindings georgia-cfi GhV-oeb-page haruko-html-jpeg hefty-water
  indexing-for-eds-and-auths-3f internallinks israelsailing jlreq-in-english jlreq-in-japanese
  kusamakura-japanese-vertical-writing linear-algebra mahabharata moby-dick page-blanche
  regime-anticancer-arabic sous-le-vent svg-in-spine trees wasteland wasteland-otf-obf WCAG
)
for name in "${idpf[@]}"; do
  fetch "$release/$name.epub" "$corpus/idpf/$name.epub"
done

echo "corpus: $(find "$corpus" -name '*.epub' | wc -l) books in $corpus"
