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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.NoteIndexItem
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
            val shape = RoundedCornerShape(6.dp)
            for (m in metrics.take(6)) {
                val on = m == metric
                Text(
                    m, style = Type.output.copy(fontSize = Type.xs.fontSize, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) t.fg else t.muted,
                    modifier = Modifier.then(if (on) Modifier.background(t.tint, shape).border(1.dp, t.line, shape) else Modifier).clickable { picked = m }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
        if (tree.size > 1) tree.forEachIndexed { i, (n, depth) ->
            if (i > 0) Hairline()
            val from = n.derivedFrom
            val said = f?.let { changeOf(it.bodies[n.id].orEmpty()) }.orEmpty()
            val code = if (f != null && from != null && from in f.bodies) codeChange(f.cells[from].orEmpty(), f.cells[n.id].orEmpty()) else ""
            val score = if (f != null && metric != null) scoreOf(n.id, f.runs, metric) else null
            val before = if (f != null && metric != null && from != null) scoreOf(from, f.runs, metric) else null
            val by = if (score != null && before != null) score - before else null
            val up = metric?.let { higherIsBetter(it) }
            val here = n.id == noteId
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (here) Modifier else Modifier.plainClick { onOpen(n.id) })
                    .padding(start = (minOf(depth, 6) * 16).dp).padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (depth > 0) Text("└", Modifier.padding(end = 8.dp), style = Type.output, color = t.faint)
                Column(Modifier.weight(1f)) {
                    Text(displayTitle(n.title), style = Type.body.copy(fontWeight = if (here) FontWeight.Medium else FontWeight.Normal), color = if (n.title.isBlank()) t.muted else t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val words = if (depth == 0 && said.isEmpty()) (if (f != null) "The first version" else "") else listOf(said, code).filter { it.isNotEmpty() }.joinToString(" · ")
                    if (words.isNotEmpty()) Text(words, style = Type.xs, color = t.muted)
                }
                if (score != null) Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) {
                    Text(formatLogged(JsonPrimitive(score)), style = Type.output, color = t.fg)
                    if (by != null) Text(
                        if (by == 0.0) "same" else (if (by > 0) "+" else "−") + formatLogged(JsonPrimitive(kotlin.math.abs(by))),
                        style = Type.output.copy(fontSize = Type.xs.fontSize),
                        color = if (by == 0.0 || up == null) t.faint else if ((by > 0) == up) t.ok else t.fail,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().then(if (tree.size > 1) Modifier.topLine(t.line) else Modifier)) { TextBtn("New attempt", { asking = true }) }
    }
    if (asking) NewAttemptDialog(onStart) { asking = false }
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
