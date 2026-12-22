package app.pervestiga.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pervestiga.core.codeHash
import app.pervestiga.data.Accounts
import app.pervestiga.data.RanCode
import app.pervestiga.data.RunCode

/**
 * "Code that ran" (the web's ran-code.tsx): every different code a cell ran, what putting one back
 * would change, and Put it back. Opened from the cell's menu, or from a run in Runs (that run's code first).
 */
@Composable
fun RanCodeDialog(cellId: String, label: String, current: String, hash: String? = null, onPutBack: (String) -> Unit, onClose: () -> Unit) {
    var list by remember { mutableStateOf<List<RanCode>?>(null) }
    var picked by remember { mutableStateOf(hash) }
    var code by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val nowHash = remember(current) { codeHash(current) }
    LaunchedEffect(cellId, attempt) {
        runCatching { RunCode.list(cellId) }
            // The newest that isn't what the cell holds now: the one a person comes here for.
            .onSuccess { l -> list = l; if (picked == null) picked = (l.firstOrNull { it.hash != nowHash } ?: l.firstOrNull())?.hash }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = Accounts.message(it, "load") }
    }
    LaunchedEffect(cellId, picked, attempt) {
        val p = picked ?: return@LaunchedEffect
        runCatching { RunCode.read(cellId, p) }.onSuccess { code = p to it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; error = Accounts.message(it, "load") }
    }
    val shown = code?.takeIf { it.first == picked }
    val same = picked == nowHash
    val back = shown?.second?.takeIf { !same }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = t.bg,
        title = { Text("Code that ran", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Muted("$label. Each code it ran is kept, exactly as it ran.")
                val l = list
                when {
                    error != null -> ErrorLine(error, actions = listOf(NoticeAction("Try again") { error = null; attempt++ }))
                    l == null -> Muted("Loading…")
                    l.isEmpty() -> Text("Nothing yet. The code of its next run is kept here.", Modifier.padding(top = 12.dp), style = Type.sm, color = t.muted)
                    else -> {
                        Row(Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (r in l) {
                                val on = r.hash == picked
                                Column(Modifier.border(1.dp, if (on) t.fg else t.line, RoundedCornerShape(8.dp)).clickable { picked = r.hash }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text("${runDay(r.lastRanAt)} ${runClock(r.lastRanAt)}", style = Type.sm, color = if (on) t.fg else t.muted)
                                    Text(if (r.hash == nowHash) "In the cell now" else if (r.runs == 1) "1 run" else "${r.runs} runs", style = Type.xs, color = t.faint)
                                }
                            }
                        }
                        val text = shown?.second
                        when {
                            shown == null -> Muted("Loading…")
                            text == null -> Text("The code of this run wasn’t kept: it ran before Pervestiga kept them.", Modifier.padding(top = 12.dp), style = Type.sm, color = t.muted)
                            same -> Text(text, Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()), style = Type.output, color = t.fg)
                            else -> {
                                Text("What putting it back changes in the cell:", Modifier.padding(top = 12.dp), style = Type.xs, color = t.muted)
                                DiffLines(current, text)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { if (back != null) TextBtn("Put this code back", { onPutBack(back); onClose() }, strong = true) },
        dismissButton = { TextBtn("Close", onClose) },
    )
}
