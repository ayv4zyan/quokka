#!/usr/bin/env bash
# Times a reader's first impressions on the running emulator or phone, with the release build:
#
# - opening a large book for the first time from Files: War and Peace, on a fresh install, so the
#   time includes starting the app, copying the book and converting it;
# - starting Quokka from the launcher, from a stopped process, back to the line in that book.
#
# Android logs two moments of each start: "Displayed", the first frame after the splash screen, and
# "Fully drawn", when Quokka reports the book's lines laid out on the page. Each start is timed
# several times and reported as a median with its range. After each kind of start, a screenshot
# checks the page shows text. Last, the engine's part of opening the book is timed step by step on
# the device's own runtime, to show where the time goes.
#
#     scripts/start-times.sh [runs]
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
adb="$sdk/platform-tools/adb"
package=app.quokka.reader
book=corpus/gutenberg/pg2600.epub3.epub
runs="${1:-7}"
out="$root/build/start"
remote=/data/local/tmp

cd "$root"
[[ -f $book ]] || { echo "Missing $book; run scripts/fetch-corpus.sh" >&2; exit 1; }
mise exec -- ./gradlew -q :app:assembleRelease :engine:timesJar
"$adb" wait-for-device
"$adb" uninstall "$package" >/dev/null 2>&1 || true
"$adb" install -t app/build/outputs/apk/release/app-release.apk >/dev/null
rm -rf "$out" && mkdir -p "$out"
"$adb" shell cmd uimode night no >/dev/null

"$adb" push "$book" /sdcard/Download/war-and-peace.epub >/dev/null
"$adb" shell content call --uri content://media/external/file --method scan_file --arg /sdcard/Download/war-and-peace.epub >/dev/null
id="$("$adb" shell content query --uri content://media/external/downloads --projection _id:_display_name | grep 'war-and-peace.epub' | sed 's/.*_id=\([0-9]*\),.*/\1/' | head -1)"

# Starts the app with `am start` and the arguments given, waits until it reports the book drawn, and
# prints the milliseconds to "Displayed" and to "Fully drawn".
start() {
  "$adb" logcat -c
  "$adb" shell am start "$@" >/dev/null
  local log=""
  for _ in $(seq 300); do
    log="$("$adb" logcat -d -s ActivityTaskManager:I)"
    grep -q "Fully drawn $package" <<<"$log" && break
    sleep 0.2
  done
  python3 -c '
import re, sys
log = sys.argv[1]
def ms(kind):
    for line in log.splitlines():
        if kind in line:
            match = re.search(r"\+(?:(\d+)s)?(\d+)ms", line)
            return int(match.group(1) or 0) * 1000 + int(match.group(2))
    sys.exit("No \"%s\" in the log: the app never reported it" % kind)
print(ms("Displayed"), ms("Fully drawn"))
' "$log"
}

# Whether the screen shows text: dark ink on a share of the middle of the page.
check_text() {
  "$adb" exec-out screencap > "$out/$1.raw"
  "$adb" exec-out screencap -p > "$out/$1.png"
  python3 - "$out/$1.raw" "$1" <<'EOF'
import struct, sys
data = open(sys.argv[1], "rb").read()
width, height = struct.unpack("<II", data[:8])
pixels = data[len(data) - width * height * 4:]
ink = total = 0
for y in range(height // 5, height * 4 // 5, 7):
    for x in range(width // 10, width * 9 // 10, 7):
        r, g, b = pixels[(y * width + x) * 4:(y * width + x) * 4 + 3]
        total += 1
        ink += 0.2126 * r + 0.7152 * g + 0.0722 * b < 100
share = ink / total
print(f"{sys.argv[2]}: {share:.1%} of the page is ink")
sys.exit(0 if share > 0.02 else f"{sys.argv[2]}: no text on the page")
EOF
  rm "$out/$1.raw"
}

summary() {
  python3 -c '
import sys
rows = [tuple(map(int, line.split())) for line in sys.stdin if line.strip()]
for column, name in ((0, "Displayed"), (1, "Fully drawn")):
    values = sorted(row[column] for row in rows)
    print(f"  {name:12} median {values[len(values) // 2]} ms ({values[0]} to {values[-1]} ms, {len(values)} runs)")
'
}

echo "== Opening War and Peace from Files for the first time: a stopped app with no books"
for i in $(seq "$runs"); do
  "$adb" shell pm clear "$package" >/dev/null
  start -a android.intent.action.VIEW -d "content://media/external/downloads/$id" -t application/epub+zip --grant-read-uri-permission | tee -a "$out/first-open.txt" >/dev/null
done
summary < "$out/first-open.txt"
sleep 2
check_text first-open

# The reader flings on past the contents into the story and leaves: the place to come back to is
# a page of prose.
x=$(("$("$adb" shell wm size | sed 's/.*: //;s/x.*//' | tail -1)" / 2))
for _ in $(seq 15); do
  "$adb" shell input swipe "$x" 1600 "$x" 400 60
  sleep 1.5
done
"$adb" shell input keyevent HOME
sleep 2

echo "== Starting from the launcher back to the line in War and Peace: a stopped app"
for i in $(seq "$runs"); do
  "$adb" shell am force-stop "$package"
  start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$package/app.quokka.MainActivity" | tee -a "$out/start.txt" >/dev/null
done
summary < "$out/start.txt"
sleep 2
check_text start

echo "== The engine's part, on the device's runtime (release, not debuggable)"
d8="$(find "$sdk/build-tools" -maxdepth 2 -name d8 | sort -V | tail -1)"
mise exec -- "$d8" --release --min-api 33 --output "$out/times.jar" engine/build/libs/times.jar >"$out/d8.log" 2>&1 || { cat "$out/d8.log" >&2; exit 1; }
"$adb" push "$out/times.jar" "$remote/quokka-times.jar" >/dev/null
"$adb" push "$book" "$remote/quokka-open-book.epub" >/dev/null
"$adb" shell app_process -Djava.class.path="$remote/quokka-times.jar" "$remote" app.quokka.engine.tools.OpenTimesKt "$remote/quokka-open-book.epub"
echo "Screenshots and raw times: $out"
