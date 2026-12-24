package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.pervestiga.core.NoteIndexItem
import app.pervestiga.core.TreeLines
import app.pervestiga.core.treeLines
import app.pervestiga.core.changeOf
import app.pervestiga.core.codeChange
import app.pervestiga.core.displayTitle
import app.pervestiga.core.family
import app.pervestiga.core.formatLogged
import app.pervestiga.core.higherIsBetter
import app.pervestiga.core.metricsOf
import app.pervestiga.core.scoreOf
import app.pervestiga.data.Accounts
import app.pervestiga.data.AttemptFacts
import app.pervestiga.data.Attempts
import app.pervestiga.data.Experiments
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/**
 * Attempts (the web's attempt-tree.tsx): the experiment this note belongs to, as a tree. Each attempt is
 * one change to the note it came from; its row says which change, and its score against that note's.
 * New attempt asks for the one change first and writes it at the top of the copy.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AttemptTree(noteId: String, notes: List<NoteIndexItem>, onOpen: (String) -> Unit, onStart: suspend (String) -> Unit) {
    val tree = remember(noteId, notes) { family(noteId, notes).take(Attempts.SHOWN) }
    val ids = tree.map { it.note.id }
    var facts by remember(noteId) { mutableStateOf<AttemptFacts?>(null) }
    val runs by Experiments.runs(noteId).collectAsState() // a new run here moves its score
    // Offline the tree still shows; the changes and scores come with the connection.
    LaunchedEffect(ids, runs?.firstOrNull()?.id) { if (ids.size > 1) runCatching { Attempts.facts(ids) }.onSuccess { facts = it }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } }
    val f = facts
    val metrics = remember(f) { f?.let { metricsOf(it.runs) }.orEmpty() }
    var picked by remember(noteId) { mutableStateOf<String?>(null) }
    val metric = picked?.takeIf { it in metrics } ?: metrics.firstOrNull()
    var asking by remember { mutableStateOf(false) }

    Column(Modifier.padding(top = 40.dp)) {
        Text("Attempts", style = Type.xs, color = t.muted)
        if (tree.size > 1 && metrics.size > 1) FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val shape = CutMd
            for (m in metrics.take(6)) {
                val on = m == metric
                Text(
                    m, style = Type.output.copy(fontSize = Type.xs.fontSize, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) t.fg else t.muted,
                    modifier = Modifier.then(if (on) Modifier.background(t.tint, shape).border(1.dp, t.line, shape) else Modifier).clickable { picked = m }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
        if (tree.size > 1) {
            val lines = remember(tree) { treeLines(tree) }
            Column(Modifier.padding(top = 12.dp)) {
                tree.forEachIndexed { i, (n, depth) ->
                    val from = n.derivedFrom
                    val said = f?.let { changeOf(it.bodies[n.id].orEmpty()) }.orEmpty()
                    val code = if (f != null && from != null && from in f.bodies) codeChange(f.cells[from].orEmpty(), f.cells[n.id].orEmpty()) else ""
                    val score = if (f != null && metric != null) scoreOf(n.id, f.runs, metric) else null
                    val before = if (f != null && metric != null && from != null) scoreOf(from, f.runs, metric) else null
                    AttemptRow(
                        n, lines[i], depth, here = n.id == noteId,
                        said = if (depth == 0 && said.isEmpty()) (if (f != null) "The first version" else "") else listOf(said, code).filter { it.isNotEmpty() }.joinToString(" · "),
                        score = score, by = if (score != null && before != null) score - before else null, up = metric?.let { higherIsBetter(it) },
                    ) { onOpen(n.id) }
                }
            }
        }
        Box(Modifier.fillMaxWidth()) { TextBtn("New attempt", { asking = true }) }
    }
    if (asking) NewAttemptDialog(onStart) { asking = false }
}

/** One attempt: what was changed, and what it scored against the one it came from. Its dot says how it went. */
@Composable
internal fun AttemptRow(n: NoteIndexItem, lines: TreeLines, depth: Int, here: Boolean, said: String, score: Double?, /** Against the one it came from. */ by: Double?, /** Whether more is better, when that is known. */ up: Boolean?, onOpen: () -> Unit) {
    val better = if (by == null || by == 0.0 || up == null) null else (by > 0) == up
    val went = app.pervestiga.core.Outcome.of(n.outcome)
    Row(
        Modifier.fillMaxWidth().then(if (here) Modifier else Modifier.plainClick(onClick = onOpen))
            .semantics(mergeDescendants = true) { went?.let { stateDescription = it.label } }
            .treeLines(lines, depth, went)
            .padding(start = level(depth) + 18.dp).padding(vertical = 14.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(displayTitle(n.title), style = Type.body.copy(lineHeight = 24.sp, fontWeight = FontWeight.Medium), color = if (n.title.isBlank()) t.muted else t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (said.isNotEmpty()) Text(said, Modifier.padding(top = 2.dp), style = Type.sm.copy(fontSize = 13.sp, lineHeight = 18.sp), color = t.muted)
        }
        if (score != null) Column(horizontalAlignment = Alignment.End) {
            Text(formatLogged(JsonPrimitive(score)), style = Type.figure, color = if (better == false) t.muted else t.fg)
            if (by != null) Text(
                if (by == 0.0) "same" else (if (by > 0) "+" else "−") + formatLogged(JsonPrimitive(kotlin.math.abs(by))),
                Modifier.padding(top = 5.dp), style = Type.output.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = if (better == null) t.faint else if (better) t.ok else t.fail,
            )
        }
    }
}

/** Where a depth's dots stand. */
private fun level(depth: Int) = (minOf(depth, 6) * 22).dp + 5.dp

/** The row's dot, the line that joins it to the attempt it came from, and those that only go past. */
private fun Modifier.treeLines(lines: TreeLines, depth: Int, went: app.pervestiga.core.Outcome?): Modifier = composed {
    val line = t.faint
    val ground = t.bg
    val worked = when (went) { app.pervestiga.core.Outcome.Success -> true; app.pervestiga.core.Outcome.Failed -> false; else -> null }
    val color = when (worked) { true -> t.ok; false -> t.fail; null -> t.muted }
    drawBehind {
        val w = 1.5.dp.toPx()
        val r = 5.dp.toPx()
        val x = level(depth).toPx()
        val y = 22.dp.toPx() // the middle of the title's first line
        val cut = 6.dp.toPx()
        fun down(at: Float, from: Float, to: Float) = drawLine(line, Offset(at, from), Offset(at, to), w)
        for (l in lines.past) down(level(l).toPx(), 0f, size.height)
        lines.from?.let {
            val p = level(it).toPx()
            if (p == x) down(x, 0f, y - r)
            else drawPath(Path().apply { moveTo(p, 0f); lineTo(p, y - cut); lineTo(p + cut, y); lineTo(x - r, y) }, line, style = Stroke(w))
        }
        if (lines.starts) down(x, y + r, size.height)
        outcomeStud(worked, Offset(x, y), r, color, ground)
    }
}

@Composable
private fun NewAttemptDialog(onStart: suspend (String) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var change by remember { mutableStateOf("") }
    var starting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!starting) onClose() },
        containerColor = t.bg,
        title = { Text("New attempt", style = Type.xl, color = t.fg) },
        text = {
            Column {
                Text("A copy of this note where you change one thing, so the score tells you what that change did.", style = Type.sm, color = t.muted)
                Text("The one change you’ll try", Modifier.padding(top = 16.dp), style = Type.xs, color = t.muted)
                UnderlineField(change, { change = it.take(300) }, "Add dropout 0.3")
                ErrorLine(error)
            }
        },
        confirmButton = {
            TextBtn(if (starting) "Starting…" else "Start", {
                starting = true; error = null
                scope.launch {
                    try { onStart(change); onClose() } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        error = Accounts.message(e, "new_attempt"); starting = false
                    }
                }
            }, strong = true, enabled = !starting)
        },
        dismissButton = { TextBtn("Cancel", { if (!starting) onClose() }) },
    )
}
