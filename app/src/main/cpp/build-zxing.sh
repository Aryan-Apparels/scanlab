#!/usr/bin/env bash
set -euo pipefail

here=$(cd -- "$(dirname -- "$0")" && pwd)
ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:?Set ANDROID_HOME or ANDROID_NDK_HOME}/ndk/27.1.12297006}
toolchains=("$ndk"/toolchains/llvm/prebuilt/*/bin)
tools=${toolchains[0]}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

tar -xzf "$here/upstream/zxing-cpp-3.2.2.tar.gz" -C "$work"
build_abi() {
    local abi=$1 build_dir=$work/$1 out=$here/../jniLibs/$1
    mkdir -p "$out"
    cmake -G Ninja -S "$here/zxing-config" -B "$build_dir" \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-24 -DANDROID_STL=c++_static \
        -DZXING_SOURCE_DIR="$work/zxing-cpp-3.2.2"
    cmake --build "$build_dir" --target qr_lab_zxing --parallel 6
    "$tools/llvm-strip" --strip-unneeded "$build_dir/libqr_lab_zxing.so" -o "$out/libqr_lab_zxing.so"
}

build_abi armeabi-v7a &
arm=$!
build_abi arm64-v8a &
arm64=$!
status=0
wait "$arm" || status=1
wait "$arm64" || status=1
exit "$status"
