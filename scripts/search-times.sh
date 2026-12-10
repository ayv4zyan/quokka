#!/usr/bin/env bash
# Times search where it runs: on the running emulator or phone, on Android's own runtime and
# outside a debuggable app, as the release build runs (a debug build runs several times slower).
# It folds the book's text once, then finds each query, as medians of 15 runs: the same tool as
# `./gradlew :engine:searchTimes`, which times the JVM on this computer.
#
#     scripts/search-times.sh [book.epub [query...]]
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
adb="$sdk/platform-tools/adb"
book="${1:-corpus/gutenberg/pg2600.epub3.epub}"
queries=("${@:2}")
# A common word, then rarer ones down to a word War and Peace has three times, and one letter.
[[ ${#queries[@]} -gt 0 ]] || queries=(the prince borodino telescope a)
remote=/data/local/tmp

cd "$root"
[[ -f $book ]] || { echo "Missing $book; run scripts/fetch-corpus.sh" >&2; exit 1; }
mise exec -- ./gradlew -q :engine:searchTimesJar
d8="$(find "$sdk/build-tools" -maxdepth 2 -name d8 | sort -V | tail -1)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
if ! mise exec -- "$d8" --release --min-api 33 --output "$work/search-times.jar" engine/build/libs/search-times.jar >"$work/d8.log" 2>&1; then
  cat "$work/d8.log" >&2
  exit 1
fi

"$adb" wait-for-device
"$adb" push "$work/search-times.jar" "$remote/quokka-search-times.jar" >/dev/null
"$adb" push "$book" "$remote/quokka-search-book.epub" >/dev/null
"$adb" shell app_process -Djava.class.path="$remote/quokka-search-times.jar" "$remote" \
  app.quokka.engine.tools.SearchTimesKt "$remote/quokka-search-book.epub" "${queries[@]}"
