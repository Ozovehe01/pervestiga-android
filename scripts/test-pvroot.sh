#!/usr/bin/env bash
# pvroot as the app sets it up: a note's /work and /root are folders from outside, /sdcard is on a disk that refuses what
# Android's refuses (proot/test/weakfs.c), what Android's rules refuse an app is refused (pvroot/test/likeandroid.c), and
# PRoot used the same system before, and does after. On an ARM computer, after scripts/build-pvroot.sh.
# With a name, only that group: files, threads, folders, programs, older.
# SLOW: how many times longer everything may take, on a machine that is.
#   needs libtalloc-dev libfuse3-dev fuse3 gawk
set -uo pipefail
cd "$(dirname "$0")/.."; T=$(readlink -f "$(mktemp -d "$HOME/pvroot.XXXX")"); mkdir "$T"/{tmp,shm,home,work,kept,phone,root}
odd=$T/$(printf 'a;b=c\\d !'); mkdir "$odd"; long=$T/$(printf '%0200d' 1)/$(printf '%0200d' 2); mkdir -p "$long"
trap 'fusermount3 -uz "$T/phone" 2>/dev/null; chmod -R u+rwx "$T"; rm -rf "$T"' EXIT
bash scripts/build-proot-android.sh host & bash scripts/fetch-linux.sh image; wait $! || exit 1
lib=$PWD/app/src/main/jniLibs/arm64-v8a
gcc -O2 -o "$T/likeandroid" pvroot/test/likeandroid.c; cc -O2 -o "$T/weakfs" proot/test/weakfs.c $(pkg-config --cflags --libs fuse3) && "$T/weakfs" "$T/kept" "$T/phone" -o fsname=weakfs || exit 1
R=$T/root; tar -xJf build/linux-host/linux.txz -C "$R" --no-same-owner; chmod -R u+rwX "$R"; mkdir -p "$R/work" "$R/sdcard" "$R/.l2s"
cat /etc/resolv.conf >"$T/dns"; rm -f "$R/etc/resolv.conf"; echo 'nameserver 8.8.8.8' >"$R/etc/resolv.conf"
printf 'APT::Sandbox::User "root";\nAPT::Install-Recommends "false";\nAPT::Get::Assume-Yes "true";\nDpkg::Use-Pty "0";\n' >"$R/etc/apt/apt.conf.d/99pervestiga"
cp engine/src/main/resources/linux/{get,gh} engine/src/test/resources/{check,get,gh,links,phone-files,both}.sh engine/src/test/resources/names.py engine/src/test/resources/threads.py "$R/tmp/"
E=(HOME=/root USER=root PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/root/.local/bin LANG=C.UTF-8 TERM=xterm DEBIAN_FRONTEND=noninteractive PIP_ROOT_USER_ACTION=ignore "SLOW=${SLOW:-1}")
old() { env -i PROOT_TMP_DIR="$T/tmp" PROOT_L2S_DIR="$R/.l2s" PROOT_PHONE_FILES="$T/phone" build/linux-host/proot-phone --link2symlink --kill-on-exit -0 -r "$R" -b /dev -b "$T/shm:/dev/shm" -b /proc -b /sys -b "$T/home:/root" -b "$T/work:/work" -b "$T/phone:/sdcard" -w /work /usr/bin/env -i "${E[@]}" /bin/bash -c "$1"; }
l=$R/usr/lib/aarch64-linux-gnu; libs=$l:$R/usr/lib:$R/usr/local/lib
new() { env -i ${OLD:+OLD=1} FR_ROOT="$R" FR_SHIM="$lib/libpvroot.so" FR_LAUNCH="$lib/libpvroot-launch.so" FR_LIBPATH="$libs" FR_EXE=/usr/bin/env \
  FR_BINDS="/dev/fd=/proc/self/fd;/dev/stdin=/proc/self/fd/0;/dev/stdout=/proc/self/fd/1;/dev/stderr=/proc/self/fd/2;/dev/shm=$T/shm;/root=$T/home;/work=$T/work;/sdcard=$T/phone!;/work/a\\;b\\=c\\\\d \\!=${T}/a\\;b\\=c\\\\d \\!;/work/$(printf '%0200d' 1)=$long" "$T/likeandroid" "$lib/libpvroot-launch.so" "$l/ld-linux-aarch64.so.1" --library-path "$libs" --preload "$lib/libpvroot.so" \
  "$R/usr/bin/env" -i "${E[@]}" /bin/bash -c "umask 022; cd /work; $1"; }
failed=0 only=${1:-}
group() { [ -z "$only" ] || [ "$only" = "$1" ]; }
part() { # what, with which, what its last line says, command
  local s=$SECONDS said; said=$("$2" "$4" 2>&1 </dev/null); if [ "$(tail -1 <<<"$said")" = "$3" ]; then echo "ok: $1 ($((SECONDS - s)) s)"; else failed=1; echo "FAILED: $1"; echo "$said" | tail -40; fi; }
if group files; then
part "the app's own check" new fine 'bash /tmp/check.sh'
rm -rf "${T:?}/work" "${T:?}/home"; mkdir "$T/work" "$T/home"
part "set up with PRoot" old "made" 'bash /tmp/both.sh made'
part "the same files in pvroot" new "ALL GOOD" 'bash /tmp/both.sh used'
[ "$(cat "$T/work/up2/deep/b")" = "x
y" ] && echo "ok: a file with several names, read by the app" || { failed=1; echo "FAILED: a file with several names, read by the app"; }
part "and in PRoot after it" old "ALL GOOD" 'bash /tmp/both.sh after'
part "and once more in pvroot" new "ALL GOOD" 'bash /tmp/both.sh last'
part "files with several names" new "ALL GOOD" 'bash /tmp/links.sh /work /root /tmp'
part "from the note's files to its home" new "ALL GOOD" 'bash /tmp/links.sh /root /work'
fi
if group threads; then
# Eight at a time, each a program of its own: a crash that comes once in many times comes here.
part "threads that come and go" new "16 fine" 'for n in $(seq 16); do python3 /tmp/threads.py /work 25 & [ $((n % 8)) = 0 ] && wait; done 2>&1 | sort | uniq -c | sed "s/^ *//"'
fi
if group files; then
part "many at once" new "updated: new new 2" 'python3 /tmp/names.py /work 3000'
fi
if group folders; then
part "links stay in the system" new "ALL GOOD" 'cd /work; mkdir -p n1/n2; cd n1/n2; is() { [ "$2" = "$3" ] || { echo "$1: $3"; exit 1; }; }; v=$(cat /etc/debian_version); ln -s /etc/debian_version dv; ln -s ../../../etc e; is a "$v" "$(cat dv)"; is b "$v" "$(cat ../../../etc/debian_version)"; is c "$v" "$(cat e/debian_version)"; cd /; is d "$v" "$(cat work/n1/n2/dv)"; cd root/../work/n1; is e /work/n1 "$(pwd -P)"; is f /etc/debian_version "$(realpath /work/n1/n2/dv)"; is g "$(echo root; echo work)" "$(ls -d root work 2>/dev/null || (cd /; ls -d root work))"; echo "ALL GOOD"'
echo token >"$T/secret"
part "folders with any name" new "ALL GOOD" 'cd /work && for d in "a;b=c\d !" "$(printf %0200d 1)"; do echo hi >"$d/f" && (cd "$d" && [ "$(cat f)" = hi ] && ln f g && [ "$(pwd -P)" = "/work/$d" ] && ln -s g l && [ "$(cat l)" = hi ]) || exit 1; done; echo "ALL GOOD"'; [ -f "$odd/f" ] && [ -f "$long/g" ] || failed=1
part "the app's own files are not there" new "ALL GOOD" "cd /work; ln -s $T/secret l; ln -s ../secret m; ln -s /proc/\$PPID/root$T/secret n; ln -s /proc/self/root o; if cat $T/secret /proc/self/root$T/secret /proc/\$PPID/root$T/secret /proc/self/cwd/../secret l m n o$T/secret /root/../secret 2>/dev/null | grep token; then echo there; elif cat o/etc/debian_version /proc/1/root/etc/debian_version >/dev/null; then echo ALL GOOD; fi"
fi
if group programs; then
part "programs that install themselves, and stopped installs" new "ALL GOOD" 'bash /tmp/get.sh /tmp/get'
part "GitHub's own program with the app's connection" new "ALL GOOD" 'bash /tmp/gh.sh /tmp/gh /tmp/get'
fi
if group older; then
# On its own it has none of the programs that the group before leaves.
[ -z "$only" ] || part "git and npm" new "ALL GOOD" 'bash /tmp/get --setup /opt/get; export PATH=$PATH:/opt/get; git --version && npm --version && echo "ALL GOOD"'
part "the phone's own folders" new "ALL GOOD" 'bash /tmp/phone-files.sh /sdcard/Documents/test'
export OLD=1 # Android 9 to 11: kernels without the calls of the last years, which end an app's program there
part "on an older Android: the app's check" new fine 'cd /work && bash /tmp/check.sh'
part "on an older Android: files with several names" new "ALL GOOD" 'bash /tmp/links.sh /work /root /tmp'
part "on an older Android: the phone's own folders" new "ALL GOOD" 'bash /tmp/phone-files.sh /sdcard/Documents/older'
unset OLD
part "one engine's work there in the other" old "hi 3" 'cd /sdcard/Documents/test && . env/bin/activate && echo $(cat l3) $(python -c "import numpy; print(numpy.arange(3).sum())") && ln -s f made' 
fi
exit $failed
