#!/bin/bash
# Runs the macrobenchmarks on the phone and prints a short summary.
# Keeps the screen on while plugged in for the run and restores the previous setting afterwards; refuses to start
# while the phone is locked (a locked phone was the cause of "Timed out waiting for chat_list").
# The app and its login stay installed (leaveApksInstalledAfterRun). Benchmarks reset compiled code, so the script
# finishes with a full AOT compile, as install_release.sh does.
# Usage: tools/run_benchmarks.sh [adb serial] [extra gradle args, e.g. a test filter]
#   filter example: -Pandroid.testInstrumentationRunnerArguments.class=dev.tgclient.baselineprofile.PerformanceBenchmark#startupBaseline
set -uo pipefail
cd "$(dirname "$0")/.."
serial=${1:-${ANDROID_SERIAL:-}}
[[ -n "$serial" ]] && export ANDROID_SERIAL="$serial"
shift || true

locked() { adb shell dumpsys window | grep -q 'isKeyguardShowing=true'; }
adb shell input keyevent KEYCODE_WAKEUP
if locked; then
    echo "The phone is locked: unlock it and run again." >&2
    exit 2
fi
previous=$(adb shell settings get global stay_on_while_plugged_in | tr -d '\r')
restore() {
    adb shell settings put global stay_on_while_plugged_in "${previous:-0}"
    adb shell cmd package compile -m speed -f com.murbenchik.sufferedgram > /dev/null
}
trap restore EXIT
adb shell svc power stayon usb

started=$(date +%s)
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
    -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true "$@"
status=$?
echo "Benchmarks took $(( ($(date +%s) - started) / 60 )) min, gradle exit $status"

results=$(find baselineprofile/build/outputs/connected_android_test_additional_output -name '*benchmarkData.json' \
    -newermt "@$started" 2>/dev/null | head -1)
if [[ -n "$results" ]]; then
    python3 -I - "$results" <<'EOF'
import json, sys
data = json.load(open(sys.argv[1]))
for b in data["benchmarks"]:
    print(b["name"])
    for metric, v in sorted(b["metrics"].items()):
        print(f"  {metric:28} median {v['median']:8.1f}  min {v['minimum']:8.1f}  max {v['maximum']:8.1f}")
    for metric, v in sorted(b.get("sampledMetrics", {}).items()):
        print(f"  {metric:28} P50 {v['P50']:6.1f}  P90 {v['P90']:6.1f}  P95 {v['P95']:6.1f}  P99 {v['P99']:6.1f}")
EOF
    echo "Full results: $results"
fi
if locked; then echo "Note: the phone was locked at the end; a timeout above may come from that." >&2; fi
exit $status
