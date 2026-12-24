package app.pervestiga.core

// A small, honest syntax highlighter for the code editor: comments, strings,
// numbers, keywords (from LANGUAGES), and names that are types or are called. The colours are
// the theme's, as on the web (code-theme.ts). Not a parser: good enough to read by.

enum class TokenKind { Keyword, Str, Number, Comment, Type }

data class Token(val start: Int, val end: Int, val kind: TokenKind)

private val NUMBER = Regex("""\b(0[xX][0-9a-fA-F_]+|\d[\d_]*(\.\d+)?([eE][+-]?\d+)?)\b""")
private val WORD = Regex("""[A-Za-z_$][A-Za-z0-9_$]*""")

private val BOOL_NULL = setOf("True", "False", "None", "true", "false", "null", "NULL", "NA", "TRUE", "FALSE", "nullptr")

/** Tokens in order, non-overlapping. Unknown languages get strings and numbers only. */
fun highlight(code: String, language: String): List<Token> {
    if (language == "text" || language == "markdown") return emptyList()
    val cfg = languageConfig(language)
    val caseInsensitive = language == "sql" || language == "fortran"
    val keywords = if (caseInsensitive) cfg.keywords.map { it.lowercase() }.toSet() else cfg.keywords.toSet()
    val comment = cfg.comment
    val blockComments = cfg.comment == "//" || language == "css"
    val python = language == "python"
    val out = mutableListOf<Token>()
    var i = 0
    val n = code.length
    while (i < n) {
        val c = code[i]
        // Line comment
        if (comment != null && code.startsWith(comment, i)) {
            val end = code.indexOf('\n', i).let { if (it < 0) n else it }
            out += Token(i, end, TokenKind.Comment); i = end; continue
        }
        if (blockComments && code.startsWith("/*", i)) {
            val end = code.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
            out += Token(i, end, TokenKind.Comment); i = end; continue
        }
        // Strings
        if (python && (code.startsWith("\"\"\"", i) || code.startsWith("'''", i))) {
            val q = code.substring(i, i + 3)
            val end = code.indexOf(q, i + 3).let { if (it < 0) n else it + 3 }
            out += Token(i, end, TokenKind.Str); i = end; continue
        }
        if (c == '"' || c == '\'' || (c == '`' && cfg.comment == "//")) {
            var j = i + 1
            while (j < n && code[j] != c && (code[j] != '\n' || c == '`')) j += if (code[j] == '\\') 2 else 1
            val end = minOf(n, j + 1)
            out += Token(i, end, TokenKind.Str); i = end; continue
        }
        if (c.isDigit()) {
            val m = NUMBER.find(code, i)
            if (m != null && m.range.first == i && (i == 0 || !code[i - 1].isLetterOrDigit() && code[i - 1] != '_')) {
                out += Token(i, m.range.last + 1, TokenKind.Number); i = m.range.last + 1; continue
            }
        }
        if (c.isLetter() || c == '_' || c == '$') {
            val m = WORD.find(code, i)!!
            val word = m.value
            val end = m.range.last + 1
            val key = if (caseInsensitive) word.lowercase() else word
            when {
                word in BOOL_NULL -> out += Token(i, end, TokenKind.Number)
                python && word.length <= 2 && end < n && (code[end] == '"' || code[end] == '\'') -> out += Token(i, end, TokenKind.Str) // the f of f"…"
                python && code.startsWith("(", end) -> out += Token(i, end, TokenKind.Type) // print( and range( are functions, like any other
                key in keywords -> out += Token(i, end, TokenKind.Keyword)
                word[0].isUpperCase() && word.length > 1 && !caseInsensitive -> out += Token(i, end, TokenKind.Type)
                code.startsWith("(", end) -> out += Token(i, end, TokenKind.Type) // a function's name
            }
            i = end; continue
        }
        i++
    }
    return out
}

data class BracketToken(val pos: Int, val level: Int)
data class BracketMatch(val a: Int, val b: Int?, val matched: Boolean)

private const val OPEN_BRACKETS = "([{"
private const val CLOSE_BRACKETS = ")]}"

private fun skipRanges(tokens: List<Token>): List<IntRange> =
    tokens.filter { it.kind == TokenKind.Comment || it.kind == TokenKind.Str }.map { it.start until it.end }

private fun inSkip(pos: Int, skips: List<IntRange>): Boolean {
    var lo = 0
    var hi = skips.lastIndex
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val r = skips[mid]
        when {
            pos < r.first -> hi = mid - 1
            pos > r.last -> lo = mid + 1
            else -> return true
        }
    }
    return false
}

/** Rainbow bracket levels (0..2) for brackets outside strings/comments, matching the web's cm-extras.ts. */
fun rainbowBrackets(code: String, language: String, tokens: List<Token> = highlight(code, language)): List<BracketToken> {
    if (language == "text" || language == "markdown") return emptyList()
    val skips = skipRanges(tokens)
    val out = mutableListOf<BracketToken>()
    var depth = 0
    for (i in code.indices) {
        val ch = code[i]
        val isOpen = ch in OPEN_BRACKETS
        if (!isOpen && ch !in CLOSE_BRACKETS) continue
        if (inSkip(i, skips)) continue
        if (!isOpen) depth = maxOf(0, depth - 1)
        out += BracketToken(i, depth % 3)
        if (isOpen) depth++
    }
    return out
}

/** Finds the matching bracket for the cursor (checks character before cursor, then at cursor). */
fun findMatchingBracket(code: String, cursor: Int, language: String, tokens: List<Token> = highlight(code, language)): BracketMatch? {
    if (code.isEmpty() || language == "text" || language == "markdown") return null
    val skips = skipRanges(tokens)
    val candidates = listOf(cursor - 1, cursor).filter { it in code.indices }
    val at = candidates.firstOrNull { (code[it] in OPEN_BRACKETS || code[it] in CLOSE_BRACKETS) && !inSkip(it, skips) } ?: return null
    val ch = code[at]
    val openIdx = OPEN_BRACKETS.indexOf(ch)
    if (openIdx >= 0) {
        val target = CLOSE_BRACKETS[openIdx]
        var depth = 0
        for (i in at until code.length) {
            if (inSkip(i, skips)) continue
            when (code[i]) {
                ch -> depth++
                target -> {
                    depth--
                    if (depth == 0) return BracketMatch(at, i, true)
                }
            }
        }
        return BracketMatch(at, null, false)
    } else {
        val closeIdx = CLOSE_BRACKETS.indexOf(ch)
        val target = OPEN_BRACKETS[closeIdx]
        var depth = 0
        for (i in at downTo 0) {
            if (inSkip(i, skips)) continue
            when (code[i]) {
                ch -> depth++
                target -> {
                    depth--
                    if (depth == 0) return BracketMatch(at, i, true)
                }
            }
        }
        return BracketMatch(at, null, false)
    }
}

