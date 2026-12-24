#!/usr/bin/env python3
"""Packs the app's Python packages for a small download: pack-python.py <requirements-*.imy>, rewritten in place.

Left out: what the packages carry for their own developers and for Jupyter in a browser, which the app
never opens (their tests, C and type sources, JupyterLab's copies of the chart libraries, Bokeh's
unminified scripts and TypeScript compiler).

The rest is packed by how it is read. Chaquopy unpacks a package's libraries and data onto the phone once,
when it is first imported, so they get the tightest packing (LZMA); modules are read from here every time
they are imported, so they keep the fast one (deflate). Python's zipfile, which Chaquopy reads this
with, knows both.
"""
import lzma
import os
import re
import sys
import zipfile
import zlib
from concurrent.futures import ProcessPoolExecutor

LEFT_OUT = re.compile(
    r"(^|/)tests?/"
    r"|\.(pyi|pyx|pxd|pxi|h|hpp|c|cpp|f|f90|map|d\.ts)$"
    r"|^plotly/(labextension/|package_data/widgetbundle\.js$)"
    r"|^bokeh/server/static/(lib/|js/(?!.*\.min\.js$).*\.js$)"
)


def pack(entry):
    """(method, packed bytes) for one file: the smaller way that suits how it is read."""
    name, data = entry
    c = zlib.compressobj(9, zlib.DEFLATED, -15, 9)
    fast = c.compress(data) + c.flush()
    if name.endswith((".py", ".pyc")) or ".dist-info/" in name or len(data) < 4096:
        return zipfile.ZIP_DEFLATED, fast
    # A window no larger than the file, which is what the phone sets aside to unpack it.
    size = max(4096, 1 << (len(data) - 1).bit_length())
    how = {"id": lzma.FILTER_LZMA1, "preset": 9 | lzma.PRESET_EXTREME, "dict_size": min(size, 1 << 26)}
    if ".so" in os.path.basename(name):
        how |= {"lp": 2, "lc": 2}  # machine code comes in fours of bytes
    props = lzma._encode_filter_properties(how)
    tight = b"\x09\x04" + len(props).to_bytes(2, "little") + props + lzma.compress(data, lzma.FORMAT_RAW, filters=[how])
    return (zipfile.ZIP_LZMA, tight) if len(tight) < len(fast) * 0.95 else (zipfile.ZIP_DEFLATED, fast)


class Packed:
    """Stands in for zipfile's compressor: hands over bytes packed already."""

    def __init__(self, data):
        self.data = data

    def compress(self, _):
        return b""

    def flush(self):
        return self.data


def main(path):
    before = os.path.getsize(path)
    with zipfile.ZipFile(path) as z:
        entries = [(i, z.read(i)) for i in z.infolist() if not LEFT_OUT.search(i.filename)]
    with ProcessPoolExecutor() as pool:
        packed = list(pool.map(pack, [(i.filename, b) for i, b in entries], chunksize=16))
    out = path + ".tmp"
    with zipfile.ZipFile(out, "w") as z:
        for (old, data), (method, small) in zip(entries, packed):
            new = zipfile.ZipInfo(old.filename, old.date_time)
            new.external_attr = old.external_attr
            new.compress_type = zipfile.ZIP_STORED if old.is_dir() or not data else method
            with z.open(new, "w") as f:
                if new.compress_type != zipfile.ZIP_STORED:
                    f._compressor = Packed(small)
                f.write(data)
    with zipfile.ZipFile(out) as z:  # read back as the phone will
        assert z.testzip() is None
        assert [(i.filename, i.file_size) for i in z.infolist()] == [(i.filename, len(b)) for i, b in entries]
    os.replace(out, path)
    print(f"{os.path.basename(path)}: {before / 1e6:.1f} -> {os.path.getsize(path) / 1e6:.1f} MB")


if __name__ == "__main__":
    main(sys.argv[1])
