#!/bin/bash
# Build, install the release APK (keeps app data) and compile all of its code ahead of time.
# Full AOT ("speed") makes everything fast from the first launch; the cost is a bigger odex on disk.
# Usage: tools/install_release.sh [adb serial]
set -euo pipefail
cd "$(dirname "$0")/.."
serial=${1:-${ANDROID_SERIAL:-}}
[[ -n "$serial" ]] && export ANDROID_SERIAL="$serial"
./gradlew -q :app:installRelease
adb shell cmd package compile -m speed -f com.murbenchik.sufferedgram
adb shell dumpsys package dexopt | grep -A2 "\[com.murbenchik.sufferedgram\]" | grep -o "status=[a-z-]*"
