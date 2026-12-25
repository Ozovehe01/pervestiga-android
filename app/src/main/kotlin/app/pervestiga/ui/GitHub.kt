package app.pervestiga.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.GitHubRepo
import app.pervestiga.core.GitHubStatus
import app.pervestiga.core.Machine
import app.pervestiga.core.Machines
import app.pervestiga.core.commandShown
import app.pervestiga.core.openCommand
import app.pervestiga.core.plainOutput
import app.pervestiga.core.repoName
import app.pervestiga.core.repoSlug
import app.pervestiga.core.saveCommand
import app.pervestiga.data.Accounts
import app.pervestiga.data.Connections
import app.pervestiga.data.GitHub
import app.pervestiga.data.PhoneStore
import app.pervestiga.data.WorkPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// GitHub in the workspace, without git's words (the web's components/notes/github.tsx): connect, save this
// folder, open a repository. The work is a command in the note's terminal, so it is seen there and the
// Assistant can go on from it.

/** The note's machines, for a save the Assistant asked for in its answer. */
val LocalMachines = staticCompositionLocalOf<() -> Machines?> { { null } }

/** Connecting: GitHub's own page asks the user to let Pervestiga read and write their repositories, and they type the code shown here. */
@Composable
internal fun ConnectGitHub() {
    val uri = LocalUriHandler.current
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val asking by GitHub.asking.collectAsState()
    val message by Connections.message.collectAsState()
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(message) { message?.let { if (it != "GitHub connected.") { problem = it; Connections.consumeMessage() } } }
    fun go(code: String) { clip.setText(androidx.compose.ui.text.AnnotatedString(code)); uri.openUri(app.pervestiga.core.GITHUB_DEVICE) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val now = asking
        val code = now?.code
        if (now == null) {
            if (GitHub.canAsk) FilledBtn("Connect GitHub", { problem = null; GitHub.connect() }, small = true)
            else Muted("Connecting GitHub needs a 64-bit phone.")
        } else if (code == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Busy()
            Text(now.said.ifEmpty { "Asking GitHub…" }, Modifier.weight(1f), style = Type.sm, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextBtn("Cancel", { GitHub.cancel() })
        } else {
            Muted("Enter this code on GitHub, then tap Authorize. GitHub’s page names its own program, GitHub CLI.")
            Text(code, style = Type.code.copy(fontSize = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp)), color = t.fg)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FilledBtn("Copy and open GitHub", { go(code) }, small = true)
                TextBtn("Cancel", { GitHub.cancel() })
            }
        }
        problem?.let { Notice(it, onDismiss = { problem = null }) }
    }
}

/** Something needed GitHub and it isn't connected: said wherever the user is in the app, with the way to connect it. */
@Composable
fun GitHubNeeded() {
    val need = GitHub.needed.collectAsState().value ?: return
    val connected = rememberGitHub().status?.connected == true
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { GitHub.answered(connected) }, containerColor = t.bg, shape = Cut2xl,
        title = { Text(if (connected) "GitHub is connected" else "Connect GitHub to continue", style = Type.xl, color = t.fg) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    if (connected) "Run the command again to finish."
                    else if (need.repo.isEmpty()) "GitHub isn’t connected yet. Connect it to use it here."
                    else if (need.writes) "GitHub isn’t connected yet. Connect it to save to ${need.repo}."
                    else "${need.repo} is private or doesn’t exist, and GitHub isn’t connected yet. Connect it to open your repositories.",
                    style = Type.sm, color = t.muted,
                )
                if (!connected) ConnectGitHub()
            }
        },
        confirmButton = { TextBtn(if (connected) "Done" else "Not now", { GitHub.answered(connected) }, strong = connected) },
    )
}

/** Runs a command to its end: whether it worked, and the last thing it printed. */
private suspend fun toEnd(m: Machine, command: String, onLine: (String) -> Unit): Pair<Boolean, String> {
    var r = m.run(command, 5.0)
    val out = StringBuilder(r.text)
    fun last() = plainOutput(out.toString()).trim().substringAfterLast('\n').trim()
    while (r.done == null) {
        onLine(last())
        r = m.poll(r.job, r.at, 5.0)
        out.append(r.text)
    }
    return (r.done?.exit == 0) to last()
}

/** The connection, read once and again when it changes. */
@Composable
private fun rememberGitHub(): Hub {
    val version by Connections.version.collectAsState()
    val hub = remember { Hub() }
    LaunchedEffect(version) { try { hub.status = GitHub.status() } catch (e: CancellationException) { throw e } catch (e: Exception) { hub.problem = Accounts.message(e, "load") } }
    return hub
}

internal class Hub {
    var status by mutableStateOf<GitHubStatus?>(null)
    var problem by mutableStateOf<String?>(null)
}

/** One folder to one repository. [folder] "" is the note's own; [phone]: on this phone's Linux. */
@Composable
internal fun SaveToGitHub(hub: Hub, machine: Machine, phone: Boolean, folder: String, asked: String, message: String, onDone: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val status = hub.status
    var problem by hub::problem
    var repo by remember(asked) { mutableStateOf(asked) }
    var private by remember { mutableStateOf(true) }
    var doing by remember { mutableStateOf<String?>(null) }
    var saved by remember(folder) { mutableStateOf<GitHubRepo?>(null) }
    saved?.let { r ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Ended(true)
            Text("Saved to", style = Type.sm, color = t.muted)
            TextBtn(r.repo, { uri.openUri(r.url) }, underline = true)
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (status == null) { if (problem == null) Busy() }
        else if (!status.connected) { Muted("GitHub isn’t connected yet. Connect it to save here."); ConnectGitHub() }
        else {
            val name = repoName(repo) ?: repoName("${status.login}/${repoSlug(repo)}")
            val known = name != null && name.lowercase() in status.repos
            Text("Repository", style = Type.sm, color = t.muted)
            UnderlineField(repo, { repo = it }, "my-project", Modifier.fillMaxWidth())
            if (!known) Row(Modifier.plainClick { if (doing == null) private = !private }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(private, { private = it }, enabled = doing == null, colors = CheckboxDefaults.colors(checkedColor = t.fg, uncheckedColor = t.faint, checkmarkColor = t.bg))
                Muted("If it’s new, only I can see it")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledBtn("Save to GitHub", {
                    if (name != null) {
                        problem = null; doing = "Asking GitHub…"
                        scope.launch {
                            try {
                                val r = GitHub.save(name, private)
                                doing = "Saving…"
                                // The connected folders are seen inside the note's own, and aren't part of it.
                                val skip = if (phone && folder.isEmpty()) PhoneStore.folders().map { it.name } else emptyList()
                                val (ok, last) = toEnd(machine, saveCommand(folder, r.repo, message, install = phone, skip = skip)) { doing = it.ifEmpty { "Saving…" } }
                                if (ok) saved = r else problem = last.ifEmpty { "It wasn’t saved. Try again." }
                                onDone()
                            } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e) } finally { doing = null }
                        }
                    }
                }, enabled = doing == null && repo.isNotBlank(), small = true, loading = doing != null)
                Text(doing ?: name.orEmpty(), Modifier.weight(1f), style = Type.sm, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!known && doing == null) Text("The Assistant can save there from then on.", style = Type.xs, color = t.faint)
        }
        problem?.let { Notice(it, onDismiss = { problem = null }); if ("Choose repositories" in it) ChooseRepositories(status?.choose) }
    }
}

/** GitHub's own page, to add or take away repositories Pervestiga may open. */
@Composable
private fun ChooseRepositories(page: String?) {
    val uri = LocalUriHandler.current
    if (page != null) TextBtn("Choose repositories on GitHub", { uri.openUri(page) }, underline = true)
}

/** The user's repositories, to work on one here. */
@Composable
private fun OpenRepository(machine: Machine, phone: Boolean, choose: String?, onOpened: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var repos by remember { mutableStateOf<List<String>?>(null) }
    var q by remember { mutableStateOf("") }
    var doing by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    // Read again on coming back from picking them on GitHub.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        val read = scope.launch { repos = try { GitHub.recent() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "load"); repos.orEmpty() } }
        onPauseOrDispose { read.cancel() }
    }
    fun open(repo: String) {
        doing = repo; problem = null
        scope.launch {
            try {
                val (ok, last) = toEnd(machine, openCommand(repo, install = phone)) {}
                if (ok) onOpened(repo) else problem = last.ifEmpty { "It wasn’t opened. Try again." }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e) } finally { doing = null }
        }
    }
    Column {
        UnderlineField(q, { q = it }, "Find one, or paste a link", Modifier.fillMaxWidth())
        if (repos == null) Busy(modifier = Modifier.padding(top = 12.dp))
        val shown = repos.orEmpty().filter { q.trim().lowercase() in it.lowercase() }.take(5)
        (listOfNotNull(repoName(q)?.takeIf { it !in shown }) + shown).forEach { r ->
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).bottomLine(t.line).plainClick { if (doing == null) open(r) }, verticalAlignment = Alignment.CenterVertically) {
                Text(r, Modifier.weight(1f), style = Type.code, color = if (doing == null || doing == r) t.fg else t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (doing == r) Busy(t.run, 14.dp)
            }
        }
        ChooseRepositories(choose)
        problem?.let { Notice(it, Modifier.padding(top = 8.dp), onDismiss = { problem = null }) }
    }
}

/** GitHub, above where commands or requests are typed. [cwd]: the folder the shell is in; [title]: the note's. */
@Composable
internal fun GitHubPart(machine: Machine, phone: Boolean, cwd: String, title: String, onDone: () -> Unit, onOpened: (String) -> Unit, onClose: () -> Unit) {
    var opening by remember { mutableStateOf(false) }
    val hub = rememberGitHub()
    var folders by remember { mutableStateOf<List<String>>(emptyList()) }
    val home = if (phone) "/work" else Regex("^/lab/work/[^/]+").find(cwd)?.value ?: cwd
    val here = cwd.trimEnd('/').removePrefix(home).trim('/')
    var folder by remember { mutableStateOf(if (here.isEmpty()) "" else cwd.trimEnd('/')) }
    LaunchedEffect(phone) {
        if (phone) folders = PhoneStore.folders().map { it.name }
        // The user's own folder is what they most likely mean; the note's holds only what was made in the terminal.
        if (here.isEmpty()) folders.firstOrNull()?.let { folder = "$home/$it" }
    }
    val choices = (listOf("" to "This note’s files") + folders.map { "$home/$it" to it } + listOfNotNull((cwd.trimEnd('/') to here.substringAfterLast('/')).takeIf { here.isNotEmpty() && here !in folders })).distinct()
    Column(Modifier.fillMaxWidth().topLine(t.line).padding(top = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (opening) "Open a repository here" else "Save to GitHub", Modifier.weight(1f), style = Type.sm, color = t.fg)
            if (hub.status?.connected == true) TextBtn(if (opening) "Save instead" else "Open a repository", { opening = !opening })
            TextBtn("Close", onClose)
        }
        if (opening) OpenRepository(machine, phone, hub.status?.choose, onOpened)
        else {
            if (choices.size > 1) Row(Modifier.horizontalScroll(rememberScrollState())) { Segmented(choices, folder, { folder = it }, name = { "Save $it" }) }
            key(folder) { SaveToGitHub(hub, machine, phone, folder, repoSlug(if (folder.isEmpty()) title else folder.substringAfterLast('/')), "Saved from Pervestiga", onDone) }
        }
    }
}

/** What the Assistant asked to save (save_to_github), in its answer. */
@Composable
internal fun AskedToSave(folder: String, repo: String, message: String, where: String) {
    val machines = LocalMachines.current
    val chosen by WorkPlace.current.collectAsState()
    val all = remember(chosen) { machines() }
    val place = where.ifEmpty { if (all?.cloud != null) Machines.CLOUD else Machines.PHONE }
    val machine = all?.at(place)
    if (machine == null) Muted("That machine isn’t used in this note now. Choose where the Assistant works in its menu.")
    else SaveToGitHub(rememberGitHub(), machine, place == Machines.PHONE, folder, repo, message)
}

/** Settings: GitHub for the whole app, connected or not, and the repositories the Assistant may save to. */
@Composable
internal fun GitHubRow(row: @Composable (status: String, action: @Composable () -> Unit, details: @Composable () -> Unit) -> Unit) {
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val message by Connections.message.collectAsState()
    val hub = rememberGitHub()
    LaunchedEffect(message, hub.status?.connected) { message?.takeIf { hub.status?.connected != false }?.let { said = it; Connections.consumeMessage() } }
    val status = hub.status
    LaunchedEffect(hub.problem) { hub.problem?.let { said = it; hub.problem = null } }
    fun act(done: String, work: suspend () -> GitHubStatus) {
        busy = true
        scope.launch { try { hub.status = work(); said = done } catch (e: CancellationException) { throw e } catch (e: Exception) { said = Accounts.message(e, "load") } finally { busy = false } }
    }
    row(
        if (status == null) (if (said == null) "…" else "Not reachable") else if (status.connected) "@${status.login}" else "Not connected",
        { if (status?.connected == true) TextBtn("Disconnect", { act("GitHub disconnected. What you saved there stays.") { GitHub.disconnect() } }, enabled = !busy) },
        {
            if (status?.connected == false) ConnectGitHub()
            if (status?.connected == true) ChooseRepositories(status.choose)
            status?.repos?.forEach { r ->
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(r, Modifier.weight(1f), style = Type.code, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextBtn("Stop saving here", { act("The Assistant can’t save to $r any more.") { GitHub.disallow(r) } }, enabled = !busy)
                }
            }
        },
    )
    said?.let { Text(it, Modifier.padding(vertical = 10.dp), style = Type.sm, color = t.fg) }
}
