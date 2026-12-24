"""One system image from a container image's layers: linux-image.py <out.tar.xz> <chip> <layer.tar.gz>...

The layers laid over each other (files a later one deletes are gone), as one .tar.xz that untar (engine/Tar.kt)
reads: a third smaller than .gz, and the app carries it. The same layers give
the same bytes.
"""
import subprocess
import sys
import tarfile

LEFT_OUT = ("usr/share/doc/", "usr/share/man/", "usr/share/info/", "usr/share/locale/", "var/cache/", "var/log/", "usr/local/lib/python3.12/idlelib/", "usr/local/lib/python3.12/turtledemo/")
# xz's reading of each chip's machine code, which packs it tighter; and a window a phone's app has the memory for.
CODE = {"aarch64": ("--arm64", "lc=2,lp=2"), "arm": ("--armthumb", "lc=3,lp=1"), "x86_64": ("--x86", "lc=3,lp=0")}


def main(out, chip, layers):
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
    code, bits = CODE[chip]
    with open(out, "wb") as f:
        xz = subprocess.Popen(["xz", "-T1", "-c", "--check=crc32", code, f"--lzma2=preset=9e,dict=16MiB,{bits}"], stdin=subprocess.PIPE, stdout=f)
    with xz.stdin, tarfile.open(fileobj=xz.stdin, mode="w|", format=tarfile.GNU_FORMAT) as o:
        for m, i in have.values():
            if m.islnk():
                m.linkname = m.linkname.lstrip("./")
            m.uname = m.gname = ""
            m.pax_headers = {}
            m.mtime = 0
            o.addfile(m, tars[i].extractfile(m) if m.isreg() else None)
    if xz.wait():
        sys.exit("xz failed")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3:])
