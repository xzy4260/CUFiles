# CUFiles audio and image decoders

CUFiles uses FFmpeg 7.1.6 from https://ffmpeg.org/releases/ffmpeg-7.1.6.tar.xz under the GNU Lesser General Public License, version 2.1 or later. The unmodified upstream archive is included here. SHA-256 is `d1406dea139dba8b99409d78222272fe25fe30cc5dad7e11c70874f45e4ed17f`. See `COPYING.LGPLv2.1` and the copyright headers of the corresponding upstream sources.

The application loads the replaceable `libcufiles_audio.so` library using JNI. The library includes the FFmpeg libraries avformat, avcodec, swresample and avutil. It decodes audio and copies encoded audio and video streams between supported containers for MCP. The adapter receives file descriptors from the app. Network protocols, programs, and video decoders are disabled. The Android app and JNI wrapper do not modify FFmpeg. Users may replace the library, including for debugging their modifications. The JNI wrapper `app/src/main/cpp/audio.c` is also distributed here under LGPL-2.1-or-later.

## Rebuild and relink

The separate `libcufiles_image.so` uses avcodec, swscale and avutil to read individual still images. The adapter at `app/src/main/cpp/image.c` is LGPL-2.1-or-later. `bash tools/build-image.sh` extracts the included source into `build/image`, builds the configured image decoders and relinks all four ABI variants. `IMAGE_BUILD_DIR` selects a separate build tree. To work on a modified copy, put it in `$IMAGE_BUILD_DIR/ffmpeg-7.1.6` before running the script. No networking or external FFmpeg executables are enabled.

Use Linux x86-64, Android NDK r28c, Bash and Make. From the project root, unpack the supplied tarball and set the NDK path before running the script. It generates the JNI libraries in `app/src/main/jniLibs` for Android API 24 and later. Pass ABI names to rebuild a subset. To change FFmpeg, edit the extracted source and use a new `AUDIO_BUILD_DIR`.

```sh
tar -xJf third_party/ffmpeg/ffmpeg-7.1.6.tar.xz -C third_party/ffmpeg
export FFMPEG_SRC="$PWD/third_party/ffmpeg/ffmpeg-7.1.6"
export ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/28.2.13676358"
bash tools/build-audio.sh
bash tools/build-image.sh
./gradlew :app:assembleRelease --offline --no-parallel
```

The supplied Android project uses prebuilt libraries for offline APK builds. This script and the native source allow relinking separately from the application. The libraries support 16 KiB page alignment.
