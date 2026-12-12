#!/usr/bin/env bash
set -euo pipefail

here=$(cd -- "$(dirname -- "$0")" && pwd)
ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:?Set ANDROID_HOME or ANDROID_NDK_HOME}/ndk/27.1.12297006}
toolchains=("$ndk"/toolchains/llvm/prebuilt/*/bin)
tools=${toolchains[0]}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

tar -xzf "$here/upstream/zbar-0.23.95.tar.gz" -C "$work"
tar -xzf "$here/upstream/libiconv-1.18.tar.gz" -C "$work"
zbar=$work/zbar-0.23.95
iconv=$work/libiconv-1.18
build=$("$iconv/build-aux/config.guess")

for abi in armeabi-v7a arm64-v8a; do
    case "$abi" in
        armeabi-v7a) target=armv7a-linux-androideabi; host=arm-linux-androideabi ;;
        arm64-v8a) target=aarch64-linux-android; host=$target ;;
    esac
    cc=$tools/${target}24-clang
    build_dir=$work/$abi
    out=$here/../jniLibs/$abi
    mkdir -p "$build_dir" "$out"
    (
        cd "$build_dir"
        CC="$cc" AR="$tools/llvm-ar" RANLIB="$tools/llvm-ranlib" CFLAGS='-O2 -fPIC' \
            "$iconv/configure" --build="$build" --host="$host" \
            --disable-shared --enable-static --disable-nls --disable-extra-encodings
        make lib/localcharset.h
        make -C lib -j4
    )
    "$cc" -shared -Wl,--no-undefined,-z,max-page-size=16384,-soname,libqr_lab_iconv.so \
        -Wl,--whole-archive "$build_dir/lib/.libs/libiconv.a" -Wl,--no-whole-archive \
        -o "$out/libqr_lab_iconv.so"
    (
        cd "$zbar/zbar"
        "$cc" -std=gnu11 -O2 -fPIC -shared -Wl,--no-undefined,-z,max-page-size=16384,-soname,libqr_lab_zbar.so \
            -I "$here/zbar-config" -I "$zbar/include" -I . -I "$build_dir/include" \
            "$here/zbar_jni.c" config.c error.c symbol.c image.c convert.c processor.c \
            processor/lock.c refcnt.c window.c video.c img_scanner.c scanner.c decoder.c misc.c \
            processor/posix.c processor/null.c window/null.c video/null.c decoder/qr_finder.c \
            qrcode/{qrdec,qrdectxt,rs,isaac,bch15_5,binarize,util}.c \
            -L "$out" -lqr_lab_iconv -lm -o "$out/libqr_lab_zbar.so"
    )
    "$tools/llvm-strip" --strip-unneeded "$out/libqr_lab_iconv.so" "$out/libqr_lab_zbar.so"
done
