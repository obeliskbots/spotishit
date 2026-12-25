#!/usr/bin/env bash
# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.
#
# Builds libffmpegJNI.so, the native side of Media3's FFmpeg audio decoder, from
# app/src/main/cpp/ffmpeg_jni.cc and peak_limiter.cc into app/src/main/jniLibs.
# It is linked against the libraries of the ffmpeg-kit-audio-min package in libs/maven.
#
# Usage:  NDK=/path/to/android-ndk-r30 FFMPEG=/path/to/ffmpeg-6.0 tools/ffmpeg/build_jni.sh
#         NDK=/path/to/android-ndk-r30 tools/ffmpeg/build_jni.sh check OUTPUT
#   FFMPEG  the unpacked FFmpeg source, of which only the headers are used
#   check   builds tests/limiter_check.cc for arm64-v8a instead; run OUTPUT on a device
set -euo pipefail

# Android 8.0, as the libraries of the package.
API=26
ANDROID="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SOURCES="$ANDROID/app/src/main/cpp"
CLANG="$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/clang++* | head -1)"
FLAGS=(-std=c++17 -O2 -fno-math-errno -Wall -Wextra -Wno-unused-parameter)

if [ "${1:-}" = check ]; then
  "$CLANG" --target=aarch64-linux-android$API "${FLAGS[@]}" -static-libstdc++ \
    "$ANDROID/tools/ffmpeg/tests/limiter_check.cc" "$SOURCES/peak_limiter.cc" -o "$2"
  exit
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
unzip -qo "$ANDROID"/libs/maven/com/music/spotui/ffmpeg-kit-audio-min/*/*.aar 'jni/*/*' -d "$WORK"
# FFmpeg's configure script writes this header; both ABIs have the same values.
mkdir -p "$WORK/include/libavutil"
printf '#define AV_HAVE_BIGENDIAN 0\n#define AV_HAVE_FAST_UNALIGNED 1\n' > "$WORK/include/libavutil/avconfig.h"

for target in arm64-v8a:aarch64-linux-android armeabi-v7a:armv7a-linux-androideabi; do
  abi="${target%%:*}"
  # The code needs no C++ runtime, so the APK does not have to carry libc++_shared.so.
  "$CLANG" --target="${target#*:}$API" "${FLAGS[@]}" \
    -shared -fPIC -fno-exceptions -fno-rtti -fvisibility=hidden -ffunction-sections -nostdlib++ -s \
    -I"$WORK/include" -I"$FFMPEG" "$SOURCES/ffmpeg_jni.cc" "$SOURCES/peak_limiter.cc" \
    -L"$WORK/jni/$abi" -lavcodec -lswresample -lavutil -llog -lm \
    -Wl,--gc-sections -Wl,--no-undefined -Wl,-z,max-page-size=16384 -Wl,-soname,libffmpegJNI.so \
    -o "$ANDROID/app/src/main/jniLibs/$abi/libffmpegJNI.so"
done
(cd "$ANDROID/app/src/main/jniLibs" && sha256sum */libffmpegJNI.so)
