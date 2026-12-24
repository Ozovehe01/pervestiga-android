#!/bin/bash
# A command that isn't installed yet, installing itself the first time it is asked for: every name below
# is a link to this file, in a folder at the very end of PATH, so the real program always comes first.
# The phone's Linux and the cloud machine both use it (both are Debian). `pv_get.sh --setup <folder>` makes the links.
set -u
of() { # command -> how it is had: Debian's packages, or pip: / npm: / link:<another name of a program>
  case "$1" in
    git) echo git ;;
    adb|fastboot) echo "$1" ;;
    gh) echo gh ;;
    node|npm|npx) echo "nodejs npm" ;;
    yarn|pnpm|tsc|ts-node|vercel) case "$1" in tsc) echo npm:typescript ;; *) echo "npm:$1" ;; esac ;;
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
    julia) echo julia ;;
    octave) echo octave ;;
    pdftotext|pdftoppm|pdfinfo) echo poppler-utils ;;
    convert|magick|identify) echo imagemagick ;;
    tesseract) echo tesseract-ocr ;;
    pdflatex|xelatex|latexmk) echo "texlive-latex-recommended texlive-latex-extra texlive-xetex latexmk" ;;
    gpg) echo gnupg ;;
    xz) echo xz-utils ;;
    7z) echo 7zip ;;
    patch|diffstat|dos2unix|gettext|expect|bzip2|zstd|time) echo "$1" ;;
    add-apt-repository|locale-gen|crontab) case "$1" in locale-gen) echo locales ;; crontab) echo cron ;; *) echo software-properties-common ;; esac ;;
    uv|uvx) echo pip:uv ;;
    pipx|poetry|ruff|black|mypy|pytest|jupyter|ipython|modal|httpie|streamlit|gradio|tensorboard|virtualenv) case "$1" in jupyter) echo pip:jupyterlab ;; *) echo "pip:$1" ;; esac ;;
    http) echo pip:httpie ;;
    hf|huggingface-cli) echo pip:huggingface_hub ;;
    aider) echo pip:aider-chat ;;
    # Their names on pip belong to other programs (codex there is a comic reader).
    codex) echo npm:@openai/codex ;;
    claude) echo npm:@anthropic-ai/claude-code ;;
    gemini) echo npm:@google/gemini-cli ;;
    aws) echo pip:awscli ;;
    *) return 1 ;;
  esac
}
NAMES="git adb fastboot gh node npm npx yarn pnpm tsc ts-node vercel gcc g++ cc c++ make cpp ld as ar gfortran clang cmake gdb valgrind autoconf automake bison flex ninja pkg-config curl wget jq less tree file rsync zip unzip tmux screen htop nano bc lsof strace ffmpeg pandoc dot parallel entr fzf ncdu figlet cowsay vim vi nvim emacs rg fd bat ssh scp sftp ssh-keygen ssh-agent ssh-add ps top free pkill pgrep watch uptime killall pstree ping ip ss ifconfig netstat dig nslookup host nc sqlite3 redis-cli psql java javac jar mvn gradle go gofmt rustc cargo ruby irb gem php lua R Rscript julia octave pdftotext pdftoppm pdfinfo convert magick identify tesseract pdflatex xelatex latexmk gpg xz 7z patch diffstat dos2unix gettext expect bzip2 zstd time add-apt-repository locale-gen crontab uv uvx pipx poetry ruff black mypy pytest jupyter ipython modal streamlit gradio tensorboard virtualenv http hf huggingface-cli aider codex claude gemini aws"

me=$(readlink -f "$0")
if [ "${1:-}" = --setup ]; then
  mkdir -p "$2"
  # A copy that may be run: this file may have been put here as plain text, and nothing finds a command in that.
  cp -f "$me" "$2/.get" && chmod 755 "$2/.get" || exit 1
  for n in $NAMES; do ln -sf .get "$2/$n"; done
  # What opens a page comes before any other of its name: the others look for a screen on this machine (pv_shell.sh).
  mkdir -p "$2/.open"
  # So does Debian's installer: it finds nothing until it has the list of what there is (below).
  for n in open xdg-open sensible-browser www-browser x-www-browser apt apt-get apt-cache; do ln -sf ../.get "$2/.open/$n"; done
  exit 0
fi

name=${0##*/}
# Debian's list of programs: asked for again when it is a week old, or was never asked for.
listed() { [ -n "$(find /var/lib/apt/lists -maxdepth 1 -name '*Packages*' -mtime -7 2>/dev/null | head -n 1)" ]; }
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
    to=$(real "$name"); [ -n "$to" ] || { echo "$name: command not found" >&2; exit 127; }
    case " $* " in *" update "*|*" --version "*|*" --help "*|"  ") ;; *)
      if ! listed; then echo "Getting Debian's list of programs…" >&2; "$(real apt-get)" update -qq >&2 || echo "It couldn't be had: only what is installed is known." >&2; fi ;;
    esac
    exec "$to" "$@" ;;
esac

how=$(of "$name") || { echo "$name: command not found" >&2; exit 127; }
log=$(mktemp)
fail() { grep -v '^$' "$log" | tail -n 8 >&2; echo "$name could not be installed: see above." >&2; rm -f "$log"; exit 127; }
apt() {
  # A list that can't be had just now (a mirror being renewed) doesn't matter to a program that is in another. Without
  # any (no internet), apt only warns.
  listed || PATH=$rest apt-get update -qq -o Acquire::Retries=3 >"$log" 2>&1
  compgen -G '/var/lib/apt/lists/*Packages*' >/dev/null || return 1
  PATH=$rest DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends -o Dpkg::Use-Pty=0 "$@" </dev/null >"$log" 2>&1
}
# Two at once wait for each other.
exec 9>/tmp/.pv-get.lock; flock 9 2>/dev/null
if [ -z "$(real "$name")" ]; then
  echo "Installing $name…" >&2
  case "$how" in
    pip:*) python3 -m pip install -q "${how#pip:}" </dev/null >"$log" 2>&1 || fail ;;
    npm:*) [ -n "$(real npm)" ] || apt nodejs npm || fail; PATH=$rest npm install -g "${how#npm:}" </dev/null >"$log" 2>&1 || fail ;;
    link:*) IFS=: read -r _ to package <<< "$how"; apt "$package" || fail; ln -sf "$(real "$to")" "/usr/local/bin/$name" ;;
    *) apt $how || fail ;;
  esac
fi
rm -f "$log"
exec 9>&-
hash -r
to=$(real "$name")
[ -n "$to" ] || { echo "$name: command not found" >&2; exit 127; }
exec "$to" "$@"
