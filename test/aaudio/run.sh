#!/bin/sh
# usage: run.sh <portaudio 19.7.0 source dir>
set -e
P=$(realpath "$1"); H=$(cd "$(dirname "$0")" && pwd); O=$(mktemp -d)
cc -std=gnu11 -Wall -Wextra -g -fsanitize=address,undefined \
  -I"$H" -I"$P/include" -I"$P/src/common" -I"$P/src/os/unix" -DPA_LITTLE_ENDIAN \
  "$H/test_backend.c" "$H/mock_aaudio.c" "$H/../../port/aaudio/pa_android_aaudio.c" \
  "$P"/src/common/pa_allocation.c "$P"/src/common/pa_converters.c "$P"/src/common/pa_cpuload.c \
  "$P"/src/common/pa_debugprint.c "$P"/src/common/pa_dither.c "$P"/src/common/pa_front.c \
  "$P"/src/common/pa_process.c "$P"/src/common/pa_stream.c "$P"/src/common/pa_trace.c \
  "$P"/src/os/unix/pa_unix_util.c -o "$O/t" -lpthread -lm
"$O/t"
