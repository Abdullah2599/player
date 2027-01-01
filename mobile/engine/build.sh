#!/bin/bash
# Build the video engine from source, both chips. Runs in Linux or WSL; usage: build.sh, then package.sh
# $BOOB_ENGINE (default ~/boobmobile) must hold ndk/, the Android NDK r30. See ../README.md for the tools needed.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
B=${BOOB_ENGINE:-~/boobmobile}; S=$B/mpv-android/buildscripts/deps
export cores=${cores:-6}
unset PKG_CONFIG_PATH

pin() { git -C "$1" checkout -qf "$2"; git -C "$1" submodule --quiet update --init --recursive; }
[ -d "$B/mpv-android" ] || git clone https://github.com/mpv-android/mpv-android "$B/mpv-android"
pin "$B/mpv-android" 2353421a51399e751780e90ef594dd72f781ef26
[ -d "$S/mpv" ] || (cd "$B/mpv-android/buildscripts" && bash include/download-deps.sh)
pin "$S/dav1d" 5d6387559f488f5f5216b8d057a917979c768e2b
pin "$S/libass" e081d8683f9d7992a988f6c140139868b987bbca
pin "$S/libplacebo" aaafef9d3f42daadb89511a04a83f6355443abae
pin "$S/ffmpeg" 74e4393595cf2b5857f0da925c4e0dd74ea306e5
pin "$S/mpv" af4a2cd74959d5f734f3d772dae7362c661cf740
for d in ffmpeg mpv; do git -C "$S/$d" clean -qfd; git -C "$S/$d" apply "$HERE/patches/$d.patch"; done

# Optional ABI arguments: arm64-v8a, armeabi-v7a, x86_64. Default: all three.
if [ $# -eq 0 ]; then set -- arm64-v8a armeabi-v7a x86_64; fi
for abi in "$@"; do
    case "$abi" in arm64-v8a|armeabi-v7a|x86_64) ;; *) echo "Unknown ABI: $abi" >&2; exit 1 ;; esac
done
arch_of() { case "$1" in arm64-v8a) echo arm64;; armeabi-v7a) echo armv7l;; x86_64) echo x86_64;; esac; }
ABIS="$*"

SC=$B/ndk/sources/third_party/shaderc
missing=0
for abi in "$@"; do [ -f "$SC/obj/local/$abi/libshaderc_combined.a" ] || missing=1; done
if [ "$missing" = 1 ]; then
    (cd "$SC" && "$B/ndk/ndk-build" NDK_PROJECT_PATH=. \
        APP_BUILD_SCRIPT=Android.mk APP_STL:=c++_static APP_ABI="$ABIS" APP_PLATFORM=android-26 \
        libshaderc_combined -j"$cores" > "$B/shaderc.log" 2>&1)
fi

build() { # <arch> <abi>
    local W=$B/w-$1 P=$B/w-$1/prefix/$1 VH=$S/libplacebo/3rdparty/Vulkan-Headers/include
    rm -rf "$W/deps" "$W/prefix" "$W/include" "$W/scripts"; mkdir -p "$W/deps" "$W/sdk/bin"
    cp -r "$B"/mpv-android/buildscripts/{include,scripts,buildall.sh} "$W/"
    for d in dav1d libxml2 freetype2 fontconfig fribidi harfbuzz unibreak libass lua libplacebo ffmpeg mpv; do
        cp -r "$S/$d" "$W/deps/"
    done
    ln -sfn "$B/ndk" "$W/sdk/android-ndk-r30"
    ln -sf /usr/bin/pkg-config "$W/sdk/bin/pkg-config" # another pkg-config first in PATH finds the wrong files
    sed -i 's/apilvl=23/apilvl=26/' "$W/buildall.sh" "$W/scripts/mpv.sh"
    sed -i 's/-Dvulkan=disabled/-Dvulkan=enabled -Dshaderc=enabled -Dglslang=disabled -Dtests=false/' "$W/scripts/libplacebo.sh"
    sed -i 's/--enable-{jni,mediacodec,mbedtls,libdav1d,libxml2} --disable-vulkan/--enable-{jni,mediacodec,libdav1d} --disable-{vulkan,network}/' "$W/scripts/ffmpeg.sh"
    # mpv's audio-spdif (compressed audio pass-through) needs FFmpeg's spdif muxer
    sed -i 's/--enable-muxer=mov,matroska,mpegts/--enable-muxer=mov,matroska,mpegts,spdif/' "$W/scripts/ffmpeg.sh"
    sed -i 's/-D{lua,libcurl}=enabled/-Dlua=enabled -Dlibcurl=disabled -Dvulkan=enabled/' "$W/scripts/mpv.sh"
    cd "$W"
    for t in dav1d libxml2 freetype2 fontconfig fribidi harfbuzz unibreak libass lua libplacebo ffmpeg mpv; do
        if [ $t = libplacebo ]; then # the NDK's own Vulkan loader and shaderc, described to pkg-config
            mkdir -p "$P/include/shaderc" "$P/lib/pkgconfig"
            cp "$SC/obj/local/$2/libshaderc_combined.a" "$P/lib/libshaderc.a"
            cp "$SC"/libshaderc/include/shaderc/* "$P/include/shaderc/"
            cp -r "$VH/vulkan" "$VH/vk_video" "$P/include/"
            local hv; hv=$(awk '/define VK_HEADER_VERSION /{print $3; exit}' "$VH/vulkan/vulkan_core.h")
            printf 'prefix=/usr/local\nName: vulkan\nDescription: NDK Vulkan loader\nVersion: 1.4.%s\nLibs: -lvulkan\nCflags: -I${prefix}/include\n' "$hv" > "$P/lib/pkgconfig/vulkan.pc"
            printf 'prefix=/usr/local\nName: shaderc\nDescription: NDK shaderc\nVersion: 2024.1\nLibs: -L${prefix}/lib -lshaderc\nCflags: -I${prefix}/include\n' > "$P/lib/pkgconfig/shaderc.pc"
        fi
        ./buildall.sh --arch "$1" -n $t > "log-$t.txt" 2>&1 || { echo "$1 $t FAILED"; tail -15 "log-$t.txt"; return 1; }
        echo "$1 $t ok"
    done
}
for abi in "$@"; do
    build "$(arch_of "$abi")" "$abi"
done
echo "Engine built. Now run package.sh $ABIS"
