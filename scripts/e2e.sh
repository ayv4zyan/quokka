#!/usr/bin/env bash
# Checks Quokka end to end on the running emulator (or a connected phone):
# builds the app and its instrumented tests, installs both, ensures corpus books are in Downloads,
# drives the real UI with UI Automator, and checks all functional suites plus AcceptanceTest F1-F20.
#
# Modes:
#   scripts/e2e.sh                  Fast CI mode: 100% of functional assertions (suites + F1-F20),
#                                   skips visual-only tour galleries and PNG capture.
#   scripts/e2e.sh --acceptance     AcceptanceTest F1-F20 only (~1.5 min).
#   scripts/e2e.sh --acceptance-part 1|2  Run half of AcceptanceTest for parallel CI sharding.
#   scripts/e2e.sh --suites         Feature suites only (skip AcceptanceTest).
#   scripts/e2e.sh --classes A,B    Run only specific test class(es) (short names or FQCNs).
#   scripts/e2e.sh --screenshots    Enable fast async PNG screenshots.
#   scripts/e2e.sh --full           Everything: functional suites, visual tours, F1-F20, all screenshots.
#   scripts/e2e.sh --no-build       Reuse existing debug APKs without invoking Gradle.
#
# Needs the corpus (scripts/fetch-corpus.sh, or shared from the main git worktree) and one device
# in `adb devices`, or ANDROID_SERIAL naming the one to use.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
adb="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
out="$root/build/e2e"
remote=/data/local/tmp/quokka-e2e
package=app.quokka.reader
remote_shots="/sdcard/Android/data/$package/files/e2e"
runner=$package.test/androidx.test.runner.AndroidJUnitRunner

full=0
screenshots=0
run_suites=1
run_acceptance=1
acceptance_part=0
do_build=1
selected_classes=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --full) full=1; screenshots=1 ;;
    --screenshots) screenshots=1 ;;
    --acceptance) run_suites=0; run_acceptance=1; acceptance_part=0 ;;
    --acceptance-part)
      shift
      [[ "${1:-}" == "1" || "${1:-}" == "2" ]] || { echo "--acceptance-part requires 1 or 2" >&2; exit 2; }
      run_suites=0
      run_acceptance=1
      acceptance_part="$1"
      ;;
    --suites) run_suites=1; run_acceptance=0 ;;
    --classes)
      shift
      [[ $# -gt 0 ]] || { echo "--classes requires a comma-separated list" >&2; exit 2; }
      selected_classes="$1"
      run_suites=0
      run_acceptance=0
      ;;
    --no-build) do_build=0 ;;
    -h|--help)
      sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'
      exit 0
      ;;
    *) echo "Unknown flag: $1" >&2; exit 2 ;;
  esac
  shift
done

# Locate the corpus: explicit QUOKKA_CORPUS, local corpus/, or the main git worktree's corpus/.
resolve_corpus() {
  if [[ -n "${QUOKKA_CORPUS:-}" && -d "$QUOKKA_CORPUS" ]]; then
    echo "$QUOKKA_CORPUS"
    return
  fi
  if [[ -d "$root/corpus" ]]; then
    echo "$root/corpus"
    return
  fi
  if common="$(git -C "$root" rev-parse --git-common-dir 2>/dev/null)"; then
    [[ "$common" = /* ]] || common="$root/$common"
    local main_root
    main_root="$(cd "$common/.." && pwd)"
    if [[ -d "$main_root/corpus" ]]; then
      echo "$main_root/corpus"
      return
    fi
  fi
  echo "$root/corpus"
}
corpus="$(resolve_corpus)"

core_books=(
  gutenberg/pg84.epub3.epub
  gutenberg/pg2600.epub3.epub
  idpf/georgia-cfi.epub
  gutenberg/pg1342.epub3.epub
  idpf/wasteland.epub
  idpf/internallinks.epub
  idpf/linear-algebra.epub
  idpf/GhV-oeb-page.epub
  gutenberg/pg33283.epub3.epub
  idpf/epub30-spec.epub
  idpf/svg-in-spine.epub
)
tour_books=(
  gutenberg/pg2701.epub3.epub
  idpf/childrens-literature.epub
  idpf/WCAG.epub
  idpf/regime-anticancer-arabic.epub
  idpf/jlreq-in-english.epub
  idpf/jlreq-in-japanese.epub
)
books=("${core_books[@]}")
if [[ $full -eq 1 ]]; then
  books+=("${tour_books[@]}")
fi

cd "$root"
for rel in "${books[@]}"; do
  [[ -f "$corpus/$rel" ]] || { echo "Missing $corpus/$rel; run scripts/fetch-corpus.sh" >&2; exit 1; }
done

t_start="$(date +%s)"
step_start="$t_start"
mark_step() {
  local now elapsed
  now="$(date +%s)"
  elapsed=$((now - step_start))
  step_start="$now"
  echo "  (${elapsed}s)"
}

if [[ $do_build -eq 1 ]]; then
  echo "== Building debug and androidTest APKs"
  if command -v mise >/dev/null 2>&1; then
    nice -n 10 mise exec -- ./gradlew -q :app:assembleDebug :app:assembleDebugAndroidTest
  else
    nice -n 10 ./gradlew -q :app:assembleDebug :app:assembleDebugAndroidTest
  fi
  mark_step
fi

"$adb" wait-for-device

# Skip adb install when both APKs are already installed with identical hashes.
app_apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
apk_stamp="$(sha256sum "$app_apk" "$test_apk" | sha256sum | awk '{print $1}')"
device_stamp="$("$adb" shell "cat /data/local/tmp/quokka-apk.sha256 2>/dev/null" | tr -d '\r\n' || true)"
if [[ "$device_stamp" != "$apk_stamp" ]] \
   || ! "$adb" shell pm path "$package" >/dev/null 2>&1 \
   || ! "$adb" shell pm path "$package.test" >/dev/null 2>&1; then
  echo "== Installing APKs"
  "$adb" install -r -t "$app_apk" >/dev/null
  "$adb" install -r -t "$test_apk" >/dev/null
  "$adb" shell "printf '%s' '$apk_stamp' > /data/local/tmp/quokka-apk.sha256"
  mark_step
fi

# Clean app state and configure the device in a single shell round-trip.
# Disable system window/activity transitions (which delay launches and can obscure immediate
# assertions) while keeping animator_duration_scale=1 so in-app springs and animations stay real.
# Another app's crash or hang on a slow emulator would put a dialog over Quokka; it shows none.
"$adb" shell "
  pm clear $package >/dev/null
  settings put global hide_error_dialogs 1
  settings put secure immersive_mode_confirmations confirmed
  settings put global window_animation_scale 0
  settings put global transition_animation_scale 0
  settings put global animator_duration_scale 1
  cmd uimode night no >/dev/null
  cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural >/dev/null 2>&1 || true
  rm -rf $remote $remote_shots && mkdir -p $remote
"
rm -rf "$out" && mkdir -p "$out"

# Sync only missing or changed books into /sdcard/Download (batched push + single shell scan).
declare -A remote_sizes=()
while read -r size path; do
  [[ -n "${size:-}" && -n "${path:-}" ]] && remote_sizes["$(basename "$path")"]="$size"
done < <("$adb" shell "stat -c '%s %n' /sdcard/Download/*.epub 2>/dev/null || true" | tr -d '\r')

to_push=()
to_scan=()
stage_if_changed() {
  local src="$1" name="$2" local_size
  local_size="$(stat -c '%s' "$src")"
  if [[ "${remote_sizes[$name]:-}" == "$local_size" ]]; then
    return
  fi
  to_push+=("$src")
  to_scan+=("$name")
}

for rel in "${books[@]}"; do
  stage_if_changed "$corpus/$rel" "$(basename "$rel")"
done

cleanup_tmp=()
if [[ "${remote_sizes[damaged.epub]:-}" != "4096" ]]; then
  python3 -c 'import sys; sys.stdout.buffer.write(bytes((i * 37 + 13) & 255 for i in range(4096)))' > "$out/damaged.epub"
  stage_if_changed "$out/damaged.epub" damaged.epub
  cleanup_tmp+=("$out/damaged.epub")
fi

if [[ -z "${remote_sizes[locked.epub]:-}" || -z "${remote_sizes[see-through.epub]:-}" ]]; then
  python3 scripts/test-books.py "$out" "$corpus"
  for book in locked.epub see-through.epub; do
    stage_if_changed "$out/$book" "$book"
    cleanup_tmp+=("$out/$book")
  done
fi

if [[ ${#to_push[@]} -gt 0 ]]; then
  "$adb" push "${to_push[@]}" /sdcard/Download/ >/dev/null
  scan_cmd=""
  for name in "${to_scan[@]}"; do
    scan_cmd+="content call --uri content://media/external/file --method scan_file --arg '/sdcard/Download/$name' >/dev/null;"
  done
  "$adb" shell "$scan_cmd"
  echo "== Synced ${#to_push[@]} book(s) to Downloads"
  mark_step
fi
if [[ ${#cleanup_tmp[@]} -gt 0 ]]; then
  rm -f "${cleanup_tmp[@]}"
fi

if [[ $screenshots -eq 1 ]]; then
  # First start, before any book: the library's empty state.
  "$adb" shell am start -W -n "$package/app.quokka.MainActivity" >/dev/null
  sleep 1
  "$adb" exec-out screencap -p > "$out/first-start.png"
fi

# Common AndroidJUnitRunner arguments.
runner_args=()
# A failed test leaves what was on screen in build/e2e/failures/.
if [[ $screenshots -eq 1 ]]; then
  runner_args+=(-e screenshots true -e listener app.quokka.FailureListener,app.quokka.FlushScreenshotsListener)
else
  runner_args+=(-e screenshots false -e listener app.quokka.FailureListener)
fi
if [[ $full -eq 0 ]]; then
  runner_args+=(-e notAnnotation app.quokka.VisualReview)
fi

failed=0
instrument() {
  local result
  result="$("$adb" shell am instrument -w "${runner_args[@]}" "$@" "$runner" 2>&1)"
  echo "$result" | grep -E "^(OK|FAILURES|Tests run|There w)" || true
  if ! grep -q "^OK (" <<<"$result"; then
    echo "$result" >&2
    failed=1
  fi
}

run_kill_relaunch() {
  instrument -e class app.quokka.RelaunchTest#leave -e relaunch leave
  "$adb" shell am force-stop "$package"
  instrument -e class app.quokka.RelaunchTest#returnAfterKill -e relaunch return
}

run_kill_highlight() {
  instrument -e class app.quokka.HighlightTest#keep -e highlights keep
  "$adb" shell am force-stop "$package"
  instrument -e class app.quokka.HighlightTest#returnAfterKill -e highlights return
}

run_kill_style() {
  instrument -e class app.quokka.StyleTest#keep -e style keep
  "$adb" shell am force-stop "$package"
  instrument -e class app.quokka.StyleTest#returnAfterKill -e style return
}

if [[ -n "$selected_classes" ]]; then
  batch_classes=()
  want_relaunch=0
  want_highlight=0
  want_style_kill=0
  IFS=, read -ra raw_classes <<<"$selected_classes"
  for item in "${raw_classes[@]}"; do
    [[ -n "$item" ]] || continue
    [[ "$item" == *.* ]] || item="app.quokka.$item"
    case "$item" in
      app.quokka.AcceptanceTest) run_acceptance=1 ;;
      app.quokka.RelaunchTest) want_relaunch=1 ;;
      app.quokka.HighlightTest) want_highlight=1 ;;
      app.quokka.StyleTest) batch_classes+=("$item"); want_style_kill=1 ;;
      *) batch_classes+=("$item") ;;
    esac
  done
  if [[ ${#batch_classes[@]} -gt 0 ]]; then
    IFS=, batch_arg="${batch_classes[*]}"
    unset IFS
    echo "== Selected suites: $batch_arg"
    instrument -e class "$batch_arg"
    mark_step
  fi
  if [[ $want_relaunch -eq 1 || $want_highlight -eq 1 || $want_style_kill -eq 1 ]]; then
    echo "== Process-kill persistence (selected)"
    [[ $want_relaunch -eq 1 ]] && run_kill_relaunch
    [[ $want_highlight -eq 1 ]] && run_kill_highlight
    [[ $want_style_kill -eq 1 ]] && run_kill_style
    mark_step
  fi
fi

if [[ $run_suites -eq 1 ]]; then
  echo "== Functional suites (batched)"
  batch_classes=(
    app.quokka.LibraryStoreTest
    app.quokka.LibraryTest
    app.quokka.BookShortcutsDeviceTest
    app.quokka.ReaderTest
    app.quokka.ChromeTest
    app.quokka.SelectionTest
    app.quokka.NoteTest
    app.quokka.PictureTest
    app.quokka.SearchTest
    app.quokka.StyleTest
    app.quokka.AccessTest
    app.quokka.PolishTest
  )
  if [[ $full -eq 1 ]]; then
    batch_classes+=(app.quokka.TourTest app.quokka.WideTableTour)
  fi
  IFS=, batch_arg="${batch_classes[*]}"
  unset IFS
  instrument -e class "$batch_arg"
  mark_step

  echo "== Process-kill persistence (relaunch, highlights, style)"
  run_kill_relaunch
  run_kill_highlight
  run_kill_style
  mark_step
fi

if [[ $run_acceptance -eq 1 ]]; then
  echo "== Acceptance: every feature of the plan, F1 to F20, through the real UI"
  acceptance=app.quokka.AcceptanceTest
  accept() {
    local log="$out/acceptance-$1.log"
    shift
    "$adb" shell am instrument -w -r "${runner_args[@]}" "$@" "$runner" > "$log" 2>&1 || true
    grep -q "^OK (" "$log" || failed=1
  }
  part1_methods=(
    "$acceptance#f01_openFromAnotherApp"
    "$acceptance#f03_reentryMarkOnTheLastLineRead"
    "$acceptance#f04_oneContinuousScrollThroughTheBook"
    "$acceptance#f05_pinchResizesTheTextAroundTheFingers"
    "$acceptance#f06_typefacesPreviewedLiveAndThemeFollowsThePhone"
    "$acceptance#f07_aWordShowsItsMeaningASentenceWhatToDoWithIt"
    "$acceptance#f08_aFootnoteOpensInASheet"
    "$acceptance#f09_aPictureOpensFullscreenAndZooms"
    "$acceptance#f10_theScrubberIsTheTableOfContents"
  )
  part2_methods=(
    "$acceptance#f11_progressIsTimeLeftInTheChapter"
    "$acceptance#f12_textIsEdgeToEdgeAndBarsFollowTheScroll"
    "$acceptance#f13_theLibraryIsOneBackGestureAway"
    "$acceptance#f14_searchInsideTheBook"
    "$acceptance#f16_joyAtTheEdges"
    "$acceptance#f17_booksQuokkaCantReadAreExplainedKindly"
    "$acceptance#f18_talkBackReadsTheBookText"
    "$acceptance#f19_predictiveBackShowsTheLibraryAsTheGestureGoes"
    "$acceptance#f20_quokkasOwnColorsOnTheChrome"
  )
  if [[ $acceptance_part -eq 0 || $acceptance_part -eq 1 ]]; then
    # Leave halves run separately so f15 (which empties the library) runs before f02; return halves
    # run in alphabetical order (f02 then f15), matching @FixMethodOrder(NAME_ASCENDING).
    accept 1 -e acceptance leave -e class "$acceptance#f15_highlightsPersistAndCanBeRevisited"
    accept 2 -e acceptance leave -e class "$acceptance#f02_launchOpensTheLastBookAtTheExactLine"
    "$adb" shell am force-stop "$package"
    accept 3 -e acceptance return -e class "$acceptance#f02_launchOpensTheLastBookAtTheExactLine,$acceptance#f15_highlightsPersistAndCanBeRevisited"
  fi
  if [[ $acceptance_part -eq 0 ]]; then
    accept 4 -e class "$acceptance"
  elif [[ $acceptance_part -eq 1 ]]; then
    IFS=, part1_arg="${part1_methods[*]}"
    unset IFS
    accept 4 -e class "$part1_arg"
  else
    IFS=, part2_arg="${part2_methods[*]}"
    unset IFS
    accept 4 -e class "$part2_arg"
  fi
  mark_step
fi

"$adb" pull "$remote/." "$out" >/dev/null 2>&1 || true
if [[ $screenshots -eq 1 ]]; then
  "$adb" pull "$remote_shots/." "$out" >/dev/null 2>&1 || true
fi

if [[ $run_acceptance -eq 1 ]]; then
  python3 - "$out" "$acceptance_part" <<'EOF' || failed=1
import glob, os, sys

out = sys.argv[1]
part = int(sys.argv[2])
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
    "Quokka's own colors on app chrome, the same whatever the wallpaper",
]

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
part1_nums = set(range(1, 11)) | {15}
part2_nums = set(range(11, 21)) - {15}
expected = part1_nums if part == 1 else part2_nums if part == 2 else set(range(1, 21))
for number, feature in enumerate(features, 1):
    if number not in expected:
        continue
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
fi

if [[ -f "$out/search-times.txt" ]]; then
  echo "Search times in the debug build (scripts/search-times.sh measures what ships):"
  cat "$out/search-times.txt"
fi
total_elapsed=$(( $(date +%s) - t_start ))
echo "E2E finished in ${total_elapsed}s (artifacts: $out)"
exit "$failed"
