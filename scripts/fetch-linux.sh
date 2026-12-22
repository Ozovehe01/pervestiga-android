#!/usr/bin/env bash
# Puts the workspace's Linux into app/src/main/jniLibs/<abi>/ (scripts/linux.lock, sha256-checked).
# Everything is named lib*.so because Android unpacks only those, into the one folder an app may run
# programs from: libproot.so, libproot-loader.so (+ -loader32), libtalloc.so, libandroid-shmem.so, and
# libalpine.so, which is Alpine's minirootfs .tar.gz (one per chip, so a phone downloads only its own).
#   scripts/fetch-linux.sh        the app's
#   scripts/fetch-linux.sh host   the engine tests' PRoot, for this machine
set -euo pipefail
cd "$(dirname "$0")/.."
lock() { grep "^$1=" scripts/linux.lock | cut -d= -f2-; }
sum() { echo "$2  $1" | sha256sum -c --quiet -; }
A=$(lock alpine)
if [ "${1:-}" = host ]; then # PRoot for this machine, for the engine tests (build/linux-host/proot)
  [ "$(uname -m)" = x86_64 ] || { echo "no test PRoot for $(uname -m)"; exit 0; }
  read -r url want <<< "$(lock host.x86_64)"
  t=$(mktemp -d); mkdir -p build/linux-host
  curl -fsSL --retry 4 -o "$t/p.apk" "https://dl-cdn.alpinelinux.org/alpine/$url"
  sum "$t/p.apk" "$want"; tar -xzf "$t/p.apk" -C "$t" 2>/dev/null
  install -m 755 "$(ls "$t"/usr/bin/proot*)" build/linux-host/proot; rm -rf "$t"; exit 0
fi
one() { # termux arch, alpine arch, abi
  local d=app/src/main/jniLibs/$3 mark=build/linux-markers/$3 t p url want
  local key; key=$(sha256sum scripts/linux.lock scripts/fetch-linux.sh | sha256sum | cut -d' ' -f1)
  if [ "$(cat "$mark" 2>/dev/null)" = "$key" ] && [ -f "$d/libproot.so" ] && [ -f "$d/libalpine.so" ]; then return 0; fi
  t=$(mktemp -d); mkdir -p "$d" build/linux-markers
  for p in proot talloc shmem; do
    read -r url want <<< "$(lock "$p.$1")"
    curl -fsSL --retry 4 -o "$t/$p.deb" "https://packages.termux.dev/apt/termux-main/$url"
    sum "$t/$p.deb" "$want"; dpkg-deb -x "$t/$p.deb" "$t/$p"
  done
  curl -fsSL --retry 4 -o "$t/alpine.tgz" "https://dl-cdn.alpinelinux.org/alpine/v${A%.*}/releases/$2/alpine-minirootfs-$A-$2.tar.gz"
  sum "$t/alpine.tgz" "$(lock "rootfs.$1")"
  local u=data/data/com.termux/files/usr
  # Android's package manager unpacks only names ending in .so, so libtalloc.so.2 is asked for by a shorter name (same bytes, padded).
  python3 -I - "$t/proot/$u/bin/proot" "$d/libproot.so" "$(ls "$t/talloc/$u"/lib/libtalloc.so.2.*)" "$d/libtalloc.so" <<'PY'
import sys
a = sys.argv[1:]
for src, dst in ((a[0], a[1]), (a[2], a[3])):
    b = open(src, "rb").read()
    old = b"libtalloc.so.2\0"
    assert b.count(old) == 1, (src, b.count(old))
    open(dst, "wb").write(b.replace(old, b"libtalloc.so\0\0\0"))
PY
  cp "$t/proot/$u/libexec/proot/loader" "$d/libproot-loader.so"
  [ -f "$t/proot/$u/libexec/proot/loader32" ] && cp "$t/proot/$u/libexec/proot/loader32" "$d/libproot-loader32.so"
  cp "$t/shmem/$u/lib/libandroid-shmem.so" "$d/libandroid-shmem.so"
  cp "$t/alpine.tgz" "$d/libalpine.so"
  chmod 755 "$d"/lib{proot,proot-loader,talloc,android-shmem}*.so
  rm -rf "$t"; echo "$key" > "$mark"; echo "linux ($3): Alpine $A"
}
one aarch64 aarch64 arm64-v8a & P1=$!
one arm armv7 armeabi-v7a & P2=$!
one x86_64 x86_64 x86_64 & P3=$!
wait $P1; wait $P2; wait $P3
