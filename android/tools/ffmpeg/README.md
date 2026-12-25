<!--
Spotishit - an open music player framework.
Copyright (C) 2026 Spotishit contributors. Portions are derived from the
upstream projects listed in NOTICE.md, whose authors retain their copyright.

This file is part of Spotishit and is distributed under the terms of the
GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
the project root. Spotishit is not affiliated with, endorsed by, or
sponsored by any music streaming service.
-->

# Audio-only FFmpeg build

The app uses FFmpegKit 6.0 LTS to run FFmpeg commands (download tagging and covers, format
conversions, Direct M4A copies) and Media3's `libffmpegJNI.so` to decode some formats during
playback. Both use the native libraries in `com.music.spotui:ffmpeg-kit-audio-min`, which is
kept in `android/libs/maven` so a fresh clone builds offline.

Those libraries are an audio-only build of FFmpeg 6.0 with FFmpegKit's modifications, LAME 3.100
as the MP3 encoder, and FFmpegKit's own native code, for arm64-v8a and armeabi-v7a at API 26. Built
for API 28 or later they would not load on Android 8: the NDK then uses RELR relocations (API 28) and
thread-local storage in ELF form (API 29), which its linker does not read.
They replace the libraries of `com.arthenica:ffmpeg-kit-audio:6.0-2.LTS` (arm64-v8a: 17.8 MB to
4.0 MB stripped). The FFmpegKit Java classes are unchanged.

The unwind tables (`.eh_frame` and `.eh_frame_hdr`) are taken out of the C libraries, which makes the
APK about 67 KB smaller. Nothing else in a library moves, and no code that runs reads them: they serve
C++ exceptions, which C code does not throw, and native crash reports. The call stack in a report of a
crash inside FFmpeg therefore ends at the first FFmpeg frame. To read such a crash, build the libraries
without the `llvm-objcopy` step in `install_android` of `build.sh`; the addresses are the same.

## Files

| file | what |
|---|---|
| `build.sh` | The whole build: downloads the pinned inputs and checks their SHA-256, applies FFmpegKit's modifications, builds both ABIs and a host test build, runs the tests and packages `out/jni`. Run `WORK=/some/dir ./build.sh all` on x86_64 Linux; no root needed. The steps `prepare` and `android` also run in Git Bash on Windows, with `HOST_TAG=windows-x86_64`, a POSIX `make`, and `WORK` and `TMPDIR` written as `/c/...`. |
| `configure-*.txt` | The exact FFmpeg configure lines (`$WORK` is the build directory). |
| `scripts/components.sh` | The enabled decoders, encoders, demuxers, muxers, parsers, filters and protocols, with the app code that needs each one. |
| `scripts/*.v`, `scripts/swscale_stub.c` | Version scripts for the exported symbols, and the `libswscale.so` placeholder (FFmpegKit loads that name; the app does not scale images). |
| `scripts/hostkit/kitmain.c`, `tests/` | Host test harness: runs every FFmpeg command shape the app builds through FFmpegKit's own command-line code and the stock `ffmpeg`, compares the outputs and checks them with `ffprobe`; checks the Android libraries (alignment, sonames, needed libraries, versioned imports, JNI symbols). When `REF_URL` points to a server with the original AAR and the app's `libffmpegJNI.so`, the test step also compares the new libraries' symbols with them; without it that comparison is skipped. |
| `build_jni.sh` | Builds Media3's `libffmpegJNI.so` for both ABIs from `app/src/main/cpp/ffmpeg_jni.cc` and `peak_limiter.cc`, with the FFmpeg headers and the libraries in `libs/maven`. It uses no C++ runtime, so `app/build.gradle.kts` leaves `libc++_shared.so` out of the APK (1.4 MB per ABI). |
| `tests/limiter_check.cc` | Checks the peak limiter on a device, with generated audio or with a file. `build_jni.sh check OUTPUT` builds it. |
| `repack_aar.py` | Writes the AAR into `android/libs/maven` from `build.sh`'s `out/jni` and the original AAR (classes, manifest and R8 rules), with the licence texts from `licenses/ffmpeg` as raw resources. Deterministic. |

These scripts are the scripts used to control compilation and installation of the LGPL libraries.
`scripts/swscale_stub.c` and the FFmpeg build files are offered under LGPL-2.1 or later.

## Updating the libraries

1. Run `build.sh all` and check its test summary.
2. From `android/`: `python tools/ffmpeg/repack_aar.py --jni <WORK>/out/jni`.
3. When the libraries change, raise `VERSION` in `repack_aar.py` and the dependency in
   `app/build.gradle.kts` together, so Gradle does not reuse a cached copy.
4. Check with `llvm-nm -D --undefined-only` that no library in the APK uses a C++ runtime symbol
   (`_Z...`, `__cxa_throw`). If one does, remove the `libc++_shared.so` exclusion from
   `app/build.gradle.kts`.
5. Check one saved download of each format (tags and cover), a Direct M4A copy, and playback of a
   file that Media3 decodes through `libffmpegJNI.so`.

## The decoder during playback

`ffmpeg_jni.cc` is Media3 1.10.1's file with a peak limiter for AAC. Most songs are AAC, and a loud
one exceeds full scale once it is decoded, by up to 6 dB. Android's decoder turns such audio down
around the peaks; without the limiter FFmpeg's samples would be cut off. Compared with Android 11's
decoder on 12 loud songs, the volume is within 0.08 dB and the samples differ by -37 to -53 dB; both
give the same number of samples. MP3 is the same except for rounding once its 529 samples of decoder
delay are left out (`Mp3DelaySink`). `FfmpegAudioRenderer` decides which formats are decoded here.

Run `limiter_check` after a change to the limiter, and update the hashes of `libffmpegJNI.so` in
`build.sh`.

## Licences and source

`licenses/ffmpeg/README.txt` lists each shipped library with its licence. The source archives
named there (FFmpeg 6.0 with its signature, LAME 3.100, FFmpegKit at commit `d6be56d`, the NDK r30
cpu-features directory) are about 20 MB and are not kept in this repository; `build.sh` downloads
them with pinned hashes, and they are published together with each release.

## Known behaviour (unchanged from the original libraries)

- Re-tagging an Ogg or Opus file keeps the source file's title, artist and album, because the
  Ogg muxer copies the stream tags over the new global tags. Passing `-metadata:s:a:0` as well
  would change that.
- `FFmpegKitConfig.parseArguments` keeps the backslash of `\"`, so a quoted title with `"` gets a
  literal backslash in its tag.
- An Ogg source with an embedded picture and no separate cover file fails to re-tag: the Ogg
  muxer of FFmpeg 6.0 does not accept the picture stream that `-map 0:v? -c:v copy` selects.
- On armeabi-v7a, FFmpegKit first looks for `libffmpegkit_armv7a_neon.so`, logs that it was not
  found and loads `libffmpegkit.so`. The armeabi-v7a libraries are built with NEON.
- `FFmpegKitConfig` reports a package name and external library list derived from the build
  configuration; both differ from "audio" because the external libraries are not included.
