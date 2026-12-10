#!/usr/bin/env bash
# Checks Quokka end to end on the running emulator (or a connected phone):
# builds the app and its instrumented tests, installs both, puts corpus books in Downloads,
# drives the real UI with UI Automator, and saves screenshots to build/e2e/. Last, AcceptanceTest
# checks the plan's features F1 to F20 one by one and writes the outcome of each, with its
# screenshots, to build/e2e/acceptance.md.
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
  # A book made of fixed pages, which Quokka explains it can't show (AcceptanceTest).
  corpus/idpf/svg-in-spine.epub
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
# The Waste Land locked the way Adobe's DRM locks a book: its text encrypted, beside a rights file.
python3 - corpus/idpf/wasteland.epub "$out/locked.epub" <<'EOF'
import sys, zipfile

source, target = sys.argv[1:]
with zipfile.ZipFile(source) as book, zipfile.ZipFile(target, "w") as locked:
    text = next(name for name in book.namelist() if name.endswith(".xhtml") and "nav" not in name)
    for item in book.infolist():
        locked.writestr(item, book.read(item))
    locked.writestr("META-INF/encryption.xml", f"""<?xml version="1.0" encoding="UTF-8"?>
<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
  <enc:EncryptedData>
    <enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
    <enc:CipherData><enc:CipherReference URI="{text}"/></enc:CipherData>
  </enc:EncryptedData>
</encryption>
""", zipfile.ZIP_DEFLATED)
    locked.writestr("META-INF/rights.xml", '<adept:rights xmlns:adept="http://ns.adobe.com/adept"/>', zipfile.ZIP_DEFLATED)
EOF
put "$out/locked.epub" locked.epub
rm "$out/locked.epub"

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

echo "== Acceptance: every feature of the plan, F1 to F20, through the real UI"
# A raw report per run holds each test's outcome. F15 and F2 run a half, the app is killed, and
# they run the other half in a new process.
acceptance=app.quokka.AcceptanceTest
accept() {
  local log="$out/acceptance-$1.log"
  shift
  "$adb" shell am instrument -w -r "$@" "$runner" > "$log" 2>&1 || true
  grep -q "^OK (" "$log" || failed=1
}
accept 1 -e acceptance leave -e class "$acceptance#f15_highlightsPersistAndCanBeRevisited"
accept 2 -e acceptance leave -e class "$acceptance#f02_launchOpensTheLastBookAtTheExactLine"
"$adb" shell am force-stop "$package"
accept 3 -e acceptance return -e class "$acceptance#f02_launchOpensTheLastBookAtTheExactLine"
accept 4 -e acceptance return -e class "$acceptance#f15_highlightsPersistAndCanBeRevisited"
accept 5 -e class "$acceptance"

"$adb" pull "$remote/." "$out" >/dev/null
python3 - "$out" <<'EOF' || failed=1
import glob, os, sys

out = sys.argv[1]
features = [
    "Open an EPUB from another app (Files, Telegram) straight into reading",
    "Launching the app opens the last book at the exact line",
    "Re-entry mark on the last line read",
    "One continuous scroll through the whole book, chapters joined seamlessly",
    "Pinch to resize text; the sentence under the fingers stays put",
    "Typeface choice (3-4 curated fonts) previewed live; light/dark follows the system",
    "Select a word: definition sheet first. Select a sentence: highlight, copy, share first",
    "Tap a footnote: the note opens in a sheet",
    "Tap an image: fullscreen, pinch to zoom",
    "Chapter scrubber showing chapter names, which is also the table of contents",
    "Progress as time: \"6 min left in chapter\"",
    "Edge-to-edge text; system bars hide on scroll down, return on scroll up",
    "Library one back gesture away: covers, continue reading, add and remove books",
    "Search inside the book",
    "Highlights persist and can be revisited",
    "Quokka joy at the edges: empty library, finishing a book",
    "Unsupported or broken books get a kind explanation",
    "TalkBack reads the book text",
    "Predictive back gesture",
    "Material You colors on app chrome",
]

# Outcomes from `am instrument -r`: 0 passed, -2 failed, -1 errored, -3 ignored, -4 skipped by an
# assumption. A test that started (1) and never ended took the app down with it.
outcomes, why = {}, {}
for log in sorted(glob.glob(os.path.join(out, "acceptance-*.log"))):
    status, key, started = {}, None, None
    for line in open(log, errors="replace"):
        line = line.rstrip("\n")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            status[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code, test = int(line.split(": ")[1]), status.get("test", "")
            if code == 1:
                started = test
            else:
                outcomes.setdefault(test, []).append(code)
                if code in (-1, -2):
                    why[test] = status.get("stack", "").strip().splitlines()[0][:240]
                started = None
            status, key = {}, None
        elif line.startswith("INSTRUMENTATION_"):
            key = None
        elif key:
            status[key] += "\n" + line
    if started:
        outcomes.setdefault(started, []).append(-1)
        why[started] = "the app stopped during the test"

rows = ["| # | Feature | Result | Screenshots |", "|---|---|---|---|"]
failures = 0
for number, feature in enumerate(features, 1):
    tag = f"f{number:02d}"
    test = next((t for t in outcomes if t.startswith(tag + "_")), None)
    codes = outcomes.get(test, [])
    if any(c in (-1, -2) for c in codes):
        result = "FAIL: " + why.get(test, "").replace("|", "/")
    elif 0 in codes:
        result = "pass"
    else:
        result = "FAIL: never ran"
    failures += result != "pass"
    shots = sorted(os.path.basename(p) for p in glob.glob(os.path.join(out, f"acceptance-{tag}*.png")))
    shots.sort(key=lambda name: name != f"acceptance-{tag}.png")
    rows.append(f"| F{number} | {feature} | {result} | " + " ".join(f"[{name}]({name})" for name in shots) + " |")
table = "# Acceptance: F1 to F20\n\n" + "\n".join(rows) + "\n"
open(os.path.join(out, "acceptance.md"), "w").write(table)
print(table)
sys.exit(1 if failures else 0)
EOF
echo "Search times in the debug build (scripts/search-times.sh measures what ships):"
cat "$out/search-times.txt"
echo "Screenshots: $out"
ls "$out"
exit "$failed"
