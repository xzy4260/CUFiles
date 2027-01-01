#!/usr/bin/env bash
# Rebuild the optional still-image decoders with the same FFmpeg sources as audio.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
work=${IMAGE_BUILD_DIR:-"$root/build/image"}
mkdir -p "$work"
work=$(realpath "$work")
src="$work/ffmpeg-7.1.6"
if [[ ! -f "$src/configure" ]]; then
    tar -xf "$root/third_party/ffmpeg/ffmpeg-7.1.6.tar.xz" -C "$work"
fi
bin=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK r28c}/toolchains/llvm/prebuilt/linux-x86_64/bin
export PATH="$bin:$PATH"
if (( $# == 0 )); then set -- x86_64 arm64-v8a armeabi-v7a x86; fi
for abi in "$@"; do
    flags=()
    case "$abi" in
        arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
        armeabi-v7a) arch=arm; target=armv7a-linux-androideabi ;;
        x86_64) arch=x86_64; target=x86_64-linux-android ;;
        x86) arch=x86; target=i686-linux-android; flags+=(--disable-asm) ;;
        *) echo "Unknown ABI $abi" >&2; exit 1 ;;
    esac
    out="$root/app/src/main/jniLibs/$abi"
    cc="$bin/${target}24-clang"
    mkdir -p "$work/$abi" "$out"
    cd "$work/$abi"
    if [[ ! -f ffbuild/config.mak || "$root/tools/build-image.sh" -nt ffbuild/config.mak ]]; then
        "$src/configure" --enable-cross-compile --target-os=android --arch="$arch" "${flags[@]}" \
            --cc="$cc" --cxx="${cc}++" --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib \
            --strip=llvm-strip --enable-pic --enable-small --disable-debug --disable-doc \
            --disable-autodetect --disable-x86asm --disable-network --disable-programs \
            --disable-avdevice --disable-avfilter --disable-avformat --disable-swresample \
            --disable-everything --enable-zlib --enable-static --disable-shared --enable-swscale \
            --extra-cflags='-Os -ffunction-sections -fdata-sections -fvisibility=hidden' \
            --enable-decoder='tiff,psd,targa,qoi,pcx,pbm,pgm,ppm,pam,pfm,jpeg2000,exr,hdr,xbm,xpm,dds,sunrast'
    fi
    make -j"${JOBS:-5}" libavcodec/libavcodec.a libswscale/libswscale.a libavutil/libavutil.a
    if [[ ${IMAGE_LIBS_ONLY:-0} == 1 ]]; then continue; fi
    "$cc" -std=c11 -O2 -Wall -Wextra -Werror -fvisibility=hidden -fPIC -shared -I. -I"$src" \
        "$root/app/src/main/cpp/image.c" -o "$out/libcufiles_image.so" \
        -Wl,-z,max-page-size=16384,-z,relro,-z,now,--no-undefined,--gc-sections,--exclude-libs,ALL \
        -Wl,-soname,libcufiles_image.so -Wl,--start-group libavcodec/libavcodec.a \
        libswscale/libswscale.a libavutil/libavutil.a -Wl,--end-group -ljnigraphics -lz -lm -ldl -latomic
    llvm-strip --strip-unneeded "$out/libcufiles_image.so"
    sha256sum "$out/libcufiles_image.so"
done
