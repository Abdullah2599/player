#!/bin/bash
# Builds the speed test's native half against the engine's FFmpeg sources; run ../../engine/build.sh first.
# With "host" as argument, builds ./bench-host for Linux instead.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); B=${BOOB_ENGINE:-~/boobmobile}; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
VH=$B/mpv-android/buildscripts/deps/libplacebo/3rdparty/Vulkan-Headers/include
for v in 0 1 2; do
    "$B/ndk/shader-tools/linux-x86_64/glslc" -O --target-env=vulkan1.0 -DFLAGS=$v -mfmt=c "$HERE/t1.comp" -o "$T/$v.inc"
    echo "static const uint32_t t1_$v[] = $(cat "$T/$v.inc");" >> "$T/shaders.h"
done
S=$B/mpv-android/buildscripts/deps/ffmpeg
one() { # <config dir> <output> <compiler and flags...>
    local cfg=$1 o=$2; shift 2
    "$@" -std=gnu17 -O3 -w -fPIC -fno-math-errno -fno-signed-zeros -fvisibility=hidden -ffunction-sections -fdata-sections -DHAVE_AV_CONFIG_H \
        -D_GNU_SOURCE -I"$cfg" -I"$S" -I"$VH" -I"$T" "$HERE/bench.c" "$S"/libavcodec/{jpeg2000,mqc,mqcdec}.c -Wl,--gc-sections -o "$o" -lm $LIBS
}
if [ "${1:-}" = host ]; then
    LIBS="-lpthread -l:libvulkan.so.1" one "$B/w-x86_64/deps/ffmpeg/_build_x86_64" "$HERE/bench-host" gcc; exit
fi
CC=$B/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang
for a in "arm64 aarch64 arm64-v8a" "x86_64 x86_64 x86_64"; do
    set -- $a; mkdir -p "$HERE/../src/main/jniLibs/$3"
    LIBS="-lvulkan" one "$B/w-$1/deps/ffmpeg/_build_$1" "$HERE/../src/main/jniLibs/$3/libbench.so" \
        "$CC" --target=$2-linux-android26 -shared -Wl,-z,max-page-size=16384 -Wl,--no-undefined
done
