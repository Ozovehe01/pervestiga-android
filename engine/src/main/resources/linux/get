#!/bin/bash
# The everyday tools of Debian, each installed from Debian the first time it is asked for: every name below
# is a link to this file, in a folder at the very end of PATH, so the real program always comes first.
# Only Debian's, and Node.js from its makers: anything else is installed as on any computer, with pip, npm or its own installer.
# The phone's Linux and the cloud machine both use it (both are Debian). `pv_get.sh --setup <folder>` makes the links.
set -u
of() { # command -> how it is had: Debian's packages, link:<another name of a program>:<its package>, or node
  case "$1" in
    git) echo git ;;
    adb|fastboot) echo "$1" ;;
    gh) echo gh ;;
    node|npm|npx) echo node ;;
    gcc|g++|cc|c++|make|cpp|ld|as|ar) echo build-essential ;;
    gfortran|clang|cmake|gdb|valgrind|autoconf|automake|bison|flex|ninja|pkg-config) case "$1" in ninja) echo ninja-build ;; *) echo "$1" ;; esac ;;
    curl|wget|jq|less|tree|file|rsync|zip|unzip|tmux|screen|htop|nano|bc|lsof|strace|ffmpeg|pandoc|graphviz|parallel|entr|fzf|ncdu|figlet|cowsay) echo "$1" ;;
    dot) echo graphviz ;;
    vim|vi) echo vim ;;
    nvim) echo neovim ;;
    emacs) echo emacs-nox ;;
    rg) echo ripgrep ;;
    fd) echo link:fdfind:fd-find ;;
    bat) echo link:batcat:bat ;;
    ssh|scp|sftp|ssh-keygen|ssh-agent|ssh-add) echo openssh-client ;;
    ps|top|free|pkill|pgrep|watch|uptime) echo procps ;;
    killall|pstree) echo psmisc ;;
    ping) echo iputils-ping ;;
    ip|ss) echo iproute2 ;;
    ifconfig|netstat) echo net-tools ;;
    dig|nslookup|host) echo bind9-dnsutils ;;
    nc) echo netcat-openbsd ;;
    sqlite3|redis-cli|psql) case "$1" in sqlite3) echo sqlite3 ;; psql) echo postgresql-client ;; *) echo redis-tools ;; esac ;;
    java|javac|jar) echo default-jdk-headless ;;
    mvn) echo maven ;;
    gradle) echo gradle ;;
    go|gofmt) echo golang-go ;;
    rustc|cargo) echo "rustc cargo" ;;
    ruby|irb|gem) echo ruby-full ;;
    php) echo php-cli ;;
    lua) echo lua5.4 ;;
    R|Rscript) echo r-base-core ;;
    octave) echo octave ;;
    pdftotext|pdftoppm|pdfinfo) echo poppler-utils ;;
    convert|magick|identify) echo imagemagick ;;
    tesseract) echo tesseract-ocr ;;
    pdflatex|xelatex|latexmk) echo "texlive-latex-recommended texlive-latex-extra texlive-xetex latexmk" ;;
    gpg) echo gnupg ;;
    xz) echo xz-utils ;;
    7z) echo 7zip ;;
    patch|diffstat|dos2unix|gettext|expect|bzip2|zstd|time) echo "$1" ;;
    locale-gen|crontab) case "$1" in locale-gen) echo locales ;; *) echo cron ;; esac ;;
    *) return 1 ;;
  esac
}
NAMES="git adb fastboot gh node npm npx gcc g++ cc c++ make cpp ld as ar gfortran clang cmake gdb valgrind autoconf automake bison flex ninja pkg-config curl wget jq less tree file rsync zip unzip tmux screen htop nano bc lsof strace ffmpeg pandoc dot parallel entr fzf ncdu figlet cowsay vim vi nvim emacs rg fd bat ssh scp sftp ssh-keygen ssh-agent ssh-add ps top free pkill pgrep watch uptime killall pstree ping ip ss ifconfig netstat dig nslookup host nc sqlite3 redis-cli psql java javac jar mvn gradle go gofmt rustc cargo ruby irb gem php lua R Rscript octave pdftotext pdftoppm pdfinfo convert magick identify tesseract pdflatex xelatex latexmk gpg xz 7z patch diffstat dos2unix gettext expect bzip2 zstd time locale-gen crontab"

me=$(readlink -f "$0")
if [ "${1:-}" = --setup ]; then
  mkdir -p "$2"
  # A copy that may be run: this file may have been put here as plain text, and nothing finds a command in that.
  cp -f "$me" "$2/.get" && chmod 755 "$2/.get" || exit 1
  for n in $NAMES; do ln -sf .get "$2/$n"; done
  # Names an earlier version had.
  for l in "$2"/*; do [ -L "$l" ] && case " $NAMES " in *" ${l##*/} "*) ;; *) rm -f "$l" ;; esac; done
  # What opens a page comes before any other of its name: the others look for a screen on this machine (pv_shell.sh).
  mkdir -p "$2/.open"
  # So does Debian's installer: it finds nothing until it has the list of what there is (below).
  for n in open xdg-open sensible-browser www-browser x-www-browser apt apt-get apt-cache; do ln -sf ../.get "$2/.open/$n"; done
  exit 0
fi

name=${0##*/}
# Debian's lists of programs: asked for again when they are a week old, or didn't all come. With one missing (a
# server being renewed, the internet gone half way) what is installed can be newer than anything listed, and then
# much that needs it can't be installed; the mark says they all came.
lists=${PV_LISTS:-/var/lib/apt/lists}
some() { compgen -G "$lists/*Packages*" >/dev/null; }
listed() { some && [ -n "$(find "$lists" -maxdepth 1 -name .pv-all -mtime -7 2>/dev/null)" ]; }
# Debian's copies on two networks: what the first can't give (it is down, or half renewed), the second is asked for,
# and one that doesn't answer isn't waited for at every file. Only where the machine still has the sources it came with.
fetch=(-o Acquire::Retries=1 -o Acquire::http::Timeout=15)
servers() {
  local at=${PV_APT:-/etc/apt} first=deb.debian.org second=cdn-aws.deb.debian.org d
  local from=$at/sources.list.d/debian.sources ask=/usr/lib/apt/apt-helper to
  grep -q "^URIs: \(http://$first\|mirror+file:$at/mirrors\)/debian" "$from" 2>/dev/null || return 0
  to=$(mktemp)
  [ ! -x "$ask" ] || "$ask" -o Acquire::Retries=0 -o Acquire::http::Timeout=5 download-file "http://$first/debian/README" "$to" >/dev/null 2>&1 || { first=$second second=deb.debian.org; }
  rm -f "$to"
  mkdir -p "$at/mirrors"
  for d in debian debian-security; do
    printf 'http://%s/%s\tpriority:%s\n' "$first" "$d" 1 "$second" "$d" 2 >"$at/mirrors/$d.list" &&
      sed -i "s#^URIs: http://deb.debian.org/$d\$#URIs: mirror+file:$at/mirrors/$d.list#" "$from"
  done
}
lists() { servers; "$(real apt-get)" update -qq "${fetch[@]}" -o APT::Update::Error-Mode=any && touch "$lists/.pv-all"; }
# An install that was stopped half way (Stop, the phone running out of memory) is finished: Debian installs nothing before.
# What was unpacked is set up; what that still needs is had, or taken out again. One going in another terminal is waited for.
stopped() { [ -n "$(ls -A /var/lib/dpkg/updates 2>/dev/null)" ] || [ -n "$(PATH=$rest dpkg --audit 2>/dev/null)" ]; }
wait=(-o DPkg::Lock::Timeout=900)
mend() {
  local -x PATH=$rest DEBIAN_FRONTEND=noninteractive
  dpkg --configure -a </dev/null || apt-get install -y -qq --no-install-recommends --fix-broken "${wait[@]}" "${fetch[@]}" </dev/null
}
# A page a program wants opened: the terminal is told, and opens it where the person is.
case "$name" in
  open|xdg-open|*-browser)
    case "${1:-}" in
      http://localhost*|http://127.*|http://0.0.0.0*|http://\[::*|localhost:*|127.0.0.1:*) echo "$1 is on this cloud machine, so your browser can't open it. Read it here with curl." >&2; exit 1 ;;
      http://*|https://*) url=$(printf %s "$1" | tr -d '\000-\037'); { printf '\033]777;open;%s\007' "$url" >/dev/tty; } 2>/dev/null || echo "Open this page in a browser: $url"; exit 0 ;;
      *) echo "$name: only web addresses open from here" >&2; exit 1 ;;
    esac ;;
esac
here=$(cd "$(dirname "$0")" && pwd)
# Everything on PATH but these folders: where the real one is, once it is there.
rest=""
IFS=: read -ra dirs <<< "$PATH"
for d in "${dirs[@]}"; do [ "$d" = "$here" ] || [ "$d" = "${here%/.open}" ] || [ "$d" = "$here/.open" ] || rest="${rest:+$rest:}$d"; done
real() { PATH=$rest type -P "$1" 2>/dev/null; }

case "$name" in
  apt|apt-get|apt-cache)
    to=$(real "$name"); [ -n "$to" ] || { echo "bash: $name: command not found" >&2; exit 127; }
    case " $* " in *" update "*|*" --version "*|*" --help "*|"  ") ;; *)
      if ! listed; then echo "Getting Debian's list of programs…" >&2; lists >&2 || { some && echo "Some of it couldn't be had just now." || echo "It couldn't be had: only what is installed is known."; } >&2; fi ;;
    esac
    [ "$name" = apt-cache ] || ! stopped || { echo "Finishing an install that was stopped…" >&2; mend >/dev/null 2>&1; }
    exec "$to" "$@" ;;
esac

how=$(of "$name") || { echo "bash: $name: command not found" >&2; exit 127; }
log=$(mktemp)
# How far it is, on the line that says what is being installed; only for a person at a terminal.
tell() { [ ! -t 2 ] || printf '\r\033[KInstalling %s… %s' "$name" "${1:+$1%}" >&2; }
said() { [ ! -t 2 ] || echo >&2; }
fail() { said; grep -v '^$' "$log" | tail -n 12 >&2; echo "$name could not be installed: see above." >&2; rm -f "$log" "$log.lists"; exit 127; }
apt() {
  # A list that can't be had just now doesn't matter to a program that is in another. When it does, it is asked for
  # once more. Without any (no internet), apt only warns.
  local again
  for again in 1 ""; do
    listed || lists >"$log.lists" 2>&1
    some || { cp "$log.lists" "$log"; return 1; }
    ! stopped || mend >"$log" 2>&1 9>&-
    # The first half is having the files, the second putting them in place.
    { PATH=$rest DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends "${wait[@]}" "${fetch[@]}" -o Dpkg::Use-Pty=0 -o APT::Status-Fd=3 "$@" </dev/null 3>&1 >"$log" 2>&1 9>&-; } |
      while IFS=: read -r what _ part _; do case $what in dlstatus) tell $((${part%.*} / 2)) ;; pmstatus) tell $((50 + ${part%.*} / 2)) ;; esac; done
    [ "${PIPESTATUS[0]}" != 0 ] || return 0
    listed && return 1
    [ -z "$again" ] || sleep "${PV_WAIT:-15}"
  done
  { echo "Some of Debian's lists couldn't be had just now, which is most likely why:"; grep -m 3 '^[EW]: ' "$log.lists"; echo "Try again in a few minutes."; } >>"$log"
  return 1
}
# Node.js as its makers release it: one download with npm in it, checked against their own list. Debian's npm is hundreds
# of packages, which takes a phone many minutes. The newest long-term version that has been out for two weeks.
node() {
  local beside="" had
  # The one library it needs that isn't here, had from Debian meanwhile.
  compgen -G "/usr/lib/*/libatomic.so.1" >/dev/null || { (log=$log.beside; tell() { :; }; apt libatomic1) & beside=$!; }
  PATH=$rest python3 -I -c "$NODE" 2>"$log" 9>&- | while read -r part; do tell "$part"; done
  had=${PIPESTATUS[0]}
  if [ -n "$beside" ] && ! wait "$beside"; then [ "$had" != 0 ] || cat "$log.beside" >"$log"; had=1; fi
  rm -f "$log.beside" "$log.beside.lists"
  [ "$had" != 0 ] || PATH=$rest command node --version >/dev/null 2>"$log" || had=1
  # Nothing half made is taken for it. Why is kept: Debian's comes instead.
  [ "$had" = 0 ] || { rm -f /usr/local/bin/{node,npm,npx}; cp "$log" /tmp/.pv-node; }
  return "$had"
}
NODE='
import datetime, hashlib, json, os, platform, shutil, sys, tarfile, tempfile, urllib.request
FROM, TO = "https://nodejs.org/dist/", "/usr/local"
chip = {"aarch64": "arm64", "x86_64": "x64"}.get(platform.machine())
if not chip or sys.maxsize < 2**32: sys.exit("Node.js has no release for this chip.")
def get(path): return urllib.request.urlopen(FROM + path, timeout=30)
said = -1
def tell(part):
    global said
    if int(part) != said: said = int(part); print(said, flush=True)
tell(0)
old = str(datetime.date.today() - datetime.timedelta(days=14))
with get("index.json") as r: every = json.load(r)
fit = [v for v in every if v["lts"] and v["date"] <= old and "linux-" + chip in v["files"]]
v = max(fit, key=lambda v: [int(n) for n in v["version"][1:].split(".")])["version"]
top = "node-%s-linux-%s" % (v, chip)
with get(v + "/SHASUMS256.txt") as r: sums = dict(reversed(l.split()) for l in r.read().decode().splitlines() if l.strip())
at = tempfile.mkdtemp(prefix=".node-", dir=TO)
try:
    file, seen, had = os.path.join(at, "node.tar.xz"), hashlib.sha256(), 0
    with get("%s/%s.tar.xz" % (v, top)) as r, open(file, "wb") as f:
        size = int(r.headers["Content-Length"])
        while data := r.read(1 << 18): f.write(data); seen.update(data); had += len(data); tell(had * 70 / size)
    if had != size or seen.hexdigest() != sums[top + ".tar.xz"]: sys.exit("The download of Node.js did not arrive whole. Try again.")
    # The program, npm and npx; not the headers and papers that come with them.
    with open(file, "rb") as f, tarfile.open(fileobj=f, mode="r:xz") as tar:
        tar.extraction_filter = tarfile.tar_filter
        for m in tar:
            name = m.name.partition("/")[2]
            if name in ("bin/node", "bin/npm", "bin/npx", "LICENSE") or name.startswith("lib/node_modules/npm/"): tar.extract(m, at)
            tell(70 + f.tell() * 29 / size)
    made = os.path.join(at, top)
    lib = TO + "/lib/node_modules"
    os.makedirs(lib, exist_ok=True); os.makedirs(TO + "/bin", exist_ok=True)
    shutil.rmtree(lib + "/npm", ignore_errors=True)
    os.rename(made + "/lib/node_modules/npm", lib + "/npm")
    os.makedirs(TO + "/share/doc/node", exist_ok=True); os.replace(made + "/LICENSE", TO + "/share/doc/node/LICENSE")
    for n in ("node", "npx", "npm"): os.replace(made + "/bin/" + n, TO + "/bin/" + n)
finally: shutil.rmtree(at, ignore_errors=True)
'
# Two at once wait for each other.
exec 9>/tmp/.pv-get.lock; flock 9 2>/dev/null
if [ -z "$(real "$name")" ]; then
  if [ -t 2 ]; then tell; else echo "Installing $name…" >&2; fi
  case "$how" in
    link:*) IFS=: read -r _ to package <<< "$how"; apt "$package" || fail; ln -sf "$(real "$to")" "/usr/local/bin/$name" ;;
    # Where its makers have none for the chip, or can't be reached, Debian's.
    node) node || apt nodejs npm || fail ;;
    *) apt $how || fail ;;
  esac
  said
fi
rm -f "$log" "$log.lists"
exec 9>&-
hash -r
to=$(real "$name")
[ -n "$to" ] || { echo "bash: $name: command not found" >&2; exit 127; }
exec "$to" "$@"
