package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.BracketMatch
import app.pervestiga.core.RuffDiagnostic
import app.pervestiga.core.TokenKind
import app.pervestiga.core.applyRuffEdits
import app.pervestiga.core.findMatchingBracket
import app.pervestiga.core.highlight
import app.pervestiga.core.languageConfig
import app.pervestiga.core.rainbowBrackets
import app.pervestiga.core.ruffOffset
import app.pervestiga.core.symbolKeys
import kotlin.math.ceil

// The native code editor, matching the web's CodeMirror setup:
//   - line numbers gutter (active line highlighted while focused, error line tinted)
//   - active line highlight (4% fg while focused) & error line tint
//   - indent guides + rainbow brackets (3 cycling theme colors) + matching bracket highlight
//   - auto-indent on Enter, auto-closing brackets/quotes, selection-aware Tab/Shift+Tab
//   - inline Ruff diagnostics (wavy underlines + compact message strip with one-tap Fix)
//   - in-cell Find & Replace with match highlights
//   - symbol row (Tab, language keys, common symbols, Undo) pinned above the keyboard

private val CLOSE_PAIRS = mapOf('(' to ')', '[' to ']', '{' to '}', '"' to '"', '\'' to '\'')
private val CLOSING_CHARS = setOf(')', ']', '}', '"', '\'')

/** The code block being typed in, for the symbol row. */
@Stable
class CodeKeysTarget(val language: String, val insert: (String) -> Unit, val undo: () -> Unit)

@Stable
class CodeKeysController { var target by mutableStateOf<CodeKeysTarget?>(null) }

val LocalCodeKeys = staticCompositionLocalOf { CodeKeysController() }

/** A code block's text plus an undo/redo history and smart editing helpers. */
@Stable
class CodeState(initial: String) {
    var field by mutableStateOf(TextFieldValue(initial))
        private set
    private val history = ArrayDeque<TextFieldValue>()
    private val redoStack = ArrayDeque<TextFieldValue>()
    val text get() = field.text

    private fun pushHistory(prev: TextFieldValue) {
        history.addLast(prev)
        if (history.size > 200) history.removeFirst()
        redoStack.clear()
    }

    fun change(next: TextFieldValue, indent: String) {
        val prev = field
        var value = next
        // Single-character insertion: auto-indent on Enter, auto-close brackets/quotes, skip-over closer.
        if (next.text.length == prev.text.length + 1 && next.selection.collapsed && prev.selection.collapsed) {
            val at = next.selection.start - 1
            if (at >= 0 && next.text.removeRange(at, at + 1) == prev.text) {
                val ch = next.text[at]
                when {
                    ch == '\n' -> {
                        val lineStart = next.text.lastIndexOf('\n', at - 1) + 1
                        val lineBefore = next.text.substring(lineStart, at)
                        val lead = lineBefore.takeWhile { it == ' ' || it == '\t' }
                        val trimmed = lineBefore.trimEnd()
                        val extra = if (trimmed.endsWith(":") || trimmed.endsWith("{") || trimmed.endsWith("(") || trimmed.endsWith("[")) indent else ""
                        val ins = lead + extra
                        if (ins.isNotEmpty()) {
                            value = TextFieldValue(
                                next.text.substring(0, at + 1) + ins + next.text.substring(at + 1),
                                TextRange(at + 1 + ins.length),
                            )
                        }
                    }
                    // Skip over an existing closing bracket/quote if cursor was right before it.
                    ch in CLOSING_CHARS && at < prev.text.length && prev.text[at] == ch && (ch !in setOf('"', '\'') || !isQuoteOpen(prev.text, at)) -> {
                        value = TextFieldValue(prev.text, TextRange(at + 1))
                    }
                    // Auto-close brackets and quotes when followed by whitespace, closer, or end of line.
                    ch in CLOSE_PAIRS -> {
                        val after = next.text.getOrNull(at + 1)
                        val before = next.text.getOrNull(at - 1)
                        val canClose = after == null || after.isWhitespace() || after in ",;:)]}"
                        val quoteOk = ch !in setOf('"', '\'') || (before == null || (!before.isLetterOrDigit() && before != '_' && before != ch))
                        if (canClose && quoteOk) {
                            val close = CLOSE_PAIRS[ch]!!
                            value = TextFieldValue(
                                next.text.substring(0, at + 1) + close + next.text.substring(at + 1),
                                TextRange(at + 1),
                            )
                        }
                    }
                }
            }
        } else if (next.text.length == prev.text.length - 1 && next.selection.collapsed && prev.selection.collapsed) {
            // Backspace inside an empty auto-closed pair `()`, `[]`, `{}`, `""`, `''` removes both.
            val at = next.selection.start
            if (at in prev.text.indices && at + 1 in prev.text.indices && prev.text.removeRange(at, at + 1) == next.text) {
                val removed = prev.text[at]
                val after = prev.text[at + 1]
                if (CLOSE_PAIRS[removed] == after) {
                    value = TextFieldValue(next.text.removeRange(at, at + 1), TextRange(at))
                }
            }
        }
        if (value.text != prev.text) pushHistory(prev)
        field = value
    }

    /** Inserts text from the symbol row, with auto-closing brackets/quotes and selection wrapping. */
    fun insert(s: String, indent: String = "    ") {
        if (s == "Tab") {
            indentSelection(indent)
            return
        }
        val f = field
        val start = minOf(f.selection.start, f.selection.end)
        val end = maxOf(f.selection.start, f.selection.end)
        pushHistory(f)
        if (s.length == 1 && s[0] in CLOSE_PAIRS) {
            val open = s[0]
            val close = CLOSE_PAIRS[open]!!
            if (start != end) {
                val wrapped = f.text.substring(0, start) + open + f.text.substring(start, end) + close + f.text.substring(end)
                field = TextFieldValue(wrapped, TextRange(start + 1, end + 1))
                return
            }
            val after = f.text.getOrNull(start)
            if (after == null || after.isWhitespace() || after in ",;:)]}") {
                val next = f.text.substring(0, start) + open + close + f.text.substring(end)
                field = TextFieldValue(next, TextRange(start + 1))
                return
            }
        }
        field = TextFieldValue(f.text.substring(0, start) + s + f.text.substring(end), TextRange(start + s.length))
    }

    /** Indents the selected lines (like CodeMirror indentMore), or inserts `indent` at a collapsed caret. */
    fun indentSelection(indent: String) {
        val f = field
        val start = minOf(f.selection.start, f.selection.end)
        val end = maxOf(f.selection.start, f.selection.end)
        pushHistory(f)
        if (start == end) {
            field = TextFieldValue(f.text.substring(0, start) + indent + f.text.substring(end), TextRange(start + indent.length))
            return
        }
        val lineStart = f.text.lastIndexOf('\n', (start - 1).coerceAtLeast(0)).let { if (start == 0) 0 else it + 1 }
        val block = f.text.substring(lineStart, end)
        val lines = block.split('\n')
        val indented = lines.joinToString("\n") { indent + it }
        val next = f.text.substring(0, lineStart) + indented + f.text.substring(end)
        field = TextFieldValue(next, TextRange(start + indent.length, end + indent.length * lines.size))
    }

    /** Outdents the current or selected lines (like CodeMirror indentLess). */
    fun outdentSelection(indent: String) {
        val f = field
        val start = minOf(f.selection.start, f.selection.end)
        val end = maxOf(f.selection.start, f.selection.end)
        val lineStart = f.text.lastIndexOf('\n', (start - 1).coerceAtLeast(0)).let { if (start == 0) 0 else it + 1 }
        val block = f.text.substring(lineStart, end)
        val lines = block.split('\n')
        var firstRemoved = 0
        var totalRemoved = 0
        val outdented = lines.mapIndexed { idx, line ->
            val rem = when {
                line.startsWith(indent) -> indent.length
                line.startsWith("\t") -> 1
                else -> line.takeWhile { it == ' ' }.length.coerceAtMost(indent.length)
            }
            if (idx == 0) firstRemoved = rem
            totalRemoved += rem
            line.drop(rem)
        }.joinToString("\n")
        if (totalRemoved == 0) return
        pushHistory(f)
        val next = f.text.substring(0, lineStart) + outdented + f.text.substring(end)
        val newStart = (start - firstRemoved).coerceAtLeast(lineStart)
        val newEnd = (end - totalRemoved).coerceAtLeast(newStart)
        field = TextFieldValue(next, TextRange(newStart, newEnd))
    }

    fun select(range: TextRange) {
        field = field.copy(selection = range)
    }

    fun replaceAll(text: String) {
        if (text == field.text) return
        pushHistory(field)
        val caret = minOf(field.selection.start, text.length)
        field = TextFieldValue(text, TextRange(caret))
    }

    fun undo() {
        history.removeLastOrNull()?.let {
            redoStack.addLast(field)
            field = it
        }
    }

    fun redo() {
        redoStack.removeLastOrNull()?.let {
            history.addLast(field)
            field = it
        }
    }

    private fun isQuoteOpen(s: String, pos: Int): Boolean {
        val q = s[pos]
        val lineStart = s.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)) + 1
        var count = 0
        var i = lineStart
        while (i < pos) {
            if (s[i] == '\\') i += 2 else { if (s[i] == q) count++; i++ }
        }
        return count % 2 == 0
    }
}

private data class CodeTones(
    val tokens: Map<TokenKind, SpanStyle>,
    val brackets: List<SpanStyle>,
    val matchBg: Color,
    val nonMatchBg: Color,
    val searchBg: Color,
    val searchActiveBg: Color,
    val errorBg: Color,
    val activeLineBg: Color,
    val indentGuide: Color,
    val diagError: Color,
    val diagWarn: Color,
)

/** Syntax colours from the theme (follow light/dark), matching web's code-theme.ts + cm-extras.ts. */
@Composable
private fun rememberCodeTones(): CodeTones {
    val tk = t
    return remember(tk) {
        CodeTones(
            tokens = mapOf(
                TokenKind.Keyword to SpanStyle(color = tk.hlKeyword, fontWeight = FontWeight.Bold),
                TokenKind.Str to SpanStyle(color = tk.hlString),
                TokenKind.Number to SpanStyle(color = tk.hlNumber),
                TokenKind.Comment to SpanStyle(color = tk.hlComment, fontStyle = FontStyle.Italic),
                TokenKind.Type to SpanStyle(color = tk.hlType),
            ),
            brackets = listOf(
                SpanStyle(color = tk.muted),
                SpanStyle(color = tk.hlType),
                SpanStyle(color = tk.hlNumber),
            ),
            matchBg = tk.line.copy(alpha = 0.85f),
            nonMatchBg = tk.fail.copy(alpha = 0.25f),
            searchBg = tk.hlNumber.copy(alpha = 0.25f),
            searchActiveBg = tk.hlNumber.copy(alpha = 0.50f),
            errorBg = tk.fg.copy(alpha = 0.07f),
            activeLineBg = tk.fg.copy(alpha = 0.04f),
            indentGuide = tk.line.copy(alpha = 0.65f),
            diagError = tk.fail,
            diagWarn = tk.muted,
        )
    }
}

/** Code with its syntax colours, rainbow brackets, bracket match, and search matches. */
private fun highlighted(
    code: String,
    language: String,
    tones: CodeTones,
    errorLine: Int? = null,
    bracketMatch: BracketMatch? = null,
    searchMatches: List<IntRange> = emptyList(),
    activeMatch: Int = -1,
): AnnotatedString {
    val b = AnnotatedString.Builder(code)
    if (errorLine != null && errorLine >= 1) {
        var start = 0
        repeat(errorLine - 1) { start = code.indexOf('\n', start).let { if (it < 0) code.length else it + 1 } }
        if (start < code.length) {
            val end = code.indexOf('\n', start).let { if (it < 0) code.length else it }
            b.addStyle(SpanStyle(background = tones.errorBg), start, end)
        }
    }
    searchMatches.forEachIndexed { idx, r ->
        if (r.first in code.indices && r.last + 1 <= code.length) {
            b.addStyle(SpanStyle(background = if (idx == activeMatch) tones.searchActiveBg else tones.searchBg), r.first, r.last + 1)
        }
    }
    val toks = highlight(code, language)
    for (tok in toks) tones.tokens[tok.kind]?.let { b.addStyle(it, tok.start, tok.end) }
    for (br in rainbowBrackets(code, language, toks)) {
        if (br.pos in code.indices) b.addStyle(tones.brackets[br.level], br.pos, br.pos + 1)
    }
    if (bracketMatch != null) {
        val bg = if (bracketMatch.matched) tones.matchBg else tones.nonMatchBg
        if (bracketMatch.a in code.indices) b.addStyle(SpanStyle(background = bg), bracketMatch.a, bracketMatch.a + 1)
        bracketMatch.b?.let { if (it in code.indices) b.addStyle(SpanStyle(background = bg), it, it + 1) }
    }
    return b.toAnnotatedString()
}

private class Highlighter(
    private val language: String,
    private val tones: CodeTones,
    private val errorLine: Int?,
    private val bracketMatch: BracketMatch?,
    private val searchMatches: List<IntRange>,
    private val activeMatch: Int,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(highlighted(text.text, language, tones, errorLine, bracketMatch, searchMatches, activeMatch), OffsetMapping.Identity)

    override fun equals(other: Any?) = other is Highlighter &&
        other.language == language && other.errorLine == errorLine && other.tones == tones &&
        other.bracketMatch == bracketMatch && other.searchMatches == searchMatches && other.activeMatch == activeMatch
    override fun hashCode() = listOf(language, errorLine, tones, bracketMatch, searchMatches, activeMatch).hashCode()
}

private fun lineNumberAt(text: String, offset: Int): Int {
    val clamped = offset.coerceIn(0, text.length)
    var line = 1
    for (i in 0 until clamped) if (text[i] == '\n') line++
    return line
}

private fun findMatches(text: String, query: String): List<IntRange> {
    if (query.isEmpty()) return emptyList()
    val out = mutableListOf<IntRange>()
    var i = 0
    while (i <= text.length - query.length) {
        val found = text.indexOf(query, i, ignoreCase = true)
        if (found < 0) break
        out += found until (found + query.length)
        i = found + maxOf(1, query.length)
    }
    return out
}

private fun isErrorDiag(d: RuffDiagnostic): Boolean {
    val c = d.code.orEmpty()
    return c.isEmpty() || c.startsWith("E9") || c == "F821" || c == "F822"
}

/** Draws subtle indent guides (vertical hairlines), active-line tint, and Ruff wavy underlines. */
private fun Modifier.codeDecorations(
    text: String,
    indentSize: Int,
    layout: TextLayoutResult?,
    focused: Boolean,
    activeLine: Int,
    diagnostics: List<RuffDiagnostic>,
    tones: CodeTones,
): Modifier = drawBehind {
    val l = layout ?: return@drawBehind
    val lineCount = l.lineCount
    if (lineCount == 0) return@drawBehind

    // 1. Active line highlight while focused (4% fg, as on the web).
    if (focused && activeLine in 1..lineCount) {
        val idx = activeLine - 1
        val top = l.getLineTop(idx)
        val bottom = l.getLineBottom(idx)
        drawRect(tones.activeLineBg, Offset(0f, top), Size(size.width, bottom - top))
    }

    // 2. Indent guides: vertical hairlines per indent stop on indented lines.
    val step = indentSize.coerceAtLeast(2)
    val charW = runCatching {
        if (text.isNotEmpty()) l.getHorizontalPosition(1, true) - l.getHorizontalPosition(0, true) else 0f
    }.getOrDefault(0f).takeIf { it > 1f } ?: (Type.code.fontSize.toPx() * 0.6f)
    val lines = text.split('\n')
    val guideStroke = 1.dp.toPx()
    for (i in 0 until minOf(lines.size, lineCount)) {
        val lead = lines[i].takeWhile { it == ' ' }.length
        val levels = lead / step
        if (levels <= 0) continue
        val top = l.getLineTop(i)
        val bottom = l.getLineBottom(i)
        for (lv in 1..levels) {
            val x = lv * step * charW
            drawLine(tones.indentGuide, Offset(x, top), Offset(x, bottom), strokeWidth = guideStroke)
        }
    }

    // 3. Ruff wavy underlines.
    if (diagnostics.isNotEmpty() && text.isNotEmpty()) {
        val waveAmp = 1.4.dp.toPx()
        val waveStep = 3.dp.toPx()
        val strokeW = 1.2.dp.toPx()
        for (d in diagnostics) {
            val start = ruffOffset(text, d.location).coerceIn(0, text.length)
            val end = ruffOffset(text, d.endLocation).coerceIn(start, text.length)
            val lineIdx = (d.location.row - 1).coerceIn(0, lineCount - 1)
            val x0 = runCatching { l.getHorizontalPosition(start, true) }.getOrDefault(0f)
            val x1 = runCatching {
                val rawEnd = if (end > start) l.getHorizontalPosition(end, true) else x0 + charW
                maxOf(rawEnd, x0 + charW)
            }.getOrDefault(x0 + charW)
            val y = l.getLineBottom(lineIdx) - 1.5.dp.toPx()
            val path = Path().apply {
                moveTo(x0, y)
                var x = x0
                var up = true
                while (x < x1) {
                    val nx = minOf(x + waveStep, x1)
                    lineTo(nx, if (up) y - waveAmp else y + waveAmp)
                    x = nx
                    up = !up
                }
            }
            drawPath(path, if (isErrorDiag(d)) tones.diagError else tones.diagWarn, style = Stroke(strokeW))
        }
    }
}

@Composable
private fun LineNumbersGutter(
    lineCount: Int,
    activeLine: Int?,
    errorLine: Int?,
    modifier: Modifier = Modifier,
) {
    val digits = maxOf(2, lineCount.toString().length)
    val gutterWidth = (digits * 9 + 14).dp
    val (fail, fg, faint) = Triple(t.fail, t.fg, t.faint)
    // One text in the code's own type, so that each number stands on its line's own baseline.
    Text(
        remember(lineCount, activeLine, errorLine, fail, fg, faint) {
            buildAnnotatedString {
                for (n in 1..lineCount) {
                    if (n > 1) append('\n')
                    val isErr = errorLine == n
                    val isActive = activeLine == n
                    withStyle(SpanStyle(color = if (isErr) fail else if (isActive) fg else faint, fontWeight = if (isActive || isErr) FontWeight.Medium else FontWeight.Normal)) { append("$n") }
                }
            }
        },
        modifier.width(gutterWidth).padding(vertical = 8.dp, horizontal = 6.dp),
        style = Type.code.copy(textAlign = TextAlign.End), softWrap = false,
    )
}

@Composable
fun CodeEditor(
    state: CodeState,
    language: String,
    label: String,
    errorLine: Int?,
    onChange: () -> Unit,
    diagnostics: List<RuffDiagnostic> = emptyList(),
    onApplyDiagFix: ((RuffDiagnostic) -> Unit)? = null,
    findOpen: Boolean = false,
    onCloseFind: () -> Unit = {},
    onToggleFind: (() -> Unit)? = null,
    onRunShortcut: (() -> Unit)? = null,
    onFormatShortcut: (() -> Unit)? = null,
) {
    val keys = LocalCodeKeys.current
    val tones = rememberCodeTones()
    val indent = languageConfig(language).indent
    var focused by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }

    // Find & Replace state
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var activeMatch by remember { mutableIntStateOf(0) }
    val searchMatches = remember(state.text, findQuery, findOpen) {
        if (findOpen && findQuery.isNotEmpty()) findMatches(state.text, findQuery) else emptyList()
    }
    if (activeMatch >= searchMatches.size && searchMatches.isNotEmpty()) activeMatch = 0

    val activeLine = remember(state.field) { lineNumberAt(state.text, state.field.selection.start) }
    val lineCount = remember(state.text) { maxOf(1, state.text.count { it == '\n' } + 1) }
    val bracketMatch = remember(state.field, language, focused) {
        if (focused && state.field.selection.collapsed) findMatchingBracket(state.text, state.field.selection.start, language) else null
    }

    val transform = remember(language, errorLine, tones, bracketMatch, searchMatches, activeMatch) {
        Highlighter(language, tones, errorLine, bracketMatch, searchMatches, if (searchMatches.isEmpty()) -1 else activeMatch)
    }
    val target = remember(language, state, indent) {
        CodeKeysTarget(language, { s -> state.insert(s, indent); onChange() }, { state.undo(); onChange() })
    }

    // Active line diagnostic (or first diagnostic if none on active line) for inline message strip.
    val activeDiag = remember(diagnostics, activeLine, focused) {
        if (diagnostics.isEmpty()) null
        else diagnostics.firstOrNull { it.location.row == activeLine }
            ?: diagnostics.firstOrNull { isErrorDiag(it) }
            ?: diagnostics.first()
    }

    Column(Modifier.fillMaxWidth()) {
        if (findOpen) {
            FindReplaceBar(
                query = findQuery,
                onQuery = { findQuery = it; activeMatch = 0 },
                replace = replaceQuery,
                onReplaceText = { replaceQuery = it },
                matchCount = searchMatches.size,
                activeIndex = activeMatch,
                onNext = {
                    if (searchMatches.isNotEmpty()) {
                        activeMatch = (activeMatch + 1) % searchMatches.size
                        val r = searchMatches[activeMatch]
                        state.select(TextRange(r.first, r.last + 1))
                    }
                },
                onPrev = {
                    if (searchMatches.isNotEmpty()) {
                        activeMatch = (activeMatch - 1 + searchMatches.size) % searchMatches.size
                        val r = searchMatches[activeMatch]
                        state.select(TextRange(r.first, r.last + 1))
                    }
                },
                onReplaceOne = {
                    val r = searchMatches.getOrNull(activeMatch) ?: return@FindReplaceBar
                    val next = state.text.substring(0, r.first) + replaceQuery + state.text.substring(r.last + 1)
                    state.replaceAll(next)
                    onChange()
                },
                onReplaceAll = {
                    if (findQuery.isNotEmpty() && searchMatches.isNotEmpty()) {
                        val sb = StringBuilder()
                        var last = 0
                        for (r in searchMatches) {
                            sb.append(state.text, last, r.first).append(replaceQuery)
                            last = r.last + 1
                        }
                        sb.append(state.text, last, state.text.length)
                        state.replaceAll(sb.toString())
                        onChange()
                    }
                },
                onClose = onCloseFind,
            )
        }

        // Line numbers gutter + horizontally-scrollable non-wrapping editor (as the web's CodeMirror).
        Row(Modifier.fillMaxWidth()) {
            LineNumbersGutter(
                lineCount = lineCount,
                activeLine = if (focused) activeLine else null,
                errorLine = errorLine,
            )
            BoxWithConstraints(Modifier.weight(1f)) {
                val width = maxWidth
                BasicTextField(
                    value = state.field,
                    onValueChange = { v ->
                        val before = state.text
                        state.change(v, indent)
                        if (state.text != before) onChange()
                    },
                    onTextLayout = { layout = it },
                    textStyle = Type.code.copy(color = t.fg),
                    cursorBrush = SolidColor(t.fg),
                    visualTransformation = transform,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .widthIn(min = width)
                        .heightIn(min = 72.dp)
                        .padding(vertical = 8.dp)
                        .codeDecorations(state.text, indent.length, layout, focused, activeLine, diagnostics, tones)
                        .semantics { contentDescription = label }
                        .onFocusChanged { f ->
                            focused = f.isFocused
                            if (f.isFocused) keys.target = target else if (keys.target === target) keys.target = null
                        }
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            val mod = e.isCtrlPressed || e.isMetaPressed
                            when {
                                (mod || e.isShiftPressed) && e.key == Key.Enter && onRunShortcut != null -> {
                                    onRunShortcut(); true
                                }
                                e.isShiftPressed && e.isAltPressed && e.key == Key.F && onFormatShortcut != null -> {
                                    onFormatShortcut(); true
                                }
                                mod && e.key == Key.F && onToggleFind != null -> {
                                    onToggleFind(); true
                                }
                                e.key == Key.Tab -> {
                                    if (e.isShiftPressed) state.outdentSelection(indent) else state.indentSelection(indent)
                                    onChange()
                                    true
                                }
                                mod && e.key == Key.Z -> {
                                    if (e.isShiftPressed) state.redo() else state.undo()
                                    onChange()
                                    true
                                }
                                else -> false
                            }
                        },
                    decorationBox = { inner ->
                        Box {
                            if (state.text.isEmpty()) Text("Code", style = Type.code, color = t.faint)
                            inner()
                        }
                    },
                )
            }
        }

        // Inline diagnostic strip (matching web's inline diagnostic message + one-click Fix).
        if (activeDiag != null) {
            val isErr = isErrorDiag(activeDiag)
            val countSuffix = if (diagnostics.size > 1) " (+${diagnostics.size - 1})" else ""
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "L${activeDiag.location.row}: ${activeDiag.message}$countSuffix",
                    Modifier.weight(1f),
                    style = Type.xs.copy(fontStyle = FontStyle.Italic),
                    color = if (isErr) t.fail else t.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (activeDiag.fixable && onApplyDiagFix != null) {
                    Box(
                        Modifier
                            .background(t.fg, CutSm)
                            .plainClick { onApplyDiagFix(activeDiag) }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text("Fix", style = Type.xs.copy(fontWeight = FontWeight.Medium), color = t.bg)
                    }
                }
            }
        }
    }
}

@Composable
private fun FindReplaceBar(
    query: String,
    onQuery: (String) -> Unit,
    replace: String,
    onReplaceText: (String) -> Unit,
    matchCount: Int,
    activeIndex: Int,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onReplaceOne: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
) {
    val fieldShape = CutMd
    val btnShape = CutMd
    Column(
        Modifier.fillMaxWidth().bottomLine(t.line).padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = Type.sm.copy(color = t.fg),
                cursorBrush = SolidColor(t.fg),
                modifier = Modifier.weight(1f).border(1.dp, t.line, fieldShape).padding(horizontal = 8.dp, vertical = 6.dp),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) Text("Find", style = Type.sm, color = t.faint)
                        inner()
                    }
                },
            )
            Text(
                if (query.isEmpty()) "" else if (matchCount == 0) "0" else "${activeIndex + 1}/$matchCount",
                style = Type.xs,
                color = t.muted,
            )
            Box(Modifier.background(t.tint, btnShape).plainClick(enabled = matchCount > 0, onClick = onPrev).padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text("Prev", style = Type.xs, color = if (matchCount > 0) t.fg else t.faint)
            }
            Box(Modifier.background(t.tint, btnShape).plainClick(enabled = matchCount > 0, onClick = onNext).padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text("Next", style = Type.xs, color = if (matchCount > 0) t.fg else t.faint)
            }
            Box(Modifier.plainClick(onClick = onClose).padding(4.dp).semantics { contentDescription = "Close find" }) {
                BjIcon(Icons.X, tint = t.muted, size = 16.dp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicTextField(
                value = replace,
                onValueChange = onReplaceText,
                singleLine = true,
                textStyle = Type.sm.copy(color = t.fg),
                cursorBrush = SolidColor(t.fg),
                modifier = Modifier.weight(1f).border(1.dp, t.line, fieldShape).padding(horizontal = 8.dp, vertical = 6.dp),
                decorationBox = { inner ->
                    Box {
                        if (replace.isEmpty()) Text("Replace", style = Type.sm, color = t.faint)
                        inner()
                    }
                },
            )
            Box(Modifier.background(t.tint, btnShape).plainClick(enabled = matchCount > 0, onClick = onReplaceOne).padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text("Replace", style = Type.xs, color = if (matchCount > 0) t.fg else t.faint)
            }
            Box(Modifier.background(t.tint, btnShape).plainClick(enabled = matchCount > 0, onClick = onReplaceAll).padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text("All", style = Type.xs, color = if (matchCount > 0) t.fg else t.faint)
            }
        }
    }
}

/** Read-only code in the editor's type, colours, line numbers, indent guides and rainbow brackets. Not editable or focusable. */
@Composable
fun StaticCode(code: String, language: String, label: String, showLineNumbers: Boolean = true) {
    val tones = rememberCodeTones()
    val indent = languageConfig(language).indent.length
    val lineCount = remember(code) { maxOf(1, code.count { it == '\n' } + 1) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Row(Modifier.fillMaxWidth().semantics { contentDescription = label }) {
        if (showLineNumbers) LineNumbersGutter(lineCount = lineCount, activeLine = null, errorLine = null)
        Text(
            remember(code, language, tones) { highlighted(code, language, tones) },
            Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .heightIn(min = tap())
                .padding(vertical = 8.dp)
                .codeDecorations(code, indent, layout, focused = false, activeLine = -1, diagnostics = emptyList(), tones = tones),
            style = Type.code,
            color = t.fg,
            softWrap = false,
            onTextLayout = { layout = it },
        )
    }
}

/** The slim symbol row pinned above the keyboard while a code block is focused. */
@Composable
fun CodeKeysRow(target: CodeKeysTarget, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().background(t.bg).topLine(t.line).horizontalScroll(rememberScrollState())) {
        (symbolKeys(target.language) + "undo").forEach { k ->
            Box(
                Modifier.height(48.dp).widthIn(min = 44.dp)
                    .plainClick { if (k == "undo") target.undo() else target.insert(k) }
                    .padding(horizontal = 10.dp)
                    .semantics { contentDescription = when (k) { "Tab" -> "Tab"; "undo" -> "Undo"; else -> "Insert $k" } },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (k == "Tab") "tab" else k, style = TextStyle(fontFamily = Type.mono, fontSize = 15.sp), color = t.fg)
            }
        }
    }
}

/**
 * The shared frame of a code block's code (editor and read-only alike; the web's folded-code.tsx):
 * over FOLD_LINES lines it shows folded to that height with a fade and a 48dp toggle.
 * Focusing the editor unfolds it, so the cursor is never hidden.
 */
@Composable
fun FoldedCode(code: String, content: @Composable () -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val fold = app.pervestiga.core.folds(code)
    val closed = fold && !open
    val line = with(LocalDensity.current) { (Type.code.fontSize * 1.65f).toDp() }
    val folded = line * app.pervestiga.core.FOLD_LINES + 8.dp
    Column(Modifier.fillMaxWidth().onFocusChanged { if (it.hasFocus && fold) open = true }) {
        Box(Modifier.fillMaxWidth().then(if (closed) Modifier.heightIn(max = folded).clipToBounds() else Modifier)) {
            // Folded, the code keeps its whole height and is cut: held to less, it would scroll away from its line numbers.
            Box(if (closed) Modifier.wrapContentHeight(Alignment.Top, unbounded = true) else Modifier) { content() }
            if (closed) Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(64.dp)
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(t.bg.copy(alpha = 0f), t.bg))),
            )
        }
        if (fold) TextBtn(app.pervestiga.core.foldLabel(code, open), { open = !open }, style = Type.xs)
    }
}
