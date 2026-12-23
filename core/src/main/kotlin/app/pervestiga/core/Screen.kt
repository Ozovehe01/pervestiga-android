package app.pervestiga.core

import kotlinx.serialization.Serializable

// A terminal's screen: what a program's output looks like once every code in it is obeyed (colours, lines
// redrawn in place, whole-screen programs such as vim and htop). The same as the web's lib/run/screen.ts;
// its tests/fixtures/screen.json holds both to it.

/** How a stretch of text looks. Colours: 0–255 a terminal colour, 0x1000000 + rgb an exact one; null the page's own. */
@Serializable
data class TextLook(val fg: Int? = null, val bg: Int? = null, val bold: Boolean = false, val dim: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val inverse: Boolean = false, /** The web address it opens. */ val link: String? = null)
@Serializable
data class TextRun(val text: String, val style: TextLook = TextLook())

private const val HISTORY = 3_000
/** Letters the line-drawing set stands for (borders in htop, dialog, tmux). */
private val LINES = "`afgjklmnopqrstuvwxyz{|}~".zip("◆▒°±┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·").toMap()

/** Cells a character takes: 0 joined to the one before, 2 for wide ones, 1 for the rest. */
private fun cells(cp: Int): Int = when {
    cp < 0x300 -> 1
    cp <= 0x36f || cp == 0x200d || cp == 0x200b || cp in 0xfe00..0xfe0f || cp in 0x1ab0..0x1aff || cp in 0x20d0..0x20ff || cp in 0x1f3fb..0x1f3ff -> 0
    cp in 0x1100..0x115f || (cp in 0x2e80..0xa4cf && cp != 0x303f) || cp in 0xac00..0xd7a3 || cp in 0xf900..0xfaff || cp in 0xfe30..0xfe6f || cp in 0xff00..0xff60 || cp in 0xffe0..0xffe6 ||
        cp in 0x1f300..0x1f64f || cp in 0x1f680..0x1f6ff || cp in 0x1f900..0x1f9ff || cp in 0x20000..0x3fffd -> 2
    else -> 1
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
    private class Kept(val x: Int, val y: Int, val look: TextLook)
    private class Main(val rows: MutableList<Row>, val x: Int, val y: Int)

    /** What the codes say is written with. */
    private var look = PLAIN
        set(v) { field = v; pen = if (href == null) v else v.copy(link = href) }
    /** That, with the link being written (OSC 8). */
    private var pen = PLAIN
    private var href: String? = null
    private var past = ArrayDeque<Row>()
    private var rows: MutableList<Row> = MutableList(lines) { blank() }
    private var x = 0
    private var y = 0
    /** The last column was written: the next letter goes on the next line. */
    private var full = false
    private var top = 0
    private var bottom = lines - 1
    private var kept = Kept(0, 0, PLAIN)
    private var main: Main? = null
    private var drawing = false
    private var left = ""

    /** What the program asked the terminal (where the cursor is, what it is), for whoever runs it to type back. */
    var replies = ""
    /** The arrow keys are asked for in their other form (vim, less). */
    var appKeys = false; private set
    /** Pasted text is asked to be marked as pasted. */
    var marksPaste = false; private set
    var cursorShown = true; private set
    /** A whole-screen program is on: it draws the screen itself, and wants each key as it is pressed. */
    val whole get() = main != null
    /** The page the program asked to have opened (the machine's `open`), until it is. */
    var asked: String? = null
    val cursorRow get() = y
    val cursorColumn get() = x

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
                i = n
            } else if (c < ' ' || c == '\u007f') { control(c); i++ }
            else if (c.isHighSurrogate() && i + 1 == s.length) { left = c.toString(); return }
            else {
                val cp = s.codePointAt(i)
                val n = Character.charCount(cp)
                put(if (drawing && n == 1) (LINES[c] ?: c).toString() else s.substring(i, i + n), cells(cp))
                i += n
            }
        }
    }

    private fun put(ch: String, w: Int) {
        if (w == 0) {
            val at = if (full) x else x - 1
            val row = rows[y]
            val k = if (at >= 0 && row.ch[at].isEmpty()) at - 1 else at
            if (k >= 0) row.ch[k] += ch
            return
        }
        if (full || x + w > columns) {
            rows[y].on = true
            x = 0; full = false
            down()
        }
        val row = rows[y]
        row.ch[x] = ch; row.st[x] = pen
        if (w == 2) { row.ch[x + 1] = ""; row.st[x + 1] = pen }
        if (x + w >= columns) { x = columns - 1; full = true } else x += w
    }

    private fun control(c: Char) {
        when (c) {
            '\n', '\u000b', '\u000c' -> { rows[y].on = false; full = false; down() }
            '\r' -> go(0, y)
            '\b' -> go(x - 1, y)
            '\t' -> go(minOf(columns - 1, (x / 8 + 1) * 8), y)
            '\u000e' -> drawing = true
            '\u000f' -> drawing = false
        }
    }

    private fun go(toX: Int, toY: Int) {
        x = toX.coerceIn(0, columns - 1)
        y = toY.coerceIn(0, lines - 1)
        full = false
    }

    private fun down() { if (y == bottom) scroll(1) else if (y < lines - 1) y++ }

    private fun scroll(n: Int) {
        repeat(minOf(kotlin.math.abs(n), bottom - top + 1)) {
            if (n > 0) {
                val gone = rows.removeAt(top)
                rows.add(bottom, blank())
                if (top == 0 && main == null) { past.addLast(gone); if (past.size > HISTORY) past.removeFirst() }
            } else { rows.removeAt(bottom); rows.add(top, blank()) }
        }
    }

    private fun erase(at: Int, from: Int, to: Int) {
        val row = rows[at]
        val e = erased()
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
                if (kind == '(') drawing = set == '0'
                return i + 3
            }
            '7' -> kept = Kept(x, y, look)
            '8' -> restore()
            'D' -> down()
            'E' -> { x = 0; down() }
            'M' -> if (y == top) scroll(-1) else go(x, y - 1)
            'c' -> reset()
            else -> Unit
        }
        return i + 2
    }

    /** Said to the terminal itself: a link's address, or a page to open. */
    private fun told(said: String) {
        val m = TOLD.matchEntire(said) ?: return
        val url = m.groupValues[2].takeIf { WEB.matches(it) }
        if (m.groupValues[1].isNotEmpty()) { if (url != null) asked = url } else { href = url; look = look }
    }

    private fun restore() { go(kept.x, kept.y); look = kept.look }
    private fun reset() {
        href = null
        look = PLAIN
        main = null
        rows = MutableList(lines) { blank() }
        top = 0; bottom = lines - 1
        drawing = false; appKeys = false; marksPaste = false; cursorShown = true
        go(0, 0)
    }

    private fun csi(body: String, end: Char) {
        val mark = body.firstOrNull()?.takeIf { it in "<=>?" }
        val inner = body.takeLastWhile { it in ' '..'/' }
        val nums = body.substring(if (mark == null) 0 else 1, maxOf(if (mark == null) 0 else 1, body.length - inner.length)).split(';', ':').map { v -> if (v.isEmpty()) -1 else minOf(9_999, v.takeWhile(Char::isDigit).take(9).toIntOrNull() ?: 0) }
        fun n(i: Int = 0, none: Int = 1) = maxOf(nums.getOrNull(i)?.takeIf { it >= 0 } ?: none, if (none == 1) 1 else 0)
        if (inner == "!" && end == 'p') { look = PLAIN; top = 0; bottom = lines - 1; appKeys = false; cursorShown = true; return }
        if (inner.isNotEmpty()) return
        if (mark == '?' && (end == 'h' || end == 'l')) { nums.forEach { mode(it, end == 'h') }; return }
        if (mark == '>' && end == 'c') { replies += "\u001b[>0;0;0c"; return }
        if (mark != null) return
        val row = rows[y]
        when (end) {
            'A' -> go(x, maxOf(if (y >= top) top else 0, y - n()))
            'B', 'e' -> go(x, minOf(if (y <= bottom) bottom else lines - 1, y + n()))
            'C', 'a' -> go(x + n(), y)
            'D' -> go(x - n(), y)
            'E' -> go(0, y + n())
            'F' -> go(0, y - n())
            'G', '`' -> go(n() - 1, y)
            'H', 'f' -> go(n(1) - 1, n(0) - 1)
            'd' -> go(x, n() - 1)
            'J' -> {
                val what = n(0, 0)
                if (what == 0) erase(y, x, columns)
                if (what == 1) erase(y, 0, x + 1)
                for (k in 0 until lines) if (what >= 2 || (if (what == 0) k > y else k < y)) erase(k, 0, columns)
                if (what == 3) past.clear()
            }
            'K' -> { val what = n(0, 0); erase(y, if (what == 0) x else 0, if (what == 1) x + 1 else columns) }
            'X' -> erase(y, x, minOf(columns, x + n()))
            'P', '@' -> {
                val k = minOf(n(), columns - x)
                val e = erased()
                val ch = row.ch.toMutableList(); val st = row.st.toMutableList()
                repeat(k) {
                    if (end == 'P') { ch.removeAt(x); st.removeAt(x); ch.add(" "); st.add(e) } else { ch.removeAt(columns - 1); st.removeAt(columns - 1); ch.add(x, " "); st.add(x, e) }
                }
                row.ch = ch.toTypedArray(); row.st = st.toTypedArray()
            }
            // Lines taken out here are gone, not history.
            'L', 'M' -> if (y in top..bottom) repeat(minOf(n(), bottom - y + 1)) {
                rows.removeAt(if (end == 'M') y else bottom)
                rows.add(if (end == 'M') bottom else y, blank())
            }
            'S' -> scroll(n())
            'T' -> scroll(-n())
            'r' -> {
                val a = n(0) - 1
                val b = minOf(lines, n(1, 0).takeIf { it > 0 } ?: lines) - 1
                if (a < b) { top = a; bottom = b; go(0, 0) }
            }
            's' -> kept = Kept(x, y, look)
            'u' -> restore()
            'n' -> { if (nums[0] == 6) replies += "\u001b[${y + 1};${x + 1}R"; if (nums[0] == 5) replies += "\u001b[0n" }
            'c' -> replies += "\u001b[?1;2c"
            'm' -> sgr(nums)
        }
    }

    private fun mode(v: Int, on: Boolean) {
        when (v) {
            1 -> appKeys = on
            25 -> cursorShown = on
            2004 -> marksPaste = on
            47, 1047, 1049 -> {
                val m = main
                if (on && m == null) {
                    main = Main(rows, x, y)
                    rows = MutableList(lines) { blank() }
                } else if (!on && m != null) {
                    rows = m.rows
                    main = null
                    go(m.x, m.y)
                    appKeys = false; cursorShown = true
                }
                top = 0; bottom = lines - 1
            }
        }
    }

    private fun sgr(nums: List<Int>) {
        var s = look
        var i = 0
        while (i < nums.size) {
            when (val v = maxOf(nums[i], 0)) {
                0 -> s = PLAIN
                1 -> s = s.copy(bold = true)
                2 -> s = s.copy(dim = true)
                3 -> s = s.copy(italic = true)
                4 -> s = s.copy(underline = true)
                7 -> s = s.copy(inverse = true)
                22 -> s = s.copy(bold = false, dim = false)
                23 -> s = s.copy(italic = false)
                24 -> s = s.copy(underline = false)
                27 -> s = s.copy(inverse = false)
                in 30..37 -> s = s.copy(fg = v - 30)
                in 90..97 -> s = s.copy(fg = v - 82)
                39 -> s = s.copy(fg = null)
                in 40..47 -> s = s.copy(bg = v - 40)
                in 100..107 -> s = s.copy(bg = v - 92)
                49 -> s = s.copy(bg = null)
                38, 48 -> {
                    fun part(k: Int) = (nums.getOrNull(i + k) ?: 0).coerceIn(0, 255)
                    val c = when (nums.getOrNull(i + 1)) {
                        5 -> part(2).also { i += 2 }
                        2 -> (0x1000000 + part(2) * 65536 + part(3) * 256 + part(4)).also { i += 4 }
                        else -> { look = s; return }
                    }
                    s = if (v == 38) s.copy(fg = c) else s.copy(bg = c)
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
                text.append(r.ch[c])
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
        val under = main ?: Main(rows, x, y)
        val at = under.x + if (main == null && full) 1 else 0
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
        val first = maxOf(0, minOf(made.size - lines, cy))
        past = ArrayDeque(made.subList(0, first))
        val now = made.subList(first, minOf(made.size, first + lines)).toMutableList()
        while (now.size < lines) now += blank()
        if (drawn != null) {
            // The program draws its own screen again as soon as it hears of the new size.
            main = Main(now, cx, cy - first)
            rows = drawn.take(lines).mapTo(mutableListOf()) { r -> blank().also { n -> for (j in 0 until minOf(old, columns)) { n.ch[j] = r.ch[j]; n.st[j] = r.st[j] } } }
            while (rows.size < lines) rows += blank()
            go(x, y)
        } else {
            rows = now
            go(cx, cy - first)
        }
        top = 0
        bottom = lines - 1
        look = style
    }

    /** Every line there is to see, earlier ones first; [caret]: with the cursor drawn, for a program that waits. */
    fun show(caret: Boolean = false): List<List<TextRun>> {
        val drawn = caret && cursorShown
        if (main != null) return linked(rows.mapIndexed { k, r -> line(listOf(r), if (drawn && k == y) x else -1) }, columns)
        var last = rows.size - 1
        while (last >= 0 && (!drawn || last != y) && rows[last].let { r -> r.ch.indices.all { r.ch[it] == " " && r.st[it] == PLAIN } }) last--
        val all = past + rows.subList(0, last + 1)
        val caretRow = past.size + y
        val out = mutableListOf<List<TextRun>>()
        var i = 0
        while (i < all.size) {
            val from = i
            while (all[i].on && i + 1 < all.size) i++
            out += line(all.subList(from, i + 1), if (drawn && caretRow in from..i) (caretRow - from) * columns + x else -1)
            i++
        }
        return linked(out, columns)
    }

    /** For a view with less room than a whole-screen program: the row being typed in (-1: none is shown), and the last with anything on it. */
    val places: Pair<Int, Int> get() {
        var last = rows.size - 1
        while (last > 0 && rows[last].let { r -> r.ch.indices.all { r.ch[it] == " " && r.st[it] == PLAIN } }) last--
        return (if (cursorShown) y else -1) to last
    }

    /** The same as plain words. */
    fun text() = show().joinToString("\n") { l -> l.joinToString("") { it.text } }

    private companion object {
        val PLAIN = TextLook()
        /** Where a drawing begins and ends, and what a program asks and waits to be answered. */
        const val DRAWS = "\u001b[?2026h"
        const val DRAWN = "\u001b[?2026l"
        val ASKS = Regex("\u001b\\[[?>=]?[\\d;]*(?:n|c|\\\$p)")
        val TOLD = Regex("(?s)(?:8;[^;]*;|(777;open;))(.*)")
        val WEB = Regex("https?://[^\\s\\u0000-\\u001f]+")
    }
}

/** A whole output as it reads. [columns] as wide as its terminal was; without one it is never broken. */
fun screenOf(raw: String, columns: Int? = null, lines: Int? = null): Screen =
    // Without a terminal nothing moves the cursor up past what it wrote, and \n alone begins a new line.
    Screen(columns ?: 400, lines ?: 50).apply { feed(if (columns != null) raw else raw.replace("\r\n", "\n").replace("\n", "\r\n"), last = true) }
