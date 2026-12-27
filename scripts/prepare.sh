#!/bin/sh
# Fetch the pinned Audacity source and apply the Android changes.
#   usage: scripts/prepare.sh <destination dir>
set -eu
PORT=$(cd "$(dirname "$0")/.." && pwd)
DEST=$1
COMMIT=ab5e9a663bc55980aa7f8d4011b4033360bdea84

git init -q "$DEST"
git -C "$DEST" fetch -q --depth 1 https://github.com/audacity/audacity.git "$COMMIT"
git -C "$DEST" checkout -q FETCH_HEAD
git -C "$DEST" submodule update -q --init --depth 1 muse muse_deps

git -C "$DEST" apply "$PORT/patches/audacity.patch"
git -C "$DEST/muse" apply "$PORT/patches/muse.patch"
git -C "$DEST/muse_deps" apply "$PORT/patches/muse_deps.patch"
cp -R "$PORT/port/android" "$DEST/android"
cp "$PORT"/port/card/cardaccess* "$DEST/src/app/"
# the app icon is Audacity's own, taken from the source
mkdir -p "$DEST/android/res/drawable-nodpi"
cp "$DEST/share/icons/AppIcon/AU4_AppIcon_512x512.png" "$DEST/android/res/drawable-nodpi/ic_launcher_art.png"
echo "Prepared $DEST"
