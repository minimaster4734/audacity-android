#!/bin/sh
# usage: run.sh <portaudio 19.7.0 source dir> [<folder that holds SLES/*.h>]
# With the OpenSL ES headers (and a JDK for jni.h) it also tests the build that
# runs on Android 7, on both sides of the version it switches at.
set -e
P=$(realpath "$1"); H=$(cd "$(dirname "$0")" && pwd); O=$(mktemp -d)
SOURCES="$H/test_backend.c $H/../../port/aaudio/pa_android_aaudio.c
  $P/src/common/pa_allocation.c $P/src/common/pa_converters.c $P/src/common/pa_cpuload.c
  $P/src/common/pa_debugprint.c $P/src/common/pa_dither.c $P/src/common/pa_front.c
  $P/src/common/pa_process.c $P/src/common/pa_stream.c $P/src/common/pa_trace.c
  $P/src/os/unix/pa_unix_util.c"
FLAGS="-std=gnu11 -Wall -Wextra -g -fsanitize=address,undefined
  -I$H -I$P/include -I$P/src/common -I$P/src/os/unix -DPA_LITTLE_ENDIAN"
cc $FLAGS $SOURCES "$H/mock_aaudio.c" -o "$O/t" -lpthread -lm
"$O/t"
if [ -n "$2" ]; then
    mkdir "$O/include"
    cp -r "$2/SLES" "$O/include/"
    J=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
    CC=${CLANG:-clang}       # the SLES headers need clang
    cc -shared -fPIC -I"$H" "$H/mock_aaudio.c" -o "$O/libaaudio.so" -lpthread
    "$CC" $FLAGS -D__ANDROID_API__=24 -I"$H/sles_host" -I"$O/include" -I"$J/include" -I"$J/include/linux" \
        $SOURCES "$H/mock_opensles.c" -o "$O/t7" -L"$O" -Wl,--no-as-needed -laaudio -ldl -lpthread -lm
    for sdk in 24 26 27; do
        echo "-- Android SDK $sdk"
        MOCK_SDK=$sdk LD_LIBRARY_PATH="$O" "$O/t7"
    done
fi
