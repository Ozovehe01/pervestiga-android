package app.pervestiga.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

// What a run printed, laid out to be read (the web's lib/run/printed.ts, checked against fixtures made
// from it): aligned text as real tables, "loss 0.41  acc 0.9" lines as a table with a column for each
// name, "name: value" as labelled values, ruled lines as headings. It only rearranges what was printed:
// anything it isn't sure of stays as text, and the output as printed is always one tap away. No I/O.

sealed interface PrintedBlock {
    data class Heading(val text: String) : PrintedBlock

    /** `index`: how many leading columns name the row. `columns` all blank: no header was printed. */
    data class Table(val columns: List<String>, val rows: List<List<String>>, val index: Int, val numeric: List<Boolean>) : PrintedBlock
    data class Pairs(val rows: List<Pair<String, String>>) : PrintedBlock

    /** A labelled piece of writing ("--- ANSWER: …"). */
    data class Passage(val label: String, val text: String) : PrintedBlock
    data class Text(val text: String) : PrintedBlock

    /** Text whose spacing carries meaning (a tree, code): shown as is. */
    data class Pre(val text: String) : PrintedBlock
}

private const val MAX_LINES = 4000
private const val LONG_LINE = 2000
private val I = RegexOption.IGNORE_CASE
private val NUMBER = Regex("""^[-+]?[$€£]?(\d[\d,]*(\.\d*)?|\.\d+)(e[-+]?\d+)?\s?(%|[a-zA-Zµ]{1,3})?$""", I)
private val WORD_VALUE = Regex("""^(nan|inf|-inf|none|true|false|null|na)$""", I)

private fun Regex.test(s: String) = containsMatchIn(s)
private fun jsTrim(s: String) = s.trim { it.isWhitespace() || it == '\uFEFF' }
private fun slice(s: String, from: Int, to: Int = s.length): String {
    val a = from.coerceIn(0, s.length)
    return s.substring(a, to.coerceIn(a, s.length))
}

// ------------------------------------------------------------------ small pieces

private val COLOURS = Regex("""\u001b\[[0-9;?]*[A-Za-z]""")

/** Keeps what a terminal would show of a line redrawn in place (a progress bar), and drops colour codes. */
private fun terminalLine(line: String): String {
    val plain = line.replace(COLOURS, "").trimEnd('\r')
    return plain.substring(plain.lastIndexOf('\r') + 1).trimEnd()
}

private val NP_NUMBER = Regex("""\bnp\.(?:float|int|uint)\d*\(([^()]*)\)""")
private val NP_OTHER = Regex("""\bnp\.(?:str_|bool_?)\(([^()]*)\)""")
private val LONG_DECIMAL = Regex("""(^|[^\w.])(-?\d+\.\d{7,})(?![\w.])""")
private val SIX = MathContext(6, RoundingMode.HALF_UP)

/** np.float64(3.1) → 3.1, and a number with a long tail of digits to six significant ones. */
fun readablePrinted(value: String): String = value
    .replace(NP_NUMBER, "$1").replace(NP_OTHER, "$1")
    .replace(LONG_DECIMAL) { m ->
        val (before, n) = m.destructured
        val v = n.toDouble()
        val size = kotlin.math.abs(v)
        if (!v.isFinite() || size < 1e-5 || size >= 1e6) m.value
        else {
            val rounded = BigDecimal(v).round(SIX)
            if (rounded.abs() >= BigDecimal(1_000_000)) before + n
            else {
                val s = rounded.toPlainString()
                before + if ('.' in s) s.trimEnd('0').trimEnd('.') else s
            }
        }
    }

private fun isNumber(s: String) = NUMBER.test(s) || WORD_VALUE.test(s)
private val PLUS_MINUS = Regex("""\s*(?:±|\+/-|\+-)\s*""")

/** A column of numbers (with their unit, or a ± b) is set to the right. */
private fun numbersIn(rows: List<List<String>>, c: Int): Boolean {
    var some = false
    for (r in rows) {
        val v = jsTrim(r.getOrElse(c) { "" })
        if (v == "" || v == "..." || v == "…") continue
        val parts = v.split(PLUS_MINUS)
        if (!parts.all(::isNumber)) return false
        if (parts.any { NUMBER.test(it) }) some = true
    }
    return some
}

private fun tableOf(columns: List<String>, rows: List<List<String>>, index: Int): PrintedBlock.Table {
    val shown = rows.map { r -> r.map(::readablePrinted) }
    return PrintedBlock.Table(columns, shown, index, columns.indices.map { it >= index && numbersIn(shown, it) })
}

/** Splits at spaces, keeping what is inside brackets together. */
private fun tokens(line: String): List<String> {
    val out = mutableListOf<String>()
    var depth = 0
    val cur = StringBuilder()
    for (ch in line) {
        if (depth == 0 && (ch == ' ' || ch == '\t')) {
            if (cur.isNotEmpty()) out += cur.toString()
            cur.clear()
            continue
        }
        if (ch == '(' || ch == '[' || ch == '{') depth++
        else if ((ch == ')' || ch == ']' || ch == '}') && depth > 0) depth--
        cur.append(ch)
    }
    if (cur.isNotEmpty()) out += cur.toString()
    return out
}

private const val PM = "\u0001"
private val SPACED_PM = Regex("""(\d)\s+(±|\+/-|\+-)\s+(\d)""")
private val NAME_EQUALS = Regex("""(^|[\s,])([A-Za-z_][\w.%/@-]*)\s*=\s*(?=[-+.\d\[(\{'"]|nan|inf|None|True|False)""")

/** A line's tokens with "lr=0.1" as two and "0.9 ± 0.1" as one. */
private fun lineTokens(line: String): List<String> =
    tokens(line.replace(SPACED_PM, "$1$PM$2$PM$3").replace(NAME_EQUALS, "$1$2 ")).map { it.replace(PM, " ") }

private val DIGIT_FIRST = Regex("""^[-+]?[$€£]?\.?\d""")
private val BRACKET_FIRST = Regex("""^[\[(\{]""")
private val VALUE_TAIL = Regex("""[,;|]+$""")
private fun startsLikeValue(t: String) = DIGIT_FIRST.test(t) || BRACKET_FIRST.test(t) || WORD_VALUE.test(t.replace(VALUE_TAIL, ""))
private val VALUE_END = Regex("""[,;|:]+$""")
private fun trimValue(t: String) = t.replace(VALUE_END, "")
private val LABEL_START = Regex("""^(?:[|,;:=\-–—>→]+\s*)+""")
private val LABEL_END = Regex("""(?:\s*[|,;:=\-–—>→]+)+$""")
private fun trimLabel(t: String) = jsTrim(t.replace(LABEL_START, "").replace(LABEL_END, ""))

/** Units that make "3m" a value; any other word glued to a number ("99.9pct", "95%CI") is a name. */
private val UNIT = Regex("""^(?=.*\d)[-+]?[$€£]?[\d.,:/-]+(e[-+]?\d+)?(%|s|ms|us|ns|m|h|d|x|k|M|G|B|KB|MB|GB|TB|kB|it/s)?$""", I)

// ------------------------------------------------------------------ dictionaries

private val ENTRY = Regex("""^\s*('(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|\([^()]*\)|[^:'"]+?)\s*:\s*(.+?)\s*$""")

/** {'a': 1, 'b': 'x'} as its entries, or null when it isn't one. Nested values stay as printed. */
private fun dictEntries(text: String): List<Pair<String, String>>? {
    if (!text.startsWith("{") || !text.endsWith("}")) return null
    val inner = jsTrim(slice(text, 1, text.length - 1))
    if (inner.isEmpty()) return null
    val parts = mutableListOf<String>()
    var depth = 0
    var quote = '\u0000'
    val cur = StringBuilder()
    var i = 0
    while (i < inner.length) {
        val ch = inner[i]
        if (quote != '\u0000') {
            if (ch == '\\') {
                cur.append(ch)
                i++
                if (i < inner.length) cur.append(inner[i])
            } else {
                cur.append(ch)
                if (ch == quote) quote = '\u0000'
            }
            i++
            continue
        }
        if (ch == '\'' || ch == '"') quote = ch
        else if (ch in "([{") depth++
        else if (ch in ")]}") depth--
        if (depth < 0) return null
        if (ch == ',' && depth == 0) {
            parts += cur.toString()
            cur.clear()
        } else cur.append(ch)
        i++
    }
    if (quote != '\u0000' || depth != 0) return null
    if (cur.isNotBlank()) parts += cur.toString()
    fun unquote(s: String) = if (s.length > 1 && (s[0] == '\'' || s[0] == '"') && s.last() == s[0]) s.substring(1, s.length - 1) else s
    return parts.map { p ->
        val m = ENTRY.find(p) ?: return null
        unquote(m.groupValues[1]) to unquote(m.groupValues[2])
    }
}

private class NamedDict(val name: String, val entries: List<Pair<String, String>>)

/** "counts: {…}" as its name and entries. */
private fun namedDict(line: String): NamedDict? {
    val at = line.indexOf('{')
    if (at < 0) return null
    val entries = dictEntries(jsTrim(line.substring(at))) ?: return null
    val name = jsTrim(line.substring(0, at))
    if (name.length > 80) return null
    return NamedDict(trimLabel(name), entries)
}

// ------------------------------------------------------------------ tables

private class Took(val blocks: List<PrintedBlock>, val next: Int, val more: Boolean = false, val title: String = "")

/** Lines a reader has looked at and turned down as a group: it skips the rest of them (long outputs stay quick). */
private typealias TurnedDown = MutableMap<String, Int>

private fun blankAt(s: String, i: Int) = i >= s.length || s[i] == ' '

private class Name(val text: String, val start: Int, val end: Int)

private val WORDS = Regex("""\S+""")
private val GAPPED = Regex("""^\s|\s{2,}""")
private val DECIMAL_IN = Regex("""\d\.\d""")
private val INDEX_NAME = Regex("""^(\S+(?: \S+)*)(?:\s+\.\.\.)?$""")
private val WIDE_GAP = Regex("""\s{2,}""")
private val SIZE_LINE = Regex("""^\[\d+ rows x \d+ columns\]$""")

/** Whether a value ends at `end` in this row (or nothing stands in the column at all). */
private fun fits(row: String, end: Int, from: Int) = blankAt(row, end) && (!blankAt(row, end - 1) || slice(row, from, end).isBlank())

/**
 * A table printed in columns that end at the same place (pandas' to_string, R's data frames). Its columns
 * end where a header word ends and every row has a value ending there too.
 */
private fun alignedTable(lines: List<String>, i: Int, printed: String, down: TurnedDown): Took? {
    if (i < (down["aligned"] ?: 0)) return null
    var header = printed
    val more = header.endsWith("\\")
    if (more) header = header.dropLast(1).trimEnd()
    val width = header.length
    val names = WORDS.findAll(header).map { Name(it.value, it.range.first, it.range.last + 1) }.toList()
    if (names.isEmpty() || !GAPPED.test(header)) return null
    // Numbers there are the first row of something else, unless the header is set in from the row names.
    if (!header.startsWith("  ") && (names.any { it.text == "|" || DECIMAL_IN.test(it.text) } || names.drop(1).all { NUMBER.test(it.text) })) return null
    // The name of the index sits on its own line under the header.
    var at = i + 1
    var indexName = ""
    val alone = lines.getOrNull(at)?.takeIf { it.isNotEmpty() }?.let { INDEX_NAME.find(it) }?.groupValues?.get(1)
    if (alone != null && header.startsWith(" ") && alone.length < names[0].start && lines.getOrNull(at + 1)?.length == width) {
        indexName = alone
        at++
    }
    val body = lines.subList(minOf(at, lines.size), minOf(at + 3, lines.size)).takeWhile { it.length == width }
    if (body.isEmpty()) return null
    val cols = mutableListOf<Name>()
    var axis = ""
    var held: Name? = null
    for ((k, n) in names.withIndex()) {
        val start = held?.start ?: n.start
        val text = held?.let { "${it.text} ${n.text}" } ?: n.text
        val from = cols.lastOrNull()?.end ?: 0
        val after = names.getOrNull(k + 1)
        if (body.all { fits(it, n.end, from) }) {
            cols += Name(text, start, n.end)
            held = null
        } else if (after != null && after.start == n.end + 1) held = Name(text, start, n.end)
        else if (k == 0 && n.start == 0) axis = n.text
        else return null
    }
    if (held != null || cols.isEmpty()) return null
    val rows = mutableListOf<String>()
    var next = at
    while (next < lines.size) {
        val row = lines[next]
        if (row.length != width || !cols.indices.all { fits(row, cols[it].end, cols.getOrNull(it - 1)?.end ?: 0) }) break
        rows += row
        next++
    }
    if (rows.isEmpty()) return null
    // The row names stand at the line's start, before the first gap that runs down every line (a wide one
    // first: a single space may only be a space every name happens to have).
    val gaps = mutableListOf<IntArray>()
    for (c in 0 until cols[0].end) {
        if (!blankAt(header, c) || !rows.all { blankAt(it, c) }) continue
        val open = gaps.lastOrNull()
        if (open != null && open[1] == c) open[1] = c + 1 else gaps += intArrayOf(c, c + 1)
    }
    val gap = if (gaps.firstOrNull()?.get(0) == 0) null else gaps.firstOrNull { it[1] - it[0] >= 2 } ?: gaps.firstOrNull()
    val limit = gap?.get(1) ?: 0
    val named = rows.map { slice(it, 0, limit) }
    val hasIndex = limit > 0 && named.any { it.isNotBlank() } && named.all { it.isBlank() || it[0] != ' ' }
    if (cols.size < 2 && !(hasIndex && header.startsWith("  "))) {
        down["aligned"] = next
        return null
    }
    val cells = rows.map { r ->
        val out = cols.indices.map { k -> jsTrim(slice(r, if (k > 0) cols[k - 1].end else if (hasIndex) limit else 0, cols[k].end)) }
        if (hasIndex) listOf(jsTrim(slice(r, 0, limit)).replace(WIDE_GAP, " · ")) + out else out
    }
    val columns = (if (hasIndex) listOf(indexName.ifEmpty { axis }) else emptyList()) + cols.map { it.text }
    // "[9 rows x 8 columns]" says what the table already shows.
    var after = next
    if (lines.getOrNull(after) == "" && SIZE_LINE.test(lines.getOrElse(after + 1) { "" })) after += 2
    val made = tableOf(columns, cells, if (hasIndex) 1 else 0)
    return Took(listOf(if (more || down["wide"] == 1) made else withoutCount(made)), after, more)
}

/** Rows only counted from 0 have no names worth a column. */
private fun withoutCount(t: PrintedBlock.Table): PrintedBlock.Table {
    if (t.index != 1 || t.columns[0].isNotEmpty() || !t.rows.withIndex().all { (n, r) -> r[0] == n.toString() }) return t
    return PrintedBlock.Table(t.columns.drop(1), t.rows.map { it.drop(1) }, 0, t.numeric.drop(1))
}

/** The same, and a title printed on the header's own line: print("Scores:", df). */
private fun titledTable(lines: List<String>, i: Int, down: TurnedDown): Took? {
    val line = lines[i]
    alignedTable(lines, i, line, down)?.let { return it }
    for (at in intArrayOf(i + 1, i + 2)) {
        val extra = line.length - (lines.getOrNull(at)?.length ?: line.length)
        if (extra <= 0 || line[extra - 1] != ' ') continue
        alignedTable(lines, i, line.substring(extra), down)?.let { return Took(it.blocks, it.next, it.more, jsTrim(line.substring(0, extra))) }
    }
    return null
}

private val DTYPE = Regex("""^(?:(?:Freq|Name|Length): .*, )?dtype: \S.*$""")
private val DTYPE_NAME = Regex("""(?:^|, )Name: (.*?), """)
private val SERIES_LINE = Regex("""^(\S.*?)\s{2,}(\S+)$""")
private val DOTS_LINE = Regex("""^\s+\.{2,3}$""")

private class Series(val rows: List<List<String>>, val name: String?, val next: Int)

/** A printed Series: a name and a value on each line, the values ending at the same place. */
private fun series(lines: List<String>, i: Int, down: TurnedDown): Series? {
    if (i < (down["series"] ?: 0)) return null
    val rows = mutableListOf<List<String>>()
    var width = -1
    var next = i
    while (next < lines.size) {
        var line = lines[next]
        if (width < 0 && line.startsWith(" ") && lines.getOrNull(next + 1)?.length == line.length - 1) line = line.substring(1)
        if (DOTS_LINE.test(line) && rows.isNotEmpty()) {
            rows += listOf("…", "…")
            next++
            continue
        }
        val m = SERIES_LINE.find(line)
        if (m == null || (width >= 0 && line.length != width) || WIDE_GAP.test(m.groupValues[1])) break
        width = line.length
        rows += listOf(m.groupValues[1], m.groupValues[2])
        next++
    }
    if (rows.isEmpty()) return null
    val tail = lines.getOrElse(next) { "" }
    if (DTYPE.test(tail)) return Series(rows, DTYPE_NAME.find(tail)?.groupValues?.get(1), next + 1)
    if (rows.size >= 3 && rows.all { isNumber(it[1]) }) return Series(rows, null, next)
    down["series"] = next
    return null
}

private val DRAWN_START = Regex("""^\s*[│┌╭╔|+]""")
private val DRAWN_RULE = Regex("""^[┌╭╔├╞╠└╰╚+|][─═╌┄┬┼┴╪╫╤╧┐┤╡┘╮╯╔╗╝╣╦╩╬┆+\-=:|\s]*$""")
private val DRAWN_LINE = Regex("""[─═\-=]""")
private val DRAWN_ROW = Regex("""^[│|].*[│|]$""")
private val DRAWN_BAR = Regex("""[│┆|]""")

/** Tables drawn with lines: polars and DuckDB boxes, tabulate's grids, Markdown. */
private fun drawnTable(lines: List<String>, i: Int, down: TurnedDown): Took? {
    if (i < (down["drawn"] ?: 0) || !DRAWN_START.test(lines[i])) return null
    val rows = mutableListOf<List<String>>()
    var ruled = false
    var next = i
    while (next < lines.size) {
        val l = jsTrim(lines[next])
        if (DRAWN_RULE.test(l) && DRAWN_LINE.test(l)) {
            ruled = true
            next++
            continue
        }
        if (!DRAWN_ROW.test(l)) break
        val cells = slice(l, 1, l.length - 1).split(DRAWN_BAR).map(::jsTrim)
        // polars prints each column's type under its name.
        if (rows.isNotEmpty() && cells.all { it == "---" }) {
            next += 2
            continue
        }
        rows += cells
        next++
    }
    val n = rows.firstOrNull()?.size ?: 0
    if (!ruled || rows.size < 2 || n < 1 || rows.any { it.size != n }) {
        down["drawn"] = next
        return null
    }
    return Took(listOf(tableOf(rows[0], rows.drop(1), 0)), next)
}

private val MATRIX_START = Regex("""^\s*\[\[""")
private val MATRIX_ROW = Regex("""^\s*(\[{1,2})([^\[\]]*)(\]{1,2})$""")
private val MATRIX_GAP = Regex("""[\s,]+""")

/** A printed array of rows: [[1 2] [3 4]]. */
private fun matrix(lines: List<String>, i: Int): Took? {
    if (!MATRIX_START.test(lines[i])) return null
    val rows = mutableListOf<List<String>>()
    for (j in i until minOf(lines.size, i + 60)) {
        val (open, values, close) = (MATRIX_ROW.find(lines[j]) ?: return null).destructured
        if (j > i && open.length == 2) return null
        rows += values.trim().split(MATRIX_GAP).filter { it.isNotEmpty() }
        if (close.length == 2) {
            val n = rows[0].size
            if (n == 0 || rows.size < 2 || rows.any { r -> r.size != n || !r.all(::isNumber) }) return null
            return Took(listOf(tableOf(List(n) { "" }, rows, 0)), j + 1)
        }
    }
    return null
}

private val NAME_GAP = Regex("""^(\S.*?)\s{2,}(\S.*)$""")

/** Where a line's own name ends: nowhere, at its first ": ", or at its first wide gap. */
private val NAMED: List<(String) -> Pair<String, String>?> = listOf(
    { l -> "" to l },
    { l ->
        val at = l.indexOf(": ")
        if (at in 1..70) jsTrim(l.substring(0, at).replace(WIDE_GAP, " ")) to l.substring(at + 2) else null
    },
    { l -> NAME_GAP.find(l)?.let { it.groupValues[1] to it.groupValues[2] } },
)

/** Lines that say the same things with different values ("step 25 loss 1.94"), as one table. */
private fun repeatedLines(lines: List<String>, i: Int, down: TurnedDown): Took? {
    var best: Took? = null
    NAMED.forEachIndexed { k, split ->
        if (i < (down["named$k"] ?: 0)) return@forEachIndexed
        val got = repeated(lines, i, split)
        if (got is Int) down["named$k"] = got
        else if (got is Took && (best == null || got.next > best!!.next)) best = got
    }
    return best
}

private val LETTER = Regex("""[A-Za-z]""")
private val RESULT_LIKE = Regex("""^(\[|[-+]?[$€£]?\.?\d)""")

/** Null: not such lines. A number: such lines up to there, which make no table. */
private fun repeated(lines: List<String>, i: Int, split: (String) -> Pair<String, String>?): Any? {
    val head = split(lines[i]) ?: return null
    val model = lineTokens(head.second)
    if (model.size < 2 || model.size > 40) return null
    val names = mutableListOf(head.first)
    val rows = mutableListOf(model)
    val seen = model.map { mutableSetOf(it) }
    for (j in i + 1 until lines.size) {
        val s = (if (lines[j].isEmpty()) null else split(lines[j])) ?: break
        if (s.first.isEmpty() != head.first.isEmpty()) break
        val toks = lineTokens(s.second)
        if (toks.size != model.size) break
        var differ = 0
        val alike = toks.indices.all { k ->
            val t = toks[k]
            when {
                t in seen[k] -> true
                startsLikeValue(t) && startsLikeValue(model[k]) -> true
                k > 0 && (startsLikeValue(model[k - 1]) || model[k - 1] != toks[k - 1]) -> false
                else -> ++differ <= 2
            }
        }
        if (!alike) break
        toks.forEachIndexed { k, t -> seen[k] += t }
        names += s.first
        rows += toks
    }
    if (rows.size < 2) return null
    val columns = mutableListOf<String>()
    val cells = rows.map { mutableListOf<String>() }
    var label = mutableListOf<String>()
    var labelled = 0
    for (k in model.indices) {
        val m = model[k]
        val same = rows.all { it[k] == m }
        val word = same && (!startsLikeValue(m) || (LETTER.test(m) && !UNIT.test(trimValue(m)) && !BRACKET_FIRST.test(m)))
        if (word) {
            label += m
            continue
        }
        val name = trimLabel(label.joinToString(" "))
        if (name.split(" ").size > 6) return i + rows.size
        label = mutableListOf()
        // A dictionary in the line gives a column for each of its names.
        val dicts = rows.map { dictEntries(trimValue(it[k])) }
        val keys = dicts[0]?.map { it.first }
        if (keys != null && dicts.all { d -> d != null && d.map { it.first } == keys }) {
            keys.forEachIndexed { n, key ->
                columns += if (name.isEmpty()) key else "$name $key"
                dicts.forEachIndexed { r, d -> cells[r] += d!![n].second }
            }
            labelled += keys.size
            continue
        }
        if (name.isNotEmpty()) labelled++
        columns += name
        rows.forEachIndexed { n, r -> cells[n] += trimValue(r[k]) }
    }
    if (columns.isEmpty()) return i + rows.size
    val tail = label.joinToString(" ")
    if (tail.isNotEmpty()) cells.forEach { it[it.lastIndex] = "${it.last()} $tail" }
    val named = head.first.isNotEmpty()
    val first = if (named) 1 else 0
    if (named) {
        columns.add(0, "")
        cells.forEachIndexed { n, c -> c.add(0, names[n]) }
    }
    val numeric = (first until columns.size).any { c -> cells.all { RESULT_LIKE.test(it[c]) || WORD_VALUE.test(it[c]) } }
    val allNumbers = !named && columns.size > 1 && cells.all { r -> r.all(::isNumber) }
    if (!numeric || !(labelled >= 2 || (labelled == 1 && rows.size >= 3) || (allNumbers && rows.size >= 3))) return i + rows.size
    val nameFirst = named || (columns[0].isEmpty() && !allNumbers)
    return Took(listOf(tableOf(columns, cells, if (nameFirst) 1 else 0)), i + rows.size)
}

/** Lines each holding a dictionary: one table when they share their names, else a small table for each. */
private fun dictLines(lines: List<String>, i: Int): Took? {
    val got = mutableListOf<NamedDict>()
    var next = i
    while (next < lines.size) {
        val d = (if (lines[next].isEmpty()) null else namedDict(lines[next])) ?: break
        if (got.isNotEmpty() && got[0].entries.map { it.first } != d.entries.map { it.first }) break
        got += d
        next++
    }
    val one = got.firstOrNull() ?: return null
    if (got.size == 1) {
        val head = if (one.name.isNotEmpty()) listOf(PrintedBlock.Heading(one.name)) else emptyList()
        return Took(head + dictTable(one.entries), next)
    }
    return Took(listOf(tableOf(listOf("") + one.entries.map { it.first }, got.map { g -> listOf(g.name) + g.entries.map { it.second } }, 1)), next)
}

private fun dictTable(entries: List<Pair<String, String>>) = tableOf(listOf("", ""), entries.map { it.toList() }, 1)

// ------------------------------------------------------------------ labelled values

/** Words that tie a sentence together rather than name a value ("folds 24 covering 2023 to 2025"). */
private val LINKING = Regex("""^(to|of|in|at|on|by|for|from|and|or|with|is|are|was|the|a|an)$""", I)
private val GROUP_FIRST = Regex("""^[\[(]""")
private val NUMBER_GROUP = Regex("""^[\[(][-+\d.,\s:eE]+[\])]$""")
private val PM_BETWEEN = Regex(""" (?:±|\+/-|\+-) """)
private val ARROW = Regex("""^(->|→)$""")

/** "loss 1.56 ppl 4.78" as its names and values: every word belongs to a value that follows it. */
private fun valueRun(line: String): List<Pair<String, String>>? {
    val out = mutableListOf<Pair<String, String>>()
    var label = mutableListOf<String>()
    fun extend(more: String) { out[out.lastIndex] = out.last().first to out.last().second + more }
    for (raw in lineTokens(line)) {
        val t = trimValue(raw)
        if (t.startsWith("(") && out.isNotEmpty() && label.isEmpty()) {
            extend(" $t")
            continue
        }
        val plain = if (GROUP_FIRST.test(t)) NUMBER_GROUP.test(t) else t.split(PM_BETWEEN).all { UNIT.test(it) || WORD_VALUE.test(it) }
        if (!plain) {
            label += raw
            continue
        }
        if (label.size == 1 && ARROW.test(label[0]) && out.isNotEmpty()) {
            extend(" → $t")
            label = mutableListOf()
            continue
        }
        val name = trimLabel(label.joinToString(" "))
        if (name.isEmpty() || !LETTER.test(name) || LINKING.test(name)) return null
        out += name to t
        label = mutableListOf()
    }
    if (label.isNotEmpty() || out.isEmpty()) return null
    val longest = out.maxOf { it.first.split(" ").size }
    return if (longest <= (if (out.size > 1) 6 else 3)) out else null
}

private val COLON_PAIR = Regex("""^([^:\{\}\[\]"]{1,60}):\s+(\S.*)$""")
private val SPACES = Regex("""\s+""")
private val FOUR_DIGITS = Regex("""\d{4,}""")
private val LETTER_FIRST = Regex("""^[A-Za-z]""")

private fun colonPair(line: String): Pair<String, String>? {
    val m = COLON_PAIR.find(line) ?: return null
    val name = jsTrim(m.groupValues[1])
    if (name.split(SPACES).size > 9 || FOUR_DIGITS.test(name) || !LETTER_FIRST.test(name)) return null
    if (name.count { it == '(' } != name.count { it == ')' }) return null
    return name to m.groupValues[2]
}

private val DICT_FIRST = Regex("""^(\{[^\{\}]*\})\s*(.*)$""")
private fun joined(pairs: List<Pair<String, String>>) = pairs.joinToString(" · ") { "${it.first} ${it.second}" }

/** "name: value" where the value holds more of them: "days: 62 weeks 12" is two, "error: day 3.8 night 8.1" one with parts. */
private fun spread(pair: Pair<String, String>): List<Pair<String, String>> {
    val (name, value) = pair
    val dict = DICT_FIRST.find(value)
    val entries = dict?.let { dictEntries(it.groupValues[1]) }
    if (entries != null) {
        val rest = dict.groupValues[2]
        return listOf(name to joined(entries)) + if (rest.isEmpty()) emptyList() else valueRun(rest) ?: listOf("" to rest)
    }
    val parts = valueRun(value)
    if (parts != null && parts.size > 1) return listOf(name to joined(parts))
    val toks = lineTokens(value)
    val first = toks.firstOrNull()
    val more = if (toks.size > 1 && first != null && UNIT.test(trimValue(first))) valueRun(toks.drop(1).joinToString(" ")) else null
    return if (more != null) listOf(name to trimValue(first!!)) + more else listOf(name to value)
}

private val BAR_BETWEEN = Regex("""\s\|\|?\s""")
private val BAR_SPLIT = Regex("""\s+\|\|?\s+""")

private fun pairsOf(line: String): List<Pair<String, String>>? {
    val s = jsTrim(line)
    if (BAR_BETWEEN.test(s)) return s.split(BAR_SPLIT).flatMap { pairsOf(it) ?: return null }
    val colon = colonPair(s)
    if (s.split(": ").size == 2 && colon != null) return spread(colon)
    return valueRun(s) ?: colon?.let(::spread)
}

// ------------------------------------------------------------------ headings and passages

private class Ruled(val text: String, val mark: String)

private val RULED = Regex("""^\s?(={3,}|#{2,}|-{3,}|\*{3,}|_{3,}|~{3,}|─{3,}|═{3,})(?:\s+(\S.*?))?\s*(?:={3,}|#{3,}|-{3,}|\*{3,}|_{3,}|~{3,}|─{3,}|═{3,})?$""")
private val RULED_LONG = Regex("""^\s?(={3,20}|#{2,20}|-{3,20}|\*{3,20})\s+(\S.*)$""")

/** "=== Title", "##### Title", "--- NAME: text": its words ("" for a bare rule) and its mark. Null: not one. */
private fun ruled(line: String): Ruled? =
    (if (line.length > LONG_LINE) RULED_LONG else RULED).find(line)?.let { Ruled(jsTrim(it.groupValues[2]), it.groupValues[1]) }

// ------------------------------------------------------------------ all of it

private val ACTION_FIRST = Regex("""^(Saved|Loaded|Loading|Downloaded|Downloading|Wrote|Written|Done|Finished|Using)\b""", I)
private val VALUES_IN = Regex("""\s{2,}\S|\d\.\d|\s\d+\s+\d+$|[.!?]$""")

/** Words that name what follows; a line of values ("(48842, 16)", "AUC gap 0.02") is not a title. */
private fun titleLike(s: String) = s.length <= 90 && LETTER_FIRST.test(s) && !ACTION_FIRST.test(s) && !VALUES_IN.test(s)

private val R_INDEX = Regex("""^\[1\]\s+(?=\S)""")
private val SHAPED = Regex("""^\s{2,}\S|\S\s{3,}\S|[├└│┌]""")
private val OWN_HEADING = Regex("""^#{2,4}$""")
private val VALUE_TITLE = Regex("""^([A-Z]|all\b)|\d-\d""")
private val SHAPE = Regex("""^\((\d+), (\d+)\)$""")
private val COLUMN_NAME = Regex("""^\s?[A-Za-z_]\S*(?: \S+){0,2}$""")
private val PASSAGE_LABEL = Regex("""^([^:]{1,40}):(?:\s+(.*))?$""")
private val COLON_HEADING = Regex("""^\s?[^\s].{0,88}:$""")
private val CODE_END = Regex("""[\{\}();]""")
private val INSET = Regex("""^\s{2,}""")

/** Lays out what a run printed. Every word printed is in the blocks, apart from rules and type lines. */
fun layoutPrinted(stdout: String): List<PrintedBlock> {
    val all = stdout.trimEnd('\n').split("\n").map(::terminalLine)
    val lines = all.take(MAX_LINES).map { it.replace(R_INDEX, "").replace("\t", "    ") }
    val out = mutableListOf<PrintedBlock>()
    val text = mutableListOf<String>()
    val pairs = mutableListOf<Pair<String, String>>()
    var lastPair = ""
    var lastCount = 0
    val down: TurnedDown = mutableMapOf()
    val marks = mutableSetOf<String>()
    fun parts(mark: String?) = mark != null && (mark in marks || !OWN_HEADING.test(mark))
    fun flushText() {
        if (text.isEmpty()) return
        val body = text.joinToString("\n")
        out += if (text.any { SHAPED.test(it) }) PrintedBlock.Pre(body) else PrintedBlock.Text(readablePrinted(body))
        text.clear()
    }
    fun flushPairs() {
        if (pairs.isNotEmpty()) out += PrintedBlock.Pairs(pairs.map { (k, v) -> k to readablePrinted(v) })
        pairs.clear()
        lastPair = ""
    }
    fun flush() {
        flushText()
        flushPairs()
    }
    /** A short line right above a table is its title. */
    fun titled() {
        // "HELD-OUT 19-24" reads as a name and a value until a table follows it.
        if (text.isEmpty() && pairs.isNotEmpty() && VALUE_TITLE.test(lastPair) && titleLike(lastPair)) {
            val title = lastPair
            repeat(lastCount) { pairs.removeAt(pairs.lastIndex) }
            flushPairs()
            text += title
        }
        val last = text.lastOrNull()?.let(::jsTrim)
        if (last == null || !titleLike(last)) return flush()
        text.removeAt(text.lastIndex)
        flush()
        out += PrintedBlock.Heading(last.removeSuffix(":"))
    }
    var i = 0
    var wide = false
    while (i < lines.size) {
        val line = lines[i]
        if (line.isBlank()) {
            flush()
            i++
            continue
        }
        if (line.length > LONG_LINE && ruled(line) == null) {
            flushPairs()
            text += line
            i++
            continue
        }
        val tableHere = drawnTable(lines, i, down) ?: matrix(lines, i) ?: titledTable(lines, i, down)
        if (tableHere != null) {
            // pandas prints a table too wide for the page in parts, with a "\" where it goes on.
            val before = out.lastOrNull()
            val part = tableHere.blocks[0] as PrintedBlock.Table
            if (wide && text.isEmpty() && pairs.isEmpty() && before is PrintedBlock.Table && part.index == before.index && part.rows.size == before.rows.size && part.rows.indices.all { part.rows[it][0] == before.rows[it][0] }) {
                val whole = tableOf(before.columns + part.columns.drop(part.index), before.rows.mapIndexed { n, r -> r + part.rows[n].drop(part.index) }, before.index)
                out[out.lastIndex] = if (tableHere.more) whole else withoutCount(whole)
            } else {
                if (tableHere.title.isNotEmpty()) {
                    flush()
                    out += PrintedBlock.Heading(tableHere.title.removeSuffix(":"))
                } else {
                    // df.shape right above df: say which number is which.
                    val shape = text.lastOrNull()?.let { SHAPE.find(jsTrim(it)) }
                    if (shape != null && shape.groupValues[2].toIntOrNull() == part.columns.size - part.index) {
                        text.removeAt(text.lastIndex)
                        flushText()
                        pairs += "Size" to "${shape.groupValues[1]} rows × ${shape.groupValues[2]} columns"
                        lastPair = ""
                    }
                    titled()
                }
                out += tableHere.blocks
            }
            wide = tableHere.more
            down["wide"] = if (wide) 1 else 0
            i = tableHere.next
            continue
        }
        val list = series(lines, i, down)
        if (list != null) {
            var first = ""
            val above = text.lastOrNull()
            if (list.name != null && above != null && COLUMN_NAME.test(above) && titleLike(jsTrim(above)) && !above.endsWith(":")) first = jsTrim(text.removeAt(text.lastIndex))
            titled()
            out += tableOf(listOf(first, list.name.orEmpty()), list.rows, 1)
            i = list.next
            continue
        }
        val found = ruled(line)
        if (found != null) {
            val rule = found.text
            marks += found.mark
            flush()
            i++
            if (rule.isEmpty()) continue
            val dict = namedDict(rule)
            val label = PASSAGE_LABEL.find(rule)
            if (dict != null) {
                if (dict.name.isNotEmpty()) out += PrintedBlock.Heading(dict.name)
                out += dictTable(dict.entries)
            } else if (label != null) {
                // Its text runs to the next ruled line (a Markdown "### Heading" is the text's own, unless the
                // output rules its parts that way); the last one ends at a blank line.
                var end = i
                while (end < lines.size && !parts(ruled(lines[end])?.mark)) end++
                if (end >= lines.size) {
                    end = i
                    while (end < lines.size && lines[end].isNotBlank()) end++
                }
                val body = jsTrim((listOf(label.groupValues[2]) + lines.subList(i, end)).joinToString("\n"))
                out += if (body.isNotEmpty()) PrintedBlock.Passage(label.groupValues[1], body) else PrintedBlock.Heading(label.groupValues[1])
                i = end
            } else out += PrintedBlock.Heading(rule)
            continue
        }
        val took = repeatedLines(lines, i, down) ?: dictLines(lines, i)
        if (took != null) {
            var blocks = took.blocks
            val named = blocks[0]
            if (named is PrintedBlock.Heading) {
                if (!titleLike(named.text)) {
                    blocks = blocks.drop(1)
                    val values = pairsOf(named.text)
                    if (values != null) {
                        flushText()
                        pairs += values
                    } else text += named.text
                }
                flush()
            } else titled()
            out += blocks
            i = took.next
            continue
        }
        if (COLON_HEADING.test(line) && !CODE_END.test(line.dropLast(1).takeLast(2))) {
            flush()
            out += PrintedBlock.Heading(jsTrim(line).dropLast(1))
            i++
            continue
        }
        val inset = line.indexOfFirst { it != ' ' }.coerceAtLeast(0)
        val pair = if (inset < 2 || (inset < 4 && pairs.isNotEmpty())) pairsOf(line) else null
        if (pair != null) {
            flushText()
            pairs += pair
            lastPair = if (": " in line) "" else jsTrim(line)
            lastCount = pair.size
            i++
            continue
        }
        // An answer that runs over several lines stays with its name ("A: 1. … / 2. …").
        val last = pairs.lastOrNull()
        if (last != null && text.isEmpty() && last.second.split(" ").size >= 8 && !INSET.test(line)) pairs[pairs.lastIndex] = last.first to "${last.second}\n${jsTrim(line)}"
        else {
            flushPairs()
            text += line
        }
        i++
    }
    flush()
    if (all.size > MAX_LINES) out += PrintedBlock.Pre(all.drop(MAX_LINES).joinToString("\n"))
    return out
}

/** True when laying it out changes how it reads (else plain text shows, and there is nothing to switch). */
fun laidOut(blocks: List<PrintedBlock>): Boolean = blocks.any { it !is PrintedBlock.Text && it !is PrintedBlock.Pre }

// ------------------------------------------------------------------ messages (stderr)

/** `ours`: what Pervestiga itself says about the run. `others`: libraries' messages, each once, with how often it came. */
class RunMessages(val ours: List<String>, val others: List<Pair<String, Int>>, val lines: Int)

private val OUR_LINE = Regex("""^\[Pervestiga\]\s+(.*)$""")
private val QUOTED_CODE = Regex("""^\s+\S""")
private val PROGRESS = Regex("""^(.*?)\s*\d{1,3}%\|""")

/** Sorts what a run wrote to stderr: our own lines, then every other message once. */
fun sortMessages(stderr: String): RunMessages {
    class Message(var text: String, var times: Int = 1)
    val ours = mutableListOf<String>()
    val seen = LinkedHashMap<String, Message>()
    var count = 0
    var last: Message? = null
    for (raw in stderr.split("\n")) {
        val line = terminalLine(raw)
        val own = OUR_LINE.find(line)
        if (line.isBlank() || own != null) {
            own?.let { ours += it.groupValues[1] }
            last = null
            continue
        }
        count++
        // The code line a warning quotes under itself belongs to it.
        val open = last
        if (open != null && QUOTED_CODE.test(line)) {
            if (open.times == 1 && "\n$line" !in open.text) open.text += "\n$line"
            continue
        }
        // A progress bar redraws itself: its last state stands for all of them.
        val bar = PROGRESS.find(line)
        val key = bar?.let { "bar:${it.groupValues[1]}" } ?: line
        val had = seen[key]
        if (had != null) {
            had.times++
            if (bar != null) had.text = line.trimStart()
            last = had
        } else last = Message(line.trimStart()).also { seen[key] = it }
    }
    return RunMessages(ours, seen.values.map { it.text to it.times }, count)
}
