package app.pervestiga.core

import kotlinx.serialization.Serializable

// A terminal's screen: what a program's output looks like once every code in it is obeyed (colours, lines
// redrawn in place, whole-screen programs such as vim and htop). The same as the web's lib/run/screen.ts;
// its tests/fixtures/screen.json holds both to it.

/** How a stretch of text looks. Colours: 0–255 a terminal colour, 0x1000000 + rgb an exact one; null the page's own. */
@Serializable
data class TextLook(val fg: Int? = null, val bg: Int? = null, val bold: Boolean = false, val dim: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false, val inverse: Boolean = false, /** Written, but not to be seen. */ val hidden: Boolean = false, /** The web address it opens. */ val link: String? = null)
@Serializable
data class TextRun(val text: String, val style: TextLook = TextLook())

private const val HISTORY = 3_000
/** Letters the line-drawing set stands for (borders in htop, dialog, tmux). */
private val LINES = "_`abcdefghijklmnopqrstuvwxyz{|}~".zip(" ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·").toMap()

/** The letters two cells wide: Unicode's own list (East Asian Width), as every terminal has it. */
private val WIDE: IntArray = (
    "1100-115f 231a-231b 2329-232a 23e9-23ec 23f0 23f3 25fd-25fe 2614-2615 2648-2653 267f 2693 26a1 26aa-26ab 26bd-26be 26c4-26c5 26ce " +
    "26d4 26ea 26f2-26f3 26f5 26fa 26fd 2705 270a-270b 2728 274c 274e 2753-2755 2757 2795-2797 27b0 27bf " +
    "2b1b-2b1c 2b50 2b55 2e80-303e 3041-3247 3250-4dbf 4e00-a4c6 a960-a97c ac00-d7a3 f900-faff fe10-fe19 fe30-fe6b ff01-ff60 ffe0-ffe6 16fe0-1b2fb 1f004 " +
    "1f0cf 1f18e 1f191-1f19a 1f200-1f320 1f32d-1f335 1f337-1f37c 1f37e-1f393 1f3a0-1f3ca 1f3cf-1f3d3 1f3e0-1f3f0 1f3f4 1f3f8-1f3fa 1f400-1f43e 1f440 1f442-1f4fc 1f4ff-1f53d " +
    "1f54b-1f54e 1f550-1f567 1f57a 1f595-1f596 1f5a4 1f5fb-1f64f 1f680-1f6c5 1f6cc 1f6d0-1f6d2 1f6d5-1f6df 1f6eb-1f6ec 1f6f4-1f6fc 1f7e0-1f7f0 1f90c-1f93a 1f93c-1f945 1f947-1f9ff " +
    "1fa70-1faf8 20000-3fffd"
    ).split(' ').flatMap { r -> r.split('-').map { it.toInt(16) }.let { listOf(it.first(), it.last()) } }.toIntArray()
private fun joined(cp: Int) = cp in 0x1160..0x11ff || cp in 0x1f3fb..0x1f3ff || Character.getType(cp).toByte().let { it == Character.NON_SPACING_MARK || it == Character.ENCLOSING_MARK || it == Character.FORMAT }

/** Cells a character takes: 0 joined to the one before, 2 for wide ones, 1 for the rest. */
private fun cells(cp: Int): Int {
    if (cp < 0x300) return 1
    if (joined(cp)) return 0
    var a = 0
    var b = WIDE.size / 2
    while (a < b) {
        val m = (a + b) / 2
        if (WIDE[m * 2 + 1] < cp) a = m + 1 else b = m
    }
    return if (a * 2 < WIDE.size && cp >= WIDE[a * 2]) 2 else 1
}

private val ADDRESS = Regex("https?://[^\\s\"'<>`]+")
private val REST = Regex("[\\w\\-.~:/?#\\[\\]@!\$&()*+,;=%]+")
private val ENDING = Regex("[.,;:!?)\\]}]+$")
private fun wide(text: String): Int = text.codePoints().map(::cells).sum()

/**
 * The addresses in what was printed, as links. A program that breaks its own lines (Rich, Ink) breaks a long
 * address too: one that ends at the last column goes on in a next line that has nothing else.
 */
private fun linked(lines: List<List<TextRun>>, columns: Int): List<List<TextRun>> {
    if (lines.none { l -> l.any { "://" in it.text } }) return lines
    class Part(val line: Int, val from: Int, val text: String)
    val out = lines.toMutableList()
    fun words(i: Int) = lines[i].joinToString("") { it.text }
    for (i in lines.indices) {
        if (lines[i].none { "://" in it.text }) continue
        val text = words(i)
        for (m in ADDRESS.findAll(text)) {
            val parts = mutableListOf(Part(i, m.range.first, m.value))
            if (m.range.last + 1 == text.length) {
                var k = i
                var last = text
                while (k + 1 < lines.size && last.isNotEmpty() && wide(last) % columns == 0) {
                    last = words(++k)
                    val rest = last.trimEnd()
                    if (!REST.matches(rest) || "://" in rest) break
                    parts += Part(k, 0, rest)
                }
            }
            val url = parts.joinToString("") { it.text }.replace(ENDING, "")
            var left = url.length
            for (p in parts) {
                out[p.line] = marked(out[p.line], p.from, p.from + minOf(left, p.text.length), url)
                left -= p.text.length
                if (left <= 0) break
            }
        }
    }
    return out
}
/** A line with its letters [from] until [to] linking to [url], where they don't link already. */
private fun marked(line: List<TextRun>, from: Int, to: Int, url: String): List<TextRun> {
    var at = 0
    return line.flatMap { r ->
        val a = maxOf(0, from - at)
        val b = minOf(r.text.length, to - at)
        at += r.text.length
        if (a >= b || r.style.link != null) listOf(r)
        else listOf(TextRun(r.text.substring(0, a), r.style), TextRun(r.text.substring(a, b), r.style.copy(link = url)), TextRun(r.text.substring(b), r.style)).filter { it.text.isNotEmpty() }
    }
}

class Screen(columns: Int = 80, lines: Int = 24) {
    var columns = columns; private set
    var lines = lines; private set
    /** [on]: goes on in the next row, broken only for lack of width. */
    private class Row(var ch: Array<String>, var st: Array<TextLook>, var on: Boolean = false)
    /** What is put away while the cursor is elsewhere (DECSC). */
    private class Kept(val x: Int, val y: Int, val look: TextLook, val first: Boolean, val second: Boolean, val shifted: Boolean, val origin: Boolean)
    private class Main(val rows: MutableList<Row>, val x: Int, val y: Int, val look: TextLook, val kept: Kept)

    /** What the codes say is written with. */
    private var look = PLAIN
        set(v) { field = v; pen = if (href == null) v else v.copy(link = href) }
    /** That, with the link being written (OSC 8). */
    private var pen = PLAIN
    private var href: String? = null
    private var past = ArrayDeque<Row>()
    private var rows: MutableList<Row> = MutableList(lines) { blank() }
    /** Where the next letter goes. At [columns] the line is full: it goes on the next one, unless the cursor moves first. */
    private var x = 0
    private var y = 0
    private var top = 0
    private var bottom = lines - 1
    private var kept = START
    private var main: Main? = null
    /** The two sets of letters a program can have at hand, whether each is the line-drawing one, and which is in use. */
    private var first = false
    private var second = false
    private var shifted = false
    /** Lines are counted from the top of the part that scrolls. */
    private var origin = false
    private var wraps = true
    private var inserts = false
    private val stops = HashMap<Int, Boolean>()
    private var noStops = false
    /** The last letter written, for a program that asks for more of it; empty once anything else came. */
    private var again = ""
    private var left = ""

    /** Where the cursor is, for a program that asked: to be typed back. The rest that programs ask is answered where they run ([answers]). */
    var replies = ""
    /** The arrow keys are asked for in their other form (vim, less). */
    var appKeys = false; private set
    /** Pasted text is asked to be marked as pasted. */
    var marksPaste = false; private set
    var cursorShown = true; private set
    /** The program hears of the mouse: every tap and turn of the wheel is its own to answer. */
    var mouse = false; private set
    private var mouseWords = false
    /** Where it doesn't, the wheel is arrow keys to a program that has the whole screen, unless it said not to. */
    private var wheelKeys = true
    /** Text it put on the clipboard (OSC 52), until that is done. */
    var copied: String? = null
    /** A whole-screen program is on: it draws the screen itself, and wants each key as it is pressed. */
    val whole get() = main != null
    /** The page the program asked to have opened (the machine's `open`), until it is. */
    var asked: String? = null
    /** The last page it asked for, opened or not: a sign-in may end there. */
    var page: String? = null; private set
    val cursorRow get() = y
    val cursorColumn get() = minOf(x, columns - 1)

    /** What [lines] turns of the wheel (up: less than 0) over a cell send the program; null: the wheel isn't its own. */
    fun wheel(lines: Int, row: Int = y, column: Int = 0): String? {
        val n = minOf(kotlin.math.abs(lines), 200)
        if (mouse) return button(if (lines < 0) 64 else 65, row, column).repeat(n)
        if (whole && wheelKeys) return "\u001b${if (appKeys) "O" else "["}${if (lines < 0) "A" else "B"}".repeat(n)
        return null
    }
    /** What a tap on a cell sends the program; null: it doesn't hear of taps. */
    fun click(row: Int, column: Int): String? = if (mouse) button(0, row, column) + button(0, row, column, true) else null
    private fun button(what: Int, row: Int, column: Int, up: Boolean = false): String {
        val a = column.coerceIn(0, columns - 1) + 1
        val b = row.coerceIn(0, lines - 1) + 1
        return if (mouseWords) "\u001b[<$what;$a;$b${if (up) "m" else "M"}" else "\u001b[M" + listOf(if (up) 3 else what, a, b).joinToString("") { (32 + minOf(it, 94)).toChar().toString() }
    }

    private fun blank() = Row(Array(columns) { " " }, erased().let { e -> Array(columns) { e } })
    /** What is erased keeps the background being written with. */
    private fun erased() = if (look.bg == null) PLAIN else TextLook(bg = look.bg)

    /** How often a drawing has been waited for that hasn't ended. */
    private var waits = 0
    /**
     * What the program printed next. One that says where a drawing begins and ends (mode 2026) is shown it
     * whole, never half: the start of one waits here for its end, unless the end doesn't come or the program
     * asks something in it. [last]: nothing more comes.
     */
    fun feed(text: String, last: Boolean = false) {
        val s = left + text
        left = ""
        if (DRAWN in text) waits = 0
        val from = s.lastIndexOf(DRAWS)
        val wait = !last && from >= 0 && s.indexOf(DRAWN, from) < 0 && s.length - from < 400_000 && !ASKS.containsMatchIn(s.substring(from)) && ++waits < 4
        eat(if (wait) s.substring(0, from) else s)
        if (wait) left += s.substring(from)
    }

    private fun eat(s: String) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\u001b') {
                val n = escape(s, i)
                if (n < 0) {
                    // The rest of the code hasn't come yet. One that never ends is dropped.
                    if (s.length - i < 4_096) left = s.substring(i)
                    return
                }
                if (s[n - 1] != 'b') again = ""
                i = n
            } else if (c < ' ' || c == '\u007f') { control(c); again = ""; i++ }
            else if (c.isHighSurrogate() && i + 1 == s.length) { left = c.toString(); return }
            else {
                val cp = s.codePointAt(i)
                val n = Character.charCount(cp)
                val ch = s.substring(i, i + n)
                val w = cells(cp)
                if (w > 0) again = if (n == 1 && (if (shifted) second else first)) (LINES[c] ?: c).toString() else ch
                put(if (w > 0) again else ch, w)
                i += n
            }
        }
    }

    private fun put(ch: String, w: Int) {
        if (w == 0) {
            val row = rows[y]
            val at = if (x > 0 && row.ch[x - 1].isEmpty()) x - 2 else x - 1
            if (at >= 0 && row.ch[at].length < 60) row.ch[at] += ch
            return
        }
        if (x + w > columns) {
            if (wraps) {
                if (x < columns) { part(rows[y], x, pen); rows[y].ch[x] = " "; rows[y].st[x] = pen }
                rows[y].on = true
                x = 0
                down()
            } else {
                x = columns - 1
                if (w == 2) return
            }
        }
        if (inserts) shift(w)
        val row = rows[y]
        part(row, x, pen)
        part(row, x + w, pen)
        row.ch[x] = ch; row.st[x] = pen
        if (w == 2) { row.ch[x + 1] = ""; row.st[x + 1] = pen }
        x += w
    }
    /** A wide letter cut in two at [x] is gone. */
    private fun part(row: Row, x: Int, st: TextLook = erased()) {
        if (x !in 1 until columns || row.ch[x].isNotEmpty()) return
        row.ch[x] = " "; row.ch[x - 1] = " "
        row.st[x] = st; row.st[x - 1] = st
    }
    /** Room for [n] more at the cursor: what follows moves on, and off the end of the line. */
    private fun shift(n: Int) {
        val row = rows[y]
        val k = minOf(n, columns - x)
        part(row, x)
        part(row, columns - k)
        val e = erased()
        for (c in columns - 1 downTo x + k) { row.ch[c] = row.ch[c - k]; row.st[c] = row.st[c - k] }
        for (c in x until x + k) { row.ch[c] = " "; row.st[c] = e }
    }

    private fun control(c: Char) {
        when (c) {
            '\n', '\u000b', '\u000c' -> { rows[y].on = false; down(); go(x, y) }
            '\r' -> go(0, y)
            '\b' -> go(cursorColumn - 1, y)
            '\t' -> tab(1)
            '\u000e' -> shifted = true
            '\u000f' -> shifted = false
        }
    }
    /** To the next place a tab stops at, or the one before ([way] -1). */
    private fun tab(way: Int) {
        if (way > 0 && x >= columns) return
        var to = cursorColumn + way
        while (to > 0 && to < columns - 1 && !(stops[to] ?: (!noStops && to % 8 == 0))) to += way
        go(to, y)
    }

    private fun go(toX: Int, toY: Int) {
        x = toX.coerceIn(0, columns - 1)
        y = toY.coerceIn(0, lines - 1)
    }
    /** To a place the program names. */
    private fun to(toX: Int, toY: Int) = go(toX, if (origin) (toY + top).coerceIn(top, bottom) else toY)

    private fun down() { if (y == bottom) scroll(1) else if (y < lines - 1) y++ }

    private fun scroll(n: Int) {
        repeat(minOf(kotlin.math.abs(n), bottom - top + 1)) {
            if (n > 0) {
                val gone = rows.removeAt(top)
                rows.add(bottom, blank())
                if (top == 0 && main == null) { past.addLast(gone); if (past.size > HISTORY) { past.removeFirst(); lost++ } }
            } else { rows.removeAt(bottom); rows.add(top, blank()) }
        }
    }

    private fun erase(at: Int, from: Int, until: Int) {
        val row = rows[at]
        val e = erased()
        val to = minOf(until, columns)
        part(row, from)
        part(row, to)
        for (k in from until to) { row.ch[k] = " "; row.st[k] = e }
        if (to == columns) row.on = false
    }

    /** Obeys the code at [i]; where it ends, or -1 when it hasn't all come. */
    private fun escape(s: String, i: Int): Int {
        when (val kind = s.getOrNull(i + 1) ?: return -1) {
            '[' -> {
                var j = i + 2
                while (j < s.length && s[j] in ' '..'?') j++
                if (j >= s.length) return -1
                csi(s.substring(i + 2, j), s[j])
                return j + 1
            }
            ']', 'P', '_', '^', 'X' -> {
                for (j in i + 2 until s.length) {
                    if (s[j] != '\u0007' && s[j] != '\u001b') continue
                    if (s[j] == '\u001b' && j + 1 >= s.length) return -1
                    if (kind == ']') told(s.substring(i + 2, j))
                    return if (s[j] == '\u0007') j + 1 else if (s[j + 1] == '\\') j + 2 else j
                }
                return -1
            }
            '(', ')', '*', '+', '#', '%', ' ' -> {
                val set = s.getOrNull(i + 2) ?: return -1
                if (kind == '(') first = set == '0'
                if (kind == ')') second = set == '0'
                if (kind == '#' && set == '8') {
                    for (r in rows) { r.ch.fill("E"); r.st.fill(PLAIN); r.on = false }
                    go(0, 0)
                }
                return i + 3
            }
            '7' -> keep()
            '8' -> restore()
            'H' -> stops[cursorColumn] = true
            'D' -> { down(); go(x, y) }
            'E' -> { x = 0; down() }
            'M' -> if (y == top) { scroll(-1); go(x, y) } else go(x, y - 1)
            'c' -> reset()
            else -> Unit
        }
        return i + 2
    }

    /** Said to the terminal itself: a link's address, a page to open, or text for the clipboard. */
    private fun told(said: String) {
        if (said.startsWith("52;")) {
            val text = runCatching { String(java.util.Base64.getDecoder().decode(said.substring(said.indexOf(';', 3) + 1)), Charsets.UTF_8) }.getOrDefault("")
            if (text.isNotEmpty()) copied = text
            return
        }
        val m = TOLD.matchEntire(said) ?: return
        val url = m.groupValues[2].takeIf { WEB.matches(it) }
        if (m.groupValues[1].isNotEmpty()) { if (url != null) { if (m.groupValues[1] == "777;open;") asked = url; page = url } } else { href = url; look = look }
    }

    private fun keep() { kept = Kept(x, y, look, first, second, shifted, origin) }
    private fun restore() {
        first = kept.first; second = kept.second; shifted = kept.shifted; origin = kept.origin
        go(kept.x, kept.y)
        look = kept.look
    }
    /** As it was at first, but for what is written on it. */
    private fun soften() {
        look = PLAIN
        top = 0; bottom = lines - 1
        first = false; second = false; shifted = false; origin = false; inserts = false; appKeys = false
        wraps = true; cursorShown = true
        kept = START
    }
    private fun reset() {
        href = null
        soften()
        main = null
        lost += past.size
        past.clear()
        rows = MutableList(lines) { blank() }
        stops.clear(); noStops = false
        marksPaste = false; mouse = false; mouseWords = false
        wheelKeys = true
        go(0, 0)
    }

    private fun csi(body: String, end: Char) {
        val mark = body.firstOrNull()?.takeIf { it in "<=>?" }
        val inner = body.takeLastWhile { it in ' '..'/' }
        val nums = body.substring(if (mark == null) 0 else 1, maxOf(if (mark == null) 0 else 1, body.length - inner.length)).split(';', ':').map { v -> if (v.isEmpty()) -1 else minOf(9_999, v.takeWhile(Char::isDigit).take(9).toIntOrNull() ?: 0) }
        fun n(i: Int = 0, none: Int = 1) = maxOf(nums.getOrNull(i)?.takeIf { it >= 0 } ?: none, if (none == 1) 1 else 0)
        if (inner == "!" && end == 'p') return soften()
        if (inner.isNotEmpty()) return
        if (mark == '?' && (end == 'h' || end == 'l')) { nums.forEach { mode(it, end == 'h') }; return }
        if (mark != null) return
        val row = rows[y]
        when (end) {
            'A', 'F' -> go(if (end == 'F') 0 else x, maxOf(if (y >= top) top else 0, y - n()))
            'e' -> go(x, y + n())
            'B', 'E' -> go(if (end == 'E') 0 else x, minOf(if (y <= bottom) bottom else lines - 1, y + n()))
            'C', 'a' -> go(cursorColumn + n(), y)
            'D' -> go(cursorColumn - n(), y)
            'G', '`' -> go(n() - 1, y)
            'H', 'f' -> to(n(1) - 1, n(0) - 1)
            'd' -> to(x, n() - 1)
            'I', 'Z' -> repeat(minOf(n(), columns)) { tab(if (end == 'I') 1 else -1) }
            'g' -> when (n(0, 0)) { 0 -> stops[cursorColumn] = false; 3 -> { stops.clear(); noStops = true } }
            'b' -> if (again.isNotEmpty()) repeat(minOf(n(), columns * lines)) { put(again, cells(again.codePointAt(0))) }
            'h', 'l' -> if (4 in nums) inserts = end == 'h'
            'J' -> {
                val what = n(0, 0)
                if (what == 0) erase(y, x, columns)
                if (what == 1) erase(y, 0, x + 1)
                for (k in 0 until lines) if (what == 2 || (what == 0 && k > y) || (what == 1 && k < y)) erase(k, 0, columns)
                if (what == 3) { lost += past.size; past.clear() }
            }
            'K' -> { val what = n(0, 0); if (what < 3) erase(y, if (what == 0) x else 0, if (what == 1) x + 1 else columns) }
            'X' -> { go(x, y); erase(y, x, x + n()) }
            '@' -> { go(x, y); shift(n()) }
            'P' -> {
                go(x, y)
                val k = minOf(n(), columns - x)
                part(row, x)
                part(row, x + k)
                val e = erased()
                for (c in x until columns) { row.ch[c] = if (c + k < columns) row.ch[c + k] else " "; row.st[c] = if (c + k < columns) row.st[c + k] else e }
            }
            // Lines taken out here are gone, not history.
            'L', 'M' -> {
                go(x, y)
                if (y in top..bottom) {
                    repeat(minOf(n(), bottom - y + 1)) {
                        rows.removeAt(if (end == 'M') y else bottom)
                        rows.add(if (end == 'M') bottom else y, blank())
                    }
                    x = 0
                }
            }
            'S' -> scroll(n())
            'T' -> scroll(-n())
            'r' -> {
                val a = n(0) - 1
                val b = minOf(lines, n(1, 0).takeIf { it > 0 } ?: lines) - 1
                if (a < b) { top = a; bottom = b; to(0, 0) }
            }
            's' -> keep()
            'u' -> restore()
            'n' -> if (nums[0] == 6) replies += "\u001b[${y - (if (origin) top else 0) + 1};${cursorColumn + 1}R"
            'm' -> sgr(body)
        }
    }

    private fun mode(v: Int, on: Boolean) {
        when (v) {
            1 -> appKeys = on
            6 -> { origin = on; to(0, 0) }
            7 -> wraps = on
            25 -> cursorShown = on
            1000, 1002, 1003 -> mouse = on
            1006 -> mouseWords = on
            1007 -> wheelKeys = on
            1048 -> if (on) keep() else restore()
            2004 -> marksPaste = on
            47, 1047, 1049 -> {
                val m = main
                if (on && m == null) {
                    main = Main(rows, x, y, look, kept)
                    kept = START
                    rows = MutableList(lines) { blank() }
                } else if (!on && m != null) {
                    rows = m.rows
                    kept = m.kept
                    main = null
                    if (v == 1049) { go(m.x, m.y); look = m.look }
                    appKeys = false; cursorShown = true
                } else if (v == 1049) return if (on) keep() else restore()
                top = 0; bottom = lines - 1
            }
        }
    }

    /** How what follows looks. A part can have parts of its own (38:2::r:g:b, 4:3), or take the ones after it (38;2;r;g;b). */
    private fun sgr(body: String) {
        val all = body.split(';').map { p -> p.split(':').map { v -> minOf(9_999, v.trim().takeWhile(Char::isDigit).take(9).toIntOrNull() ?: 0) } }
        var s = look
        var i = 0
        while (i < all.size) {
            val part = all[i]
            when (val v = part[0]) {
                0 -> s = PLAIN
                1 -> s = s.copy(bold = true)
                2 -> s = s.copy(dim = true)
                3 -> s = s.copy(italic = true)
                4 -> s = s.copy(underline = part.getOrNull(1) != 0)
                21 -> s = s.copy(underline = true)
                7 -> s = s.copy(inverse = true)
                8 -> s = s.copy(hidden = true)
                9 -> s = s.copy(strike = true)
                22 -> s = s.copy(bold = false, dim = false)
                23 -> s = s.copy(italic = false)
                24 -> s = s.copy(underline = false)
                27 -> s = s.copy(inverse = false)
                28 -> s = s.copy(hidden = false)
                29 -> s = s.copy(strike = false)
                in 30..37 -> s = s.copy(fg = v - 30)
                in 90..97 -> s = s.copy(fg = v - 82)
                39 -> s = s.copy(fg = null)
                in 40..47 -> s = s.copy(bg = v - 40)
                in 100..107 -> s = s.copy(bg = v - 92)
                49 -> s = s.copy(bg = null)
                38, 48, 58 -> {
                    val own = part.size > 1
                    val of = if (own) part.drop(1) else all.subList(minOf(i + 1, all.size), minOf(i + 5, all.size)).map { it[0] }
                    fun at(k: Int) = (of.getOrNull(k) ?: 0).coerceIn(0, 255)
                    val c = when (of.getOrNull(0)) {
                        5 -> at(1)
                        2 -> 0x1000000 + (if (own && of.size > 4) listOf(2, 3, 4) else listOf(1, 2, 3)).fold(0) { n, k -> n * 256 + at(k) }
                        else -> { look = s; return }
                    }
                    if (!own) i += if (of[0] == 5) 2 else 4
                    if (v == 38) s = s.copy(fg = c)
                    if (v == 48) s = s.copy(bg = c)
                }
            }
            i++
        }
        look = s
    }

    private fun line(part: List<Row>, caret: Int = -1): List<TextRun> {
        val out = mutableListOf<TextRun>()
        val text = StringBuilder()
        var last: TextLook? = null
        fun close() { last?.let { out += TextRun(text.toString(), it) }; text.clear(); last = null }
        var at = 0
        for ((k, r) in part.withIndex()) {
            // The spaces after what was written aren't part of it, unless they are coloured, or the line goes on.
            var end = columns
            if (k == part.size - 1) while (end > 0 && r.ch[end - 1] == " " && r.st[end - 1] == PLAIN) end--
            if (caret >= at) end = maxOf(end, minOf(columns, caret - at + 1))
            for (c in 0 until end) {
                val here = caret == at + c
                val st = if (here) r.st[c].copy(inverse = !r.st[c].inverse) else r.st[c]
                if (here || st != last) { close(); last = st }
                text.append(if (r.st[c].hidden && r.ch[c].isNotEmpty()) " " else r.ch[c])
                if (here) close()
            }
            at += columns
        }
        close()
        return out
    }

    /** The terminal is another size now (a phone turned, the keyboard): lines are broken anew, and the cursor stays by its letter. */
    fun resize(columns: Int, lines: Int) {
        if (columns == this.columns && lines == this.lines) return
        val old = this.columns
        val drawn = if (main != null) rows else null
        val under = main ?: Main(rows, x, y, look, kept)
        val at = under.x
        var last = under.rows.size - 1
        while (last > under.y && under.rows[last].let { r -> r.ch.indices.all { r.ch[it] == " " && r.st[it] == PLAIN } }) last--
        val all = past + under.rows.subList(0, last + 1)
        val row = past.size + under.y
        this.columns = columns
        this.lines = lines
        val style = look
        look = PLAIN
        val made = mutableListOf<Row>()
        var cx = 0
        var cy = 0
        var i = 0
        while (i < all.size) {
            val from = i
            while (all[i].on && i + 1 < all.size) i++
            val ch = all.subList(from, i + 1).flatMap { it.ch.asList() }
            val st = all.subList(from, i + 1).flatMap { it.st.asList() }
            val caret = if (row in from..i) (row - from) * old + at else -1
            var end = ch.size
            while (end > maxOf(caret, 0) && ch[end - 1] == " " && st[end - 1] == PLAIN) end--
            var k = 0
            do {
                var to = minOf(k + columns, end)
                if (to < end && ch[to] == "" && to > k + 1) to-- // a wide letter goes whole to the next line
                val r = blank()
                for (j in k until to) { r.ch[j - k] = ch[j]; r.st[j - k] = st[j] }
                r.on = to < end
                if (caret >= k && (caret < to || to == end)) { cx = minOf(caret - k, columns - 1); cy = made.size }
                made += r
                k = to
            } while (k < end)
            i++
        }
        val from = maxOf(0, minOf(made.size - lines, cy))
        past = ArrayDeque(made.subList(0, from))
        val now = made.subList(from, minOf(made.size, from + lines)).toMutableList()
        while (now.size < lines) now += blank()
        if (drawn != null) {
            // The program draws its own screen again as soon as it hears of the new size.
            main = Main(now, cx, cy - from, under.look, under.kept)
            rows = drawn.take(lines).mapTo(mutableListOf()) { r -> blank().also { n -> for (j in 0 until minOf(old, columns)) { n.ch[j] = r.ch[j]; n.st[j] = r.st[j] } } }
            while (rows.size < lines) rows += blank()
            go(x, y)
        } else {
            rows = now
            go(cx, cy - from)
        }
        top = 0
        bottom = lines - 1
        look = style
    }

    /** Every line there is to see, earlier ones first; [caret]: with the cursor drawn, for a program that waits. */
    fun show(caret: Boolean = false): List<List<TextRun>> {
        val drawn = caret && cursorShown
        if (main != null) return linked(rows.mapIndexed { k, r -> line(listOf(r), if (drawn && k == y) cursorColumn else -1) }, columns)
        var last = rows.size - 1
        while (last >= 0 && (!drawn || last != y) && rows[last].let { r -> r.ch.indices.all { r.ch[it] == " " && r.st[it] == PLAIN } }) last--
        val all = past + rows.subList(0, last + 1)
        val caretRow = past.size + y
        val out = mutableListOf<List<TextRun>>()
        var i = 0
        while (i < all.size) {
            val from = i
            while (all[i].on && i + 1 < all.size) i++
            out += line(all.subList(from, i + 1), if (drawn && caretRow in from..i) (caretRow - from) * columns + cursorColumn else -1)
            i++
        }
        return linked(out, columns)
    }

    // Row by row, for a terminal whose view is as large as its screen (a computer's).

    /** A row as it is on the screen: a letter for each cell, none in the second half of a wide one. [on]: broken only for lack of width. */
    class Seen(val ch: Array<String>, val look: Array<TextLook>, val on: Boolean)
    private val above get() = if (main == null) past.size else 0
    /** How many rows there are: those that went up, then the screen's. A program that has the whole screen has only that. */
    val height get() = above + rows.size
    /** Rows that are gone for good: counted from there, a row's number stays its own. */
    var lost = 0L; private set
    /** The cursor's row among them. */
    val caretRow get() = above + y
    private fun row(at: Int) = if (at < above) past[at] else rows[at - above]

    /** The rows, their web addresses as links: those a program made, and those that read as one, also where one goes on in the next row. */
    fun rows(from: Int, until: Int): List<Seen> {
        val a = maxOf(0, from)
        val b = minOf(height, until)
        if (a >= b) return emptyList()
        // An address can be a few rows long: the lines around are read too, each whole.
        var first = maxOf(0, a - 12)
        while (first > 0 && row(first - 1).on) first--
        var last = minOf(height, b + 12)
        while (last < height && row(last - 1).on) last++
        val seen = (first until last).map { k -> row(k).let { Seen(it.ch.copyOf(), it.st.copyOf(), it.on) } }
        val starts = seen.indices.filter { it == 0 || !seen[it - 1].on }
        val lines = starts.mapIndexed { n, at -> line((at until starts.getOrElse(n + 1) { seen.size }).map { row(first + it) }) }
        linked(lines, columns).forEachIndexed { n, runs ->
            var at = 0
            for (r in runs) {
                val w = wide(r.text)
                if (r.style.link != null) for (c in at until at + w) seen.getOrNull(starts[n] + c / columns)?.let { it.look[c % columns] = it.look[c % columns].copy(link = r.style.link) }
                at += w
            }
        }
        return seen.subList(a - first, b - first)
    }

    /** What is written from one cell until another, the rows between them whole; a line broken for lack of width is one line. */
    fun text(fromRow: Int, fromColumn: Int, toRow: Int, toColumn: Int): String {
        val out = StringBuilder()
        val last = minOf(toRow, height - 1)
        for (k in maxOf(0, fromRow)..last) {
            val r = row(k)
            val part = StringBuilder()
            for (c in (if (k == fromRow) fromColumn else 0) until minOf(if (k == toRow) toColumn else columns, columns)) part.append(if (r.st[c].hidden && r.ch[c].isNotEmpty()) " " else r.ch[c])
            out.append(if (r.on && k < last) part else part.trimEnd())
            if (!r.on && k < last) out.append('\n')
        }
        return out.toString()
    }

    /** The web address in a cell. */
    fun linkAt(row: Int, column: Int): String? = rows(row, row + 1).firstOrNull()?.look?.getOrNull(column)?.link

    /** For a view with less room than a whole-screen program: the row being typed in (-1: none is shown), and the last with anything on it. */
    val places: Pair<Int, Int> get() {
        var last = rows.size - 1
        while (last > 0 && rows[last].let { r -> r.ch.indices.all { r.ch[it] == " " && r.st[it] == PLAIN } }) last--
        return (if (cursorShown) y else -1) to last
    }

    /** What stands out on the screen (the row a menu is on, a button), for a reader of its plain words. */
    val highlighted: List<String> get() = show().takeLast(lines).flatMap { l ->
        val parts = mutableListOf("")
        for (r in l) {
            if (r.style.inverse || (r.style.bg ?: 0) != 0) parts[parts.size - 1] += r.text
            else if (parts.last().isNotEmpty()) parts += ""
        }
        parts.map { it.trim() }.filter { p -> p.codePoints().anyMatch(Character::isLetterOrDigit) }
    }
    /** Where these words are on the screen now, for a click on them; null: they aren't. */
    fun find(words: String): Pair<Int, Int>? {
        for ((row, r) in rows.withIndex()) {
            val at = if (words.isEmpty()) -1 else r.ch.joinToString("").indexOf(words)
            if (at < 0) continue
            var column = 0
            var n = 0
            while (n + r.ch[column].length <= at) n += r.ch[column++].length
            return row to column
        }
        return null
    }

    /** The same as plain words. */
    fun text() = show().joinToString("\n") { l -> l.joinToString("") { it.text } }

    private companion object {
        val PLAIN = TextLook()
        val START = Kept(0, 0, PLAIN, false, false, false, false)
        /** Where a drawing begins and ends, and what a program asks and waits to be answered. */
        const val DRAWS = "\u001b[?2026h"
        const val DRAWN = "\u001b[?2026l"
        val ASKS = Regex("\u001b\\[[?>=]?[\\d;]*(?:n|c|\\\$p)")
        val TOLD = Regex("(?s)(?:8;[^;]*;|(777;open(?:ed)?;))(.*)")
        val WEB = Regex("https?://[^\\s\\u0000-\\u001f]+")
    }
}

/** A whole output as it reads. [columns] as wide as its terminal was; without one it is never broken. */
fun screenOf(raw: String, columns: Int? = null, lines: Int? = null): Screen =
    // Without a terminal nothing moves the cursor up past what it wrote, and \n alone begins a new line.
    Screen(columns ?: 400, lines ?: 50).apply { feed(if (columns != null) raw else raw.replace("\r\n", "\n").replace("\n", "\r\n"), last = true) }
