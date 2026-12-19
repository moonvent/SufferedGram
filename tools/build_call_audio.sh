#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
work="$HOME/.cache/sufferedgram-voip"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
ndk="$sdk/ndk/30.0.16248370"
cmake="$sdk/cmake/4.1.2/bin/cmake"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
jobs=${CALL_AUDIO_JOBS:-16}
if [[ ! -x "$bin/clang" || ! -x "$cmake" ]]; then
    printf 'Android NDK 30.0.16248370 and CMake 4.1.2 are required under %s\n' "$sdk" >&2
    exit 1
fi
mkdir -p "$work/tmp"
exec 9>"$work/build.lock"
flock 9
export TMPDIR="$work/tmp"

while read -r name url commit; do
    [[ "$name" =~ ^[a-z]+$ && "$commit" =~ ^[0-9a-f]{40}$ ]]
    checkout="$work/$name"
    if [[ ! -d "$checkout/.git" ]]; then
        git init -q "$checkout"
    fi
    if ! git -C "$checkout" cat-file -e "$commit^{commit}" 2>/dev/null; then
        git -C "$checkout" config remote.origin.url "$url"
        if [[ "$name" == android ]]; then
            git -C "$checkout" config remote.origin.promisor true
            git -C "$checkout" config remote.origin.partialclonefilter blob:none
            git -C "$checkout" fetch --quiet --depth 1 --filter=blob:none origin "$commit"
        else
            git -C "$checkout" fetch --quiet --depth 1 origin "$commit"
        fi
    fi
    # The Android checkout is used as a blob store for build inputs and BSD code.
    if [[ "$name" != android ]]; then
        git -C "$checkout" checkout -q --detach "$commit"
    else
        android_commit=$commit
    fi
done < "$root/tools/call_audio.version"

# Opus with DRED needs its generated DNN sources (the hash is the one opus' autogen.sh pins).
if [[ ! -f "$work/opus/dnn/dred_rdovae_enc_data.c" ]]; then
    model=$(sed -n 's#^dnn/download_model.sh "\([0-9a-f]*\)"$#\1#p' "$work/opus/autogen.sh")
    [[ "$model" =~ ^[0-9a-f]{64}$ ]]
    (cd "$work/opus" && dnn/download_model.sh "$model")
fi

inputs="$work/android-inputs-audio-$android_commit"
jni=TMessagesProj/jni
java=TMessagesProj_Modules/webrtc/src/main/java
if [[ ! -f "$inputs/sources.txt" ]]; then
    mkdir -p "$inputs"
    # The native source list supplies paths only. Build recipes and the JNI bridge live in this repo.
    git -C "$work/android" show "$android_commit:$jni/voip/webrtc_sources.cmake" |
        awk '$1 ~ /^(voip\/webrtc|tgcalls\/tgcalls)\/.+\.(c|cc|cpp)$/ {print $1}' > "$inputs/sources.tmp"
    git -C "$work/android" archive "$android_commit" \
        "$jni/voip/webrtc_generated" "$jni/voip/webrtc_jni_generated" \
        "$jni/voip/third_party/crc32c" "$jni/voip/third_party/jni_zero" \
        "$jni/third_party/pffft" "$jni/third_party/rnnoise" | tar -xf - -C "$inputs"
    mv "$inputs/sources.tmp" "$inputs/sources.txt"
fi

build="$work/build-arm64-api31"
configure=()
if [[ -f "$build/CMakeCache.txt" ]] &&
    ! grep -Fxq "CMAKE_HOME_DIRECTORY:INTERNAL=$root/tools/call_audio" "$build/CMakeCache.txt"; then
    configure+=(--fresh)
fi
"$cmake" "${configure[@]}" -S "$root/tools/call_audio" -B "$build" -G Ninja \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.10 -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static \
    -DCALL_AUDIO_WORK="$work" -DCALL_AUDIO_INPUTS="$inputs"
"$cmake" --build "$build" --parallel "$jobs" --target suffered_call_audio
for name in suffered_call_audio suffered_tgcalls; do
    "$bin/llvm-strip" --strip-unneeded -o "$build/$name.so" "$build/lib$name.so"
    "$bin/llvm-readelf" -W -l "$build/$name.so" | awk '
        $1 == "LOAD" { count++; if ($NF != "0x4000") invalid = 1 }
        END { exit(!count || invalid) }
    '
done
output="$root/app/src/calls"
mapfile -t java_paths < <(git -C "$work/android" ls-tree -r --name-only "$android_commit" "$java" |
    grep -E '/org/(jni_zero/|webrtc/(audio/|ApplicationContextProvider\.java|CalledByNative(Unchecked)?\.java|(ContextUtils|JniHelper|WebRtcClassLoader|UsedReflectively)\.java|JniCommon(Jni)?\.java|Loggable\.java|Logging(Jni)?\.java|Network(ChangeDetector(Factory)?|Monitor(AutoDetect|Jni)?|Preference)\.java|ThreadUtils\.java))')
(( ${#java_paths[@]} > 0 ))
mkdir -p "$output/webrtcJava"
git -C "$work/android" archive "$android_commit" "${java_paths[@]}" |
    tar -xf - --strip-components=5 -C "$output/webrtcJava"
for name in suffered_tgcalls suffered_call_audio; do
    install -Dm755 "$build/$name.so" "$output/jniLibs/arm64-v8a/lib$name.so"
    wc -c "$output/jniLibs/arm64-v8a/lib$name.so"
done
