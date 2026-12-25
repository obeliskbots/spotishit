FFmpeg, LAME, FFmpegKit, libc++ and cpu-features in Spotishit
================================================================

Spotishit uses FFmpeg to write tags and covers into saved files, to convert saved audio, to
compress Direct copies to M4A, and to decode some audio formats during playback (Media3's
libffmpegJNI.so). The native libraries are an audio-only build made from the sources below by
android/tools/ffmpeg/build.sh, with the component list in android/tools/ffmpeg/scripts/.
The Java classes are FFmpegKit's, unchanged. android/tools/ffmpeg/repack_aar.py writes the
library that the app depends on (android/libs/maven/com/music/spotui/ffmpeg-kit-audio-min).

Shipped libraries (lib/arm64-v8a and lib/armeabi-v7a in the APK):

  libavutil.so, libavcodec.so, libavformat.so, libavfilter.so, libavdevice.so, libswresample.so
      FFmpeg 6.0 (https://ffmpeg.org) with FFmpegKit's modifications to FFmpeg.
      GNU Lesser General Public License version 2.1 or later: LGPL-2.1.txt.
      Configured without --enable-gpl, --enable-nonfree and --enable-version3.

  libavcodec.so (part)
      LAME 3.100 (https://lame.sourceforge.io), linked into libavcodec as its MP3 encoder.
      GNU Library General Public License version 2 or later: LAME-COPYING.txt.

  libffmpegkit.so, libffmpegkit_abidetect.so
      FFmpegKit 6.0 LTS (https://github.com/arthenica/ffmpeg-kit, commit
      d6be56d7aec286eb3c292d6b23ff07a6b70d8693), together with FFmpeg's fftools as modified by
      FFmpegKit. GNU Lesser General Public License version 3 or later: LGPL-3.0.txt, which
      builds on the GNU General Public License version 3: GPL-3.0.txt.
      The FFmpegKit Java classes in the app are under the same licence.

  libffmpegkit_abidetect.so (part)
      cpu-features from the Android NDK r30: cpu-features-NOTICE.txt.

  libswscale.so
      A placeholder that keeps the library name FFmpegKit loads. It contains no FFmpeg code
      (android/tools/ffmpeg/scripts/swscale_stub.c) and is offered under LGPL-2.1 or later.

  libc++_shared.so (in the library package only; the APK leaves it out, because no library uses it)
      libc++ from the Android NDK r30: libc++-LICENSE.txt (Apache License 2.0 with LLVM
      Exceptions; earlier libc++ code under the University of Illinois/NCSA and MIT licences).

Corresponding source
--------------------

The exact sources used for the shipped libraries are:

  ffmpeg-6.0.tar.xz and ffmpeg-6.0.tar.xz.asc   https://ffmpeg.org/releases/
  lame-3.100.tar.gz                             https://lame.sourceforge.io
  ffmpeg-kit-d6be56d-android.tar.gz             FFmpegKit at the commit above (native sources,
                                                Android.mk, protocol patches, LICENSE)
  cpufeatures-ndk-r30.tar.gz                    Android NDK r30 sources/android/cpufeatures

Their SHA-256 values are pinned in android/tools/ffmpeg/build.sh, which downloads and checks
them, applies FFmpegKit's modifications and builds the libraries. These archives, the build
script and its helper files are published together with each Spotishit release, so that anyone
who receives the app can rebuild the libraries, change them and replace the copies in the app.
Nothing in Spotishit's terms restricts modifying these libraries or reverse engineering the app
to debug such modifications.
