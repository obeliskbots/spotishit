#!/usr/bin/env bash
# Reproducible build of the minimal audio-only FFmpeg / FFmpegKit native libraries
# for Spotishit (drop-in for com.arthenica:ffmpeg-kit-audio:6.0-2.LTS).
#
# Usage:  build.sh [all|fetch|prepare|android|host|test|package]   (default: all)
#   all = fetch prepare android host test package
# Environment:
#   WORK   work directory; downloads, toolchain, sources and builds go here and the
#          libraries to $WORK/out (default: the current directory)
#   JOBS   parallel make jobs (default: nproc)
#   WITH_LAME=0  leave libmp3lame 3.100 out of libavcodec (default: 1 = included, see README.md)
#   SOURCE_DATE_EPOCH  build date reported by FFmpegKitConfig.getBuildDate()
#          (default 1796947200 = 2026-12-11, the date of the delivered build)
#
#   HOST_TAG  the NDK's name for the build computer (default: linux-x86_64)
#
# Needs (x86_64 Linux): bash, curl, git, tar, xz, unzip, make, gcc, python3, sha256sum,
# zip/unzip; ffmpeg/ffprobe (any recent full build) only for the "test" step.
# The steps "prepare" and "android" also run in Git Bash on Windows with HOST_TAG=windows-x86_64.
# No root needed.  Takes ~5 minutes on 22 cores plus the 735 MB NDK download.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# helper files live in scripts/ and tests/ next to build.sh (package layout) or
# next to it / one level up (development layout)
if [ -f "$SCRIPT_DIR/scripts/components.sh" ]; then HELPERS="$SCRIPT_DIR/scripts"; else HELPERS="$SCRIPT_DIR"; fi
if [ -d "$SCRIPT_DIR/tests" ]; then TESTS="$SCRIPT_DIR/tests"; else TESTS="$SCRIPT_DIR/../tests"; fi
WORK="${WORK:-$PWD}"
JOBS="${JOBS:-$(nproc)}"
WITH_LAME="${WITH_LAME:-1}"
export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-1796947200}"
# Android 8.0. Its linker knows neither RELR relocations nor thread-local storage in ELF form,
# which the NDK uses when it builds for API 28 and 29.
API=26
HOST_TAG="${HOST_TAG:-linux-x86_64}"

# ---------------------------------------------------------------- pinned inputs
NDK_VER=r30                       # Pkg.Revision 30.0.16248370
NDK_ZIP=android-ndk-r30-linux.zip
NDK_URL=https://dl.google.com/android/repository/$NDK_ZIP
NDK_SHA1=5107f898313790e449e87eee2183d9a20602dee9      # from Google's repository2-3.xml
NDK_SHA256=753611f410d002cfcd3f3dc2ef49aad532089d3180b436c060a90bf0fcb64df2

FFMPEG_TAR=ffmpeg-6.0.tar.xz      # identical to arthenica/FFmpeg tag n6.0 (ea3d24bb) + VERSION file
FFMPEG_URL=https://ffmpeg.org/releases/$FFMPEG_TAR
FFMPEG_SHA256=57be87c22d9b49c112b6d24bc67d42508660e6b718b3db89c44e47e289137082

FFKIT_REPO=https://github.com/arthenica/ffmpeg-kit.git
FFKIT_COMMIT=d6be56d7aec286eb3c292d6b23ff07a6b70d8693   # tags v6.0 and v6.0.LTS (= AAR 6.0-2.LTS)

ZLIB_TAR=zlib-1.3.1.tar.gz        # host test build only (Android links the system libz.so)
ZLIB_URL=https://zlib.net/fossils/$ZLIB_TAR
ZLIB_SHA256=9a93b2b7dfdac77ceba5a558a580e74667dd6fede4585b91eefb60f03b72df23

LAME_TAR=lame-3.100.tar.gz
LAME_URL=https://downloads.sourceforge.net/project/lame/lame/3.100/$LAME_TAR
LAME_SHA256=ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e

DL="$WORK/dl"
TOOLS="$WORK/tools"
SRC="$WORK/src"
BUILD="${BUILD:-$WORK/build}"
OUT="${OUT:-$WORK/out}"
NDK="$TOOLS/android-ndk-$NDK_VER"
TC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
FFSRC="$SRC/ffmpeg-6.0-kit"       # patched FFmpeg source tree
FFKIT="$SRC/ffmpeg-kit"

# shellcheck source=scripts/components.sh
. "$HELPERS/components.sh"

log() { printf '\n==== %s\n' "$*"; }

check_sha256() { echo "$2  $1" | sha256sum -c --quiet - ; }

# ---------------------------------------------------------------- fetch
fetch() {
  mkdir -p "$DL" "$TOOLS" "$SRC"
  log "fetch"
  [ -f "$DL/$FFMPEG_TAR" ] || curl -fL --retry 3 -o "$DL/$FFMPEG_TAR" "$FFMPEG_URL"
  check_sha256 "$DL/$FFMPEG_TAR" "$FFMPEG_SHA256"

  [ -f "$DL/$ZLIB_TAR" ] || curl -fL --retry 3 -o "$DL/$ZLIB_TAR" "$ZLIB_URL"
  check_sha256 "$DL/$ZLIB_TAR" "$ZLIB_SHA256"

  if [ "$WITH_LAME" = 1 ]; then
    [ -f "$DL/$LAME_TAR" ] || curl -fL --retry 3 -o "$DL/$LAME_TAR" "$LAME_URL"
    check_sha256 "$DL/$LAME_TAR" "$LAME_SHA256"
  fi

  if [ ! -d "$NDK" ]; then
    [ -f "$DL/$NDK_ZIP" ] || curl -fL --retry 3 -o "$DL/$NDK_ZIP" "$NDK_URL"
    echo "$NDK_SHA1  $DL/$NDK_ZIP" | sha1sum -c --quiet -
    check_sha256 "$DL/$NDK_ZIP" "$NDK_SHA256"
    unzip -q "$DL/$NDK_ZIP" -d "$TOOLS"
  fi
  grep -q 'Pkg.Revision = 30.0.16248370' "$NDK/source.properties"

  if [ ! -d "$FFKIT/.git" ]; then
    git init -q "$FFKIT"
    git -C "$FFKIT" fetch -q --depth 1 "$FFKIT_REPO" "$FFKIT_COMMIT"
    git -C "$FFKIT" checkout -q FETCH_HEAD
  fi
  [ "$(git -C "$FFKIT" rev-parse HEAD)" = "$FFKIT_COMMIT" ]
}

# ---------------------------------------------------------------- prepare
# Recreates the FFmpeg tree exactly as ffmpeg-kit's scripts/android/ffmpeg.sh
# customises it ("CUSTOMIZATIONS" section), then sets the version string that a
# git checkout of tag n6.0 reports ("n6.0"; the release tarball's VERSION says "6.0").
prepare() {
  log "prepare FFmpeg source"
  rm -rf "$FFSRC" "$SRC/ffmpeg-6.0"
  tar -xf "$DL/$FFMPEG_TAR" -C "$SRC"
  mv "$SRC/ffmpeg-6.0" "$FFSRC"
  (
    cd "$FFSRC"
    # 1. thread-local log level (ffmpeg-kit runs sessions on several threads)
    sed -i 's/static int av_log_level/__thread int av_log_level/g' libavutil/log.c
    grep -q '^__thread int av_log_level' libavutil/log.c
    # 2. ffmpeg-kit "saf:" protocol and av_[gs]et_saf_{open,close}
    cat "$FFKIT/tools/protocols/libavformat_file.c" >> libavformat/file.c
    cat "$FFKIT/tools/protocols/libavutil_file.h"   >> libavutil/file.h
    cat "$FFKIT/tools/protocols/libavutil_file.c"   >> libavutil/file.c
    awk '{gsub(/ff_file_protocol;/,"ff_file_protocol;\nextern const URLProtocol ff_saf_protocol;")}1' \
        libavformat/protocols.c > libavformat/protocols.c.tmp
    cat libavformat/protocols.c.tmp > libavformat/protocols.c
    rm libavformat/protocols.c.tmp
    # 3. version string as reported by the original build
    echo "n6.0" > VERSION
  )
}

# ---------------------------------------------------------------- lame (optional)
build_lame() { # $1=abi $2=cc-triple $3=cflags
  local abi=$1 triple=$2 cflags=$3 dir="$BUILD/$abi/lame" prefix="$BUILD/$abi/lame-prefix"
  rm -rf "$dir" "$prefix"; mkdir -p "$dir"
  tar -xzf "$DL/$LAME_TAR" -C "$dir" --strip-components=1
  (
    cd "$dir"
    CC="$TC/bin/${triple}${API}-clang" AR="$TC/bin/llvm-ar" RANLIB="$TC/bin/llvm-ranlib" \
    CFLAGS="$cflags -Os -flto -ffunction-sections -fdata-sections -DANDROID" \
      ./configure --host="$triple" --prefix="$prefix" --disable-shared --enable-static \
        --disable-frontend --disable-decoder --disable-analyzer-hooks --disable-gtktest --with-pic >/dev/null
    make -j"$JOBS" >/dev/null && make install >/dev/null
  )
}

# ---------------------------------------------------------------- android
# arm64-v8a mirrors ffmpeg-kit's arm64-v8a build; armeabi-v7a mirrors its
# "arm-v7a-neon" build (NEON, ARM mode) but is installed under the default
# names (no _neon suffix), see README.md.
android_abi_vars() {
  case $1 in
    arm64-v8a)
      TRIPLE=aarch64-linux-android; FF_ARCH=aarch64; FF_CPU=armv8-a
      ARCH_CFLAGS="-march=armv8-a"; KIT_DEF=FFMPEG_KIT_ARM64_V8A
      ASM_FLAGS="--enable-neon --enable-asm --enable-inline-asm"
      ARCH_LDFLAGS=""; KIT_ARM_MODE="" ;;
    armeabi-v7a)
      TRIPLE=armv7a-linux-androideabi; FF_ARCH=armv7-a; FF_CPU=armv7-a
      ARCH_CFLAGS="-march=armv7-a -mfpu=neon -mfloat-abi=softfp"; KIT_DEF=FFMPEG_KIT_ARM_V7A
      ASM_FLAGS="--enable-neon --enable-asm --enable-inline-asm"
      ARCH_LDFLAGS="-Wl,--fix-cortex-a8"; KIT_ARM_MODE="-marm" ;;
    *) echo "unknown abi $1"; exit 1 ;;
  esac
  CC="$TC/bin/${TRIPLE}${API}-clang"
  COMMON_CFLAGS="$ARCH_CFLAGS -fstrict-aliasing -fPIC -DANDROID -D__ANDROID__ -D__ANDROID_MIN_SDK_VERSION__=$API -ffunction-sections -fdata-sections"
  # 16 KiB page size; garbage-collect unused sections; identical code folding; relocations in the
  # packed form that Android reads since version 6.
  COMMON_LDFLAGS="$ARCH_LDFLAGS -Wl,--pack-dyn-relocs=android -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,--gc-sections -Wl,--icf=safe -Wl,--hash-style=both -Wl,--exclude-libs,libgcc.a -Wl,--exclude-libs,libunwind.a -Wl,--build-id=sha1"
}

ffmpeg_configure_android() { # $1=abi
  local abi=$1 bdir="$BUILD/$1/ffmpeg" prefix="$BUILD/$1/prefix"
  android_abi_vars "$abi"
  local extra_cflags="$COMMON_CFLAGS -Wno-unused-function -DBIONIC_IOCTL_NO_SIGNEDNESS_OVERLOAD"
  local extra_ldflags="$COMMON_LDFLAGS"
  local extra_libs="-lm -ldl -llog"
  local lameflags=""
  if [ "$WITH_LAME" = 1 ]; then
    extra_cflags="$extra_cflags -I$BUILD/$abi/lame-prefix/include"
    extra_ldflags="$extra_ldflags -L$BUILD/$abi/lame-prefix/lib"
    lameflags="--enable-libmp3lame --enable-encoder=libmp3lame"
  fi
  rm -rf "$bdir"; mkdir -p "$bdir"
  CONFIGURE_CMD=( "$FFSRC/configure"
    --prefix="$prefix"
    --target-os=android --arch="$FF_ARCH" --cpu="$FF_CPU"
    --enable-cross-compile --sysroot="$TC/sysroot"
    --cc="$CC" --cxx="${CC}++" --ar="$TC/bin/llvm-ar" --nm="$TC/bin/llvm-nm"
    --ranlib="$TC/bin/llvm-ranlib" --strip="$TC/bin/llvm-strip"
    --pkg-config=false
    --extra-cflags="$extra_cflags" --extra-ldflags="$extra_ldflags" --extra-libs="$extra_libs"
    --disable-static --enable-shared --enable-pic
    --enable-lto
    --enable-jni
    --disable-programs
    $ASM_FLAGS
    --disable-neon-clobber-test --disable-xmm-clobber-test
    $FF_COMMON_FLAGS
    $(ff_component_flags)
    $lameflags )
  ( cd "$bdir" && "${CONFIGURE_CMD[@]}" > configure.log 2>&1 ) || { tail -30 "$bdir/configure.log"; tail -40 "$bdir/ffbuild/config.log"; exit 1; }
  printf '%q ' "${CONFIGURE_CMD[@]}" | sed "s#$WORK#\$WORK#g" > "$BUILD/$abi/configure-cmdline.txt"
}

build_ffmpeg_android() { # $1=abi
  local abi=$1 bdir="$BUILD/$1/ffmpeg" prefix="$BUILD/$1/prefix"
  log "FFmpeg $abi"
  android_abi_vars "$abi"
  if [ "$WITH_LAME" = 1 ]; then build_lame "$abi" "$TRIPLE" "$ARCH_CFLAGS -fPIC"; fi
  ffmpeg_configure_android "$abi"
  make -C "$bdir" -j"$JOBS" > "$bdir/make.log" 2>&1 || { tail -40 "$bdir/make.log"; exit 1; }
  rm -rf "$prefix"
  make -C "$bdir" install > "$bdir/install.log" 2>&1
  # ffmpeg-kit compiles its fftools against the FFmpeg build's private headers.
  cp "$bdir/config.h" "$prefix/include/config.h"
  for h in libavcodec/mathops.h libavcodec/arm/mathops.h libavutil/internal.h libavutil/libm.h \
           libavutil/attributes_internal.h libavutil/thread.h libavutil/timer.h \
           libavutil/aarch64/timer.h libavutil/arm/timer.h libavutil/macos_kperf.h \
           libavcodec/x86/mathops.h libavformat/network.h libavformat/os_support.h \
           libavformat/url.h libavutil/x86/asm.h libavutil/x86/timer.h libavutil/x86/emms.h \
           libavutil/getenv_utf8.h libavutil/wchar_filename.h compat/va_copy.h \
           libswscale/swscale.h libswscale/version.h libswscale/version_major.h ; do
    if [ -f "$FFSRC/$h" ]; then mkdir -p "$prefix/include/$(dirname "$h")"; cp "$FFSRC/$h" "$prefix/include/$h"; fi
  done
}

# Builds libffmpegkit.so and libffmpegkit_abidetect.so from ffmpeg-kit's own
# sources, with the flags of ffmpeg-kit's android/jni/Android.mk and Application.mk.
build_kit_android() { # $1=abi
  local abi=$1 prefix="$BUILD/$1/prefix" kdir="$BUILD/$1/kit" cpp="$FFKIT/android/ffmpeg-kit-android-lib/src/main/cpp"
  log "FFmpegKit $abi"
  android_abi_vars "$abi"
  rm -rf "$kdir"; mkdir -p "$kdir"
  local build_date; build_date="$(date -u -d "@$SOURCE_DATE_EPOCH" +%Y%m%d)"
  # ffmpeg-kit's Application.mk uses -O3; -Os -flto is used here for size (the
  # CLI driver code is not performance critical).
  local cflags="$COMMON_CFLAGS -Os -flto -DANDROID -DFFMPEG_KIT_LTS -DFFMPEG_KIT_BUILD_DATE=$build_date -D$KIT_DEF \
    -Wall -Wno-deprecated-declarations -Wno-pointer-sign -Wno-switch -Wno-unused-result -Wno-unused-variable \
    -Wno-unused-parameter -Wno-sign-compare $KIT_ARM_MODE -I$prefix/include -I$cpp"
  local ldflags="$COMMON_LDFLAGS -Os -flto -shared -Wl,--no-undefined -Wl,-z,relro -Wl,-z,now"

  # cpu-features (static, from the NDK) for the ABI detector
  "$CC" $cflags -I"$NDK/sources/android/cpufeatures" -c "$NDK/sources/android/cpufeatures/cpu-features.c" -o "$kdir/cpu-features.o"
  "$CC" $cflags -I"$NDK/sources/android/cpufeatures" -c "$cpp/ffmpegkit_abidetect.c" -o "$kdir/ffmpegkit_abidetect.o"
  "$CC" $ldflags -Wl,-soname,libffmpegkit_abidetect.so -Wl,--version-script,"$HELPERS/abidetect.v" \
     -o "$kdir/libffmpegkit_abidetect.so" \
     "$kdir/ffmpegkit_abidetect.o" "$kdir/cpu-features.o" -llog -lz -landroid -ldl -lm

  local srcs="ffmpegkit.c ffprobekit.c ffmpegkit_exception.c fftools_cmdutils.c fftools_ffmpeg.c fftools_ffprobe.c
    fftools_ffmpeg_mux.c fftools_ffmpeg_mux_init.c fftools_ffmpeg_demux.c fftools_ffmpeg_opt.c fftools_opt_common.c
    fftools_ffmpeg_hw.c fftools_ffmpeg_filter.c fftools_objpool.c fftools_sync_queue.c fftools_thread_queue.c"
  local objs=""
  for s in $srcs; do
    "$CC" $cflags -c "$cpp/$s" -o "$kdir/${s%.c}.o"
    objs="$objs $kdir/${s%.c}.o"
  done
  "$CC" $ldflags -Wl,-soname,libffmpegkit.so -Wl,--version-script,"$HELPERS/ffmpegkit.v" \
     -o "$kdir/libffmpegkit.so" $objs \
     -L"$prefix/lib" -lavfilter -lavformat -lavcodec -lavutil -lswresample -lavdevice \
     -llog -lz -landroid -ldl -lm
}

# libswscale is not built (no feature of the app scales or converts images),
# but FFmpegKit's Java NativeLoader calls System.loadLibrary("swscale"), so a
# tiny library with the same file name, soname and version node is installed.
build_swscale_stub() { # $1=abi
  local abi=$1 kdir="$BUILD/$1/kit"
  android_abi_vars "$abi"
  "$CC" $COMMON_CFLAGS -Os -c "$HELPERS/swscale_stub.c" -o "$kdir/swscale_stub.o"
  "$CC" $COMMON_LDFLAGS -shared -Wl,--no-undefined -Wl,-soname,libswscale.so \
     -Wl,--version-script,"$HELPERS/swscale_stub.v" -o "$kdir/libswscale.so" "$kdir/swscale_stub.o"
}

install_android() { # $1=abi
  local abi=$1 prefix="$BUILD/$1/prefix" kdir="$BUILD/$1/kit" dest="$OUT/jni/$1"
  rm -rf "$dest"; mkdir -p "$dest"
  for l in avutil avcodec avformat avfilter avdevice swresample; do
    cp "$prefix/lib/lib$l.so" "$dest/lib$l.so"
  done
  cp "$kdir/libffmpegkit.so" "$kdir/libffmpegkit_abidetect.so" "$kdir/libswscale.so" "$dest/"
  case $abi in
    arm64-v8a)   cp "$TC/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$dest/" ;;
    armeabi-v7a) cp "$TC/sysroot/usr/lib/arm-linux-androideabi/libc++_shared.so" "$dest/" ;;
  esac
  # Strip everything, including the NDK's libc++_shared.so (as the Android
  # Gradle plugin does when it packages native libraries).
  for f in "$dest"/*.so; do
    "$TC/bin/llvm-strip" --strip-unneeded "$f"
    # Only C++ exceptions and the call stacks of native crash reports need the unwind tables, and the
    # C libraries throw none. objcopy writes zeros in their place, so nothing else in the file moves.
    case $f in
      */libc++_shared.so) ;;
      *) "$TC/bin/llvm-objcopy" --remove-section=.eh_frame --remove-section=.eh_frame_hdr "$f" ;;
    esac
  done
  cp "$BUILD/$abi/configure-cmdline.txt" "$OUT/configure-$abi.txt"
}

android() {
  for abi in arm64-v8a armeabi-v7a; do
    build_ffmpeg_android "$abi"
    build_kit_android "$abi"
    build_swscale_stub "$abi"
    install_android "$abi"
  done
}

# ---------------------------------------------------------------- host (x86_64 Linux) test build
# Same component set; builds the stock ffmpeg/ffprobe programs and a harness
# ("kitffmpeg") that runs ffmpeg-kit's own fftools (the code that runs on the phone).
host() {
  local bdir="$BUILD/host/ffmpeg" prefix="$BUILD/host/prefix"
  log "FFmpeg host x86_64"
  local lameflags="" hostcflags="" hostldflags=""
  # static zlib for the host (the build machine has no zlib headers)
  local zdir="$BUILD/host/zlib" zprefix="$BUILD/host/zlib-prefix"
  rm -rf "$zdir" "$zprefix"; mkdir -p "$zdir"
  tar -xzf "$DL/$ZLIB_TAR" -C "$zdir" --strip-components=1
  ( cd "$zdir" && CFLAGS="-O2 -fPIC" ./configure --static --prefix="$zprefix" >/dev/null && make -j"$JOBS" >/dev/null && make install >/dev/null )
  hostcflags="-I$zprefix/include"; hostldflags="-L$zprefix/lib"
  if [ "$WITH_LAME" = 1 ]; then
    local ldir="$BUILD/host/lame" lprefix="$BUILD/host/lame-prefix"
    rm -rf "$ldir" "$lprefix"; mkdir -p "$ldir"
    tar -xzf "$DL/$LAME_TAR" -C "$ldir" --strip-components=1
    ( cd "$ldir" && CFLAGS="-O2 -fPIC" ./configure --prefix="$lprefix" --disable-shared --enable-static \
        --disable-frontend --disable-decoder --disable-analyzer-hooks --disable-gtktest --with-pic >/dev/null \
      && make -j"$JOBS" >/dev/null && make install >/dev/null )
    lameflags="--enable-libmp3lame --enable-encoder=libmp3lame"
    hostcflags="$hostcflags -I$lprefix/include"; hostldflags="$hostldflags -L$lprefix/lib"
  fi
  rm -rf "$bdir"; mkdir -p "$bdir"
  HOST_CONFIGURE_CMD=( "$FFSRC/configure" --prefix="$prefix"
    --extra-cflags="$hostcflags"
    --enable-shared --disable-static --enable-pic
    --enable-ffmpeg --enable-ffprobe --disable-ffplay
    --disable-x86asm --disable-inline-asm   # FFmpeg 6.0 x86 inline asm does not assemble with binutils >= 2.41 (host test build only)
    --extra-ldflags="-Wl,-rpath,$prefix/lib $hostldflags"
    $FF_COMMON_FLAGS
    $(ff_component_flags)
    $lameflags )
  ( cd "$bdir" && "${HOST_CONFIGURE_CMD[@]}" > configure.log 2>&1 ) || { tail -30 "$bdir/configure.log"; tail -30 "$bdir/ffbuild/config.log"; exit 1; }
  printf '%q ' "${HOST_CONFIGURE_CMD[@]}" | sed "s#$WORK#\$WORK#g" > "$BUILD/host/configure-cmdline.txt"
  make -C "$bdir" -j"$JOBS" > "$bdir/make.log" 2>&1 || { tail -40 "$bdir/make.log"; exit 1; }
  rm -rf "$prefix"; make -C "$bdir" install > "$bdir/install.log" 2>&1
  cp "$bdir/config.h" "$prefix/include/config.h"
  for h in libavcodec/mathops.h libavutil/internal.h libavutil/libm.h libavutil/attributes_internal.h \
           libavutil/thread.h libavutil/timer.h libavcodec/x86/mathops.h libavutil/x86/asm.h \
           libavutil/x86/timer.h libavutil/x86/emms.h libavutil/getenv_utf8.h libavutil/wchar_filename.h \
           libavformat/network.h libavformat/os_support.h libavformat/url.h compat/va_copy.h libavutil/macos_kperf.h \
           libswscale/swscale.h libswscale/version.h libswscale/version_major.h; do
    if [ -f "$FFSRC/$h" ]; then mkdir -p "$prefix/include/$(dirname "$h")"; cp "$FFSRC/$h" "$prefix/include/$h"; fi
  done
  cp "$BUILD/host/configure-cmdline.txt" "$OUT/configure-host-x86_64.txt"
  # harness around ffmpeg-kit's fftools.  Compiled with the NDK's clang
  # targeting the host (ffmpeg-kit's sources use clang-only "__thread static").
  local HOSTCC="$TC/bin/clang --target=x86_64-redhat-linux"
  local cpp="$FFKIT/android/ffmpeg-kit-android-lib/src/main/cpp" kdir="$BUILD/host/kit"
  rm -rf "$kdir"; mkdir -p "$kdir"
  local srcs="ffmpegkit_exception.c fftools_cmdutils.c fftools_ffmpeg.c fftools_ffprobe.c fftools_ffmpeg_mux.c fftools_ffmpeg_mux_init.c
    fftools_ffmpeg_demux.c fftools_ffmpeg_opt.c fftools_opt_common.c fftools_ffmpeg_hw.c fftools_ffmpeg_filter.c
    fftools_objpool.c fftools_sync_queue.c fftools_thread_queue.c"
  local objs=""
  for s in $srcs; do
    $HOSTCC -O2 -I"$HELPERS/hostkit" -I"$prefix/include" -I"$cpp" -Wno-deprecated-declarations -w -c "$cpp/$s" -o "$kdir/${s%.c}.o"
    objs="$objs $kdir/${s%.c}.o"
  done
  $HOSTCC -O2 -I"$prefix/include" -I"$cpp" -I"$HELPERS/hostkit" -c "$HELPERS/hostkit/kitmain.c" -o "$kdir/kitmain.o"
  $HOSTCC -o "$kdir/kitffmpeg" "$kdir/kitmain.o" $objs -L"$prefix/lib" -Wl,-rpath,"$prefix/lib" \
     -lavfilter -lavformat -lavcodec -lavutil -lswresample -lavdevice -lpthread -lm
}

# ---------------------------------------------------------------- reference files
# The original AAR and the app's libffmpegJNI.so are only needed by the Android symbol
# comparison in the test step. Set REF_URL to a server that has them (the AAR from Maven
# Central, libffmpegJNI.so from android/app/src/main/jniLibs); the hashes below are checked.
# Without REF_URL the build and the host tests still run; only the comparison with the
# original AAR is skipped.
REF_URL="${REF_URL:-}"
REF_FILES="774371e1131da4dba503544d0b66778d164faa680e8d0eb97db88d508fcd34b7 ffmpeg-kit-audio-6.0-2.LTS.aar
0df9e689764d13244610fc9d81334ba896e0f0e6f37177f3291227d521e8a058 ffmpegJNI/arm64-v8a/libffmpegJNI.so
9456a62eae7328dc1f452a1fc15b8ef0581b7f72c44ed387f8416e9e97b3e0b6 ffmpegJNI/armeabi-v7a/libffmpegJNI.so"
fetch_ref() {
  local r="$WORK/ref"
  [ -n "$REF_URL" ] || { echo "REF_URL is not set: skipping the comparison with the original AAR" >&2; return 1; }
  while read -r h f; do
    if [ ! -f "$r/$f" ]; then
      mkdir -p "$(dirname "$r/$f")"
      curl -fsS -m 300 -o "$r/$f" "$REF_URL/$f" || { rm -f "$r/$f"; return 1; }
    fi
    check_sha256 "$r/$f" "$h" || return 1
  done <<< "$REF_FILES"
  [ -d "$r/aar/jni" ] || { mkdir -p "$r/aar" && unzip -q -o "$r/ffmpeg-kit-audio-6.0-2.LTS.aar" -d "$r/aar"; }
}

# ---------------------------------------------------------------- test
# Host verification (see README.md): sample generation with the system ffmpeg,
# every app command shape through ffmpeg-kit's fftools and the stock ffmpeg,
# the Media3 decoder path, and static checks of the Android libraries.
run_tests() {
  log "tests"
  local v="$OUT/verification" s="$WORK/work/samples"
  mkdir -p "$v" "$WORK/work"
  bash "$TESTS/gen_samples.sh" "$s" > "$v/samples.txt" 2>&1
  python3 -I "$TESTS/run_tests.py" "$WORK" "$s" "$WORK/work/verify" > "$v/host-commands.txt" 2>&1 || { tail -20 "$v/host-commands.txt"; exit 1; }
  cp "$WORK/work/verify/results.json" "$v/host-commands.json"
  local P="$BUILD/host/prefix"
  gcc -O1 -I"$P/include" "$TESTS/media3check.c" -o "$WORK/work/media3check" -L"$P/lib" -Wl,-rpath,"$P/lib" \
      -lavformat -lavcodec -lswresample -lavutil
  {
    "$WORK/work/media3check" --names
    while read -r f n; do
      for m in s16 float; do "$WORK/work/media3check" "$s/$f" "$n" "$m" 2>/dev/null; done
    done <<'LIST'
plain.m4a aac
adts.aac aac
plain.mp3 mp3
m3_mp2_mp2.mov mp3
m3_ac3_ac3.mov ac3
m3_eac3.mp4 eac3
m3_truehd51.mp4 truehd
m3_dts_dts.mov dca
vorbis.ogg vorbis
opus.opus opus
m3_amrnb_amr.mov amrnb
m3_amrwb_amr.mov amrwb
plain.flac flac
alac.m4a alac
mulaw_wav.mov pcm_mulaw
alaw_wav.mov pcm_alaw
LIST
  } > "$v/media3-decoders.txt" 2>&1
  if grep -q '^FAIL' "$v/media3-decoders.txt"; then cat "$v/media3-decoders.txt"; exit 1; fi
  if fetch_ref; then
    python3 -I "$TESTS/check_android.py" "$WORK" "$WORK/ref" "$v" > /dev/null
  else
    echo "WARNING: reference AAR / libffmpegJNI.so not available; Android symbol checks skipped" | tee "$v/android-checks.md"
  fi
  tail -1 "$v/host-commands.txt"
}

# ---------------------------------------------------------------- package
cp_to() { # cp_to DESTDIR FILE... (skips files that already are the destination)
  local d=$1; shift
  for f in "$@"; do
    [ "$(realpath "$f")" = "$(realpath -m "$d/$(basename "$f")")" ] || cp "$f" "$d/"
  done
}

package() {
  log "package"
  mkdir -p "$OUT/scripts/hostkit" "$OUT/tests"
  cp_to "$OUT" "$SCRIPT_DIR/build.sh"
  cp_to "$OUT/scripts" "$HELPERS/components.sh" "$HELPERS/swscale_stub.c" "$HELPERS/swscale_stub.v" \
     "$HELPERS/ffmpegkit.v" "$HELPERS/abidetect.v"
  cp_to "$OUT/scripts/hostkit" "$HELPERS/hostkit/kitmain.c"
  cp_to "$OUT/tests" "$TESTS/gen_samples.sh" "$TESTS/run_tests.py" "$TESTS/media3check.c" "$TESTS/check_android.py"
  # Corresponding source of the LGPL libraries (and the BSD cpu-features file)
  # in the exact versions used; build.sh applies ffmpeg-kit's modifications.
  mkdir -p "$OUT/source"
  cp_to "$OUT/source" "$DL/$FFMPEG_TAR"
  [ ! -f "$DL/$FFMPEG_TAR.asc" ] || cp_to "$OUT/source" "$DL/$FFMPEG_TAR.asc"
  [ "$WITH_LAME" != 1 ] || cp_to "$OUT/source" "$DL/$LAME_TAR"
  git -C "$FFKIT" archive --format=tar --prefix=ffmpeg-kit-${FFKIT_COMMIT:0:7}/ "$FFKIT_COMMIT" \
      LICENSE README.md android/jni android/ffmpeg-kit-android-lib/src/main tools/protocols \
      | gzip -n -9 > "$OUT/source/ffmpeg-kit-${FFKIT_COMMIT:0:7}-android.tar.gz"
  tar -C "$NDK/sources/android" --sort=name --owner=0 --group=0 --numeric-owner --mtime="@$SOURCE_DATE_EPOCH" \
      -cf - cpufeatures | gzip -n -9 > "$OUT/source/cpufeatures-ndk-$NDK_VER.tar.gz"
  ( cd "$OUT" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum | sed 's#  \./#  #' > SHA256SUMS )
}

case "${1:-all}" in
  fetch) fetch ;;
  prepare) prepare ;;
  android) android ;;
  host) host ;;
  ffmpeg-android) build_ffmpeg_android "$2" ;;
  kit-android) build_kit_android "$2"; build_swscale_stub "$2"; install_android "$2" ;;
  test) run_tests ;;
  package) package ;;
  all) fetch; prepare; android; host; run_tests; package ;;
  *) echo "usage: $0 [all|fetch|prepare|android|host|test|package]"; exit 2 ;;
esac
