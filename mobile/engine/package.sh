#!/bin/bash
# Compile the JNI bridge and copy the stripped engine into the app. Usage: package.sh (inside WSL)
set -euo pipefail
B=${BOOB_ENGINE:-~/boobmobile}
APP=$(cd "$(dirname "$0")/.." && pwd)/app/src/main
T=$B/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
# Optional ABI arguments: arm64-v8a, armeabi-v7a, x86_64. Default: all three.
for a in "$@"; do
    case "$a" in arm64-v8a|armeabi-v7a|x86_64) ;; *) echo "Unknown ABI: $a" >&2; exit 1 ;; esac
done
# build arch:abi:clang target prefix:sysroot library directory (32-bit ARM uses armv7a-linux-androideabi / arm-linux-androideabi)
for pair in arm64:arm64-v8a:aarch64-linux-android:aarch64-linux-android armv7l:armeabi-v7a:armv7a-linux-androideabi:arm-linux-androideabi x86_64:x86_64:x86_64-linux-android:x86_64-linux-android; do
    IFS=: read -r arch abi cc sys <<< "$pair"
    if [ $# -gt 0 ]; then
        case " $* " in *" $abi "*) ;; *) continue ;; esac
    fi
    lib=$B/w-$arch/prefix/$arch/lib; out=$APP/jniLibs/$abi
    mkdir -p "$out"
    "$T/${cc}26-clang++" -std=c++17 -O2 -Wall -Werror -fPIC -shared \
        -I"$lib/../include" "$APP/cpp/player.cpp" -L"$lib" -lmpv -lavcodec -llog -Wl,-soname,libplayer.so -o "$out/libplayer.so"
    cp "$lib"/lib{mpv,avcodec,avdevice,avfilter,avformat,avutil,swresample,swscale}.so "$out/"
    cp "$T/../sysroot/usr/lib/$sys/libc++_shared.so" "$out/"
    "$T/llvm-strip" --strip-unneeded "$out"/*.so
    "$T/llvm-readelf" -d "$out"/*.so | grep NEEDED | sort -u | awk '{print $NF}' | tr '\n' ' '; echo; du -sh "$out"
done
