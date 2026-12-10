#!/usr/bin/env bash
# Measures scroll smoothness: flings through War and Peace on the running emulator or phone and
# reads the frame timings from `dumpsys gfxinfo`.
#
# Prints the system's own summary (janky frames, frame-time percentiles) and splits each frame
# into UI-thread work (input, the fling step, recording the drawing: Quokka's code) and
# RenderThread work (turning the recording into pixels: the GPU, or on an emulator without one,
# the CPU). Measures the release build, which is what readers run.
#
#     scripts/scroll-perf.sh [flings]
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
adb="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
package=app.quokka.reader
book=corpus/gutenberg/pg2600.epub3.epub
flings="${1:-30}"
out="$root/build/perf"

cd "$root"
[[ -f $book ]] || { echo "Missing $book; run scripts/fetch-corpus.sh" >&2; exit 1; }
mise exec -- ./gradlew -q :app:assembleRelease
"$adb" wait-for-device
"$adb" uninstall "$package" >/dev/null 2>&1 || true
"$adb" install -t app/build/outputs/apk/release/app-release.apk >/dev/null
mkdir -p "$out" && rm -f "$out"/*

"$adb" push "$book" /sdcard/Download/war-and-peace.epub >/dev/null
"$adb" shell content call --uri content://media/external/file --method scan_file --arg /sdcard/Download/war-and-peace.epub >/dev/null
id="$("$adb" shell content query --uri content://media/external/downloads --projection _id:_display_name | grep 'war-and-peace.epub' | sed 's/.*_id=\([0-9]*\),.*/\1/' | head -1)"
"$adb" shell am start -a android.intent.action.VIEW -d "content://media/external/downloads/$id" -t application/epub+zip --grant-read-uri-permission >/dev/null

# The first open converts the book; wait until the reader is on screen.
for _ in $(seq 120); do
  "$adb" shell uiautomator dump /data/local/tmp/quokka-ui.xml >/dev/null 2>&1 || true
  if "$adb" shell cat /data/local/tmp/quokka-ui.xml | grep -q "$package:id/reader"; then break; fi
  sleep 1
done
sleep 2

size="$("$adb" shell wm size | sed 's/.*: //' | tail -1)"
width="${size%x*}"
height="${size#*x}"
x=$((width / 2))

"$adb" shell dumpsys gfxinfo "$package" reset >/dev/null
for i in $(seq "$flings"); do
  # A quick flick up the middle of the screen, as a reader skims forward.
  "$adb" shell input swipe "$x" $((height * 3 / 4)) "$x" $((height / 4)) 60
  sleep 2.5
  # framestats holds the last 120 frames, so it is read after every fling.
  "$adb" shell dumpsys gfxinfo "$package" framestats > "$out/framestats-$i.txt"
done
"$adb" shell dumpsys gfxinfo "$package" > "$out/gfxinfo.txt"
"$adb" exec-out screencap -p > "$out/after-flings.png"

echo "== dumpsys gfxinfo ($flings flings through War and Peace)"
grep -E "Total frames rendered|Janky frames|percentile|Number (Missed|High input|Slow)" "$out/gfxinfo.txt" | sed 's/^ *//' | head -12

python3 - "$out" <<'EOF'
import glob, sys

# Per-frame timestamps (ns) from framestats, deduplicated by intended vsync.
frames = {}
for path in glob.glob(sys.argv[1] + "/framestats-*.txt"):
    header = None
    inside = False
    for line in open(path):
        line = line.strip()
        if line == "---PROFILEDATA---":
            inside = not inside
            header = None
            continue
        if not inside or not line:
            continue
        cells = line.rstrip(",").split(",")
        if header is None:
            header = cells
            continue
        row = dict(zip(header, (int(c) for c in cells)))
        if row["Flags"] != 0:
            continue
        frames[row["IntendedVsync"]] = row

def ms(a, b, row):
    return (row[b] - row[a]) / 1e6

def percentile(values, p):
    values = sorted(values)
    return values[min(len(values) - 1, int(round(p / 100 * (len(values) - 1))))]

rows = list(frames.values())
parts = {
    "UI thread: input + fling step + layout + draw recording": [ms("HandleInputStart", "SyncQueued", r) for r in rows],
    "   of which draw recording (onDraw)": [ms("DrawStart", "SyncQueued", r) for r in rows],
    "RenderThread: sync + issue + swap (pixels)": [ms("SyncStart", "FrameCompleted", r) for r in rows],
    "   of which issuing draw commands": [ms("IssueDrawCommandsStart", "SwapBuffers", r) for r in rows],
    "Whole frame: vsync to completed": [ms("IntendedVsync", "FrameCompleted", r) for r in rows],
}
print(f"== Where the time goes ({len(rows)} frames from framestats)")
print(f"{'':58} {'p50':>7} {'p90':>7} {'p99':>7} {'max':>7}  ms")
for name, values in parts.items():
    print(f"{name:58} {percentile(values, 50):7.2f} {percentile(values, 90):7.2f} {percentile(values, 99):7.2f} {max(values):7.2f}")
slow_ui = sum(1 for v in parts["UI thread: input + fling step + layout + draw recording"] if v > 16.7)
slow_render = sum(1 for v in parts["RenderThread: sync + issue + swap (pixels)"] if v > 16.7)
print(f"Frames over 16.7 ms on the UI thread: {slow_ui}; on the RenderThread: {slow_render}")
EOF
echo "Raw data: $out"
