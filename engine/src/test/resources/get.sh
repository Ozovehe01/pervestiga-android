# The programs that install themselves (linux/get), from inside the Linux in the app: an install stopped half way,
# early and late, doesn't keep the next one from working, and npm is one download. Ends with ALL GOOD, or says what failed.
failed=0
is() { # what, expected, command
  local said; said=$(timeout $((${T:-280} * ${SLOW:-1})) bash -c "$3" 2>&1 </dev/null); said=${said%$'\n'}
  if [[ $said == $2 ]]; then echo "ok: $1"; else echo "FAILED: $1: $said"; failed=1; fi
}
bash "$1" --setup /opt/get; export PATH=/opt/get/.open:$PATH:/opt/get
undone() { dpkg-query -W -f '${db:Status-Abbrev}\n' | grep -vc '^ii'; }; export -f undone
stop() { # packages, how many of them are to be there when it is stopped
  apt-get install -y -qq --download-only --no-install-recommends $1 >/dev/null 2>&1
  local had p; had=$(dpkg-query -W | wc -l)
  setsid /usr/bin/apt-get install -y -qq --no-install-recommends $1 >/dev/null 2>&1 & p=$!
  while kill -0 $p 2>/dev/null && [ $(($(dpkg-query -W | wc -l) - had)) -lt "$2" ]; do sleep 0.1; done
  kill -9 -- -$p; wait $p 2>/dev/null; sleep 1
  echo "stopped with $(undone) not done"
}
stop "git tree build-essential" 8
is "a program after a stopped install" "*curl 8*left 0" "curl --version; echo left \$(undone)"
stop "nodejs npm" 150
is "apt after a stopped install" "*jq-1*left 0" "apt-get install -y -qq jq; jq --version; echo left \$(undone)"
apt-get purge -y -qq nodejs npm >/dev/null 2>&1; hash -r
is "npm in one download" "*/usr/local/bin/npm*added *moo*" "npm --version; hash -r; type -P npm; npm install -g --no-audit --no-fund cowsay 2>&1; cowsay moo; cat /tmp/.pv-node 2>/dev/null"
export PATH=$PATH:/root/.local/bin # where the terminal has it too (pv_shell)
is "Claude Code by its own installer" "*successfully installed*Claude Code?" "curl -fsSL https://claude.ai/install.sh | bash; claude --version"
[ $failed = 0 ] && echo "ALL GOOD"
