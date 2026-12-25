# What people's programs lean on. Ends with "fine".
set -e
trap 'echo "line $LINENO"' ERR
cd /work
echo one > a; ln a b; ln a /root/c; echo two >> /root/c; rm a; mkdir d; mv b d/b
[ "$(cat d/b)" = "one
two" ]; [ "$(stat -c %h d/b)" = 2 ]; rm -r d; [ "$(wc -l < /root/c)" = 2 ]
ln -s /etc/debian_version v; [ "$(cat v)" = "$(cat /etc/debian_version)" ]; [ "$(readlink -f v)" = /etc/debian_version ]
printf '#!/bin/sh\necho "$1"\n' > s; chmod +x s; [ "$(./s hi)" = hi ]
cp /bin/echo own; [ "$(./own hi)" = hi ]; [ "$(pwd -P)" = /work ]; [ "$(id -u)" = 0 ]
[ "$(seq 3000 | sort -rn | awk 'END { print NR, $1 }')" = "3000 1" ]
for n in 1 2 3 4 5 6 7 8 9 10; do [ "$(cat <(echo "$n"))" = "$n" ] & done; wait
sleep 60 & kill $!; ! wait $! 2>/dev/null
script -qefc 'tty' /dev/null </dev/null | grep -q /dev/pts/
python3 - <<'P'
import ctypes, hashlib, json, multiprocessing, os, signal, socket, sqlite3, ssl, subprocess, tempfile, threading
with multiprocessing.Pool(2) as p: assert p.map(abs, range(-40, 0)) == list(range(40, 0, -1))
def each(n):
    for k in range(40):
        with open(f"t{n}", "w") as f: f.write("x" * k)
        os.replace(f"t{n}", f"u{n}"); assert os.stat(f"u{n}").st_size == k
        assert "work" in os.listdir("/")
many = [threading.Thread(target=each, args=(n,)) for n in range(6)]
for t in many: t.start()
for n in range(10): assert subprocess.run(["sh", "-c", "echo $0", str(n)], capture_output=True, text=True).stdout == f"{n}\n"
for t in many: t.join()
s = socket.create_server(("127.0.0.1", 0)); c = socket.create_connection(s.getsockname()); a, _ = s.accept(); c.sendall(b"hi"); assert a.recv(2) == b"hi"
d = sqlite3.connect("x.db"); d.execute("pragma journal_mode=wal"); d.execute("create table t(a)"); d.execute("insert into t values(1)"); d.commit()
got = []; signal.signal(signal.SIGALRM, lambda *_: got.append(1)); signal.setitimer(signal.ITIMER_REAL, 0.05); signal.pause(); assert got
P
echo fine
