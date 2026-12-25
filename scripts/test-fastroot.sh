#!/usr/bin/env bash
# fastroot with what fastroot/ changes in it, set up as the app sets up its Linux: a note's /work and /root are folders from
# outside, Android's rules hold, and the system was used with PRoot before. On an arm64 computer; needs libtalloc-dev libfuse3-dev fuse3 gawk.
set -uo pipefail
cd "$(dirname "$0")/.."; T=$HOME/fr-test; mkdir -p "$T"/{tmp,shm,home,work,kept,phone,root}; T=$(readlink -f "$T")
bash scripts/build-proot-android.sh host & bash scripts/fetch-linux.sh image; wait $! || exit 1
git clone -q https://github.com/spizganed/fastroot "$T/fr" && git -C "$T/fr" checkout -q d84cc8b2bfcce5742dd7fed2fd522019e1a120a5 && patch -s -d "$T/fr" -p1 <fastroot/fastroot.patch && make -s -C "$T/fr" CC=gcc 2>"$T/make" || { cat "$T/make"; exit 1; }
gcc -O2 -o "$T/likeandroid" scripts/trial/likeandroid.c; cc -O2 -o "$T/weakfs" proot/test/weakfs.c $(pkg-config --cflags --libs fuse3) && "$T/weakfs" "$T/kept" "$T/phone" -o fsname=weakfs
R=$T/root; tar -xJf build/linux-host/linux.txz -C "$R" --no-same-owner; chmod -R u+rwX "$R"; mkdir -p "$R/work" "$R/sdcard" "$R/.l2s"
rm -f "$R/etc/resolv.conf"; echo 'nameserver 8.8.8.8' >"$R/etc/resolv.conf"
printf 'APT::Sandbox::User "root";\nAPT::Install-Recommends "false";\nAPT::Get::Assume-Yes "true";\nDpkg::Use-Pty "0";\n' >"$R/etc/apt/apt.conf.d/99pervestiga"
cp engine/src/main/resources/linux/get engine/src/test/resources/{get,links,phone-files}.sh engine/src/test/resources/names.py "$R/tmp/"
E=(HOME=/root USER=root PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/root/.local/bin LANG=C.UTF-8 TERM=xterm DEBIAN_FRONTEND=noninteractive PIP_ROOT_USER_ACTION=ignore)
old() { env -i PROOT_TMP_DIR="$T/tmp" ${KEEP:+PROOT_L2S_DIR="$R/.l2s"} PROOT_PHONE_FILES="$T/phone" build/linux-host/proot-phone --link2symlink --kill-on-exit -0 -r "$R" -b /dev -b "$T/shm:/dev/shm" -b /proc -b /sys -b "$T/home:/root" -b "$T/work:/work" -b "$T/phone:/sdcard" -w /work /usr/bin/env -i "${E[@]}" /bin/bash -c "$1"; }
l=$R/usr/lib/aarch64-linux-gnu; libs=$l:$R/usr/lib:$R/usr/local/lib
new() { env -i FR_ROOT="$R" FR_SHIM="$T/fr/libfastroot.so" FR_LAUNCH="$T/fr/fastroot-launch" FR_LIBPATH="$libs" FR_EXE=/usr/bin/env ${ERRS:+FR_ERRS="$T/errs"} \
  FR_BINDS="/dev/fd=/proc/self/fd;/dev/shm=$T/shm;/root=$T/home;/work=$T/work;/sdcard=$T/phone!" "$T/likeandroid" "$T/fr/fastroot-launch" "$l/ld-linux-aarch64.so.1" --library-path "$libs" --preload "$T/fr/libfastroot.so" \
  "$R/usr/bin/env" -i "${E[@]}" /bin/bash -c "umask 022; cd /work; $1"; }
part() { echo "== $1"; local s=$(date +%s); "$2" "$3" 2>&1 </dev/null | tail -${4:-40} | cut -c1-300; echo "-- $1: $(($(date +%s) - s)) s"; }
KEEP=1; part "used with PRoot" old 'apt-get -qq update; apt-get install -y -qq git >/dev/null 2>&1; pip install -q uv 2>/dev/null; mkdir -p up && cd up && echo x >a && ln a b && ln a /root/up-c && ln a /usr/up-d && git init -q g && cd g && git config user.name a && git config user.email a@b.c && echo 1 >f && git add f && git commit -qm m && cd .. && git clone -q g h && uv venv -q v && uv pip install -q --link-mode hardlink --python v/bin/python requests rich; echo made $?'
cat >"$R/tmp/after.sh" <<'I'
cd /work/up; is() { [ "$2" = "$3" ] && echo "ok $1" || echo "WRONG $1: [$3]"; }
is names "x x x x" "$(echo $(cat a b /root/up-c /usr/up-d))"; is count 4 "$(stat -c %h a)"; echo y >>b; is through "x y" "$(echo $(cat /usr/up-d))"
is venv fine "$(v/bin/python -c 'import requests, rich; print("fine")' 2>&1)"; is git "1" "$(git -C h log --oneline | wc -l)"; is more fine "$(uv pip install -q --python v/bin/python idna flask 2>&1; v/bin/python -c 'import flask; print("fine")' 2>&1)"
mv /work/up /work/up2; cd /work/up2; rm -rf g a; is moved "x y" "$(echo $(cat b))"; is fsck "" "$(git -C h fsck 2>&1 | grep -v dangling)"; rm b /root/up-c; is left "x y" "$(echo $(cat /usr/up-d))"
I
part "the same system in the new engine" new 'bash /tmp/after.sh'
part "and back in PRoot" old 'cd /work/up2 && cat /usr/up-d && v/bin/python -c "import requests, flask; print(\"fine\")"; git -C h log --oneline | wc -l'
part "links in the note's folders" new 'bash /tmp/links.sh /work /root /tmp'
part "links from work to home" new 'bash /tmp/links.sh /root /work'
part "many at once" new 'python3 /tmp/names.py /work 1000'
part "owners and modes in work" new 'echo a >o; chown 5:6 o; echo "chown $?"; chmod 755 o; stat -c "%a" o; mkdir t; cd t; echo b >b; cd ..; tar cf t.tar t --owner=9 --group=9; rm -r t; tar xf t.tar; echo "tar $?"; cat t/b; printf "#!/bin/sh\necho ran\n" >s; chmod +x s; ./s; cp /bin/echo own; ./own copied; readlink /proc/self/cwd; pwd -P; python3 -c "import os; print(os.getcwd(), os.path.realpath(\"o\"))"'
echo token >"$T/secret"
part "the app's own files" new "cat $T/secret; cat /proc/self/root$T/secret; ln -s $T/secret l; cat l; cat ../../../../../..$T/secret; python3 -c 'print(open(\"/proc/self/cwd/../secret\").read())' 2>&1 | tail -1; ls /proc/self/root | head -3"
part "installs and stopped installs" new 'bash /tmp/get.sh /tmp/get'
part "a terminal" new 'script -qefc "tty; stty size; echo typed" /dev/null; python3 -c "import multiprocessing as m; print(m.Pool(4).map(abs,[-1,-2]))"'
part "claude again" new 'ls -la /root/.local/bin; readlink -f /root/.local/bin/claude; /root/.local/bin/claude --version'
part "nested and back" new 'cd /work; mkdir -p n1/n2; cd n1/n2; ls ../../../etc/hostname ; cat ../../../etc/debian_version; ln -s /etc/debian_version dv; cat dv; ln -s ../../../etc deb; ls deb/debian_version; cd /; ls -d work root; cat work/n1/n2/dv; cd root/../work/n1; pwd -P; find /work/n1 -name dv; realpath /work/n1/n2/dv'
part "phone files" new 'bash /tmp/phone-files.sh /sdcard/Documents/test' 60
part "phone files of one engine in the other" old 'cd /sdcard/Documents/test && cat l g/b && ls -l g/b && . env/bin/activate && python -c "import numpy; print(numpy.arange(3).sum())"; ln -s /etc/debian_version made'
part "and back" new 'cd /sdcard/Documents/test && cat made && readlink made && stat -c "%F %a %U %s" made && stat -L -c "%F %a" made && ls -la | head -5; chown 5:6 f; echo $?; chmod 600 f; echo $?; cp -a g /work/g3 && git -C /work/g3 status -s | head -3; cp -a /work/g3 g4 && git -C g4 fsck; tar xf /work/t.tar && cat t/b; rm -rf g4 env; ls env'
part "speed there" new 'cd /sdcard/Documents/test; time (for i in $(seq 200); do /bin/true; done); time find . | wc -l' 
(new 'sleep 300 & sleep 301' & p=$!; sleep 2; pgrep -af 'sleep 30[01]' | cut -c1-120; ps -o pid,ppid,pgid,sid,comm -e | grep -i 'sleep\|bash' | tail -5; pkill -f 'sleep 30[01]'; wait $p)
fusermount3 -uz "$T/phone"
