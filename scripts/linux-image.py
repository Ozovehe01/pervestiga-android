"""One system image from a container image's layers: linux-image.py <out.tar.gz> <python that can run here, or -> <layer.tar.gz>...

The layers laid over each other (files a later one deletes are gone), as one .tar.gz that untar (engine/Tar.kt)
reads. The same layers give the same bytes. Python's own modules are compiled here once, so they don't have
to be on every start on the phone: the compiled files are the same for every chip.
"""
import gzip
import io
import os
import subprocess
import sys
import tarfile
import tempfile

LEFT_OUT = ("usr/share/doc/", "usr/share/man/", "usr/share/info/", "usr/share/locale/", "var/cache/", "var/log/", "usr/local/lib/python3.12/idlelib/", "usr/local/lib/python3.12/turtledemo/")
LIB = "usr/local/lib/python3.12/"


def main(out, python, layers):
    tars = [tarfile.open(p) for p in layers]
    have = {}
    for i, t in enumerate(tars):
        for m in t:
            name = m.name.lstrip("./").rstrip("/")
            folder, _, base = name.rpartition("/")
            if base == ".wh..wh..opq":
                for k in [k for k in have if k.startswith(folder + "/") and have[k][1] < i]:
                    del have[k]
            elif base.startswith(".wh."):
                gone = (folder + "/" if folder else "") + base[4:]
                for k in [k for k in have if k == gone or k.startswith(gone + "/")]:
                    del have[k]
            elif name and not m.isdev():
                m.name = name
                have.pop(name, None)
                have[name] = (m, i)
    have = {k: v for k, v in have.items() if v[0].isdir() or not k.startswith(LEFT_OUT)}
    compiled = compile_modules(python, {k: tars[i].extractfile(m).read() for k, (m, i) in have.items() if k.startswith(LIB) and k.endswith(".py") and "/site-packages/" not in k and "/test" not in k and m.isreg()})
    with open(out, "wb") as f, gzip.GzipFile("", "wb", 9, f, mtime=0) as g, tarfile.open(fileobj=g, mode="w|", format=tarfile.GNU_FORMAT) as o:
        for m, i in have.values():
            if m.islnk():
                m.linkname = m.linkname.lstrip("./")
            m.uname = m.gname = ""
            m.pax_headers = {}
            m.mtime = 0
            o.addfile(m, tars[i].extractfile(m) if m.isreg() else None)
        for folder in sorted({os.path.dirname(k) for k in compiled}):
            d = tarfile.TarInfo(folder)
            d.type, d.mode = tarfile.DIRTYPE, 0o755
            o.addfile(d)
        for k in sorted(compiled):
            e = tarfile.TarInfo(k)
            e.size, e.mode = len(compiled[k]), 0o644
            o.addfile(e, io.BytesIO(compiled[k]))


def compile_modules(python, sources):
    if python == "-":
        return {}
    with tempfile.TemporaryDirectory() as d:
        for k, b in sources.items():
            os.makedirs(os.path.dirname(os.path.join(d, k)), exist_ok=True)
            with open(os.path.join(d, k), "wb") as f:
                f.write(b)
        # Never checked against the source's time: unpacking doesn't keep times.
        subprocess.run([python, "-I", "-m", "compileall", "-q", "-j", "0", "-s", d, "-p", "/", "--invalidation-mode", "unchecked-hash", os.path.join(d, LIB)], check=False, stdout=subprocess.DEVNULL)
        out = {}
        for at, _, names in os.walk(d):
            for n in names:
                if n.endswith(".cpython-312.pyc"):
                    p = os.path.join(at, n)
                    with open(p, "rb") as f:
                        out[os.path.relpath(p, d)] = f.read()
        return out


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3:])
