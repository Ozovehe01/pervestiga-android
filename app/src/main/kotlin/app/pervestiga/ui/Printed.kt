package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.Chunk
import app.pervestiga.core.PrintedBlock
import app.pervestiga.core.RunMessages
import app.pervestiga.core.Stream
import app.pervestiga.core.laidOut
import app.pervestiga.core.layoutPrinted
import app.pervestiga.core.sortMessages

// What a run printed, laid out (the web's printed-output.tsx; the reading itself is core Printed.kt).

/** `differs`: laying it out changes how it reads, so "As printed" is offered. */
class PrintedLayout(val blocks: List<PrintedBlock>, val messages: RunMessages, val differs: Boolean)

fun printedLayout(chunks: List<Chunk>): PrintedLayout {
    fun of(stream: Stream) = chunks.filter { it.stream == stream }.joinToString("") { it.text }
    val blocks = layoutPrinted(of(Stream.Stdout))
    val messages = sortMessages(of(Stream.Stderr))
    return PrintedLayout(blocks, messages, laidOut(blocks) || messages.others.isNotEmpty())
}

/** The laid-out output. Taller than the screen, it shows its first part and a button for all of it. */
@Composable
fun PrintedOutput(layout: PrintedLayout, error: String?) {
    val limit = with(LocalDensity.current) { (LocalConfiguration.current.screenHeightDp * 0.8f).dp.roundToPx() }
    var height by remember(layout) { mutableIntStateOf(0) }
    var all by remember(layout) { mutableStateOf(false) }
    val tall = height > limit
    Box(Modifier.fillMaxWidth().clipToBounds()) {
        Layout(
            content = {
                Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height }.padding(bottom = 4.dp).testTag("printed"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    layout.blocks.forEach { PrintedBlockView(it) }
                    MessagesView(layout.messages, open = error != null)
                    error?.let { Text(it, style = Type.output, color = t.fg) }
                }
            },
        ) { measured, constraints ->
            val child = measured.first().measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            layout(child.width, if (all) child.height else minOf(child.height, limit)) { child.place(0, 0) }
        }
        if (tall && !all) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(48.dp).background(Brush.verticalGradient(listOf(t.raise.copy(alpha = 0f), t.raise))))
    }
    if (tall) TextBtn(if (all) "Show less" else "Show all of the output", { all = !all })
}

@Composable
private fun PrintedBlockView(block: PrintedBlock) {
    when (block) {
        is PrintedBlock.Heading -> Text(block.text, Modifier.padding(top = 4.dp), style = Type.sm.copy(fontWeight = FontWeight.Medium), color = t.fg)
        is PrintedBlock.Table -> PrintedTable(block)
        is PrintedBlock.Pairs -> Pairs(block.rows)
        is PrintedBlock.Passage -> Column {
            Text(block.label, style = Type.xs, color = t.muted)
            Text(block.text, style = Type.sm.copy(lineHeight = 22.sp), color = t.fg)
        }
        is PrintedBlock.Text -> Text(block.text, style = Type.sm.copy(lineHeight = 22.sp), color = t.fg)
        is PrintedBlock.Pre -> Text(block.text, Modifier.horizontalScroll(rememberScrollState()), style = Type.output, color = t.fg, softWrap = false)
    }
}

/** Names and values in two columns, so the values line up; a long name wraps before it takes half the width. */
@Composable
private fun Pairs(rows: List<Pair<String, String>>) {
    Layout({
        rows.forEach { (name, value) ->
            Text(name, style = Type.sm, color = t.muted)
            Text(value, style = Type.sm, color = t.fg)
        }
    }) { parts, limits ->
        val gap = 16.dp.roundToPx()
        val down = 4.dp.roundToPx()
        val free = Constraints(maxWidth = limits.maxWidth)
        val names = rows.indices.map { parts[it * 2].measure(if (limits.hasBoundedWidth) Constraints(maxWidth = limits.maxWidth * 45 / 100) else free) }
        val left = names.maxOfOrNull { it.width } ?: 0
        val values = rows.indices.map { i ->
            val x = if (rows[i].first.isEmpty()) 0 else left + gap
            x to parts[i * 2 + 1].measure(if (limits.hasBoundedWidth) Constraints(maxWidth = (limits.maxWidth - x).coerceAtLeast(0)) else free)
        }
        val heights = rows.indices.map { maxOf(names[it].height, values[it].second.height) }
        val wide = values.maxOfOrNull { (x, v) -> x + v.width } ?: 0
        layout(limits.constrainWidth(maxOf(left, wide)), limits.constrainHeight(heights.sum() + down * (rows.size - 1).coerceAtLeast(0))) {
            var y = 0
            rows.indices.forEach { i ->
                names[i].place(0, y)
                values[i].second.place(values[i].first, y)
                y += heights[i] + down
            }
        }
    }
}

/** Longer tables show their first and last rows; one tap opens the rest. */
private const val WHOLE = 14
private const val ENDS = 5

@Composable
private fun PrintedTable(table: PrintedBlock.Table) {
    var all by remember(table) { mutableStateOf(false) }
    val folded = !all && table.rows.size > WHOLE
    val scroll = rememberScrollState()
    val mono = TextStyle(fontFamily = Type.mono, fontSize = 12.sp, lineHeight = 16.sp)

    @Composable
    fun Rows(rows: List<List<String>>, header: Boolean) = Row {
        table.columns.indices.forEach { c ->
            val style = mono.copy(textAlign = if (table.numeric[c]) TextAlign.End else TextAlign.Start)
            Column(Modifier.width(IntrinsicSize.Max)) {
                val cell = Modifier.fillMaxWidth().padding(start = if (c == 0) 0.dp else 8.dp, end = 8.dp)
                if (header && table.columns.any { it.isNotEmpty() }) {
                    Text(table.columns[c], cell.padding(vertical = 6.dp), style = style, color = t.muted, maxLines = 1, softWrap = false)
                    Hairline()
                }
                rows.forEach { r ->
                    Text(r.getOrElse(c) { "" }, cell.padding(vertical = 4.dp), style = style, color = if (c < table.index) t.muted else t.fg, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    Hairline()
                }
            }
        }
    }
    // One set of columns for every row shown, so the folded table's two ends line up.
    val shown = if (folded) table.rows.take(ENDS) + listOf(table.columns.map { "…" }) + table.rows.takeLast(ENDS) else table.rows
    Column {
        Box(Modifier.fillMaxWidth()) {
            Row(Modifier.horizontalScroll(scroll)) { Rows(shown, header = true) }
            if (scroll.value < scroll.maxValue) {
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                    Box(Modifier.width(24.dp).fillMaxHeight().background(Brush.horizontalGradient(listOf(t.raise.copy(alpha = 0f), t.raise))))
                }
            }
        }
        if (folded) TextBtn("Show ${table.rows.size - 2 * ENDS} more rows", { all = true }, style = Type.xs)
    }
}

/** What a run wrote besides its results: Pervestiga's own lines, then libraries' messages, folded. */
@Composable
private fun MessagesView(messages: RunMessages, open: Boolean) {
    if (messages.ours.isEmpty() && messages.others.isEmpty()) return
    var shown by remember(messages) { mutableStateOf(open) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        messages.ours.forEach { Text(it, style = Type.xs, color = t.muted) }
        if (messages.others.isEmpty()) return@Column
        TextBtn(if (messages.others.size == 1) "1 message from the libraries" else "${messages.others.size} messages from the libraries", { shown = !shown }, style = Type.xs)
        if (shown) messages.others.forEach { (text, times) ->
            Text(if (times > 1) "$text ×$times" else text, style = TextStyle(fontFamily = Type.mono, fontSize = 12.sp, lineHeight = 17.sp), color = t.muted)
        }
    }
}
