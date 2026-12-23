package app.pervestiga.core

// Lines of a Python cell that are the shell's (the web's src/lib/run/shell-lines.ts). As in Jupyter they are marked:
// `!git clone …`, `%pip install x`, or a whole %%bash cell. pv_capture.py runs them on the server, so a cell that has
// one goes there. A command typed as in a terminal isn't run: the cell says so and hands it to the Terminal
// (terminalCommand). shell_lines.json checks the two agree.

/** Programs a line is known to be meant for when it has no mark in front. */
internal val SHELL_NAMES = setOf(
    "pip", "pip3", "python", "python3", "uv", "conda", "mamba", "apt", "apt-get", "sudo", "git", "gh", "ls", "cd", "pwd", "cat", "head", "tail", "mkdir", "rm", "cp", "mv", "touch",
    "wget", "curl", "unzip", "zip", "tar", "gunzip", "node", "npm", "npx", "yarn", "pnpm", "bash", "sh", "chmod", "chown", "find", "grep", "sed", "awk", "echo", "export", "source",
    "which", "make", "cmake", "gcc", "g++", "go", "cargo", "rustc", "java", "javac", "ssh", "scp", "rsync", "df", "du", "ps", "whoami", "uname", "wc", "sort", "uniq", "tree", "ln", "diff",
    "nvidia-smi", "hf", "huggingface-cli", "modal", "vercel", "aws", "wandb", "jupyter", "pytest", "ruff", "black", "ffmpeg", "docker", "kubectl",
)
/** Those a line can be with nothing after: df, say, is more likely a table someone forgot to load. */
private val ALONE = setOf("ls", "pwd", "whoami", "nvidia-smi", "make", "tree", "ps")
private val SHELL_MAGIC = Regex("^%{1,2}(?:pip|conda|mamba|uv|cd|ls|pwd|mkdir|rmdir|rm|cp|mv|cat|run|system|sx|bash|sh|script)\\b")
private val WHOLE = Regex("^%%(?:bash|sh|script|writefile|file)\\b")
private val STRINGS = Regex("(\"\"\"|''')[\\s\\S]*?(?:\\1|$)")
private val MARKED = Regex("^(?:!|[A-Za-z_]\\w*\\s*=\\s*!(?!=))")
private val NAMED = Regex("^([A-Za-z][\\w.+-]*)(?:\\s+[^=\\s:,)]|$)")
private val ANY_NAME = Regex("^\\s*from\\s+\\S+\\s+import\\s+\\*", RegexOption.MULTILINE)
private val WORDS = Regex("^\\s*[\\w.+-]+\\s+(?:in|is|if|and|or|not)\\b")

private fun outsideStrings(code: String) = STRINGS.replace(code) { m -> m.value.replace(Regex("[^\\n]"), " ").replace(Regex("^ {3}"), "'' ") }

private fun bound(name: String, code: String) = Regex("^\\w+$").matches(name) &&
    Regex("(?:^|[^\\w.])$name[ \\t]*(?:=(?!=)|,.*=|:)|\\b(?:import|as|for|def|class)[ \\t]+(?:[^\\n]*[ \\t,(])?$name\\b", RegexOption.MULTILINE).containsMatchIn(code)

/** The line numbers (from 0) of a cell's marked lines, [needs] being those that only a machine with a shell runs; and of the commands [typed] with no mark. */
class ShellLines(val all: List<Int>, val needs: List<Int>, val typed: List<Int>, val whole: Boolean)

fun shellLines(code: String): ShellLines {
    val plain = outsideStrings(code)
    val lines = plain.split("\n")
    val first = lines.indexOfFirst { it.isNotBlank() && !it.trimStart().startsWith("#") }
    if (first >= 0 && WHOLE.containsMatchIn(lines[first])) {
        val all = (first..lines.lastIndex).toList()
        return ShellLines(all, if (SHELL_MAGIC.containsMatchIn(lines[first])) all else emptyList(), emptyList(), true)
    }
    // After `from x import *` any name may be the code's own.
    val anyName = ANY_NAME.containsMatchIn(plain)
    val all = mutableListOf<Int>()
    val needs = mutableListOf<Int>()
    val typed = mutableListOf<Int>()
    // A line that ends in \ goes on in the next, which is what the first is.
    var into: List<MutableList<Int>> = emptyList()
    lines.forEachIndexed { i, line ->
        if (i == 0 || !lines[i - 1].endsWith("\\")) {
            val text = line.trim()
            val name = NAMED.find(text)?.groupValues?.get(1).orEmpty()
            into = when {
                MARKED.containsMatchIn(text) || SHELL_MAGIC.containsMatchIn(text) -> listOf(all, needs)
                text.startsWith("%") -> listOf(all)
                !anyName && name in SHELL_NAMES && (text != name || name in ALONE) && !WORDS.containsMatchIn(line) && !bound(name, plain) -> listOf(typed)
                else -> emptyList()
            }
        }
        into.forEach { it += i }
    }
    return ShellLines(all, needs, typed, false)
}

/** What a cell has that was meant for a terminal: the commands, the line (from 1) of the first, and what to say about it. */
data class TerminalCommand(val commands: String, val line: Int, val message: String)

fun terminalCommand(code: String): TerminalCommand? {
    val typed = shellLines(code).typed
    if (typed.isEmpty()) return null
    val lines = code.split("\n")
    val first = lines[typed[0]].trim()
    val shown = if (first.length > 60) first.take(59) + "…" else first
    val here = if (Regex("^pip3?\\s").containsMatchIn(first)) "write %pip instead of pip" else "start the line with !"
    return TerminalCommand(typed.joinToString("\n") { lines[it].trim() }, typed[0] + 1, "“$shown” is a terminal command, and a cell runs Python. Run it in the Terminal, or $here to run it here.")
}

/** Whether a cell has a line only a machine with a shell can run. */
fun needsShell(code: String) = shellLines(code).needs.isNotEmpty()

private val TIME = Regex("^%time\\s+(\\S.*)$")
private val SET = Regex("^([A-Za-z_]\\w*)\\s*=\\s*!")

/** The code as Python for whoever only reads it: its shell and notebook lines as lines that do nothing, each in its place. */
fun withoutMagics(code: String): String {
    val found = shellLines(code)
    if (found.all.isEmpty()) return code
    val at = found.all.toSet()
    return code.split("\n").mapIndexed { i, line ->
        val text = line.trimStart()
        val indent = line.dropLast(text.length)
        if (i !in at) line
        else if (found.whole) "# $line"
        else TIME.find(text)?.let { "$indent${it.groupValues[1]}" } ?: SET.find(text)?.let { "$indent${it.groupValues[1]} = []  # $text" } ?: "${indent}pass  # $text"
    }.joinToString("\n")
}
