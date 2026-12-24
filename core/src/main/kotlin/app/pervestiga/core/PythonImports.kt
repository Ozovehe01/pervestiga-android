package app.pervestiga.core

import kotlinx.serialization.json.Json
import java.io.File

// Where the agent's run goes, decided by the app from the cell's imports, not by the model (the
// web's serverOnlyImports and runPlace in src/lib/ai/agent.ts; agent.json checks they agree).

/** Python's own module names (the web's src/lib/run/python-stdlib.json, copied by scripts/web-fixtures.mjs). */
private val STDLIB: Set<String> by lazy {
    val text = object {}.javaClass.getResourceAsStream("/python-stdlib.json")?.bufferedReader()?.use { it.readText() } ?: "[]"
    Json.decodeFromString<List<String>>(text).toSet()
}

/** Whether a top-level module is Python's own (the standard library). */
fun isStdlib(module: String): Boolean = module in STDLIB

/** What Python has on every device (the phone's built-in set; the browser has these too) besides its standard library. */
val DEVICE_PYTHON = setOf("numpy", "pandas", "scipy", "sklearn", "matplotlib", "mpl_toolkits", "seaborn", "PIL", "plotly", "altair", "bokeh", "IPython")

/** Libraries the phone has and the browser doesn't: for the files on it (Excel, PDF; app/build.gradle.kts). */
val PHONE_PYTHON = setOf("openpyxl", "et_xmlfile", "pypdf")

/** The top-level modules a cell imports (`import a.b as c, d` → a, d; `from e.f import g` → e), in order; relative imports skipped. */
fun topLevelImports(code: String): List<String> {
    val found = mutableListOf<String>()
    fun add(name: String) {
        val top = name.trim().substringBefore(".")
        if (Regex("^[A-Za-z_]\\w*$").matches(top) && top !in found) found += top
    }
    for (raw in code.split("\n")) {
        val line = raw.replace(Regex("#.*$"), "")
        for (stmt in line.split(";")) {
            Regex("^\\s*import\\s+(.+)$").find(stmt)?.let { m -> m.groupValues[1].split(",").forEach { add(it.trim().split(Regex("\\s+as\\s+"))[0]) } }
            Regex("^\\s*from\\s+([A-Za-z_][\\w.]*)\\s+import\\b").find(stmt)?.let { add(it.groupValues[1]) }
        }
    }
    return found
}

/** The libraries a Python cell imports that the phone's built-in Python hasn't got (PyTorch, XGBoost, transformers, …), without the note's [own] files. */
fun notBuiltIn(code: String, own: (String) -> Boolean = { false }): List<String> =
    topLevelImports(code).filter { it !in STDLIB && it !in DEVICE_PYTHON && it !in PHONE_PYTHON && !own(it) }

/** The libraries a Python cell imports that only the server has, and "notebook commands" when it has some. */
fun serverOnlyImports(code: String): List<String> =
    notBuiltIn(code) + if (needsShell(code)) listOf("notebook commands") else emptyList()

/** What the built-in Python has of a cell's imports, each with the name pip installs it by: the phone's Linux gets those it lacks. */
fun builtInPackages(code: String): Map<String, String> = topLevelImports(code).filter { it in DEVICE_PYTHON || it in PHONE_PYTHON }.associateWith { PIP_NAMES[it] ?: it }
private val PIP_NAMES = mapOf("sklearn" to "scikit-learn", "PIL" to "pillow", "mpl_toolkits" to "matplotlib", "IPython" to "ipython", "et_xmlfile" to "et-xmlfile")

/** Whether `import [module]` in a cell means a file of the note's folder [dir] (cells/train.py, a package beside them), not a library. */
fun isOwnModule(dir: File, module: String): Boolean = listOf(dir, File(dir, "cells")).any { File(it, "$module.py").isFile || File(it, "$module/__init__.py").isFile }

/** What runs a Python cell: the phone's built-in Python, its Linux (the terminal's Python), or the server. */
enum class PythonHome { BuiltIn, Linux, Server }

/**
 * Where a Python cell runs when nothing was chosen for it. The built-in Python starts at once, so it takes what it
 * can. What it hasn't got is looked for in the phone's Linux, once that has been used ([linuxUsed]: until then nothing
 * is installed there); a command (!pip install x) runs there as in the terminal. The server is for what neither has,
 * and never for a cell that uses the note's own files, which aren't there. [linux]: this phone has it, and may use it.
 */
fun pythonHome(code: String, linux: Boolean, linuxUsed: Boolean, own: (String) -> Boolean): PythonHome = when {
    needsShell(code) -> if (linux) PythonHome.Linux else PythonHome.Server
    notBuiltIn(code, own).isEmpty() -> PythonHome.BuiltIn
    linux && linuxUsed -> PythonHome.Linux
    topLevelImports(code).any(own) -> PythonHome.BuiltIn
    else -> PythonHome.Server
}

/** A Python cell importing a library only the server has runs there; otherwise where the model asked, or the phone. */
fun runPlace(language: String, code: String, asked: String?): String? =
    if (language == "python" && serverOnlyImports(code).isNotEmpty()) "server" else asked

/**
 * The library a device run failed for lack of, when the server has it (the web's missingOnDevice): an
 * import the code's own text doesn't show (pandas' to_excel needs openpyxl), so it wasn't sent to the
 * server up front. Null for any other error, and for the phone's own libraries.
 */
fun missingOnDevice(errorText: String?): String? {
    val m = Regex("ModuleNotFoundError: No module named '([\\w.]+)'").find(errorText ?: "") ?: return null
    val top = m.groupValues[1].substringBefore(".")
    return top.takeIf { it !in DEVICE_PYTHON && !isStdlib(it) }
}
