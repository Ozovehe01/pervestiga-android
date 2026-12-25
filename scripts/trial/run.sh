#!/usr/bin/env bash
# Two ways of running the phone's Linux, side by side on the phone's kind of chip: what people do in a terminal, what goes
# wrong and how long it takes. For choosing between them; nothing of the app.   run.sh proot|fastroot
set -uo pipefail
cd "$(dirname "$0")/../.."; E=$1; T=$HOME/trial; mkdir -p "$T"/{tmp,shm,log}; T=$(readlink -f "$T")
bash scripts/fetch-linux.sh image; mkdir "$T/ready"; tar -xJf build/linux-host/linux.txz -C "$T/ready" --no-same-owner; chmod -R u+rwX "$T/ready"
if [ "$E" = proot ]; then bash scripts/build-proot-android.sh host
else
  git clone -q https://github.com/spizganed/fastroot "$T/fr"; git -C "$T/fr" checkout -q d84cc8b2bfcce5742dd7fed2fd522019e1a120a5; # It clears x0 and then jumps to an address the compiler may have put in x0: said to the compiler.
  sed -i 's/: "r"(nsp), "r"(entry) : "memory");/: "r"(nsp), "r"(entry) : "x0", "memory");/' "$T/fr/launch.c"; git -C "$T/fr" diff --stat; make -s -C "$T/fr" CC=gcc || exit 1
fi
inside() { # system, command
  local r=$1 l=$1/usr/lib/aarch64-linux-gnu; mkdir -p "$r/.l2s"
  local with=(HOME=/root USER=root PATH=/opt/get/.open:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/root/.local/bin:/usr/games:/opt/get LANG=C.UTF-8 TERM=xterm DEBIAN_FRONTEND=noninteractive PIP_ROOT_USER_ACTION=ignore)
  if [ "$E" = proot ]; then
    env -i PROOT_TMP_DIR="$T/tmp" PROOT_L2S_DIR="$r/.l2s" build/linux-host/proot-phone --link2symlink --kill-on-exit -0 -r "$r" -b /dev -b "$T/shm:/dev/shm" -b /proc -b /sys -w /root /usr/bin/env -i "${with[@]}" /bin/bash -c "$2"
  else
    /usr/bin/env -i ${WITH:-} FR_ROOT="$r" FR_SHIM="$T/fr/libfastroot.so" FR_LAUNCH="$T/fr/fastroot-launch" FR_LIBPATH="$l:$r/usr/lib:$r/usr/local/lib" FR_EXE=/usr/bin/env FR_LOG="$T/log/fr" \
      FR_BINDS="/dev/fd=/proc/self/fd;/dev/shm=$T/shm" ${FIRST:-} "$T/fr/fastroot-launch" "$l/ld-linux-aarch64.so.1" --library-path "$l:$r/usr/lib:$r/usr/local/lib" --preload "$T/fr/libfastroot.so" \
      "$r/usr/bin/env" -i "${with[@]}" /bin/bash -c "umask 022; cd /root; $2"
  fi
}
# Where it stops, and the first way of starting it that works.
if [ "$E" = fastroot ]; then
  uname -r; gcc --version | head -1; gcc -O2 -o "$T/likeandroid" scripts/trial/likeandroid.c || exit 1
  way() { # name, first, with
    export FIRST=$2 WITH=$3; local out; out=$(WITH="$3 FR_DEBUG=1" inside "$T/ready" 'id -u; uname -m; ls / | wc -l; python3 -c "print(6*7)"' 2>&1); echo "WAY $1: ${out//$'\n'/ | }" | cut -c1-900
    local pc; pc=$(grep -o 'pc=[0-9a-f]*' <<<"$out" | head -1 | cut -c4-)
    [ -z "$pc" ] || objdump -d --start-address=$((0x$pc - 32)) --stop-address=$((0x$pc + 12)) "$T/fr/fastroot-launch" 2>/dev/null | tail -14
    grep -qx 42 <<<"$out"
  }
  works=
  for w in "as on Android|$T/likeandroid|" "plain||" "as on Android, old start|$T/likeandroid|FR_KEXEC=0" "old start||FR_KEXEC=0"; do
    IFS='|' read -r n f e <<<"$w"; way "$n" "$f" "$e" && { echo "WORKS: $n"; works=1; break; }
  done
  [ -n "$works" ] || { echo "No way of starting it works here"; exit 1; }
fi
rm -f "$T/ready/etc/resolv.conf"; printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' >"$T/ready/etc/resolv.conf"
printf 'APT::Sandbox::User "root";\nAPT::Install-Recommends "false";\nAcquire::Languages "none";\nDpkg::Use-Pty "0";\nAPT::Get::Assume-Yes "true";\n' >"$T/ready/etc/apt/apt.conf.d/99pervestiga"
printf '#!/bin/sh\nexec "$@"\n' >"$T/ready/usr/local/bin/sudo"; chmod +x "$T/ready/usr/local/bin/sudo"
cp engine/src/main/resources/linux/get engine/src/test/resources/{get,links}.sh "$T/ready/tmp/"
inside "$T/ready" 'id; uname -m; bash /tmp/get --setup /opt/get; /opt/get/.open/apt-get update -qq; echo ready $?' 2>&1 | tail -20
cp scripts/trial/speed.sh "$T/ready/tmp/"; for i in 1 2; do cp -a "$T/ready" "$T/s$i"; echo "SPEED $i"; inside "$T/s$i" 'bash /tmp/speed.sh' 2>&1 | grep '^S '; chmod -R u+rwX "$T/s$i"; rm -rf "$T/s$i"; done
if [ "$E" = fastroot ]; then
  cp -a "$T/ready" "$T/c"; cp "$T/fr/compat.sh" "$T/c/tmp/"; echo "ITS OWN CHECKS"
  FR_NONE=1 inside "$T/c" 'apt-get install -y -qq gcc libc6-dev git python3 >/dev/null 2>&1; timeout 900 sh /tmp/compat.sh' >"$T/log/compat" 2>&1 </dev/null; echo "ended $?"
  grep -c PASS "$T/log/compat"; grep -v PASS "$T/log/compat" | cut -c1-220 | head -60
fi
one() {
  local n=${1%%|*} c=${1#*|} s e; cp -a "$T/ready" "$T/$n"; s=$(date +%s%N)
  export -f inside; export E T; timeout -s KILL 420 bash -c 'inside "$@"' _ "$T/$n" "$c" >"$T/log/$n" 2>&1 </dev/null; e=$?
  echo "$([ $e = 0 ] && echo ok || echo BAD) $n $((($(date +%s%N) - s) / 100000000)) $e" >>"$T/result"
  chmod -R u+rwX "$T/$n" 2>/dev/null; rm -rf "$T/$n"
}
while IFS= read -r l; do one "$l" & while [ "$(jobs -rp | wc -l)" -ge 2 ]; do wait -n; done; done <scripts/trial/list; wait
echo "RESULT $E (tenths of a second)"; sort -k2 "$T/result" | sed 's/^/R /'
for f in "$T"/log/*; do case ${f##*/} in fr|compat) ;; *) echo "L ${f##*/}: $(grep -v '^$' "$f" | tail -1 | cut -c1-140)";; esac; done
grep '^BAD' "$T/result" | while read -r _ n _; do echo "=== $n"; tail -25 "$T/log/$n" | cut -c1-300; done
[ ! -f "$T/log/fr" ] || { echo "=== what it says was refused"; cut -d' ' -f3- "$T/log/fr" | sort | uniq -c | sort -rn | head -40; }
