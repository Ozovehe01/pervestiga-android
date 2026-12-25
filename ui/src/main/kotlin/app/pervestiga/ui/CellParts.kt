package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.Cell
import app.pervestiga.core.Chunk
import app.pervestiga.core.DiffKind
import app.pervestiga.core.Logged
import app.pervestiga.core.RunResult
import app.pervestiga.core.Stream
import app.pervestiga.core.diffHunks
import app.pervestiga.core.formatLogged
import app.pervestiga.core.languageConfig
import app.pervestiga.core.lineDiff
import app.pervestiga.core.outputText
import app.pervestiga.core.runSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val headerMono = TextStyle(fontFamily = Type.mono, fontSize = 12.sp)
/** What is said beside code (its place, its language, how long it took): the interface's letters, figures of one width. The code's typeface is for code and file names. */
internal val beside = Type.xs.copy(fontFeatureSettings = "tnum")

/**
 * A code block's header row: file name and language on the left, actions (Run, Stop, ...) on the right.
 * As the web's cell-header.tsx.
 */
@Composable
fun CellHeader(/** Its place in the note, from 1: what the Assistant and the messages call it. */ number: Int, filename: String, language: @Composable () -> Unit, actions: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = tap()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.weight(1f).heightIn(min = tap()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Cell $number", style = beside, color = t.faint, maxLines = 1)
            if (filename.isNotEmpty()) Text(filename, Modifier.weight(1f, fill = false), style = headerMono, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            language()
        }
        actions?.invoke()
    }
}

/** The language as plain text in the header's type (read-only blocks). */
@Composable
fun LanguageLabel(language: String) = Text(languageConfig(language).label, style = beside, color = t.muted)

/**
 * What a run printed, under a code block. Once it has finished it is laid out to be read (tables, labelled
 * values, headings; library messages folded; ui/Printed.kt); "As printed" shows the plain text. Then the
 * error and the status line. Without `onClear` it is read-only.
 */
@Composable
fun RunOutput(
    chunks: List<Chunk>,
    status: String,
    running: Boolean,
    result: RunResult?,
    stale: Boolean = false,
    note: String? = null,
    onClear: (() -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val error = result?.error?.text
    val text = outputText(chunks, error)
    val maxH = (screenHeightDp() / 2).dp
    var asPrinted by remember { mutableStateOf(false) }
    // By what was printed, not by the list: a run that ends before the next frame fills the same one again.
    val printed = if (running) null else chunks.toList()
    val layout = remember(printed) { printed?.let(::printedLayout) }
    Column(Modifier.fillMaxWidth().topLine(t.line).padding(top = 8.dp)) {
        if (layout != null && !asPrinted) {
            if (chunks.isNotEmpty() || error != null) PrintedOutput(layout, error)
        } else if (chunks.isNotEmpty() || error != null) {
            Text(
                buildAnnotatedString {
                    chunks.forEach { c -> if (c.stream == Stream.Stderr) withStyle(SpanStyle(color = t.muted)) { append(c.text) } else append(c.text) }
                    error?.let { append(it) }
                },
                Modifier.heightIn(max = maxH).verticalScroll(rememberScrollState()), style = Type.output, color = t.fg,
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (running) Busy(size = 14.dp)
            Text(
                runSummary(result, running, status) + if (stale) " · Output from an earlier version" else "",
                Modifier.weight(1f), style = beside, color = t.faint,
            )
            if (layout?.differs == true) TextBtn(if (asPrinted) "Laid out" else "As printed", { asPrinted = !asPrinted }, style = Type.xs)
            if (!running && onClear != null) {
                Box {
                    Box(
                        Modifier.heightIn(min = tap(40.dp)).width(tap(36.dp)).plainClick { menuOpen = true }
                            .semantics { contentDescription = "Output options" },
                        contentAlignment = Alignment.Center,
                    ) { BjIcon(Icons.More, tint = t.muted, size = 16.dp) }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = t.bg) {
                        if (text.isNotEmpty()) {
                            DropdownMenuItem(text = { Text(if (copied) "Copied" else "Copy output", style = Type.sm, color = t.fg) }, onClick = {
                                menuOpen = false
                                clipboard.setText(AnnotatedString(text)); copied = true
                                scope.launch { delay(1500); copied = false }
                            })
                        }
                        if (onDownload != null) {
                            DropdownMenuItem(text = { Text("Download run (zip)", style = Type.sm, color = t.fg) }, onClick = { menuOpen = false; onDownload() })
                        }
                        DropdownMenuItem(text = { Text("Clear output", style = Type.sm, color = t.fg) }, onClick = { menuOpen = false; onClear() })
                    }
                }
            }
        }
        note?.let { Notice(it, Modifier.padding(bottom = 6.dp)) }
    }
}

/** The lines that differ between two codes, each with one line around it. */
@Composable
fun DiffLines(before: String, after: String) {
    val hunks = remember(before, after) { diffHunks(lineDiff(before, after)) }
    val mono = TextStyle(fontFamily = Type.mono, fontSize = 12.5.sp, lineHeight = 20.sp)
    Column(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
        hunks.forEach { h ->
            if (h == null) Text("⋯", style = mono, color = t.faint)
            else Row(Modifier.then(if (h.kind == DiffKind.Add) Modifier.background(t.tint) else Modifier)) {
                Text("${h.line}", Modifier.width(36.dp).padding(end = 8.dp), style = mono.copy(textAlign = androidx.compose.ui.text.style.TextAlign.End), color = t.faint)
                Text(when (h.kind) { DiffKind.Same -> " "; DiffKind.Del -> "−"; DiffKind.Add -> "+" }, Modifier.width(16.dp), style = mono, color = t.faint)
                Text(
                    h.text.ifEmpty { " " },
                    style = if (h.kind == DiffKind.Del) mono.copy(textDecoration = TextDecoration.LineThrough) else mono,
                    color = when (h.kind) { DiffKind.Add -> t.fg; DiffKind.Del -> t.muted; DiffKind.Same -> t.faint },
                )
            }
        }
    }
}

/** What a run logged with log(), under its output. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoggedValues(logged: Logged) {
    if (logged.isEmpty()) return
    Column(Modifier.padding(top = 12.dp)) {
        Eyebrow("Logged")
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((k, v) in logged) {
                Row {
                    Text(k, style = Type.output, color = t.muted)
                    Spacer(Modifier.width(6.dp))
                    Text(formatLogged(v), style = Type.output, color = t.fg)
                }
            }
        }
    }
}
