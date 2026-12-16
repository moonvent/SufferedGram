#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
work="$root/build-tdlib"
td="$work/td"
sdk="$HOME/Android/Sdk"
ndk="$sdk/ndk/30.0.16248370"
ndk_bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
abi=arm64-v8a
api=36
jobs=16
cmake="$sdk/cmake/4.1.2/bin/cmake"
[[ -x "$cmake" ]] || cmake=/usr/bin/cmake

fail() {
    printf 'Error: %s\n' "$*" >&2
    exit 1
}

IFS= read -r td_commit < "$root/tools/tdlib.version"
[[ "$td_commit" =~ ^[0-9a-f]{40}$ ]] || fail "Invalid commit in tools/tdlib.version"
[[ -x "$ndk_bin/clang" && -x "$cmake" ]] || fail "Expected NDK and CMake in $sdk"

mkdir -p "$work/downloads" "$work/tmp"
exec 9>"$work/build.lock"
flock 9
export TMPDIR="$work/tmp"
export CCACHE_DIR="$work/ccache"
SECONDS=0

download() {
    local url=$1 checksum=$2 archive=$3
    if ! printf '%s  %s\n' "$checksum" "$archive" | sha256sum --check --status 2>/dev/null; then
        curl --fail --silent --show-error --location --retry 3 "$url" -o "$archive.part"
        printf '%s  %s\n' "$checksum" "$archive.part" | sha256sum --check --status ||
            fail "Checksum mismatch for $url"
        mv -f -- "$archive.part" "$archive"
    fi
}

echo "Checking out TDLib $td_commit"
if [[ ! -d "$td/.git" ]]; then
    git clone --depth 1 --no-checkout https://github.com/tdlib/td.git "$td"
fi
if ! git -C "$td" cat-file -e "$td_commit^{commit}" 2>/dev/null; then
    git -C "$td" fetch --depth 1 origin "$td_commit"
fi
git -C "$td" checkout --detach "$td_commit"

gperf_version=3.3
host_tools="$work/host-tools"
if [[ ! -x "$host_tools/bin/gperf" ]]; then
    echo "Building GNU gperf $gperf_version"
    gperf_tar="$work/downloads/gperf-$gperf_version.tar.gz"
    download "https://ftp.gnu.org/gnu/gperf/gperf-$gperf_version.tar.gz" \
        fd87e0aba7e43ae054837afd6cd4db03a3f2693deb3619085e6ed9d8d9604ad8 "$gperf_tar"
    tar -xf "$gperf_tar" -C "$work"
    (
        cd "$work/gperf-$gperf_version"
        ./configure --prefix="$host_tools"
        make -j"$jobs"
        make -j"$jobs" install
    )
fi
export PATH="$host_tools/bin:$PATH"

# Adapt TDLib's Android OpenSSL build to one ABI and the installed NDK.
openssl_version=3.5.10
openssl_name="openssl-$openssl_version"
openssl_build="$work/$openssl_name-android-$api-$abi-${ndk##*/}"
openssl_prefix="$openssl_build/install"
if [[ ! -f "$openssl_prefix/lib/libcrypto.a" || ! -f "$openssl_prefix/lib/libssl.a" ||
      ! -f "$openssl_prefix/include/openssl/configuration.h" ]]; then
    # Minimal Fedora Perl installations can omit modules OpenSSL needs.
    if ! perl -MFindBin -MIPC::Cmd -MExtUtils::MakeMaker -MLocale::Maketext::Simple -MPod::Usage -e 1 2>/dev/null; then
        perl_name=perl-5.42.3
        if [[ ! -x "$host_tools/bin/perl" ]]; then
            echo "Building $perl_name for the OpenSSL host tools"
            perl_tar="$work/downloads/$perl_name.tar.xz"
            download "https://www.cpan.org/src/5.0/$perl_name.tar.xz" \
                c9387e1473a1866935cb047ece7c2e0a80767a3acdecb79d4a375f8a95970ddc "$perl_tar"
            tar -xf "$perl_tar" -C "$work"
            (
                cd "$work/$perl_name"
                sh Configure -des -Dprefix="$host_tools" -Uinstallusrbinperl
                make -j"$jobs"
                make install
            )
        fi
        hash -r
    fi

    echo "Building static OpenSSL $openssl_version for $abi"
    openssl_tar="$work/downloads/$openssl_name.tar.gz"
    download "https://github.com/openssl/openssl/releases/download/$openssl_name/$openssl_name.tar.gz" \
        809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03 "$openssl_tar"
    tar -xf "$openssl_tar" -C "$work"
    mkdir -p "$openssl_build"
    (
        cd "$openssl_build"
        export ANDROID_NDK_ROOT="$ndk"
        export PATH="$ndk_bin:$PATH"
        export PERL
        PERL=$(command -v perl)
        "$PERL" "$work/$openssl_name/Configure" android-arm64 no-shared no-tests \
            --prefix="$openssl_prefix" --libdir=lib \
            -D__ANDROID_API__="$api" -fPIC -ffunction-sections -fdata-sections
        make -j"$jobs" build_libs
        make -j"$jobs" install_dev
    )
fi

# Use the Android example's host generators and skip PHP documentation and source splitting.
android_example="$td/example/android"
host_build="$work/td-host-$td_commit"
android_build="$work/td-android-$api-$abi-$td_commit"
cmake_options=(-G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_POLICY_VERSION_MINIMUM=3.10
    -DBUILD_TESTING=OFF -DPHP_EXECUTABLE=OFF -DTD_GIT_COMMIT_HASH="$td_commit")

echo "Generating TDLib C++ and Java sources"
"$cmake" -S "$android_example" -B "$host_build" "${cmake_options[@]}" \
    -DTD_GENERATE_SOURCE_FILES=ON
# The Java target expects the schema files from the completed host preparation.
"$cmake" --build "$host_build" -j "$jobs" --target prepare_cross_compiling
"$cmake" --build "$host_build" -j "$jobs" --target tl_generate_java

echo "Building TDLib JNI for $abi at API $api"
"$cmake" -S "$android_example" -B "$android_build" "${cmake_options[@]}" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$api" -DANDROID_STL=c++_static \
    -DOPENSSL_ROOT_DIR="$openssl_prefix" -DOPENSSL_USE_STATIC_LIBS=ON \
    -DTD_ENABLE_PCH=ON
# The upstream tdjni target strips libtdjni.so using the NDK's llvm-strip.
"$cmake" --build "$android_build" -j "$jobs" --target tdjni

library="$android_build/libtdjni.so"
"$ndk_bin/llvm-readelf" -W -l "$library" | awk '
    $1 == "LOAD" { print; count++; if ($NF != "0x4000") invalid = 1 }
    END { exit(!count || invalid) }
' || fail "Expected 16 KB alignment for all libtdjni.so LOAD segments"

java_package=org/drinkless/tdlib
main="$root/tdlib/src/main"
install -Dm755 "$library" "$main/jniLibs/$abi/libtdjni.so"
install -Dm644 "$android_example/$java_package/TdApi.java" "$main/java/$java_package/TdApi.java"
install -Dm644 "$td/example/java/$java_package/Client.java" "$main/java/$java_package/Client.java"
printf 'TDLib outputs installed in %s in %ds\n' "$main" "$SECONDS"
