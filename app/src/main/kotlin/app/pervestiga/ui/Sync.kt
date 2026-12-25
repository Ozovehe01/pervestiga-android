package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.onPhone
import app.pervestiga.core.waits
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.data.Offline
import app.pervestiga.data.SignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Pervestiga cloud, in the same words as the app for the computer: a note is on this phone alone until its
// owner saves it there too, in their own projects.

/** Whether the note is in the account too, and how that goes: always said, in the line that says where the note is. */
@Composable
internal fun SyncLine(noteId: String, online: Boolean) {
    val copy by Offline.data.collectAsState()
    val signedIn = LocalSignedIn.current
    var asking by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }
    if (copy.onPhone(noteId)) TextBtn("Save to cloud", { SignIn.with(SignIn.STORE) { asking = true } }, style = Type.xs)
    else Box {
        val said = when {
            !signedIn -> "Sign in to save to cloud"
            !copy.waits(noteId) -> "In cloud"
            online -> "Saving to cloud…"
            else -> "Saves when online"
        }
        TextBtn(said, { open = true }, style = Type.xs)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = t.bg) {
            if (!signedIn) DropdownMenuItem(text = { Text("Sign in", style = Type.sm, color = t.fg) }, onClick = { open = false; SignIn.with(SignIn.BACK) })
            DropdownMenuItem(text = { Text("Stop saving to cloud", style = Type.sm, color = t.fg) }, onClick = { open = false; stopping = true })
        }
    }
    if (asking) ConfirmDialog(
        "Its text, cells and results go there. The files in its data folder stay on this phone.",
        "Save to Pervestiga cloud?", "Save",
    ) { asking = false; if (it) Backend.scope.launch { Backend.syncNote(noteId) } }
    if (stopping) UnsyncDialog(noteId) { stopping = false }
}

/** Why the note couldn't join the account, until it is read. */
@Composable
internal fun SyncRefused(noteId: String) {
    val refused by Offline.refused.collectAsState()
    refused[noteId]?.let { Notice(it, Modifier.padding(top = 12.dp), onDismiss = { Offline.heard(noteId) }) }
}

@Composable
private fun UnsyncDialog(noteId: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var delete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() }, containerColor = t.bg, shape = Cut2xl,
        title = { Text("Stop saving to cloud?", style = Type.xl, color = t.fg) },
        text = {
            Column {
                Text("The note stays on this phone. Your other devices no longer get its changes.", style = Type.sm, color = t.muted)
                Tick("Delete it from the cloud", delete, Modifier.padding(top = 8.dp), enabled = !busy) { delete = it }
                Text("Ends its shared link too.", Modifier.padding(start = 28.dp), style = Type.xs, color = t.muted)
                problem?.let { Text(it, Modifier.padding(top = 10.dp), style = Type.sm, color = t.fail) }
            }
        },
        confirmButton = {
            TextBtn(if (busy) "Stopping…" else "Stop", {
                busy = true; problem = null
                scope.launch {
                    try { Backend.unsyncNote(noteId, delete); onClose() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "load"); busy = false }
                }
            }, strong = true, enabled = !busy)
        },
        dismissButton = { TextBtn("Cancel", onClose, enabled = !busy) },
    )
}

/** Settings: every note or only the chosen ones, and the notes that are in the cloud but not here, by project. */
@Composable
internal fun CloudRow() {
    val scope = rememberCoroutineScope()
    val copy by Offline.data.collectAsState()
    var there by remember { mutableStateOf<List<Backend.There>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var coming by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(copy.apart) {
        if (copy.apart.isEmpty()) { there = emptyList(); return@LaunchedEffect }
        try { there = Backend.there() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "load") }
    }
    fun bring(notes: List<Backend.There>) = scope.launch {
        problem = null
        val asked = notes.map { it.id }.filter { it !in coming }
        coming = coming + asked
        for (id in asked) {
            try { Backend.bring(id); there = there?.filter { it.id != id } } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "load") }
            coming = coming - id
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Tick("Save all projects and notes", copy.all) { on -> Backend.scope.launch { Backend.syncAll(on) } }
        val list = there.orEmpty()
        if (list.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 40.dp).bottomLine(t.line), verticalAlignment = Alignment.CenterVertically) {
                Text("Only in the cloud", Modifier.weight(1f), style = Type.xs, color = t.muted)
                if (list.size > 1) TextBtn("Download all", { bring(list) }, style = Type.xs)
            }
            list.forEach { n ->
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(n.title, Modifier.weight(1f), style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    n.project?.let { Text(it, Modifier.widthIn(max = 120.dp), style = Type.xs, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (n.id in coming) Busy(size = 14.dp) else TextBtn("Download", { bring(listOf(n)) }, style = Type.xs)
                }
            }
        }
        problem?.let { Text(it, Modifier.padding(vertical = 6.dp), style = Type.xs, color = t.fail) }
    }
}

/** A choice that is on or off. */
@Composable
fun Tick(text: String, on: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(
    modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(on, enabled = enabled, interactionSource = null, indication = null, role = Role.Checkbox, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    Box(Modifier.size(18.dp).background(if (on) t.fg else t.bg, CutSm).border(1.dp, if (on) t.fg else t.faint, CutSm), contentAlignment = Alignment.Center) { if (on) BjIcon(Icons.Check, tint = t.bg, size = 13.dp) }
    Text(text, style = Type.body, color = t.fg)
}
