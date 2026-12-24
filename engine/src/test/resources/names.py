# Names given and taken away by many at once, as npm does with every file it stores. Prints fine, or what went wrong.
#   python3 names.py FOLDER TIMES
import os, sys, threading, tempfile
d = tempfile.mkdtemp(dir=sys.argv[1]); bad = {}
def note(what, e): bad[what + " " + type(e).__name__] = bad.get(what + " " + type(e).__name__, 0) + 1
def work(k):
    for i in range(int(sys.argv[2])):
        s, t = f"{d}/s{k}.{i}", f"{d}/t{k}.{i}"
        open(s, "w").write("x" * 100); os.link(s, t)
        def un():
            try: os.unlink(s)
            except OSError as e: note("unlink", e)
        def ch():
            try: os.chmod(t, 0o444)
            except OSError as e: note("chmod", e)
        a, b = threading.Thread(target=un), threading.Thread(target=ch); a.start(); b.start(); a.join(); b.join()
        try: assert open(t).read() == "x" * 100 and os.stat(t).st_nlink == 1, "wrong"
        except Exception as e: note("read", e)
        os.unlink(t)
ts = [threading.Thread(target=work, args=(k,)) for k in range(6)]; [t.start() for t in ts]; [t.join() for t in ts]
print(bad or "fine", "left:", len(os.listdir(d)))

# And a folder moved away, made anew in its place, then deleted, as npm updates a package: what is new stays whole.
import shutil
os.chdir(d)
os.makedirs("p/bin")
for when in ("former", "new"):
    if when == "new":
        os.rename("p", "p.away"); os.makedirs("p/bin")
    with open("p/program", "w") as f: f.write(when)
    os.link("p/program", "p/bin/program")
shutil.rmtree("p.away")
print("updated:", open("p/program").read(), open("p/bin/program").read(), os.stat("p/program").st_nlink)
os.chdir("/"); shutil.rmtree(d)
