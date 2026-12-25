# Short threads that come and go by the thousand, each at work with files, beside programs being started: what each one
# reads must be its own. Prints fine, or what went wrong.
#   python3 threads.py FOLDER SECONDS
import os, subprocess, sys, tempfile, threading, time
d = tempfile.mkdtemp(dir=sys.argv[1]); end = time.time() + float(sys.argv[2]); bad = []; made = [0] * 9
def one(name):
    for k in range(3):
        with open(f"{d}/{name}", "w") as f: f.write(name * k)
        os.replace(f"{d}/{name}", f"{d}/{name}.b")
        if open(f"{d}/{name}.b").read() != name * k or os.stat(f"{d}/{name}.b").st_size != len(name) * k: bad.append(name)
        if not os.path.realpath(f"{d}/{name}.b").endswith(f"{name}.b"): bad.append("path " + name)
    os.unlink(f"{d}/{name}.b")
def many(n):
    while time.time() < end and not bad:
        ts = [threading.Thread(target=one, args=(f"f{n}-{made[n]}-{i}",)) for i in range(1 + made[n] % 5)]
        for t in ts: t.start()
        for t in ts: t.join()
        made[n] += len(ts)
def start():
    while time.time() < end and not bad:
        if subprocess.run(["/bin/sh", "-c", "echo $0", "x"], capture_output=True, text=True).stdout != "x\n": bad.append("program")
        made[8] += 1
ts = [threading.Thread(target=many, args=(n,)) for n in range(8)] + [threading.Thread(target=start)]
for t in ts: t.start()
for t in ts: t.join()
left = os.listdir(d); os.rmdir(d) if not left else bad.append(f"left {left[:3]}")
# Memory of the engine for each thread must be used again.
maps = sum(1 for _ in open("/proc/self/maps"))
if maps > 900: bad.append(f"{maps} pieces of memory")
print(bad[:5] or "fine", *( [sum(made[:8]), "threads", made[8], "programs", maps] if len(sys.argv) > 3 else []))
