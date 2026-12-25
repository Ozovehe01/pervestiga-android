package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.LAB_KIND_LABEL
import app.pervestiga.core.LabEntry
import app.pervestiga.core.canTry
import app.pervestiga.core.labFolder
import app.pervestiga.core.labName
import app.pervestiga.core.labSize
import app.pervestiga.core.listDate
import app.pervestiga.core.loadCode
import app.pervestiga.data.Accounts
import app.pervestiga.data.WebApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Models (the web's components/lab/models.tsx): every model in the user's lab storage (/lab on the
// server), found by what it is. Each one can be tried with a prompt (text-generation models, on a GPU),
// loaded in a cell (Code copies the lines), or downloaded over a short-lived private link.

private const val EMPTY_CODE = "import os\nlab = os.environ[\"PV_LAB\"]\nmodel.save_pretrained(lab + \"/my-model\")"

@Composable
fun ModelsScreen(onHome: () -> Unit, onSettings: () -> Unit) {
    var entries by remember { mutableStateOf<List<LabEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val signedIn = LocalSignedIn.current
    LaunchedEffect(reload, signedIn) {
        entries = null; error = null
        if (!signedIn) return@LaunchedEffect
        runCatching { WebApi.labList() }.onSuccess { entries = it }.onFailure { error = Accounts.message(it, "load") }
    }
    val models = entries.orEmpty().filter { it.kind != "folder" }
    val folders = entries.orEmpty().filter { it.kind == "folder" }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 64.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column {
                TopBar(onHome = onHome) {
                    if (entries != null) TextBtn("Refresh", { reload++ })
                    AccountButton(onSettings)
                }
                Text("Models", Modifier.padding(top = 8.dp), style = Type.h1, color = t.fg)
                Muted("The models in your lab, and every public one on Hugging Face.", Modifier.padding(top = 8.dp))
                if (!signedIn) {
                    NeedsAccount(app.pervestiga.data.SignIn.MODELS, "The lab is in the cloud, where models are trained, kept and tried.", Modifier.padding(top = 28.dp))
                    return@Column
                }
                FindModels(onGot = { reload++ })
                error?.let { Notice(it, Modifier.padding(top = 16.dp), actions = listOf(NoticeAction("Try again") { reload++ })) }
                if (entries == null && error == null) Working("Loading…", Modifier.padding(top = 20.dp))
                if (entries != null) Eyebrow("In your lab", Modifier.padding(top = 28.dp))
                if (entries != null && models.isEmpty()) {
                    Column(Modifier.padding(top = 10.dp).fillMaxWidth().card().padding(16.dp)) {
                        Muted("No models yet.")
                        Text(EMPTY_CODE, Modifier.padding(top = 12.dp).fillMaxWidth().background(t.tint, CutLg).horizontalScroll(rememberScrollState()).padding(12.dp), style = Type.output.copy(fontSize = Type.xs.fontSize), color = t.fg, softWrap = false)
                    }
                }
            }
        }
        val grouped = models.groupBy { it.kind }.entries.toList()
        grouped.forEach { (kind, itemsInKind) ->
            item(key = "kind-$kind") {
                Eyebrow("${LAB_KIND_LABEL[kind] ?: kind} · ${itemsInKind.size}", Modifier.padding(top = 12.dp))
            }
            items(itemsInKind, key = { it.path }) { ModelCard(it) }
        }
        if (folders.isNotEmpty()) item {
            Column(Modifier.padding(top = 16.dp)) {
                Eyebrow("Other folders", Modifier.padding(bottom = 10.dp))
                Column(Modifier.fillMaxWidth().card()) {
                    folders.forEachIndexed { i, f ->
                        if (i > 0) Hairline()
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(f.path, Modifier.weight(1f), style = Type.output, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(labSize(f.size), style = Type.xs, color = t.faint)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelCard(e: LabEntry) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    /** The panel open under the card: "try" or "push" (to Hugging Face). */
    var panel by remember { mutableStateOf<String?>(null) }
    val open = panel == "try"
    fun toggle(p: String) { panel = if (panel == p) null else p }
    var copied by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val tryable = canTry(e)
    val folder = labFolder(e.path)
    val meta = buildString {
        append(LAB_KIND_LABEL[e.kind] ?: e.kind)
        e.base?.takeIf { it.isNotEmpty() }?.let { append(" · "); if (e.kind == "lora") append("on "); append(it) }
        append(" · ").append(labSize(e.size))
        if (e.modified.isNotEmpty()) append(" · ").append(runCatching { listDate(e.modified) }.getOrDefault(""))
        if (folder.isNotEmpty() && folder != "models") append(" · $folder/")
    }

    Column(Modifier.fillMaxWidth().card().padding(16.dp)) {
        Text(labName(e.path), style = Type.body, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(meta, Modifier.padding(top = 4.dp), style = Type.xs, color = t.faint)
        // Matching web ModelCard: Try it + Copy code inline, Download + Push to Hugging Face in ⋮ menu.
        Row(Modifier.padding(top = 12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tryable) FilledBtn(if (open) "Hide" else "Try it", { toggle("try") }, variant = ButtonVariant.Soft, small = true, icon = if (open) null else Icons.Play)
            TextBtn(if (copied) "Copied" else "Copy code", {
                clipboard.setText(AnnotatedString(loadCode(e))); copied = true
                scope.launch { delay(1500); copied = false }
            }, icon = Icons.Copy)
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Box {
                Box(
                    Modifier.size(40.dp).plainClick { menuOpen = true },
                    contentAlignment = Alignment.Center,
                ) { BjIcon(Icons.More, tint = t.muted, size = 18.dp) }
                androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = t.bg) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Download", style = Type.sm, color = t.fg) },
                        enabled = !busy,
                        onClick = {
                            menuOpen = false
                            busy = true; problem = null
                            scope.launch {
                                runCatching { WebApi.labDownload(e.path, e.kind) }
                                    .onSuccess { link = it; runCatching { uri.openUri(it) } }
                                    .onFailure { problem = Accounts.message(it, "download") }
                                busy = false
                            }
                        },
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Push to Hugging Face", style = Type.sm, color = t.fg) },
                        onClick = { menuOpen = false; toggle("push") },
                    )
                }
            }
        }
        if (busy) Working("Preparing…", Modifier.padding(top = 12.dp))
        problem?.let { Notice(it, Modifier.padding(top = 12.dp), onDismiss = { problem = null }) }
        if (link != null && !busy) {
            Row(Modifier.padding(top = 12.dp)) {
                TextBtn("Download link", { runCatching { uri.openUri(link!!) } }, style = Type.xs, underline = true)
                Muted(" · valid 30 min", style = Type.xs)
            }
        }
        if (open && tryable) TryBox(e)
        if (panel == "push") PushBox(e)
    }
}

private class Turn(val prompt: String, val reply: String?, val error: String?, val ms: Long?)

/** A prompt box that runs the model on a GPU and shows its reply; each try is one of the day's GPU runs. */
@Composable
private fun TryBox(e: LabEntry) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val turns = remember { mutableStateListOf<Turn>() }
    fun send() {
        val p = prompt.trim()
        if (p.isEmpty() || busy) return
        busy = true
        scope.launch {
            runCatching { WebApi.labTry(e.path, e.kind, e.base, p) }
                .onSuccess { turns.add(Turn(p, it.reply, it.error, it.ms)); prompt = "" }
                .onFailure { turns.add(Turn(p, null, Accounts.message(it, "run_server"), null)) }
            busy = false
        }
    }
    Column(Modifier.padding(top = 16.dp)) {
        Hairline()
        Muted("T4 GPU · 1 GPU run per try", Modifier.padding(top = 14.dp), style = Type.xs, color = t.faint)
        for (turn in turns) {
            Text("You: ${turn.prompt}", Modifier.padding(top = 12.dp), style = Type.sm, color = t.muted)
            if (turn.reply != null) {
                Text(turn.reply.ifEmpty { "(empty)" }, Modifier.padding(top = 6.dp).fillMaxWidth().background(t.tint, CutLg).padding(horizontal = 12.dp, vertical = 8.dp), style = Type.sm, color = t.fg)
            } else {
                Text(turn.error ?: "No reply.", Modifier.padding(top = 6.dp).fillMaxWidth().background(t.tint, CutLg).padding(horizontal = 12.dp, vertical = 8.dp), style = Type.output.copy(fontSize = Type.xs.fontSize), color = t.fail)
            }
            turn.ms?.let { Text(String.format(java.util.Locale.US, "%.1f s", it / 1000.0), Modifier.padding(top = 4.dp), style = Type.xs, color = t.faint) }
        }
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            UnderlineField(prompt, { prompt = it }, "Prompt", Modifier.weight(1f), keyboard = KeyboardOptions(imeAction = ImeAction.Send), actions = KeyboardActions(onSend = { send() }))
            FilledBtn(if (busy) "Running…" else "Send", ::send, enabled = !busy && prompt.isNotBlank(), small = true)
        }
        if (busy) Working("Generating…", Modifier.padding(top = 12.dp))
    }
}

/**
 * Push to Hugging Face: the repo's name (the model's, by default) and whether it's private (by default
 * it is), then Push; the model goes up with a model card saying how to load it. Without a connection,
 * or one from before uploads, it offers to connect Hugging Face.
 */
@Composable
private fun PushBox(e: LabEntry) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val uri = LocalUriHandler.current
    var repo by remember { mutableStateOf(app.pervestiga.core.repoNameFor(e.path)) }
    var private by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<app.pervestiga.data.LabPushed?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var offerHf by remember { mutableStateOf(false) }
    val valid = app.pervestiga.core.validRepoName(repo)
    fun push() {
        if (!valid || busy) return
        busy = true; problem = null; offerHf = false
        scope.launch {
            runCatching { WebApi.labPush(e, repo, private) }
                .onSuccess { done = it }
                .onFailure { problem = Accounts.message(it); offerHf = (it as? app.pervestiga.data.OfferException)?.offer == "hf" }
            busy = false
        }
    }
    Column(Modifier.padding(top = 16.dp)) {
        Hairline()
        val d = done
        if (d != null) {
            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Muted("Pushed to ")
                TextBtn(d.repo, { runCatching { uri.openUri(d.url) } }, underline = true, style = Type.output)
            }
            return@Column
        }
        Muted("Repository", Modifier.padding(top = 14.dp), style = Type.xs, color = t.faint)
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            UnderlineField(repo, { repo = it.trim() }, "my-model", Modifier.weight(1f), keyboard = KeyboardOptions(imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { push() }))
            FilledBtn("Push", ::push, enabled = valid && !busy, small = true, loading = busy)
        }
        if (!valid) Text("Letters, digits, - _ . only", Modifier.padding(top = 6.dp), style = Type.xs, color = t.fail)
        Row(Modifier.padding(top = 10.dp).plainClick(role = androidx.compose.ui.semantics.Role.Checkbox) { private = !private }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Checkbox(private, { private = it }, enabled = !busy)
            Muted("Private")
        }
        if (busy) Working("Pushing…", Modifier.padding(top = 8.dp))
        problem?.let { msg ->
            Notice(msg, Modifier.padding(top = 12.dp), actions = if (offerHf) listOf(NoticeAction("Connect Hugging Face") { scope.launch { app.pervestiga.data.Connections.start(context, app.pervestiga.data.Connections.Provider.Hf) } }) else emptyList())
        }
    }
}

private fun count(n: Long): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, if (n >= 10_000_000) "%.0fM" else "%.1fM", n / 1e6)
    n >= 1_000 -> "${Math.round(n / 1e3)}K"
    else -> "$n"
}

/** Find models (the web's FindModels): search Hugging Face by words and task, then Get one into the lab or copy the code that loads it from the Hub. */
@Composable
private fun FindModels(onGot: () -> Unit) {
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<app.pervestiga.core.FoundModel>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    fun search() {
        if ((q.isBlank() && task == null) || busy) return
        busy = true; problem = null
        scope.launch {
            runCatching { WebApi.labModels(q.trim(), task) }.onSuccess { found = it }.onFailure { problem = Accounts.message(it, "load") }
            busy = false
        }
    }
    Column(Modifier.padding(top = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            UnderlineField(q, { q = it }, "Search Hugging Face", Modifier.weight(1f), keyboard = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { search() }))
            androidx.compose.foundation.layout.Box {
                TextBtn(task?.let { app.pervestiga.core.taskName(it) } ?: "Any task", { choosing = true }, style = Type.xs)
                androidx.compose.material3.DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }, containerColor = t.bg) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Any task", style = Type.sm, color = t.fg) }, onClick = { choosing = false; task = null })
                    for (tk in app.pervestiga.core.MODEL_TASKS) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text(app.pervestiga.core.taskName(tk), style = Type.sm, color = t.fg) }, onClick = { choosing = false; task = tk; search() })
                    }
                }
            }
        }
        if (busy) Working("Searching…", Modifier.padding(top = 12.dp))
        problem?.let { Notice(it, Modifier.padding(top = 12.dp), onDismiss = { problem = null }) }
        found?.let { list ->
            Row(Modifier.padding(top = 16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Eyebrow("On Hugging Face", Modifier.weight(1f))
                TextBtn("Clear", { found = null }, style = Type.xs)
            }
            if (list.isEmpty()) Muted("Nothing found.", Modifier.padding(top = 6.dp))
            else Column(Modifier.padding(top = 6.dp).fillMaxWidth().card()) {
                list.forEachIndexed { i, m ->
                    if (i > 0) Hairline()
                    FoundRow(m, onGot)
                }
            }
        }
    }
}

@Composable
private fun FoundRow(m: app.pervestiga.core.FoundModel, onGot: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var state by remember { mutableStateOf("idle") }
    var copied by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var offerHf by remember { mutableStateOf(false) }
    val meta = listOfNotNull(m.task?.let { app.pervestiga.core.taskName(it) }, app.pervestiga.core.formatParams(m.params), "${count(m.downloads)} downloads").joinToString(" · ") + if (m.gated) " · Gated" else ""
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(m.id, Modifier.plainClick { runCatching { uri.openUri("https://huggingface.co/${m.id}") } }, style = Type.body, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(meta, Modifier.padding(top = 2.dp), style = Type.xs, color = t.faint)
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            FilledBtn(if (state == "got") "In your lab" else "Get", {
                state = "getting"; problem = null; offerHf = false
                scope.launch {
                    runCatching { WebApi.labGet(m.id) }
                        .onSuccess { state = "got"; onGot() }
                        .onFailure { state = "idle"; problem = Accounts.message(it); offerHf = (it as? app.pervestiga.data.OfferException)?.offer == "hf" }
                }
            }, enabled = state == "idle", variant = ButtonVariant.Soft, small = true, loading = state == "getting")
            TextBtn(if (copied) "Copied" else "Copy code", {
                clipboard.setText(AnnotatedString(app.pervestiga.core.hubLoad(m.id, m.task, m.library))); copied = true
                scope.launch { delay(1500); copied = false }
            })
        }
        if (state == "getting") Working("Copying into your lab…", Modifier.padding(top = 8.dp))
        problem?.let { msg -> Notice(msg, Modifier.padding(top = 8.dp), actions = if (offerHf) listOf(NoticeAction("Connect Hugging Face") { scope.launch { app.pervestiga.data.Connections.start(context, app.pervestiga.data.Connections.Provider.Hf) } }) else emptyList()) }
    }
}
