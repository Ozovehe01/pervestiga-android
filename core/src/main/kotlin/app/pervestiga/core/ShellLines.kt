package app.pervestiga.core

// The lines of a Python cell that are Jupyter's own notation (the web's src/lib/run/shell-lines.ts): `!git clone …`,
// `%pip install x`, `a = !ls`, `print?`, a whole %%bash cell, and `ls` or `pip install x` alone in a cell. Jupyter's engine
// (IPython) reads and runs them on the server (pv_capture.py _jupyter), so a cell that has one goes there, and which
// commands exist is for it to say. Among other lines a command with no mark is an error in Jupyter too. It is known by
// Python's grammar, not by its name: two words side by side are never Python. The cell says so and hands it to the
// Terminal (terminalCommand). shell_lines.json checks the two agree.

/** The words a line of Python can begin with and have another word after (print and exec: Python 2's, whose error Python explains). */
private val PYTHON = "False None True and as assert async await break class continue def del elif else except finally for from global if import in is lambda nonlocal not or pass raise return try while with yield match case type lazy print exec".split(" ").toSet()
/** A name, perhaps options, then what Python can't have there: a word, a string, ~, $ or a path from here. Python's own words between two names (x in y) can. */
private val COMMAND = Regex("^([A-Za-z]\\w*)[\\w.+-]*(?:\\s+--?\\w[\\w-]*)*\\s+(?!(?:and|as|async|else|for|if|in|is|not|or)(?![\\w./-]))(?:[\\w\"'~$]|\\.(?:[/.]|\\s*$))")
/** Jupyter's notation at the start of a line, in what a name is set to, or a ? for help. */
private val MARKED = Regex("^(?:!(?!=)|%{1,2}[A-Za-z]|\\?{1,2}[\\w%*.]|[A-Za-z_]\\w*\\s*=\\s*(?:!(?!=)|%[A-Za-z]))|^[\\w%*.]+\\?{1,2}$")
/** What the browser and the phone have in place already: how figures look, code reloading, a variable. */
private val DEVICE = Regex("^%(?:matplotlib|config|load_ext|reload_ext|autoreload|env|set_env)\\b")
/** Whole cells that are Python all the same. */
private val PYTHON_CELL = Regex("^%%(?:time|timeit|capture|prun|debug|code_wrap)\\b")
/** All there is in the cell: a name, or a name and what follows it that isn't an assignment or a call. No such line does anything in Python. */
private val ALONE = Regex("^[A-Za-z_]\\w*(?:\\s+(?![=(\\[]|\\S{1,3}=)\\S.*)?$")
/** A mark that no single \ is in front of. */
private const val BARE = "(?<!(?<!\\\\)\\\\)"
/** Strings and comments, whichever begins first: quotes in one don't open another. (Loops over single characters only: over a group, a long string would overflow the stack.) */
private val QUOTED = Regex("(\"\"\"|''')[\\s\\S]*?(?:$BARE\\1|\\z)|\"(?:\"|[^\\n]*?$BARE\")|'(?:'|[^\\n]*?$BARE')|#[^\\n]*")

private fun outsideStrings(code: String) = QUOTED.replace(code) { m -> if (m.groupValues[1].isEmpty()) m.value else m.value.replace(Regex("[^\\n]"), " ").replace(Regex("^ {3}"), "'' ") }

/** The cell's one line, if that is all it has besides comments and it is a command as Jupyter reads one. */
private fun aloneLine(code: String): String? {
    val said = code.split("\n").map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.singleOrNull() ?: return null
    return said.takeIf { ALONE.containsMatchIn(it) && Regex("^\\w+").find(it)!!.value !in PYTHON }
}

/** The line numbers (from 0) of a cell's lines in Jupyter's notation, [needs] being those that only the server runs; and of the commands [typed] with no mark. */
class ShellLines(val all: List<Int>, val needs: List<Int>, val typed: List<Int>, val whole: Boolean)

fun shellLines(code: String): ShellLines {
    val plain = outsideStrings(code)
    val lines = plain.split("\n")
    val first = lines.indexOfFirst { it.isNotBlank() && !it.trimStart().startsWith("#") }
    if (first >= 0 && lines[first].startsWith("%%") && !PYTHON_CELL.containsMatchIn(lines[first])) {
        val all = (first..lines.lastIndex).toList()
        return ShellLines(all, all, emptyList(), true)
    }
    if (aloneLine(code) != null) return ShellLines(listOf(first), listOf(first), emptyList(), false)
    val all = mutableListOf<Int>()
    val needs = mutableListOf<Int>()
    val typed = mutableListOf<Int>()
    // A line that ends in \ goes on in the next, which is what the first is.
    var into: List<MutableList<Int>> = emptyList()
    lines.forEachIndexed { i, line ->
        if (i == 0 || !lines[i - 1].endsWith("\\")) {
            val text = line.trim()
            val name = COMMAND.find(text)?.groupValues?.get(1)
            into = when {
                DEVICE.containsMatchIn(text) -> listOf(all)
                MARKED.containsMatchIn(text) -> listOf(all, needs)
                name != null && name !in PYTHON -> listOf(typed)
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
    return TerminalCommand(typed.joinToString("\n") { lines[it].trim() }, typed[0] + 1, "“$shown” isn’t Python. If it’s a command, run it in the Terminal, or $here as in Jupyter.")
}

/** A sum with a name the cell doesn't have (x - 1): a mistake in Python, not a command. */
private val SUMS = Regex("^\\w+\\s+[-+*/%<>&|^@]{1,2}\\s+\\S")
private val NOT_KNOWN = Regex("(?:Syntax|Name|Usage)Error: ")
private val UNKNOWN = Regex("NameError: name '(\\w+)' is not defined")

/**
 * What to hand to the Terminal after a cell failed with [error]: its commands, or the line Python took for sums with
 * a name it doesn't have (`ls -la`, `cd /tmp`, `nvidia-smi`).
 */
fun commandsFor(code: String, error: String): String? {
    terminalCommand(code)?.let { return it.commands }
    val alone = aloneLine(code)
    if (alone != null && NOT_KNOWN.containsMatchIn(error) && !SUMS.containsMatchIn(alone)) return alone
    val name = UNKNOWN.find(error)?.groupValues?.get(1) ?: return null
    val sums = Regex("^$name(?:[-+]+\\w+)*(?:\\s+[-/~.*][^\\s=].*)?\\s*$")
    return outsideStrings(code).split("\n").firstOrNull { sums.containsMatchIn(it) }?.trim()
}

/** Whether a cell has a line only the server can run. */
fun needsShell(code: String) = shellLines(code).needs.isNotEmpty()

private val TIME = Regex("^%time\\s+(\\S.*)$")
private val SET = Regex("^([A-Za-z_]\\w*)\\s*=\\s*[!%]")

/** The code as Python for whoever only reads it: its lines in Jupyter's notation as lines that do nothing, each in its place. */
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
