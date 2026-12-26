# What people do in a folder on a computer, done in one of the phone's own ($1), from inside the Linux in the app.
# Android's storage refuses half of it; proot/phone_files.c makes up for that. Ends with ALL GOOD, or says what failed.
mkdir -p "$1" && cd "$1" || exit 1
failed=0
is() { # what, expected, command
  local said; said=$(timeout $((${T:-60} * ${SLOW:-1})) bash -c "$3" 2>&1); said=${said%$'\n'}
  if [[ $said == $2 ]]; then echo "ok: $1"; else echo "FAILED: $1: $said"; failed=1; fi
}
is "mine, and I may run it" "root 700" "echo hi > f; stat -c '%U %a' f"
is "a link" "f hi" "ln -s f l; echo \$(readlink l) \$(cat l)"
is "a link is listed as one" "l" "find . -type l -printf %f"
is "a link to a folder" "in" "mkdir -p d/e; echo in > d/e/x; ln -s d/e to; cat to/x; rm to; test -f d/e/x || echo gone"
is "a link moves and goes" "hi gone" "mv l l2; echo \$(cat l2) \$(rm l2; test -L l2 || echo gone)"
is "no second name, and nothing lost" "refused keep" "echo keep > h; ln h h2 2>/dev/null || echo -n 'refused '; cat h"
is "a script" "ran 2" "printf '#!/bin/sh\necho ran \$#\n' > s.sh; chmod +x s.sh; ./s.sh a b"
is "a program" "copied" "cp /bin/echo own; ./own copied"
is "a program by a link" "linked" "ln -s own own2; ./own2 linked"
is "a file without a name" "x" "python3 -c \"import os;f=open('u','w+');os.unlink('u');f.write('x');f.flush();f.seek(0);print(f.read())\""
is "a lock" "locked" "python3 -c \"import fcntl;f=open('k','w');fcntl.flock(f,2);g=open('k','w')
try: fcntl.flock(g,6); print('not locked')
except OSError: print('locked')\""
is "a database" "1" "python3 -c \"import sqlite3;c=sqlite3.connect('x.db');c.execute('pragma journal_mode=wal');c.execute('create table t(a)');c.execute('insert into t values(1)');c.commit();print(sqlite3.connect('x.db').execute('select a from t').fetchone()[0])\""
T=300 is "git" "*one two 0" "git init -q g && cd g && git config user.name T && git config user.email t@example.com && echo 1 > a && ln -s a b && git add . && git commit -qm one && git clone -q . ../g2 && cd ../g2 && git config user.name T && git config user.email t@example.com && test -L b && echo 2 > b && git commit -qam two && echo \$(git log --reverse --format=%s) \$(git status -s | wc -l)"
T=200 is "a Python environment with a compiled package" "3 $(pwd -P)/env" "python3 -m venv env && . env/bin/activate && pip install -q --disable-pip-version-check numpy && python -c 'import numpy,sys; print(numpy.arange(3).sum(), sys.prefix)'"
T=300 is "npm, with programs that came with packages" "*let a = 1;*moo*" "mkdir n && cd n && npm init -y >/dev/null && npm install --silent --no-audit --no-fund esbuild cowsay && echo 'let a: number = 1' | npx esbuild --loader=ts && npx cowsay moo"
ln -s f l3
[ $failed = 0 ] && echo "ALL GOOD"
