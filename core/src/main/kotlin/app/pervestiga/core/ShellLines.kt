package app.pervestiga.core

// Shell lines in a Python cell (the web's src/lib/run/shell-lines.ts, which says what they are): pv_capture.py runs
// them on the server, so a cell that has one goes there. shell-lines.json checks the two agree.

/** Programs a line of a cell is known to be for without a ! in front. */
internal val SHELL_NAMES = setOf(
    "pip", "pip3", "python", "python3", "uv", "conda", "mamba", "apt", "apt-get", "sudo", "git", "gh", "ls", "cd", "pwd", "cat", "head", "tail", "mkdir", "rm", "cp", "mv", "touch",
    "wget", "curl", "unzip", "zip", "tar", "gunzip", "node", "npm", "npx", "yarn", "pnpm", "bash", "sh", "chmod", "chown", "find", "grep", "sed", "awk", "echo", "export", "source",
    "which", "make", "cmake", "gcc", "g++", "go", "cargo", "rustc", "java", "javac", "ssh", "scp", "rsync", "df", "du", "ps", "whoami", "uname", "wc", "sort", "uniq", "tree", "ln", "diff",
    "nvidia-smi", "hf", "huggingface-cli", "modal", "vercel", "aws", "wandb", "jupyter", "pytest", "ruff", "black", "ffmpeg", "docker", "kubectl",
)
/** Those a line can be with nothing after: df, say, is more likely a table someone forgot to load. */
private val ALONE = setOf("ls", "pwd", "whoami", "nvidia-smi", "make", "tree", "ps")
private val SHELL_MAGIC = Regex("^%{1,2}(?:pip|conda|mamba|uv|run|system|sx|bash|sh|script)\\b")
private val WHOLE = Regex("^%%(?:bash|sh|script|writefile|file)\\b")
private val STRINGS = Regex("(\"\"\"|''')[\\s\\S]*?(?:\\1|$)")
private val MARKED = Regex("^(?:!|[A-Za-z_]\\w*\\s*=\\s*!(?!=))")
private val NAMED = Regex("^([A-Za-z][\\w.+-]*)(?:\\s+[^=\\s:,)]|$)")
private val WORDS = Regex("^\\s*[\\w.+-]+\\s+(?:in|is|if|and|or|not)\\b")

private fun outsideStrings(code: String) = STRINGS.replace(code) { m -> m.value.replace(Regex("[^\\n]"), " ").replace(Regex("^ {3}"), "'' ") }

private fun bound(name: String, code: String) = Regex("^\\w+$").matches(name) &&
    Regex("(?:^|[^\\w.])$name[ \\t]*(?:=(?!=)|,.*=|:)|\\b(?:import|as|for|def|class)[ \\t]+(?:[^\\n]*[ \\t,(])?$name\\b", RegexOption.MULTILINE).containsMatchIn(code)

/** The line numbers (from 0) of a cell's shell and notebook lines; [needs]: those that only a machine with a shell runs. */
class ShellLines(val all: List<Int>, val needs: List<Int>, val whole: Boolean)

fun shellLines(code: String): ShellLines {
    val plain = outsideStrings(code)
    val lines = plain.split("\n")
    val first = lines.indexOfFirst { it.isNotBlank() && !it.trimStart().startsWith("#") }
    if (first >= 0 && WHOLE.containsMatchIn(lines[first])) {
        val all = (first..lines.lastIndex).toList()
        return ShellLines(all, if (SHELL_MAGIC.containsMatchIn(lines[first])) all else emptyList(), true)
    }
    val all = mutableListOf<Int>()
    val needs = mutableListOf<Int>()
    lines.forEachIndexed { i, line ->
        val text = line.trim()
        val marked = MARKED.containsMatchIn(text)
        val name = NAMED.find(text)?.groupValues?.get(1).orEmpty()
        val bare = name in SHELL_NAMES && (text != name || name in ALONE) && !WORDS.containsMatchIn(line) && !bound(name, plain)
        if (marked || bare || text.startsWith("%")) all += i
        if (marked || bare || SHELL_MAGIC.containsMatchIn(text)) needs += i
    }
    return ShellLines(all, needs, false)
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
