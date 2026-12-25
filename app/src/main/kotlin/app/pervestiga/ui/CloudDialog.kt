package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pervestiga.core.PLACE_GPUS
import app.pervestiga.core.PLACE_MINUTES
import app.pervestiga.core.PlaceKind
import app.pervestiga.core.RunPlan
import app.pervestiga.core.readPlace
import app.pervestiga.core.writePlace
import app.pervestiga.data.Accounts
import app.pervestiga.data.WebApi
import app.pervestiga.run.CloudQuestions
import kotlinx.coroutines.CancellationException

/** Asked before a cell runs in the cloud, as in the Windows app. Anything but "Run in cloud" is a no. */
@Composable
fun CloudDialog() {
    val q = CloudQuestions.current ?: return
    key(q) { CloudQuestion(q.language, q.code, q.why, { l, c -> WebApi.runPlan(l, c) }) { CloudQuestions.answer(q, it) } }
}

/** [onDone]: the code to run, with what was chosen at its top; null for no. */
@Composable
fun CloudQuestion(language: String, code: String, why: String?, planOf: suspend (String, String) -> RunPlan, onDone: (String?) -> Unit) {
    val was = remember { readPlace(language, code) }
    var place by remember { mutableStateOf(was) }
    val next = if (place == was) code else writePlace(language, code, place)
    var plan by remember { mutableStateOf<RunPlan?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf(CloudQuestions.on) }
    LaunchedEffect(next) {
        plan = null; problem = null
        try { plan = planOf(language, next) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "load") }
    }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        containerColor = t.bg,
        shape = Cut2xl,
        title = { Text("Run this cell in the cloud?", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                if (why != null) Text(why, Modifier.padding(bottom = 6.dp), style = Type.sm, color = t.fg)
                if (language == "python") {
                    Label("Machine")
                    val picks = listOf(PlaceKind.Auto to null, PlaceKind.Server to null) + (PLACE_GPUS.map { it.id } + listOfNotNull(was.gpu)).distinct().map { PlaceKind.Gpu to it }
                    Chips(picks, place.kind to place.gpu, { (kind, gpu) -> when (kind) { PlaceKind.Auto -> "Automatic"; PlaceKind.Server -> "No GPU"; else -> gpu.orEmpty() } }) { (kind, gpu) -> place = place.copy(kind = kind, gpu = gpu) }
                }
                Label("Time limit")
                Chips((PLACE_MINUTES + (place.minutes ?: 60)).distinct().sorted(), place.minutes ?: 60, { if (it % 60 != 0) "$it min" else if (it == 60) "1 hour" else "${it / 60} hours" }) { place = place.copy(minutes = it) }
                // Its room is there from the start: nothing moves when the answer comes.
                Column(Modifier.padding(top = 16.dp).heightIn(min = 88.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val p = plan
                    val no = problem
                    if (no != null) Text(no, style = Type.sm, color = t.fail)
                    else if (p == null) Working("Checking")
                    else {
                        Text(p.machine, style = Type.sm.copy(fontWeight = FontWeight.Medium), color = t.fg)
                        if (p.why.isNotEmpty()) Text(p.why, style = Type.xs, color = t.muted, maxLines = 2)
                        Text(p.cost, style = Type.xs, color = if (p.ok) t.muted else t.fail)
                    }
                }
                Text("The cell’s code is sent to Pervestiga. It can’t open the files in this note’s folder.", Modifier.padding(top = 4.dp), style = Type.xs, color = t.muted)
                Tick("Don’t ask again", !ask, Modifier.padding(top = 6.dp)) { off -> ask = !off }
            }
        },
        confirmButton = { TextBtn("Run in cloud", { CloudQuestions.on = ask; onDone(next) }, strong = true, enabled = plan?.ok != false) },
        dismissButton = { TextBtn("Cancel", { onDone(null) }) },
    )
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(top = 10.dp, bottom = 6.dp), style = Type.xs, color = t.muted)
