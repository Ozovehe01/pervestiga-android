package app.pervestiga.core

// What a terminal says back to a program that asks what it is, how large, and its colours (the web's
// pv_machine.py answers()). Said where the program runs, at once: it waits a moment for it, and takes what
// comes later for typing. Where the cursor is, only the screen knows (Screen.replies).

private val ASKED = Regex("\u001b\\[(?:([>=]?)0?c|(>)0?q|(5)n|\\?(\\d+)\\\$p|(1[48])t)|\u001b\\](1[012]);\\?(?:\u0007|\u001b\\\\)")
/** What the terminal does, of the modes a program can ask about ([Screen]). */
private val HAS = setOf(1, 6, 7, 25, 1000, 1002, 1003, 1006, 1007, 1048, 1049, 2004, 2026)

/** One program's: what it prints goes through [to], which gives what to type back. */
class TerminalAnswers {
    private var half = ""

    fun to(text: String, tty: Tty): String {
        if (half.isEmpty() && '\u001b' !in text) return ""
        val s = half + text
        val out = StringBuilder()
        for (m in ASKED.findAll(s)) {
            val (kind, name, well, mode, size, colour) = m.destructured
            out.append(when {
                name.isNotEmpty() -> "\u001bP>|Pervestiga\u001b\\"
                well.isNotEmpty() -> "\u001b[0n"
                mode.isNotEmpty() -> "\u001b[?$mode;${if (mode.toIntOrNull() in HAS) 2 else 0}\$y"
                size == "18" -> "\u001b[8;${tty.lines};${tty.columns}t"
                size.isNotEmpty() -> "\u001b[4;${tty.lines * 20};${tty.columns * 8}t"
                colour.isNotEmpty() -> "\u001b]$colour;rgb:${(if (tty.light) (if (colour == "11") "e3e9ec" else "0b0d0f") else if (colour == "11") "080a0b" else "c9d1d5").chunked(2).joinToString("/") { it + it }}\u001b\\"
                kind == "=" -> ""
                kind == ">" -> "\u001b[>0;277;0c"
                else -> "\u001b[?1;2c"
            })
        }
        // A question cut in two is read with its other half.
        val last = s.lastIndexOf('\u001b')
        half = if (last >= 0 && s.length - last < 12 && ASKED.find(s, last)?.range?.first != last) s.substring(last) else ""
        return out.toString()
    }
}
