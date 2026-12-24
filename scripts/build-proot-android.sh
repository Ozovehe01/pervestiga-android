#!/usr/bin/env bash
# Builds PRoot, the program the workspace's Linux runs under, for Android with what proot/ adds to it
# (proot/phone_files.c: the phone's own files behave as on a computer's disk; proot/proot.patch: that, and names
# of a file that can't be lost while others use it), and puts it where the APK picks it up: app/src/main/jniLibs/<abi>/libproot.so and its loader(s).
#   scripts/build-proot-android.sh        for phones and the emulator
#   scripts/build-proot-android.sh host   for this machine, to try it: build/linux-host/proot-phone (needs libtalloc-dev)
# The source is Termux's PRoot at the version in scripts/linux.lock, sha256-checked (GPL-2.0; proot/ is too).
# Needs: the Android NDK ($ANDROID_NDK_LATEST_HOME or $ANDROID_NDK_HOME), make, gawk, curl, dpkg-deb, unzip.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$PWD
API=26 # the app's minSdk
lock() { grep "^$1=" scripts/linux.lock | cut -d= -f2-; }
sum() { echo "$2  $1" | sha256sum -c --quiet -; }
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
read -r url want <<< "$(lock proot.source)"
curl -fsSL --retry 4 -o "$T/proot.zip" "$url"; sum "$T/proot.zip" "$want"
unzip -q "$T/proot.zip" -d "$T/source"
SRC=$(ls -d "$T"/source/*/)
VERSION=$(basename "$SRC" | sed 's/^proot-//')
patch -s -d "$SRC" -p1 < proot/proot.patch
mkdir -p "$SRC/src/extension/phone_files"; cp proot/phone_files.[ch] "$SRC/src/extension/phone_files/"
if [ "${1:-}" = host ]; then
  # An arm64 computer's compiler makes no 32-bit programs: this copy runs 64-bit ones only.
  [ "$(uname -m)" = x86_64 ] || sed -i '/define HAS_LOADER_32BIT/d' "$SRC/src/arch.h"
  make -s -C "$SRC/src" -j"$(nproc)" CFLAGS="-O2 -w -DVERSION='\"$VERSION\"'" >/dev/null
  mkdir -p build/linux-host; install -m 755 "$SRC/src/proot" build/linux-host/proot-phone; exit 0
fi
NDK=${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME}}
mkdir "$T/bin"; ln -s "$(command -v gawk)" "$T/bin/awk"; export PATH="$T/bin:$PATH" # PRoot's makefile says awk and means gawk
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
one() { # termux arch, clang target, abi
  local w="$T/$1" d="$ROOT/app/src/main/jniLibs/$3" p url want
  cp -r "$SRC/src" "$w"
  for p in talloc shmem; do
    read -r url want <<< "$(lock "$p.$1")"
    curl -fsSL --retry 4 -o "$w/$p.deb" "https://packages.termux.dev/apt/termux-main/$url"
    sum "$w/$p.deb" "$want"; dpkg-deb -x "$w/$p.deb" "$w/deps"
  done
  local u="$w/deps/data/data/com.termux/files/usr"
  # PRoot has no use for the names Termux's folders have; the app says where everything is.
  make -s -C "$w" -j4 CC="$TC/$2$API-clang" LD="$TC/$2$API-clang -Wl,-z,max-page-size=16384" STRIP="$TC/llvm-strip" OBJCOPY="$TC/llvm-objcopy" OBJDUMP="$TC/llvm-objdump" GIT=false \
    PROOT_WITH_LIBANDROID_SHMEM=true PROOT_UNBUNDLE_LOADER=/none \
    CPPFLAGS="-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -I. -I./ -I$u/include -DARG_MAX=131072 -DVERSION='\"$VERSION\"'" \
    CFLAGS="-O2 -w -Wimplicit-function-declaration -Wno-error=implicit-function-declaration -DWITH_LIBANDROID_SHMEM -DPROOT_UNBUNDLE_LOADER='\"/none\"'" \
    LDFLAGS="-L$u/lib -ltalloc -landroid-shmem -Wl,-z,noexecstack" >/dev/null
  mkdir -p "$d"
  "$TC/llvm-strip" -o "$w/out" "$w/proot"
  # Android unpacks only names ending in .so: libtalloc.so.2 goes by a shorter one, as in fetch-linux.sh (same bytes, padded).
  python3 -I - "$w/out" "$d/libproot.so" <<'PY'
import sys
b = open(sys.argv[1], "rb").read()
old = b"libtalloc.so.2\0"
assert b.count(old) == 1, b.count(old)
open(sys.argv[2], "wb").write(b.replace(old, b"libtalloc.so\0\0\0"))
PY
  "$TC/llvm-strip" -o "$d/libproot-loader.so" "$w/loader/loader"
  [ -f "$w/loader/loader-m32" ] && "$TC/llvm-strip" -o "$d/libproot-loader32.so" "$w/loader/loader-m32"
  chmod 755 "$d"/libproot*.so
  echo "proot $VERSION ($1)"
}
one aarch64 aarch64-linux-android arm64-v8a
one arm armv7a-linux-androideabi armeabi-v7a
one x86_64 x86_64-linux-android x86_64
