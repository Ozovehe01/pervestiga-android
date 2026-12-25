package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.BuildConfig
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.data.Connections
import app.pervestiga.data.HfStatus
import app.pervestiga.data.Usage
import app.pervestiga.data.WebApi
import kotlinx.coroutines.launch

// As the web's components/account/settings.tsx: grouped like a platform settings page. Account
// (username, email), AI (the model: Sonnet or Haiku), Usage, Connections (Hugging Face: a row with its
// status and one action, the steps under "How it works"), Usage, On this phone (the notes
// folder, Android only), Appearance (theme), then one "How your keys are kept" link and Sign out.

@Composable
fun SettingsScreen(onHome: () -> Unit) {
    val username = LocalUsername.current
    val signedIn = LocalSignedIn.current
    var leaving by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    PageColumn(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(onHome = onHome, back = "All notes" to onHome)
        Text("Settings", Modifier.padding(top = 8.dp), style = Type.h1, color = t.fg)

        val deleted by Accounts.deletedNotice.collectAsState()
        if (deleted && !signedIn) Notice("Your account and everything in it were deleted. Notes that were only on this phone are still here.", Modifier.padding(top = 24.dp), onDismiss = { Accounts.clearDeletedNotice() }, error = false)

        if (!signedIn) Section("Account") {
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(app.pervestiga.data.SignIn.PLAIN + " " + app.pervestiga.data.SignIn.ANY, Modifier.weight(1f), style = Type.sm, color = t.muted)
                FilledBtn("Sign in", { app.pervestiga.data.SignIn.with(app.pervestiga.data.SignIn.ANY) }, small = true)
            }
        } else Section("Account") {
            // Who is signed in: an initial in a ring, the username, the email.
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(48.dp).background(t.bg, Stud).border(1.dp, t.line, Stud), contentAlignment = Alignment.Center) {
                    Text(username.take(1).uppercase(), style = Type.xl.copy(fontSize = 20.sp), color = t.fg)
                }
                Column(Modifier.weight(1f)) {
                    Text("@$username", style = Type.body.copy(fontSize = 17.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Backend.email(), style = Type.sm, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Section("Sync") { SyncAllRow() }
        if (signedIn) Section("AI") { ModelRow() }
        if (signedIn) Section("Connections") {
            GitHubRow { status, action, details ->
                ConnectionRow("GitHub", status, "Save a folder to your GitHub, or open a repository and work on it.", action) {
                    details()
                    Steps(
                        "Connect once. The key is kept encrypted on our server and never goes into the terminal.",
                        "The Assistant saves only to the repositories you say yes to. What you run in the terminal may save wherever your account may.",
                        "A save adds to what is on GitHub and never writes over it. Passwords and key files are left out.",
                    )
                }
            }
        }
        if (signedIn) Section("Usage") { UsageBlock() }
        if (signedIn) Section("Where the Assistant works") { WorkPlaceRow() }
        Section("On this phone") {
            NotesFolderRow()
        }
        Section("Appearance") {
            SettingRow("Theme") {
                Segmented(ThemeChoice.entries.map { it to it.label }, ThemePref.current.value, { ThemePref.set(context, it) })
            }
        }

        if (signedIn) Section("Danger zone") { DeleteAccountRow(username) }

        Row(Modifier.padding(top = 32.dp, bottom = 48.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            TextBtn("How your keys are kept", { uri.openUri("${BuildConfig.WEB_URL}/security") })
            if (signedIn) Box(
                Modifier.heightIn(min = 44.dp).border(1.dp, t.line, Stud).plainClick { leaving = true }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Sign out", style = Type.sm, color = t.fail) }
        }
    }
    if (leaving) ConfirmDialog("Synced notes leave this phone and come back when you sign in. Notes that are only on this phone stay.", "Sign out?", "Sign out") { ok ->
        leaving = false
        if (ok) Backend.scope.launch { runCatching { Accounts.signOut() } }
    }
}

/**
 * A labelled group of settings (the web's Section): a small mono heading, a line on what it is for,
 * then its rows on a raised card. The last row's rule is hidden under the card's edge.
 */
@Composable
private fun Section(title: String, hint: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.padding(top = 32.dp).fillMaxWidth()) {
        Eyebrow(title, Modifier.semantics { heading() })
        if (hint != null) Text(hint, Modifier.padding(top = 6.dp), style = Type.sm, color = t.muted)
        Column(
            Modifier.padding(top = 10.dp).fillMaxWidth().card().clipToBounds().padding(horizontal = 16.dp)
                .layout { m, c -> val p = m.measure(c); layout(p.width, (p.height - 1.dp.roundToPx()).coerceAtLeast(0)) { p.place(0, 0) } },
        ) { content() }
    }
}

@Composable
private fun SettingRow(label: String, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).bottomLine(t.line),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Text(label, style = Type.body, color = t.muted)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

/**
 * One connection as a settings row (the web's ConnectionRow): its name and status on the left, the one
 * action on the right, a line on what it's for, and the details under "How it works".
 */
@Composable
private fun ConnectionRow(name: String, status: String, description: String, action: @Composable () -> Unit, details: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().bottomLine(t.line).padding(vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, style = Type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = t.fg)
                Text(status, style = Type.sm, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            action()
        }
        Text(description, Modifier.padding(top = 8.dp), style = Type.sm, color = t.faint)
        TextBtn(if (open) "⌄ How it works" else "› How it works", { open = !open }, style = Type.sm)
        if (open) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { details() }
    }
}

@Composable
private fun Steps(vararg steps: String) {
    steps.forEachIndexed { i, s ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${i + 1}", style = Type.xs.copy(fontFamily = Type.mono), color = t.faint)
            Text(s, style = Type.sm, color = t.muted)
        }
    }
}

private fun day(iso: String): String = runCatching {
    java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.UK).format(java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()))
}.getOrDefault("")

/** Hugging Face: connect for gated and private models and datasets. Shown in Data → Sources (the web keeps it there too). */
@Composable
internal fun ConnectionsBlock() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val version by Connections.version.collectAsState()
    val message by Connections.message.collectAsState()
    var hf by remember { mutableStateOf<HfStatus?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var tokenInput by remember { mutableStateOf("") }
    LaunchedEffect(version) {
        hf = runCatching { WebApi.hfStatus() }.getOrNull()
        if (hf?.hfRemoved == true) note = app.pervestiga.data.HF_REMOVED
    }
    LaunchedEffect(message) { message?.let { note = it; Connections.consumeMessage() } }

    fun act(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { block() } catch (e: Exception) { note = Accounts.message(e, "load") } finally { busy = false }
        }
    }

    val hfNow = hf
    val hfOn = hfNow?.hf == true
    ConnectionRow(
        name = "Hugging Face",
        status = when {
            !hfOn -> "Not connected"
            hfNow.hfUser != null -> "Connected as @${hfNow.hfUser}"
            hfNow.hfBy == "token" -> "Connected with a token"
            else -> "Connected"
        },
        description = "For gated and private models and datasets in server runs (Llama, Gemma and others). Public ones need nothing.",
        action = {
            if (hfOn) TextBtn("Disconnect", { act { Connections.disconnect(Connections.Provider.Hf); note = "Hugging Face disconnected." } }, enabled = !busy)
            else FilledBtn("Connect", { act { Connections.start(context, Connections.Provider.Hf) } }, enabled = !busy, small = true)
        },
        details = {
            Steps(
                "Hugging Face opens in your browser. Sign in (free).",
                "Tap Allow. Pervestiga gets read-only access: it can’t change anything on your account.",
                "You come back here, connected. Server runs get it as HF_TOKEN.",
            )
            Text("For a gated model, also accept its terms once on its Hugging Face page.", style = Type.sm, color = t.muted)
            if (hfOn && hfNow.hfBy != "token") TextBtn("Manage on Hugging Face", { uri.openUri("https://huggingface.co/settings/connected-applications") }, underline = true)
            if (!hfOn) {
                Text("Or paste a Read token from huggingface.co → Settings → Access Tokens (starts with hf_):", Modifier.padding(top = 6.dp), style = Type.sm, color = t.muted)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UnderlineField(tokenInput, { tokenInput = it }, "hf_…", Modifier.weight(1f), password = true)
                    FilledBtn("Save", {
                        val tok = tokenInput.trim()
                        if (tok.isNotEmpty()) act {
                            WebApi.saveHfToken(tok)
                            tokenInput = ""
                            hf = WebApi.hfStatus()
                            note = "Hugging Face token saved."
                        }
                    }, enabled = !busy && tokenInput.isNotBlank(), variant = ButtonVariant.Neutral, small = true)
                }
            }
        },
    )
    val own = hfNow?.hfJobs
    ConnectionRow(
        name = "Runs on your own account",
        status = if (own != null) "Allowed on @$own" else "Not allowed",
        description = "Python cells can use Hugging Face’s machines, billed to you by Hugging Face. They don’t count as your GPU runs here.",
        action = {
            if (own != null) TextBtn("Stop allowing", {
                act {
                    Connections.disconnect(Connections.Provider.HfJobs)
                    note = "Pervestiga can’t start runs on your account any more. One already going there goes on until its time limit; you can stop it at huggingface.co/settings/jobs."
                }
            }, enabled = !busy)
            else FilledBtn("Allow", { act { Connections.start(context, Connections.Provider.HfJobs) } }, enabled = !busy, variant = ButtonVariant.Neutral, small = true)
        },
        details = {
            Steps(
                "Add credit to your Hugging Face account, at huggingface.co/settings/billing.",
                "Tap Allow here, then on Hugging Face. This is separate from the connection above: code you run never gets it.",
                "In a cell’s menu, open Where it runs and pick Your Hugging Face account. You see the price first.",
            )
            Text("You’re asked before a run costs more than you agreed to. The Assistant can’t start these runs. /lab storage isn’t available there, and files a run leaves on the machine are deleted when it ends.", style = Type.sm, color = t.muted)
            TextBtn("See your runs on Hugging Face", { uri.openUri("https://huggingface.co/settings/jobs") }, underline = true)
        },
    )
    note?.let { Text(it, Modifier.padding(top = 12.dp), style = Type.sm, color = t.fg) }
}

/** Which Claude model answers (AiModel): Sonnet or Haiku, with what each is for. */
@Composable
private fun ModelRow() {
    val context = LocalContext.current
    val model by app.pervestiga.data.AiModel.current.collectAsState()
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).bottomLine(t.line).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Model", style = Type.body, color = t.fg)
            Text(model.what, style = Type.sm, color = t.faint)
        }
        Segmented(app.pervestiga.data.AiModel.Choice.entries.map { it to it.label }, model, { app.pervestiga.data.AiModel.set(context, it) })
    }
}

/**
 * Settings → Usage (the web's usage.tsx): this account's numbers, each against its limit. Read from
 * the web for the signed-in account, so another account shows its own.
 */
@Composable
private fun UsageBlock() {
    var usage by remember { mutableStateOf<Usage?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    val version by Connections.version.collectAsState()
    LaunchedEffect(version, Backend.email(), attempt) {
        failed = false
        runCatching { WebApi.usage() }.onSuccess { usage = it; failed = false }.onFailure { failed = true }
    }
    Column(Modifier.fillMaxWidth().bottomLine(t.line).padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val u = usage
        when {
            failed && u == null -> Notice("Couldn’t load your usage.", actions = listOf(NoticeAction("Try again") { attempt++ }))
            u == null -> Working("Loading…")
            else -> {
                val aiLimit = u.effectiveAiPerDay
                val gpuLimit = u.effectiveGpuPerDay
                val full = u.aiOwn24h >= aiLimit
                Meter("AI requests today", u.aiOwn24h.toDouble(), aiLimit.toDouble(), if (full && u.aiOldestAt != null) "Next one at ${clock(u.aiOldestAt)}" else "Each Assistant step, Fix or picture check is one")
                Meter("AI credits this month", u.aiCreditsMonth, u.aiCreditsPerMonth.toDouble(), u.aiMonthResetsAt?.let { "Renews ${day(it)} · Haiku uses fewer" })
                Meter("GPU runs today", u.gpuRuns24h.toDouble(), gpuLimit.toDouble(), null)
            }
        }
    }
}

/** When a request made at [iso] leaves the 24 hours. */
private fun clock(iso: String): String = runCatching {
    java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.parse(iso).plusSeconds(86_400).atZone(java.time.ZoneId.systemDefault()))
}.getOrDefault("")

private fun num(v: Double) = if (v == Math.floor(v)) "%,d".format(v.toLong()) else "%,.1f".format(v)

/** A count against its limit, with a bar and a line under it (the web's Meter). */
@Composable
private fun Meter(label: String, used: Double, limit: Double, note: String?) {
    val fraction = (used / limit.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.weight(1f), style = Type.sm, color = t.fg)
            val full = used >= limit
            Text(if (full) "Limit reached · ${num(limit)}" else "${num(used)} / ${num(limit)}", style = Type.xs.copy(fontFamily = Type.mono), color = if (full) t.fail else t.muted)
        }
        Channel(fraction, Modifier.padding(top = 4.dp).fillMaxWidth(), color = if (fraction >= 1f) t.fail else t.fg)
        if (note != null) Text(note, Modifier.padding(top = 4.dp), style = Type.xs, color = t.faint)
    }
}

/** The Assistant's computers: this phone's own and the cloud's, or the cloud's only (data/WorkPlace.kt). */
@Composable
private fun WorkPlaceRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val place by app.pervestiga.data.WorkPlace.current.collectAsState()
    val can = remember { app.pervestiga.run.PhoneMachines.available(context) }
    if (!can) { Muted("In the cloud. This phone can’t run a Linux of its own.", Modifier.padding(vertical = 14.dp)); return }
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Segmented(app.pervestiga.data.WorkPlace.Choice.entries.map { it to it.label }, place, { app.pervestiga.data.WorkPlace.set(context, it) })
        Muted(place.what, color = t.faint)
    }
}

/** Every note's folder in the phone's Documents, where it outlives the app (NoteFolder); on by default. */
@Composable
private fun NotesFolderRow() {
    val folder = app.pervestiga.data.NoteFolder
    var on by remember { mutableStateOf(folder.isOn) }
    val left by folder.left.collectAsState()
    val waiting by folder.waiting.collectAsState()
    SettingRow("Notes folder") { TextBtn(if (on) "On" else "Off", { on = !on; folder.setOn(on) }, strong = on) }
    Muted(
        if (on) "Your notes and their files are in ${app.pervestiga.data.NoteFolder.LOCATION}. They stay there if you uninstall the app, and come back when you install it again."
        else "Your notes are only inside the app. Uninstalling it deletes them.",
        Modifier.padding(vertical = 14.dp),
        color = t.faint,
    )
    if (on && left > 0) Muted("$left ${if (left == 1) "file isn’t" else "files aren’t"} there: this phone is short of space.", Modifier.padding(bottom = 14.dp), color = t.faint)
    val barred by app.pervestiga.data.NoteFolder.barred.collectAsState()
    if (on && waiting != 0) FoundNotes(waiting, Modifier.padding(bottom = 14.dp), null)
    else if (on && barred) BarredNotes(Modifier.padding(bottom = 14.dp), null)
}

/** Notes from before the app was uninstalled, which Android lets it open only with the user's yes. */
@Composable
fun FoundNotes(n: Int, modifier: Modifier, onDismiss: (() -> Unit)?) = Notice(
    when (n) { app.pervestiga.data.NoteFolder.SOME -> "Your notes are still on this phone."; 1 -> "Your note is still on this phone."; else -> "Your $n notes are still on this phone." } +
        " Android asks you once to let Pervestiga open ${if (n == 1) "it" else "them"}.",
    modifier, listOf(NoticeAction(if (n == 1) "Open my note" else "Open my notes") { app.pervestiga.data.Backend.scope.launch { runCatching { app.pervestiga.data.NoteFolder.open() } } }), onDismiss, error = false,
)

/** The notes are in the app, and Android no longer lets it write to their folders (NoteKeeper.keep). */
@Composable
fun BarredNotes(modifier: Modifier, onDismiss: (() -> Unit)?) = Notice(
    "Your notes are back. Android asks you once to let Pervestiga keep them up to date in Documents.",
    modifier, listOf(NoticeAction("Allow") { app.pervestiga.data.Backend.scope.launch { runCatching { app.pervestiga.data.NoteFolder.open() } } }), onDismiss, error = false,
)

/**
 * Settings → Delete account (as the web's components/account/delete-account.tsx): says what goes,
 * asks for the username typed out, then deletes the account on the server and signs out here.
 */
@Composable
private fun DeleteAccountRow(username: String) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val matches = username.isNotEmpty() && typed.trim().removePrefix("@").equals(username, ignoreCase = true)

    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Delete account", style = Type.body, color = t.fg)
            Text("Your account and everything in it, for good. Notes only on this phone stay.", style = Type.sm, color = t.muted)
        }
        Box(
            Modifier.heightIn(min = 40.dp).border(1.dp, t.fail.copy(alpha = 0.4f), Stud).plainClick { typed = ""; error = null; open = true }.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Text("Delete account", style = Type.sm, color = t.fail) }
    }

    if (open) androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        containerColor = t.bg,
        title = { Text("Delete your account?", style = Type.xl, color = t.fg) },
        text = {
            Column {
                Text(
                    "This deletes, for good and right away: every note and project, their code and outputs, your Data library, your lab models and files, Assistant history and memory, shared links, and your sign-in. It can't be undone. To keep a copy, export your notes first.",
                    style = Type.sm, color = t.muted,
                )
                Text("Type $username to confirm", Modifier.padding(top = 16.dp, bottom = 4.dp), style = Type.sm, color = t.fg)
                UnderlineField(
                    typed, { typed = it }, username, Modifier.fillMaxWidth(),
                    keyboard = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
                error?.let { Text(it, Modifier.padding(top = 10.dp), style = Type.sm, color = t.fail) }
            }
        },
        confirmButton = {
            Box(
                Modifier.heightIn(min = 44.dp).background(if (matches && !busy) t.fail else t.fail.copy(alpha = 0.4f), Stud)
                    .plainClick(enabled = matches && !busy) {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                Accounts.deleteAccount(typed)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                error = Accounts.message(e)
                                busy = false
                            }
                        }
                    }.padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) { Text(if (busy) "Deleting…" else "Delete account", style = Type.sm, color = androidx.compose.ui.graphics.Color.White) }
        },
        dismissButton = { TextBtn("Cancel", { if (!busy) open = false }) },
    )
}
