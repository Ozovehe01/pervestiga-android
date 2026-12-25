# How long work on files and starting programs takes, with nothing downloaded while it is timed.
apt-get install -y -qq git gcc libc6-dev >/dev/null 2>&1
t() { local n=$1 s e; shift; s=$(date +%s%N); "$@" >/dev/null 2>&1; e=$?; echo "S $n $((($(date +%s%N) - s) / 1000000)) $e"; }
cd /tmp; mkdir w; cd w; export GIT_AUTHOR_NAME=a GIT_AUTHOR_EMAIL=a@b.c GIT_COMMITTER_NAME=a GIT_COMMITTER_EMAIL=a@b.c
t find-all find /usr /etc /var -type f
t look-at-each find /usr -type f -size +1M
t search-text grep -rIl nosuchword /usr/lib /usr/local/lib
t copy-folder cp -a /usr/local/lib/python3.12 py
t git-init-add bash -c 'cd py && git init -q && git add -A && git commit -qm a'
t git-status bash -c 'cd py && for i in 1 2 3 4 5; do git status --short; done'
t git-clone git clone -q py py2
t tar-folder tar cf p.tar py
t untar bash -c 'mkdir u && tar xf p.tar -C u'
t delete-folder rm -rf py2 u
t start-100-programs bash -c 'for i in $(seq 100); do /bin/true; done'
t start-python-20 bash -c 'for i in $(seq 20); do python3 -c pass; done'
t python-imports bash -c 'for i in 1 2 3 4 5; do python3 -c "import asyncio, http.client, email, sqlite3, unittest.mock"; done'
t compile bash -c 'for i in $(seq 10); do printf "#include <stdio.h>\n#include <stdlib.h>\nint main(){puts(\"a\");}" > a$i.c; gcc -O2 -o a$i a$i.c; done; ./a1'
t only-counting python3 -c 'print(sum(i*i for i in range(6000000)))'
