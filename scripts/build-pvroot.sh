#!/usr/bin/env bash
# Builds pvroot (pvroot/README.md) on a 64-bit ARM Linux computer, once for the app and the tests, so that what is
# tested is what is shipped: app/src/main/jniLibs/arm64-v8a/libpvroot.so and libpvroot-launch.so.
# The source is the commit in scripts/linux.lock, which its number proves. Needs git, gcc, make.
set -euo pipefail
cd "$(dirname "$0")/.."
[ "$(uname -m)" = aarch64 ] || { echo "pvroot is built on arm64"; exit 1; }
read -r url commit <<< "$(grep '^pvroot.source=' scripts/linux.lock | cut -d= -f2-)"
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
git init -q "$T"; git -C "$T" fetch -q --depth 1 "$url" "$commit"; git -C "$T" checkout -q FETCH_HEAD
[ "$(git -C "$T" rev-parse HEAD)" = "$commit" ]
patch -s -d "$T" -p1 < pvroot/pvroot.patch
make -s -C "$T" CC=gcc
d=app/src/main/jniLibs/arm64-v8a; mkdir -p "$d"
strip -o "$d/libpvroot.so" "$T/libfastroot.so"; strip -o "$d/libpvroot-launch.so" "$T/fastroot-launch"; chmod 755 "$d"/libpvroot*.so
echo "pvroot $(cat "$d"/libpvroot*.so | sha256sum | cut -c1-12)"
