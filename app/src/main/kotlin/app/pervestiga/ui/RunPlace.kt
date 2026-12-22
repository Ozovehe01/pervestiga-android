package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pervestiga.core.PLACE_GPUS
import app.pervestiga.core.PLACE_MINUTES
import app.pervestiga.core.Place
import app.pervestiga.core.PlaceKind
import app.pervestiga.core.RunPlan
import app.pervestiga.core.readPlace
import app.pervestiga.core.writePlace
import app.pervestiga.data.Accounts
import app.pervestiga.data.WebApi

/**
 * "Where it runs" (the web's run-place.tsx): automatic, the server, or one of its GPUs, and the longest the
 * run may take; with what the server would give this code and what it costs, before anything runs.
 * The choice is written at the top of the cell.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RunPlaceDialog(language: String, code: String, onDevice: Boolean, onChange: (String) -> Unit, onClose: () -> Unit) {
    val was = remember { readPlace(language, code) }
    var place by remember { mutableStateOf(was) }
    val next = if (place == was) code else writePlace(language, code, place)
    var plan by remember { mutableStateOf<RunPlan?>(null) }
    var planError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(next) {
        plan = null; planError = null
        if (next.isBlank()) return@LaunchedEffect
        try { plan = WebApi.runPlan(language, next) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            planError = Accounts.message(e, "load")
        }
    }
    val gpus = language == "python"
    val choices = buildList {
        add(Triple(PlaceKind.Auto, "Automatic", if (onDevice) "On this phone when it can, which is free and starts at once. On the server when the code needs more." else "On the server, with a GPU when the code needs one."))
        if (onDevice || gpus) add(Triple(PlaceKind.Server, "Server", "More memory, and it keeps going when you close the app. Free."))
        if (gpus) add(Triple(PlaceKind.Gpu, "Server with a GPU", "For training neural networks and running large models."))
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = t.bg,
        title = { Text("Where it runs", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((kind, label, text) in choices) {
                    val on = place.kind == kind
                    Column(
                        Modifier.fillMaxWidth().border(1.dp, if (on) t.fg else t.line, RoundedCornerShape(8.dp))
                            .selectable(on, role = Role.RadioButton) { place = place.copy(kind = kind, gpu = if (kind == PlaceKind.Gpu) place.gpu ?: PLACE_GPUS[0].id else null) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(label, style = Type.sm.copy(fontWeight = FontWeight.Medium), color = t.fg)
                        Text(text, style = Type.xs, color = t.muted)
                    }
                }
                if (place.kind == PlaceKind.Gpu) {
                    Chips((PLACE_GPUS.map { it.id } + listOfNotNull(place.gpu)).distinct(), place.gpu, { it.orEmpty() }) { place = place.copy(gpu = it) }
                    PLACE_GPUS.firstOrNull { it.id == place.gpu }?.let { Text("${it.label}. ${it.use}.", style = Type.xs, color = t.muted) }
                }
                Text("Longest it may run on the server", Modifier.padding(top = 4.dp), style = Type.xs, color = t.muted)
                val minutes = place.minutes ?: 60
                Chips((PLACE_MINUTES + minutes).distinct().sorted(), minutes, { if (it % 60 != 0) "$it min" else "${it / 60} h" }) { place = place.copy(minutes = it) }
                if (code.isNotBlank()) Column(Modifier.fillMaxWidth().background(t.tint, RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                    val p = plan
                    if (p == null) Text(planError ?: "Checking what this run would use…", style = Type.xs, color = t.muted)
                    else {
                        Text(if (place.kind == PlaceKind.Auto && onDevice) "If it goes to the server: ${p.machine}" else p.machine, style = Type.xs.copy(fontWeight = FontWeight.Medium), color = t.fg)
                        if (p.why.isNotEmpty()) Text(p.why, style = Type.xs, color = t.muted)
                        Text(p.time, style = Type.xs, color = t.muted)
                        Text(p.cost, style = Type.xs, color = if (p.ok) t.muted else t.fail)
                    }
                }
            }
        },
        confirmButton = { TextBtn("Done", { if (next != code) onChange(next); onClose() }, strong = true) },
        dismissButton = { TextBtn("Cancel", onClose) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<T>, value: T, label: (T) -> String, onPick: (T) -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (o in options) {
            val on = o == value
            Text(
                label(o), style = Type.xs.copy(fontWeight = if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) t.fg else t.muted,
                modifier = Modifier.then(if (on) Modifier.background(t.tint, shape) else Modifier).border(1.dp, if (on) t.fg else t.line, shape)
                    .selectable(on, role = Role.RadioButton) { onPick(o) }.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}
