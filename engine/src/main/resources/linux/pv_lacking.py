"""What cells have without asking (numpy, pandas, …) is had by the user's own files too, wherever they run: the first
time one of them imports it, it is installed, and said. Only for what the user wrote: a library that merely looks
whether another is there gets the answer it always got. In the phone's Linux every Python has it (LinuxBox.kt puts it
there); a cell's has it everywhere (cell.py). An environment the user made for themselves is left as it is.
"""

import ast
import importlib
import os
import subprocess
import sys
from importlib.machinery import PathFinder

# As the app's own Python has them (core PythonImports.kt), each with the name it is installed by.
PACKAGES = {
    "numpy": "numpy", "pandas": "pandas", "scipy": "scipy", "sklearn": "scikit-learn", "matplotlib": "matplotlib",
    "mpl_toolkits": "matplotlib", "seaborn": "seaborn", "PIL": "pillow", "plotly": "plotly", "altair": "altair",
    "bokeh": "bokeh", "IPython": "ipython", "openpyxl": "openpyxl", "et_xmlfile": "et-xmlfile", "pypdf": "pypdf",
}
INSTALL = [sys.executable, "-m", "pip", "install", "-q", "--no-cache-dir"]
THEIRS = tuple({os.path.join(p, "") for p in ("/usr", sys.prefix, sys.base_prefix, os.path.dirname(os.__file__))})


def asker():
    """The user's file or line whose import this is; None when a library's, or when it is only looked for."""
    f, importing = sys._getframe(2), False
    while f:
        name = f.f_code.co_filename
        if "importlib" in name:
            importing = importing or f.f_code.co_name == "_find_and_load"
        else:
            return name if importing and not os.path.abspath(name).startswith(THEIRS) and "-packages" + os.sep not in name else None
        f = f.f_back
    return None


def imported(file):
    """What a file imports, so that all of it comes in one go."""
    try:
        with open(file, encoding="utf-8") as f:
            tree = ast.parse(f.read())
    except (OSError, SyntaxError, ValueError):
        return []
    names = []
    for n in ast.walk(tree):
        if isinstance(n, ast.Import):
            names += [a.name for a in n.names]
        elif isinstance(n, ast.ImportFrom) and not n.level:
            names.append(n.module)
    return [n.partition(".")[0] for n in names]


class Lacking:
    """The last to be asked where a module is, when nothing else has found it."""

    def __init__(self, install):
        self.install, self.asked = install, set()

    def find_spec(self, name, path=None, target=None):
        if path is not None or name not in PACKAGES or name in self.asked:
            return None
        file = asker()
        if file is None:
            return None
        lacks = [n for n in dict.fromkeys([name, *imported(file)]) if n in PACKAGES and n not in self.asked and n not in sys.modules and PathFinder.find_spec(n) is None]
        self.asked.update(lacks)
        packages = ", ".join(dict.fromkeys(PACKAGES[n] for n in lacks))
        sys.stderr.write(f"Installing {packages} (first use only)…\n")
        sys.stderr.flush()
        r = subprocess.run([*self.install, *packages.split(", ")], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace", check=False)
        if r.returncode:
            sys.stderr.write("\n".join(r.stdout.strip().split("\n")[-6:]) + f"\n{packages} couldn't be installed: see above.\n")
        importlib.invalidate_caches()
        return PathFinder.find_spec(name)


def watch(install=None):
    sys.meta_path[:] = [f for f in sys.meta_path if type(f).__name__ != "Lacking"] + [Lacking(install or INSTALL)]
