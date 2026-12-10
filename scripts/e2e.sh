#!/usr/bin/env bash
# Checks Quokka end to end on the running emulator (or a connected phone):
# builds the app and its instrumented tests, installs both, puts corpus books in Downloads,
# drives the real UI with UI Automator, and saves screenshots to build/e2e/.
#
# Needs the corpus (scripts/fetch-corpus.sh) and one device in `adb devices`, or ANDROID_SERIAL
# naming the one to use.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
adb="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
out="$root/build/e2e"
remote=/data/local/tmp/quokka-e2e
package=app.quokka.reader
runner=$package.test/androidx.test.runner.AndroidJUnitRunner
books=(
  corpus/gutenberg/pg84.epub3.epub
  corpus/gutenberg/pg2600.epub3.epub
  corpus/idpf/georgia-cfi.epub
  # The tour of every kind of block (TourTest).
  corpus/gutenberg/pg2701.epub3.epub
  corpus/gutenberg/pg1342.epub3.epub
  corpus/idpf/wasteland.epub
  corpus/idpf/internallinks.epub
  corpus/idpf/linear-algebra.epub
  corpus/idpf/GhV-oeb-page.epub
  corpus/idpf/childrens-literature.epub
  corpus/idpf/WCAG.epub
  corpus/idpf/regime-anticancer-arabic.epub
  # Notes and wide tables (NoteTest, PictureTest, WideTableTour).
  corpus/gutenberg/pg33283.epub3.epub
  corpus/idpf/epub30-spec.epub
  corpus/idpf/jlreq-in-english.epub
  corpus/idpf/jlreq-in-japanese.epub
)

cd "$root"
for book in "${books[@]}"; do
  [[ -f $book ]] || { echo "Missing $book; run scripts/fetch-corpus.sh" >&2; exit 1; }
done

mise exec -- ./gradlew -q :app:assembleDebug :app:assembleDebugAndroidTest
"$adb" wait-for-device
"$adb" install -r -t app/build/outputs/apk/debug/app-debug.apk >/dev/null
"$adb" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
"$adb" shell pm clear "$package" >/dev/null
# The first time an app hides the system bars, Android shows a one-time "Viewing full screen" sheet.
# Readers see it once; the checks start past it.
"$adb" shell settings put secure immersive_mode_confirmations confirmed
# The phone is light, so the app starts light, and navigates by gestures, as Android does out of
# the box: leaving a book is checked with a real back swipe from the edge.
"$adb" shell cmd uimode night no >/dev/null
"$adb" shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural
"$adb" shell "rm -rf $remote && mkdir -p $remote"
rm -rf "$out" && mkdir -p "$out"

# Books arrive in Downloads, where Files and MediaStore see them.
put() {
  "$adb" push "$1" "/sdcard/Download/$2" >/dev/null
  "$adb" shell content call --uri content://media/external/file --method scan_file --arg "/sdcard/Download/$2" >/dev/null
}
for book in "${books[@]}"; do put "$book" "$(basename "$book")"; done
head -c 4096 /dev/urandom > "$out/damaged.epub"
put "$out/damaged.epub" damaged.epub
rm "$out/damaged.epub"

# First start, before any book: the library's empty state.
"$adb" shell am start -W -n "$package/app.quokka.MainActivity" >/dev/null
sleep 2
"$adb" exec-out screencap -p > "$out/first-start.png"

failed=0
instrument() {
  local result
  result="$("$adb" shell am instrument -w "$@" "$runner" 2>&1)"
  echo "$result" | grep -E "^(OK|FAILURES|Tests run|There w)" || true
  if ! grep -q "^OK (" <<<"$result"; then
    echo "$result" >&2
    failed=1
  fi
}

echo "== Library: adding through the picker, covers, back, the launcher, removing, finishing"
instrument -e class app.quokka.LibraryStoreTest
instrument -e class app.quokka.LibraryTest
echo "== Reader"
instrument -e class app.quokka.ReaderTest
echo "== Chrome: bars, time left, the scrubber, back"
instrument -e class app.quokka.ChromeTest
echo "== A tour of every kind of block, in screenshots"
instrument -e class app.quokka.TourTest
echo "== Relaunch after the process is killed"
instrument -e class app.quokka.RelaunchTest#leave -e relaunch leave
"$adb" shell am force-stop "$package"
instrument -e class app.quokka.RelaunchTest#returnAfterKill -e relaunch return
echo "== Selection: a word's meaning, a sentence's actions, another language's Translate"
instrument -e class app.quokka.SelectionTest
echo "== Notes open in a sheet over the text, and back steps back through it"
instrument -e class app.quokka.NoteTest
echo "== Pictures and squeezed tables open fullscreen, zoom, and go back into the text"
instrument -e class app.quokka.PictureTest
echo "== The widest tables, in the text and opened"
instrument -e class app.quokka.WideTableTour
echo "== Highlights survive the process being killed, and can be listed and removed"
instrument -e class app.quokka.HighlightTest#keep -e highlights keep
"$adb" shell am force-stop "$package"
instrument -e class app.quokka.HighlightTest#returnAfterKill -e highlights return
echo "== Search: results as you type, a tap goes to the match, back returns; a note's match opens the note"
instrument -e class app.quokka.SearchTest
echo "== Typeface and theme: each sets the page live at the same line, and outlives the process"
instrument -e class app.quokka.StyleTest
instrument -e class app.quokka.StyleTest#keep -e style keep
"$adb" shell am force-stop "$package"
instrument -e class app.quokka.StyleTest#returnAfterKill -e style return
echo "== TalkBack's view of the page: headings and paragraphs, words, pictures, tables, links, the finish card, the scrubber"
instrument -e class app.quokka.AccessTest
echo "== Polish: raised note references, formulas at text size, the viewer and back, the bubble's part, chapter titles"
instrument -e class app.quokka.PolishTest

"$adb" pull "$remote/." "$out" >/dev/null
echo "Search times in the debug build (scripts/search-times.sh measures what ships):"
cat "$out/search-times.txt"
echo "Screenshots: $out"
ls "$out"
exit "$failed"
