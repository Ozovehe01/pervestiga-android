"""Runs a code block on the phone, as the web's Pyodide worker (public/workers/python.js):
a fresh __main__ namespace per run, stdout/stderr line by line, no stdin, top-level
await, and the code compiled as "<exec>" so tracebacks point at the user's lines.
The code runs through pv_capture.py (the web's own file, copied by
scripts/web-fixtures.mjs), so figures, tables and charts land in `out_dir` with a
manifest.json, exactly as in the browser; the app uploads them after the run.

`emit` is a Kotlin object (PythonService.Emitter) with out(stream, text), start(),
done() and error(text).
"""
import builtins
import faulthandler
import importlib
import io
import os
import sys
import traceback
import warnings

# OpenMP (LLVM libomp, used by scikit-learn): on Linux it pins every thread it starts, the
# calling one included, to the CPU set it saw at start-up, and aborts the process if that call
# fails (__kmp_affinity_bind_init_mask -> sched_setaffinity, abort_on_error; android/ndk#1180).
# Android moves an app between cpusets (foreground, background) while it runs, so the saved set
# can become invalid (EINVAL) and the first parallel region kills Python: seen as SIGABRT in
# KMeans on armeabi-v7a. Pinning buys nothing on a phone; switch it off before libomp reads its
# settings (at its first use, after this). A user's own KMP_AFFINITY still wins.
os.environ.setdefault("KMP_AFFINITY", "disabled")

sys.dont_write_bytecode = True  # no __pycache__ in the user's folders

# Started inside an app, Python has none of the warning filters it starts with on a computer, and a
# cell printed what those keep for Python's own developers (a file left open, say). Last in the list,
# so a filter the user or a library sets comes first.
warnings.filterwarnings("default", category=DeprecationWarning, module="__main__", append=True)
for _w in (DeprecationWarning, PendingDeprecationWarning, ImportWarning, ResourceWarning):
    warnings.simplefilter("ignore", _w, append=True)

import pv_capture  # noqa: E402 (after the OpenMP setting above)


class _Stream:
    """Line-buffered like Pyodide's batched stdout: each line goes out with its newline."""

    encoding = "utf-8"
    errors = "strict"

    def __init__(self, emit, name):
        self._emit, self.name, self._buf = emit, name, ""

    def write(self, s):
        if not isinstance(s, str):
            raise TypeError(f"write() argument must be str, not {type(s).__name__}")
        self._buf += s
        if "\n" in self._buf:
            *lines, self._buf = self._buf.split("\n")
            self._emit.out(self.name, "\n".join(lines) + "\n")
        return len(s)

    def flush(self):
        if self._buf:
            self._emit.out(self.name, self._buf + "\n")
            self._buf = ""

    def isatty(self):
        return False

    def writable(self):
        return True


class _NoStdin:
    """Pyodide runs with setStdin({ error: true }): reading input fails."""

    def _fail(self, *args):
        raise OSError(29, "I/O error")

    read = readline = readlines = _fail

    def isatty(self):
        return False


def capture_native_stderr(path):
    """Native code reports a crash on fd 2 (CPython's fatal errors, OpenMP, C asserts), which Android
    discards. Send fd 2 to `path`, a file that outlives this process, and dump the Python traceback of
    every thread there on a fatal signal (SIGABRT, SIGSEGV...); the app shows the file's tail when the
    Python process dies. Truncated per run, so it holds only this run's messages."""
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    try:
        os.dup2(fd, 2)
    finally:
        os.close(fd)
    faulthandler.enable(file=2, all_threads=True)


def _matplotlib_home(work_dir):
    """Where matplotlib keeps its config and font cache: the same folder for runs and renders."""
    os.makedirs(work_dir, exist_ok=True)
    os.environ.setdefault("MPLCONFIGDIR", os.path.join(work_dir, ".matplotlib"))


def render(src, fmt, dest, made_with, work_dir):
    """A kept figure's SVG / PDF on Download (pv_capture.render_file); RenderError's message is the user's."""
    _matplotlib_home(work_dir)
    pv_capture.render_file(src, fmt, dest, made_with)


def _flush_files(names):
    """Files the code left open: what it wrote is on disk before the app reads the folder."""
    for v in list(names.values()):
        if isinstance(v, io.IOBase):
            try:
                if not v.closed and v.writable():
                    v.flush()
            except (OSError, ValueError):
                pass


def _own_modules(note_dir):
    """A note's cells can import each other's files (cells/train.py: import train), as they are now:
    this process outlives a run, so a module from an earlier one, or from another note, is let go.
    Last on the path, so a cell called random.py never stands in for Python's own."""
    for name, m in list(sys.modules.items()):
        at = getattr(m, "__file__", None)
        if at and _notes and any(os.path.abspath(at).startswith(d + os.sep) for d in _notes):
            del sys.modules[name]
    sys.path[:] = [p for p in sys.path if p not in {q for d in _notes for q in (d, os.path.join(d, "cells"))}]
    _notes.clear()
    if note_dir:
        d = os.path.abspath(note_dir)
        _notes.add(d)
        sys.path += [d, os.path.join(d, "cells")]
        importlib.invalidate_caches()


_notes = set()


def run(code, emit, out_dir, work_dir, native_stderr=None, note_dir=None):
    if native_stderr:
        capture_native_stderr(native_stderr)
    out, err = _Stream(emit, "stdout"), _Stream(emit, "stderr")
    saved = sys.stdout, sys.stderr, sys.stdin
    sys.stdout, sys.stderr, sys.stdin = out, err, _NoStdin()
    globals_ = {"__name__": "__main__", "__builtins__": builtins}
    try:
        # Files the code writes land here (kept between runs, like Pyodide's home folder).
        _matplotlib_home(work_dir)
        # A note's cell runs in the note's folder, the one its terminal opens in.
        if note_dir:
            os.makedirs(note_dir, exist_ok=True)
        _own_modules(note_dir)
        os.chdir(note_dir or work_dir)
        emit.start()
        pv_capture.run_sync(code, out_dir, "<exec>", globals_)
        _flush_files(globals_)
        out.flush()
        err.flush()
        emit.done()
    except BaseException as e:  # SystemExit too: the run ends with its traceback, as in Pyodide
        _flush_files(globals_)
        out.flush()
        err.flush()
        emit.error("".join(traceback.format_exception(type(e), e, e.__traceback__)))
    finally:
        sys.stdout, sys.stderr, sys.stdin = saved
