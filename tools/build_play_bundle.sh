#!/usr/bin/env bash
# Builds the release bundle for Google Play, signed with the upload key from signing.properties,
# and copies it to ~/Downloads for the upload in Play Console.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ -f signing.properties ]] || { echo "signing.properties is missing: the upload key is not set up" >&2; exit 1; }
# Calls without their audio libraries would connect in silence: build them first.
for lib in libsuffered_call_audio.so libsuffered_tgcalls.so; do
    [[ -f app/src/calls/jniLibs/arm64-v8a/$lib ]] || { echo "$lib is missing: run tools/build_call_audio.sh" >&2; exit 1; }
done
./gradlew -q :app:bundleRelease -PplayUpload
bundle=app/build/outputs/bundle/release/app-release.aab
version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
code=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts)
# The bundle must carry the upload certificate, not the debug one.
if keytool -printcert -jarfile "$bundle" | grep -q "CN=Android Debug"; then
    echo "The bundle is signed with the debug key" >&2
    exit 1
fi
target="$HOME/Downloads/SufferedGram-$version-$code.aab"
cp "$bundle" "$target"
keytool -printcert -jarfile "$target" | grep -E "Owner|SHA256"
echo "$target"
