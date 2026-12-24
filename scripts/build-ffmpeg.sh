#!/bin/sh
# Build the FFmpeg libraries Audacity loads for M4A/AAC, AC3, AMR, WMA and for
# importing the sound of video files. Audio only, to keep the app small.
#   usage: scripts/build-ffmpeg.sh <output dir>
# With ANDROID_NDK_ROOT set it builds for Android: arm64 by default, or 32-bit ARM
# when ANDROID_ABI=armeabi-v7a. ANDROID_API is the oldest Android (default 28). Without ANDROID_NDK_ROOT, for this computer (only
# useful for testing).
set -eu
mkdir -p "$1"
OUT=$(cd "$1" && pwd)
WORK="$OUT/work"
mkdir -p "$WORK" "$OUT/deps"

# exact commits, so a build does not change on its own
FFMPEG_URL=https://github.com/FFmpeg/FFmpeg.git
FFMPEG_COMMIT=db69d06eeeab4f46da15030a80d539efb4503ca8      # tag n7.1.1
AMR_URL=https://github.com/BelledonneCommunications/opencore-amr.git
AMR_COMMIT=3b67218fb8efb776bcd79e7445774e02d778321d

fetch() {   # fetch <dir> <url> <commit>
    [ -d "$1/.git" ] && return 0
    git init -q "$1"
    git -C "$1" fetch -q --depth 1 "$2" "$3"
    git -C "$1" checkout -q FETCH_HEAD
}
fetch "$WORK/ffmpeg" "$FFMPEG_URL" "$FFMPEG_COMMIT"
fetch "$WORK/amr" "$AMR_URL" "$AMR_COMMIT"
JOBS=$(nproc)

if [ -n "${ANDROID_NDK_ROOT:-}" ]; then
    BIN="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin"
    case "${ANDROID_ABI:-arm64-v8a}" in
    armeabi-v7a)
        TRIPLE=armv7a-linux-androideabi${ANDROID_API:-28}
        AMR_HOST=--host=arm-linux-androideabi
        # no hand-written assembly: it is a risk with shared libraries on 32-bit ARM,
        # and decoding audio is fast enough without it
        CPU="--arch=arm --cpu=armv7-a --disable-asm" ;;
    *)
        TRIPLE=aarch64-linux-android${ANDROID_API:-28}
        AMR_HOST=--host=aarch64-linux-android
        CPU="--arch=aarch64" ;;
    esac
    CC="$BIN/$TRIPLE-clang"
    CXX="$BIN/$TRIPLE-clang++"
    export CC CXX AR="$BIN/llvm-ar" RANLIB="$BIN/llvm-ranlib" STRIP="$BIN/llvm-strip" NM="$BIN/llvm-nm"
    CROSS="--enable-cross-compile --target-os=android $CPU
           --cc=$CC --cxx=$CXX --ar=$AR --ranlib=$RANLIB --strip=$STRIP --nm=$NM"
    LINK="-Wl,-z,max-page-size=16384"
else
    AMR_HOST=
    CROSS=
    LINK=
fi

# the AMR encoder is the one thing FFmpeg does not have itself
(
    cd "$WORK/amr"
    [ -x configure ] || autoreconf -i >/dev/null 2>&1
    # When cross-compiling, configure cannot try malloc out, assumes the worst and
    # asks for an rpl_malloc that does not exist. Android's malloc is fine.
    ac_cv_func_malloc_0_nonnull=yes ac_cv_func_realloc_0_nonnull=yes \
        ./configure $AMR_HOST --prefix="$OUT/deps" --disable-shared --with-pic >/dev/null
    make -j"$JOBS" >/dev/null
    make install >/dev/null
)

only() {    # only <kind> <names...>
    kind=$1; shift
    for name in "$@"; do printf ' --enable-%s=%s' "$kind" "$name"; done
}

cd "$WORK/ffmpeg"
set -f  # the wildcards below are for configure, not for the shell
./configure $CROSS --prefix="$OUT" \
    --enable-shared --disable-static --enable-pic --enable-version3 \
    --disable-autodetect --enable-zlib --disable-programs --disable-doc \
    --disable-avdevice --disable-avfilter --disable-swscale --disable-network \
    --disable-everything \
    --enable-libopencore-amrnb \
    --extra-cflags="-I$OUT/deps/include" \
    --extra-ldflags="-L$OUT/deps/lib $LINK" \
    $(only encoder aac ac3 wmav1 wmav2 libopencore_amrnb alac flac mp2 'pcm_*') \
    $(only decoder aac aac_latm ac3 eac3 alac amrnb amrwb flac mp1 mp2 mp3 mp3float opus vorbis \
        wmav1 wmav2 wmapro wmalossless wmavoice dca truehd mlp ape tta wavpack speex gsm gsm_ms \
        qdm2 cook ra_144 ra_288 'adpcm_*' 'pcm_*') \
    $(only demuxer mov matroska ogg mp3 aac ac3 eac3 amr asf avi flac flv wav aiff w64 caf au \
        mpegts mpegps ape tta wv rm dts truehd) \
    $(only muxer ipod mov mp4 ac3 amr asf adts flac ogg wav aiff caf mp2 mp3 matroska) \
    $(only parser aac aac_latm ac3 flac mpegaudio opus vorbis dca mlp amr gsm) \
    --enable-protocol=file,pipe --enable-bsf=aac_adtstoasc >"$WORK/configure.out" || {
    # FFmpeg reports errors on standard output, the details in config.log
    cat "$WORK/configure.out"
    tail -n 40 ffbuild/config.log
    exit 1
}
set +f
make -j"$JOBS" >/dev/null
make install >/dev/null
ls -l "$OUT"/lib/*.so
