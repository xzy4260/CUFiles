#!/usr/bin/env bash
# Audio decoding and stream-copy muxing from the unmodified FFmpeg release.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
source_dir=$(realpath "${FFMPEG_SRC:?Set FFMPEG_SRC to the extracted FFmpeg 7.1.6 directory}")
work_dir=${AUDIO_BUILD_DIR:-"$root/build/ffmpeg"}
bin=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK r28c}/toolchains/llvm/prebuilt/linux-x86_64/bin
export PATH="$bin:$PATH"
jobs=${JOBS:-6}
abis=("$@")
if (( ${#abis[@]} == 0 )); then abis=(arm64-v8a armeabi-v7a x86_64 x86); fi

for abi in "${abis[@]}"; do
    case "$abi" in
        arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
        armeabi-v7a) arch=arm; target=armv7a-linux-androideabi ;;
        x86_64) arch=x86_64; target=x86_64-linux-android ;;
        x86) arch=x86; target=i686-linux-android ;;
        *) echo "Unknown ABI $abi" >&2; exit 1 ;;
    esac
    cc="$bin/${target}24-clang"
    out="${AUDIO_OUTPUT_DIR:-$root/app/src/main/jniLibs}/$abi"
    mkdir -p "$work_dir/$abi" "$out"
    cd "$work_dir/$abi"
    if [[ ! -f ffbuild/config.mak || "$root/tools/build-audio.sh" -nt ffbuild/config.mak ]]; then
        "$source_dir/configure" --enable-cross-compile --target-os=android --arch="$arch" \
            --cc="$cc" --cxx="${cc}++" --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib \
            --strip=llvm-strip --enable-pic --enable-small --disable-debug --disable-doc \
            --disable-autodetect --disable-x86asm --disable-network --disable-programs \
            --disable-avdevice --disable-avfilter --disable-swscale --disable-everything \
            --enable-zlib --enable-static --disable-shared --enable-swresample \
            --enable-muxer='mp4,matroska,mov,ipod,adts,mp3,flac,ogg,webm,wav' \
            --enable-parser='h264,hevc,av1,vp9' --enable-bsf='aac_adtstoasc,extract_extradata' \
            --extra-cflags='-Os -ffunction-sections -fdata-sections -fvisibility=hidden' \
            --enable-demuxer='aac,ac3,eac3,aiff,amr,amrnb,amrwb,ape,asf,au,caf,dsf,dts,dtshd,flac,iff,loas,matroska,mlp,mov,mp3,mpc,mpc8,mpegts,ogg,oma,rm,tak,truehd,tta,w64,wav,wv,wve' \
            --enable-decoder='aac,aac_latm,ac3,eac3,alac,amrnb,amrwb,ape,atrac3,atrac3plus,cook,dca,dsd_lsbf,dsd_lsbf_planar,dsd_msbf,dsd_msbf_planar,dst,flac,mlp,mp1float,mp2float,mp3float,mp3on4float,mpc7,mpc8,opus,ra_144,ra_288,ralf,sipr,tak,truehd,tta,vorbis,wavpack,wmalossless,wmapro,wmav1,wmav2,wmavoice,pcm_*,adpcm_ima_wav,adpcm_ima_qt,adpcm_ms,adpcm_yamaha' \
            --enable-decoder=atrac3p --enable-parser='aac,aac_latm,ac3,amr,dca,flac,mlp,mpegaudio,opus,tak,vorbis'
    fi
    make -j"$jobs" libavformat/libavformat.a libavcodec/libavcodec.a libswresample/libswresample.a libavutil/libavutil.a
    if [[ ${AUDIO_LIBS_ONLY:-0} == 1 ]]; then continue; fi
    "$cc" -std=c11 -D_FILE_OFFSET_BITS=64 -O2 -Wall -Wextra -Werror -fvisibility=hidden -fPIC -shared \
        -I. -I"$source_dir" "$root/app/src/main/cpp/audio.c" -o "$out/libcufiles_audio.so" \
        -Wl,-z,max-page-size=16384,-z,relro,-z,now,--no-undefined,--gc-sections,--exclude-libs,ALL \
        -Wl,-soname,libcufiles_audio.so -Wl,--start-group libavformat/libavformat.a libavcodec/libavcodec.a \
        libswresample/libswresample.a libavutil/libavutil.a -Wl,--end-group -lz -lm -ldl -latomic
    llvm-strip --strip-unneeded "$out/libcufiles_audio.so"
    sha256sum "$out/libcufiles_audio.so"
done
