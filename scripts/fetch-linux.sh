#!/usr/bin/env bash
# Puts the workspace's Linux into app/src/main/jniLibs/<abi>/ (scripts/linux.lock, sha256-checked).
# Everything is named lib*.so because Android unpacks only those, into the one folder an app may run
# programs from: libproot.so and libproot-loader.so (+ -loader32), which scripts/build-proot-android.sh builds,
# the two libraries PRoot uses (libtalloc.so, libandroid-shmem.so), and liblinux.so, which is the system
# itself, a .tar.gz (one per chip, so a phone downloads only its own):
# Debian with Python and pip, the same image the cloud machine starts from (python:3.12-slim), so what
# installs there installs here.
#   scripts/fetch-linux.sh        the app's
#   scripts/fetch-linux.sh host   the engine tests' PRoot, for this machine
#   scripts/fetch-linux.sh image  the system alone, for this machine's chip (build/linux-host/linux.tgz)
set -euo pipefail
cd "$(dirname "$0")/.."
lock() { grep "^$1=" scripts/linux.lock | cut -d= -f2-; }
sum() { echo "$2  $1" | sha256sum -c --quiet -; }
# A layer of the image, by its sha256, from whichever registry answers.
layer() { # sha256, file
  local host t
  for host in public.ecr.aws/docker/library mirror.gcr.io/library; do
    case $host in
      public*) t=$(curl -fsSL --retry 4 "https://public.ecr.aws/token/?scope=repository:docker/library/python:pull&service=public.ecr.aws" | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])') || continue ;;
      *) t="" ;;
    esac
    curl -fsSL --retry 4 ${t:+-H "Authorization: Bearer $t"} -o "$2" "https://${host%%/*}/v2/${host#*/}/python/blobs/sha256:$1" && sum "$2" "$1" && return 0
  done
  return 1
}
if [ "${1:-}" = host ]; then # PRoot for this machine, for the engine tests (build/linux-host/proot)
  [ "$(uname -m)" = x86_64 ] || { echo "no test PRoot for $(uname -m)"; exit 0; }
  read -r url want <<< "$(lock host.x86_64)"
  t=$(mktemp -d); mkdir -p build/linux-host
  curl -fsSL --retry 4 -o "$t/p.apk" "https://dl-cdn.alpinelinux.org/alpine/$url"
  sum "$t/p.apk" "$want"; tar -xzf "$t/p.apk" -C "$t" 2>/dev/null
  install -m 755 "$(ls "$t"/usr/bin/proot*)" build/linux-host/proot; rm -rf "$t"; exit 0
fi
# Python 3.12 of this machine compiles Python's own modules; without one the phone compiles them as it goes.
PY=$(command -v python3.12 || echo -)
system() { # termux arch, out: the system itself, from the image's layers
  local d p n=0 layers=(); d=$(mktemp -d)
  for p in $(lock "image.$1"); do n=$((n + 1)); layer "$p" "$d/layer.$n"; layers+=("$d/layer.$n"); done
  python3 -I scripts/linux-image.py "$2" "$PY" "${layers[@]}"; rm -rf "$d"
}
if [ "${1:-}" = image ]; then mkdir -p build/linux-host; system "$(uname -m)" build/linux-host/linux.tgz; exit 0; fi
one() { # termux arch, abi
  local d=app/src/main/jniLibs/$2 mark=build/linux-markers/$2 t p url want
  local key; key=$(cat scripts/linux.lock scripts/fetch-linux.sh scripts/linux-image.py | sha256sum | cut -d' ' -f1)
  if [ "$(cat "$mark" 2>/dev/null)" = "$key" ] && [ -f "$d/libtalloc.so" ] && [ -f "$d/liblinux.so" ]; then return 0; fi
  t=$(mktemp -d); mkdir -p "$d" build/linux-markers
  for p in talloc shmem; do
    read -r url want <<< "$(lock "$p.$1")"
    curl -fsSL --retry 4 -o "$t/$p.deb" "https://packages.termux.dev/apt/termux-main/$url"
    sum "$t/$p.deb" "$want"; dpkg-deb -x "$t/$p.deb" "$t/$p"
  done
  local u=data/data/com.termux/files/usr
  # Android's package manager unpacks only names ending in .so, so libtalloc.so.2 is asked for by a shorter name (same bytes, padded).
  python3 -I - "$(ls "$t/talloc/$u"/lib/libtalloc.so.2.*)" "$d/libtalloc.so" <<'PY'
import sys
b = open(sys.argv[1], "rb").read()
old = b"libtalloc.so.2\0"
assert b.count(old) == 1, b.count(old)
open(sys.argv[2], "wb").write(b.replace(old, b"libtalloc.so\0\0\0"))
PY
  cp "$t/shmem/$u/lib/libandroid-shmem.so" "$d/libandroid-shmem.so"
  system "$1" "$t/linux.tgz"
  rm -f "$d/libalpine.so"; mv "$t/linux.tgz" "$d/liblinux.so"
  chmod 755 "$d"/lib{talloc,android-shmem}.so
  rm -rf "$t"; echo "$key" > "$mark"; echo "linux ($2)"
}
one aarch64 arm64-v8a & P1=$!
one arm armeabi-v7a & P2=$!
one x86_64 x86_64 & P3=$!
wait $P1; wait $P2; wait $P3
