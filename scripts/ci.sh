#!/usr/bin/env bash
# Resource-safe local CI runner for Quokka.
# Runs unit tests, lint, parallel corpus checks, and change-aware E2E under low CPU/IO priority
# with bounded workers and RAM so the machine stays responsive for other work in parallel.
#
# Usage:
#   scripts/ci.sh                Smart fast CI: Gradle checks + only the E2E suites affected by
#                                your git diff (or AcceptanceTest F1-F20 for core app changes;
#                                skips emulator completely when only engine/dictionary/docs changed).
#   scripts/ci.sh --acceptance   Gradle checks + AcceptanceTest F1-F20 (~1.5-2 min).
#   scripts/ci.sh --all          Gradle checks + all 95 functional E2E tests (no visual galleries/PNGs).
#   scripts/ci.sh --screenshots  Adds fast async PNG screenshots to the E2E run.
#   scripts/ci.sh --full         Complete release gate: adds assembleRelease, visual tours & all screenshots.
#   scripts/ci.sh --no-e2e       Gradle checks only (unit tests, lint, corpusTest); no emulator.
#   scripts/ci.sh --keep-emulator Keep an emulator started by this script running after exit.
#   scripts/ci.sh --low-ram      Always stop Gradle daemons before booting the emulator.
set -euo pipefail

# Drop CPU and disk priority so interactive work on the same machine never stalls.
if [[ -z "${QUOKKA_CI_NICED:-}" ]]; then
  export QUOKKA_CI_NICED=1
  prefix=()
  command -v ionice >/dev/null 2>&1 && prefix+=(ionice -c 2 -n 7)
  command -v nice >/dev/null 2>&1 && prefix+=(nice -n 10)
  if [[ ${#prefix[@]} -gt 0 ]]; then
    exec "${prefix[@]}" "$0" "$@"
  fi
fi

root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
adb="$sdk/platform-tools/adb"
emulator="$sdk/emulator/emulator"
avd="${QUOKKA_AVD:-quokka}"
emu_cores="${QUOKKA_EMU_CORES:-4}"
emu_memory="${QUOKKA_EMU_MEMORY:-2048}"
emu_gpu="${QUOKKA_EMU_GPU:-auto}"

mode="smart"
screenshots=0
keep_emulator=0
low_ram=0

for arg in "$@"; do
  case "$arg" in
    --acceptance) mode="acceptance" ;;
    --all) mode="all" ;;
    --full) mode="full"; screenshots=1 ;;
    --no-e2e) mode="no-e2e" ;;
    --screenshots) screenshots=1 ;;
    --keep-emulator) keep_emulator=1 ;;
    --low-ram) low_ram=1 ;;
    -h|--help)
      sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'
      exit 0
      ;;
    *) echo "Unknown flag: $arg" >&2; exit 2 ;;
  esac
done

cd "$root"
t_start="$(date +%s)"

# Determine which E2E scope is needed in smart mode based on changed files vs origin/main (or main).
resolve_smart_e2e() {
  local base=""
  if git rev-parse --verify origin/main >/dev/null 2>&1; then
    base="$(git merge-base HEAD origin/main 2>/dev/null || echo origin/main)"
  elif git rev-parse --verify main >/dev/null 2>&1; then
    base="$(git merge-base HEAD main 2>/dev/null || echo main)"
  fi

  local changed=""
  if [[ -n "$base" ]]; then
    changed="$(git diff --name-only "$base"...HEAD 2>/dev/null || true)"
  fi
  changed+=$'\n'"$(git diff --name-only 2>/dev/null || true)"
  changed+=$'\n'"$(git diff --cached --name-only 2>/dev/null || true)"
  changed+=$'\n'"$(git ls-files --others --exclude-standard 2>/dev/null || true)"
  changed="$(printf '%s\n' "$changed" | sed '/^$/d' | sort -u)"

  # Clean tree with no diff: run AcceptanceTest F1-F20.
  if [[ -z "$changed" ]]; then
    echo "acceptance"
    return
  fi

  local need_e2e=0
  local need_acceptance=0
  declare -A classes=()

  while IFS= read -r path; do
    case "$path" in
      app/src/main/*/reader/chrome/*|app/src/androidTest/*/ChromeTest.kt)
        need_e2e=1; classes[ChromeTest]=1 ;;
      app/src/main/*/reader/search/*|app/src/androidTest/*/SearchTest.kt)
        need_e2e=1; classes[SearchTest]=1 ;;
      app/src/main/*/reader/selection/*|app/src/androidTest/*/SelectionTest.kt|app/src/androidTest/*/Selecting.kt)
        need_e2e=1; classes[SelectionTest]=1; classes[HighlightTest]=1 ;;
      app/src/androidTest/*/HighlightTest.kt)
        need_e2e=1; classes[HighlightTest]=1 ;;
      app/src/main/*/reader/notes/*|app/src/androidTest/*/NoteTest.kt|app/src/androidTest/*/Noting.kt)
        need_e2e=1; classes[NoteTest]=1 ;;
      app/src/main/*/reader/pictures/*|app/src/androidTest/*/PictureTest.kt|app/src/androidTest/*/Viewing.kt)
        need_e2e=1; classes[PictureTest]=1 ;;
      app/src/main/*/reader/access/*|app/src/androidTest/*/AccessTest.kt)
        need_e2e=1; classes[AccessTest]=1 ;;
      app/src/main/*/library/*|app/src/androidTest/*/LibraryTest.kt|app/src/androidTest/*/LibraryStoreTest.kt|app/src/androidTest/*/Picker.kt)
        need_e2e=1; classes[LibraryStoreTest]=1; classes[LibraryTest]=1 ;;
      app/src/main/*/style/*|app/src/androidTest/*/StyleTest.kt)
        need_e2e=1; classes[StyleTest]=1 ;;
      app/src/androidTest/*/ReaderTest.kt)
        need_e2e=1; classes[ReaderTest]=1 ;;
      app/src/androidTest/*/RelaunchTest.kt)
        need_e2e=1; classes[RelaunchTest]=1 ;;
      app/src/androidTest/*/PolishTest.kt)
        need_e2e=1; classes[PolishTest]=1 ;;
      app/src/androidTest/*/TourTest.kt)
        need_e2e=1; classes[TourTest]=1; classes[WideTableTour]=1 ;;
      app/src/androidTest/*/AcceptanceTest.kt)
        need_e2e=1; need_acceptance=1 ;;
      app/src/main/*|app/src/androidTest/*|app/build.gradle.kts|gradle/libs.versions.toml)
        need_e2e=1; need_acceptance=1 ;;
      # Engine, dictionary, unit tests, scripts, docs, Gradle config: Gradle checks cover them without booting QEMU.
      *) ;;
    esac
  done <<<"$changed"

  if [[ $need_e2e -eq 0 ]]; then
    echo "none"
  elif [[ $need_acceptance -eq 1 ]]; then
    echo "acceptance"
  else
    local list
    list="$(printf '%s\n' "${!classes[@]}" | sort | paste -sd, -)"
    echo "classes:$list"
  fi
}

run_e2e=1
e2e_args=(--no-build)
if [[ $screenshots -eq 1 ]]; then
  e2e_args+=(--screenshots)
fi

case "$mode" in
  no-e2e)
    run_e2e=0
    ;;
  acceptance)
    e2e_args+=(--acceptance)
    ;;
  all)
    ;;
  full)
    e2e_args=(--no-build --full)
    ;;
  smart)
    plan="$(resolve_smart_e2e)"
    case "$plan" in
      none)
        echo "== Smart CI: no Android UI changes detected; skipping emulator E2E (use --acceptance or --all to force)"
        run_e2e=0
        ;;
      acceptance)
        echo "== Smart CI: running AcceptanceTest F1-F20 (use --all for all 95 tests)"
        e2e_args+=(--acceptance)
        ;;
      classes:*)
        cls="${plan#classes:}"
        echo "== Smart CI: running affected E2E suites ($cls)"
        e2e_args+=(--classes "$cls")
        ;;
    esac
    ;;
esac

gradle_tasks=(
  :engine:test
  :dictionary:test
  :app:testDebugUnitTest
  :app:lint
  :engine:corpusTest
)
if [[ $run_e2e -eq 1 ]]; then
  gradle_tasks+=(:app:assembleDebug :app:assembleDebugAndroidTest)
fi
if [[ "$mode" == "full" ]]; then
  gradle_tasks+=(:app:assembleRelease)
fi

echo "== Gradle: ${gradle_tasks[*]}"
t_gradle="$(date +%s)"
mise exec -- ./gradlew "${gradle_tasks[@]}"
echo "  Gradle finished in $(( $(date +%s) - t_gradle ))s"

if [[ $run_e2e -eq 0 ]]; then
  echo "== Total CI time: $(( $(date +%s) - t_start ))s"
  exit 0
fi

# Reclaim Gradle daemon memory before booting QEMU if available RAM is tight.
avail_mb="$(awk '/^MemAvailable:/ {printf "%d", $2/1024}' /proc/meminfo 2>/dev/null || echo 8192)"
started_emulator=0
emu_pid=""
emu_serial=""

cleanup() {
  if [[ $started_emulator -eq 1 && $keep_emulator -eq 0 ]]; then
    if [[ -n "$emu_serial" ]]; then
      "$adb" -s "$emu_serial" emu kill >/dev/null 2>&1 || true
    fi
    if [[ -n "$emu_pid" ]] && kill -0 "$emu_pid" 2>/dev/null; then
      kill "$emu_pid" 2>/dev/null || true
    fi
  fi
}
trap cleanup EXIT

has_device() {
  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    "$adb" -s "$ANDROID_SERIAL" get-state 2>/dev/null | grep -q '^device$'
  else
    "$adb" devices | awk 'NR>1 && $2=="device" {found=1} END {exit !found}'
  fi
}

if ! has_device; then
  if [[ $low_ram -eq 1 || $avail_mb -lt 6144 ]]; then
    echo "== Reclaiming Gradle daemon RAM (${avail_mb} MiB available) before starting emulator"
    mise exec -- ./gradlew --stop >/dev/null 2>&1 || true
  fi

  port=5554
  while "$adb" devices | grep -q "emulator-$port"; do
    port=$((port + 2))
  done
  emu_serial="emulator-$port"

  gpu="$emu_gpu"
  if [[ "$gpu" == "auto" ]]; then
    if [[ -e /dev/dri/renderD128 && ( -n "${DISPLAY:-}" || -n "${WAYLAND_DISPLAY:-}" ) ]]; then
      gpu="host"
    else
      gpu="swiftshader_indirect"
    fi
  fi

  mkdir -p "$root/build/ci"
  emu_log="$root/build/ci/emulator-$port.log"
  echo "== Starting emulator $avd on $emu_serial (cores=$emu_cores, memory=${emu_memory}M, gpu=$gpu)"
  t_boot="$(date +%s)"
  "$emulator" -avd "$avd" -port "$port" \
    -no-window -no-audio -no-boot-anim -no-snapshot-save \
    -cores "$emu_cores" -memory "$emu_memory" -gpu "$gpu" \
    >"$emu_log" 2>&1 &
  emu_pid=$!
  started_emulator=1

  booted=0
  for _ in $(seq 120); do
    if ! kill -0 "$emu_pid" 2>/dev/null; then
      if [[ "$gpu" == "host" && "$emu_gpu" == "auto" ]]; then
        echo "  Host GPU unavailable headless; falling back to swiftshader_indirect"
        gpu="swiftshader_indirect"
        "$emulator" -avd "$avd" -port "$port" \
          -no-window -no-audio -no-boot-anim -no-snapshot-save \
          -cores "$emu_cores" -memory "$emu_memory" -gpu "$gpu" \
          >"$emu_log" 2>&1 &
        emu_pid=$!
        sleep 1
        continue
      fi
      echo "Emulator exited early; log: $emu_log" >&2
      tail -n 30 "$emu_log" >&2 || true
      exit 1
    fi
    if [[ "$("$adb" -s "$emu_serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n')" == "1" ]]; then
      booted=1
      break
    fi
    sleep 1
  done
  if [[ $booted -ne 1 ]]; then
    echo "Timed out waiting for $emu_serial to boot; log: $emu_log" >&2
    exit 1
  fi
  echo "  Emulator ready in $(( $(date +%s) - t_boot ))s"
  export ANDROID_SERIAL="$emu_serial"
fi

scripts/e2e.sh "${e2e_args[@]}"
echo "== Total CI time: $(( $(date +%s) - t_start ))s"
