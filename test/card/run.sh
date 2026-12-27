#!/bin/sh
# The SD card redirection on a Linux desktop. Needs root (it drops to nobody) and
# libsqlite3 with its header.
set -e
here=$(cd "$(dirname "$0")" && pwd)
port="$here/../../port/card"
out=$(mktemp -d)
chmod 755 "$out"
g++ -std=c++17 -Wall -Wextra -I"$port" -Wl,-z,now "$here/test.cpp" "$port/cardaccess.cpp" -lsqlite3 -ldl -o "$out/test"
gcc -Wall -Wextra -shared -fPIC -Wl,-z,now "$here/late.c" -o "$out/late.so"
chmod 755 "$out/late.so"
# every library but the C library itself, as on the phone
LD_BIND_NOW=1 "$out/test" "" "$out/late.so"   # Android always binds at load time
rm -rf "$out" /tmp/card??????
