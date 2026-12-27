#!/usr/bin/env bash
# Makes a release of the version in app/build.gradle.kts: runs the unit tests, builds the APK for the GitHub release
# and the bundle for Google Play, both signed with the upload key, and puts them into ~/Downloads.
# With --publish it also pushes the tag v<version> and creates the GitHub release with the APK.
# It runs on this machine and not in CI: the signing key and the API keys never leave it.
#
# Before it: raise versionCode and versionName, write docs/releases/<version>.md, commit, push.
# Usage: tools/release.sh [--publish]
set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "$1" >&2; exit 1; }

publish=false
case "${1:-}" in
    "") ;;
    --publish) publish=true ;;
    *) fail "Usage: tools/release.sh [--publish]" ;;
esac

version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
code=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts)
tag="v$version"
notes="docs/releases/$version.md"

[[ -f signing.properties ]] || fail "signing.properties is missing: the upload key is not set up"
[[ -f secrets.properties ]] || fail "secrets.properties is missing: the app could not sign in"
[[ -f $notes ]] || fail "$notes is missing: write the release notes first"
if $publish; then
    # The release must be exactly what is in the repository.
    [[ -z $(git status --porcelain) ]] || fail "There are uncommitted changes"
    git fetch -q origin main
    [[ $(git rev-parse HEAD) == $(git rev-parse origin/main) ]] || fail "HEAD is not origin/main: push first"
    [[ -z $(git ls-remote --tags origin "refs/tags/$tag") ]] || fail "$tag is already on GitHub: raise the version"
    gh auth status > /dev/null 2>&1 || fail "gh is not signed in"
fi

./gradlew -q :app:testDebugUnitTest :app:assembleRelease :app:bundleRelease -PplayUpload
tools/build_play_bundle.sh

sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
apksigner=$(printf '%s\n' "$sdk"/build-tools/*/apksigner | sort -V | tail -1)
built=app/build/outputs/apk/release/app-release.apk
certificate=$("$apksigner" verify --print-certs "$built")
if grep -q "CN=Android Debug" <<< "$certificate"; then fail "The APK is signed with the debug key"; fi

apk="$HOME/Downloads/SufferedGram-$version.apk"
cp "$built" "$apk"
(cd "$(dirname "$apk")" && sha256sum "$(basename "$apk")" > "$(basename "$apk").sha256")
echo "$apk"

if $publish; then
    [[ $(git rev-parse -q --verify "refs/tags/$tag^{commit}" || git rev-parse HEAD) == $(git rev-parse HEAD) ]] ||
        fail "The local tag $tag points to another commit"
    git rev-parse -q --verify "refs/tags/$tag" > /dev/null || git tag -a "$tag" -m "SufferedGram $version"
    git push -q origin "$tag"
    gh release create "$tag" "$apk" "$apk.sha256" --verify-tag --title "SufferedGram $version" --notes-file "$notes"
fi
