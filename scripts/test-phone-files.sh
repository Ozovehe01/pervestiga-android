#!/usr/bin/env bash
# The phone's files as a computer's disk (proot/phone_files.c), tried on this machine's own chip: the PRoot the app
# ships, built for here, runs the app's Linux over a folder that refuses what Android's storage refuses
# (proot/test/weakfs.c), and engine/src/test/resources/phone-files.sh does there what people do in a folder.
# CI runs it on arm64, the chip phones have, which no Android emulator there can.
#   scripts/test-phone-files.sh      needs libtalloc-dev libfuse3-dev fuse3 gawk, and to be root or have user_allow_other
set -euo pipefail
cd "$(dirname "$0")/.."
bash scripts/build-proot-android.sh host & build=$!
bash scripts/fetch-linux.sh image
wait $build
T=$(mktemp -d); trap 'fusermount3 -uz "$T/phone" 2>/dev/null; chmod -R u+rwx "$T"; rm -rf "$T"' EXIT
mkdir -p "$T"/{root,tmp,kept,phone}
tar -xJf build/linux-host/linux.txz -C "$T/root" --no-same-owner
cc -O2 -o "$T/weakfs" proot/test/weakfs.c $(pkg-config --cflags --libs fuse3)
"$T/weakfs" "$T/kept" "$T/phone" -o "fsname=weakfs"
cp /etc/resolv.conf "$T/root/etc/resolv.conf"; cp engine/src/test/resources/phone-files.sh "$T/root/tmp/"; cp engine/src/test/resources/names.py "$T/root/tmp/"
cp -a "$T/root" "$T/get"; cp engine/src/test/resources/get.sh engine/src/main/resources/linux/get "$T/get/tmp/"
# Behind a proxy with a certificate of its own ($SSL_CERT_FILE), that is trusted in there too.
[ -z "${SSL_CERT_FILE:-}" ] || for r in root get; do cp "$SSL_CERT_FILE" "$T/$r/tmp/ca.crt"; done
ca=(); for n in SSL_CERT_FILE PIP_CERT NODE_EXTRA_CA_CERTS; do ca+=(${SSL_CERT_FILE:+$n=/tmp/ca.crt}); done
in=$T/root
inside() { mkdir -p "$in/.l2s"; env -i PROOT_TMP_DIR="$T/tmp" PROOT_L2S_DIR="$(readlink -f "$in")/.l2s" PROOT_PHONE_FILES="$T/phone" build/linux-host/proot-phone --link2symlink --kill-on-exit -0 -r "$in" -b /dev -b /proc -b /sys -b "$T/phone:/sdcard" ${2:+-b "$2"} -w /root \
  /usr/bin/env -i HOME=/root PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin LANG=C.UTF-8 ${HTTPS_PROXY:+https_proxy=$HTTPS_PROXY} ${HTTP_PROXY:+http_proxy=$HTTP_PROXY} "${ca[@]}" DEBIAN_FRONTEND=noninteractive /bin/bash -c "$1"; }
# Files with several names, there and in folders from outside the system (a note's home and its files).
mkdir "$T/home"; cp engine/src/test/resources/links.sh "$T/root/tmp/"
# Programs that install themselves, in a system of their own, beside the rest.
(in=$T/get; inside "bash /tmp/get.sh /tmp/get" >"$T/got" 2>&1) & got=$!
inside "uname -m; (apt-get -o APT::Sandbox::User=root -qq update && apt-get -o APT::Sandbox::User=root -qq install -y --no-install-recommends git && pip install -q --root-user-action=ignore --disable-pip-version-check 'nodejs-wheel<23') >/tmp/setup 2>&1 || tail -20 /tmp/setup"
inside "python3 /tmp/names.py /root 3000; bash /tmp/phone-files.sh /sdcard/Documents/test" | tee "$T/said"
grep -qx "fine left: 0" "$T/said" && grep -qx "updated: new new 2" "$T/said" && grep -qx "ALL GOOD" "$T/said"
inside "bash /tmp/links.sh /tmp /opt" "$T/home:/opt" | tee "$T/linked"; grep -qx "ALL GOOD" "$T/linked"
wait $got || true; cat "$T/got"; grep -qx "ALL GOOD" "$T/got"
