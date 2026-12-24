"""One cell of a note, run by this Linux's own Python: the terminal's, so what is installed there is here too.

  python3 cell.py <job folder> <outputs folder>

It runs in the note's folder, and what it shows is kept as the phone's built-in Python keeps it (pv_capture.py).
In the job folder: `code`; `needs`, the libraries it imports that must be here before anything runs, one a line;
`get`, the others it imports, which are installed when missing, "name package" a line; `say`, printed among its
errors once it has all it needs. `end` is written there when
the cell came to its end: empty, or its error. Without it, Python itself was ended.
"""

import builtins
import importlib
import importlib.util
import os
import subprocess
import sys
import traceback


def found(name):
    """Whether `import name` finds something with code in it: a folder of data of the same name isn't a library."""
    try:
        spec = importlib.util.find_spec(name)
    except (ImportError, ValueError, AttributeError):
        return False
    if spec is None or spec.origin:
        return spec is not None
    return any(f.endswith((".py", ".so")) for at in spec.submodule_search_locations or () for _, _, files in os.walk(at) for f in files)


def get(lines):
    """What the cell uses that the phone's built-in Python has and this one doesn't yet. None, or why it couldn't be had."""
    missing = list(dict.fromkeys(package for name, package in (line.split() for line in lines) if not found(name)))
    if not missing:
        return None
    sys.stderr.write(f"Installing {', '.join(missing)} (first use only)…\n")
    sys.stderr.flush()
    r = subprocess.run([sys.executable, "-m", "pip", "install", "-q", "--no-cache-dir", *missing], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace", check=False)
    importlib.invalidate_caches()
    return None if r.returncode == 0 else "\n".join(r.stdout.strip().split("\n")[-6:]) + f"\n{', '.join(missing)} couldn't be installed: see above."


def main(job, out):
    def lines(name):
        with open(os.path.join(job, name), encoding="utf-8") as f:
            return [line for line in f.read().split("\n") if line.strip()]

    def end(error):
        sys.stdout.flush()
        sys.stderr.flush()
        with open(os.path.join(job, "end.part"), "w", encoding="utf-8", errors="replace") as f:
            f.write(error)
        os.replace(os.path.join(job, "end.part"), os.path.join(job, "end"))

    here = os.path.dirname(os.path.abspath(__file__))
    sys.path[:] = [p for p in sys.path if p != here]
    note = os.getcwd()
    # The note's own files last, so a cell called random.py never stands in for Python's own.
    sys.path += [note, os.path.join(note, "cells")]
    lacks = [name for name in lines("needs") if not found(name)]
    if lacks:
        return end(f"ModuleNotFoundError: No module named '{lacks[0]}'")
    failed = get(lines("get"))
    if failed:
        return end(failed)
    sys.stderr.write("".join(line + "\n" for line in lines("say")))
    os.environ.setdefault("KMP_AFFINITY", "disabled")  # Android keeps an app from choosing its processors (pv_runner.py)
    os.environ.setdefault("MPLCONFIGDIR", "/var/cache/matplotlib")  # its list of fonts is made once, not in every note
    # Kept compiled, for the next cell; nothing is left beside the note's own files.
    sys.dont_write_bytecode = False
    sys.path.insert(0, here)
    import pv_capture

    sys.path.remove(here)
    sys.dont_write_bytecode = True
    with open(os.path.join(job, "code"), encoding="utf-8") as f:
        code = f.read()
    sys.argv = [""]
    try:
        # Figures come with their SVG and PDF: their kept form would need this Python's matplotlib later.
        pv_capture.run_sync(code, out, "<exec>", {"__name__": "__main__", "__builtins__": builtins}, vectors=True)
    except BaseException as e:  # SystemExit too: the run ends with its traceback, as in the built-in Python
        return end("".join(traceback.format_exception(type(e), e, e.__traceback__)))
    end("")


if __name__ == "__main__":
    main(*sys.argv[1:3])
