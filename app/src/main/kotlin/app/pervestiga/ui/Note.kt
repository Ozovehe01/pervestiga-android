@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.pervestiga.ui

import app.pervestiga.core.runsOnServer
import app.pervestiga.core.runsOnDevice
import app.pervestiga.core.endPosition
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.pervestiga.core.Autosaver
import app.pervestiga.core.CodeFile
import app.pervestiga.core.assistantLanguage
import app.pervestiga.core.Note
import app.pervestiga.core.NoteIndexItem
import app.pervestiga.core.OUTCOME_CHOICES
import app.pervestiga.core.Outcome
import app.pervestiga.core.SaveRegistry
import app.pervestiga.core.SaveState
import app.pervestiga.core.ancestors
import app.pervestiga.core.backlinksTo
import app.pervestiga.core.childrenOf
import app.pervestiga.core.completeLink
import app.pervestiga.core.displayTitle
import app.pervestiga.core.linkQueryAt
import app.pervestiga.core.linkSuggestions
import app.pervestiga.core.mapRoute
import app.pervestiga.core.noteRoute
import app.pervestiga.core.parentCandidates
import app.pervestiga.core.searchTerms
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.home
import app.pervestiga.leaveDeletedNote
import app.pervestiga.project
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import app.pervestiga.data.OutputStore
import app.pervestiga.core.Cell
import app.pervestiga.core.AgentNote
import app.pervestiga.core.SeeRequest
import app.pervestiga.core.OtherNote
import app.pervestiga.core.OtherNoteRow
import app.pervestiga.core.OtherNotes
import app.pervestiga.core.SavedNote
import app.pervestiga.core.SearchFrom
import app.pervestiga.core.NoteWrite
import app.pervestiga.core.placeNoteText
import app.pervestiga.core.rankOtherNotes
import app.pervestiga.core.OTHER_NOTES_MAX
import app.pervestiga.core.toSee
import app.pervestiga.core.withSeen
import app.pervestiga.data.WebApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Placeholder and accessible name of the note body (the user's wording). */
private const val NOTE_LABEL = "Experiment note"

private data class NoteText(val title: String, val notes: String)

@Composable
fun NoteScreen(id: String, nav: NavHostController, cell: String? = null) {
    // The note itself loads once (edits live here); lists around it reload after writes.
    val loaded by produceState<Pair<Boolean, Note?>>(false to null, id) {
        value = true to runCatching { Backend.note(id) }.getOrNull()
    }
    val projects = rememberLive { Backend.projects() }
    val (done, note) = loaded
    val project = projects.value?.firstOrNull { it.id == note?.projectId }
    val back: Pair<String, () -> Unit> =
        if (project != null) project.name to { nav.project(project.id) } else "All notes" to { nav.home() }
    if (!done) {
        PageColumn { TopBar({ nav.home() }, back) }
        return
    }
    if (note == null) {
        PageColumn {
            TopBar({ nav.home() }, back)
            Muted("This note doesn’t exist.", Modifier.padding(vertical = 40.dp))
        }
        return
    }
    if (note.deletedAt != null) {
        DeletedNote(note, nav, back)
        return
    }
    Editor(note, nav, cell)
}

/** A note in Recently Deleted, opened from a link: not editable; Restore or Delete now (the web's DeletedNote). */
@Composable
private fun DeletedNote(note: Note, nav: NavHostController, back: Pair<String, () -> Unit>) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    fun act(action: String, then: () -> Unit, f: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { f(); then() } catch (e: Exception) { error = Accounts.message(e, action) }
            busy = false
        }
    }
    PageColumn {
        TopBar({ nav.home() }, back)
        Text(displayTitle(note.title), Modifier.padding(top = 16.dp), style = Type.h1, color = if (note.title.isBlank()) t.muted else t.fg)
        Muted("This note is in Recently Deleted (${app.pervestiga.core.daysLeftText(note.deletedAt!!)}). Restore it to open and edit it again.", Modifier.padding(top = 12.dp))
        Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            FilledBtn("Restore", { act("restore", { nav.navigate(noteRoute(note.id, null)) { popUpTo("home") } }) { Backend.restoreNote(note.id) } }, loading = busy)
            TextBtn("Delete now", { confirm = true }, enabled = !busy, color = t.fail)
        }
        error?.let { Notice(it, Modifier.padding(top = 12.dp), onDismiss = { error = null }) }
    }
    if (confirm) {
        ConfirmDialog("Delete this note and its code for good? This can’t be undone.") { ok ->
            confirm = false
            if (ok) act("delete_note", { nav.navigate("deleted") { popUpTo("home") } }) { Backend.deleteNotesForever(listOf(note.id)) }
        }
    }
}

@Composable
private fun Editor(note: Note, nav: NavHostController, openAt: String? = null) {
    val scope = rememberCoroutineScope()
    val registry = remember(note.id) { SaveRegistry() }
    // Back online: save what's waiting now, not at the next retry.
    val online = rememberOnline { scope.launch { registry.flushAll() } }
    val keys = remember { CodeKeysController() }
    var title by remember(note.id) { mutableStateOf(note.title) }
    // The note body: one live Markdown block (its own text, selection and undo history).
    val body = remember(note.id) { MarkdownBlockState(note.notes) }
    // The one format bar acts on the focused Markdown block; the "+" sheet outlives that focus.
    val formatBar = remember { FormatBarController() }
    var sheetFor by remember { mutableStateOf<MarkdownBlockState?>(null) }
    var assistant by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var projectId by remember(note.id) { mutableStateOf(note.projectId) }
    var parentId by remember(note.id) { mutableStateOf(note.parentId) }
    var outcome by remember(note.id) { mutableStateOf(Outcome.of(note.outcome)) }
    var moveError by remember { mutableStateOf<String?>(null) }
    var parentError by remember { mutableStateOf<String?>(null) }
    var outcomeError by remember { mutableStateOf<String?>(null) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var choosingProject by remember { mutableStateOf(false) }
    var attempting by remember { mutableStateOf(false) }
    var pinned by remember(note.id) { mutableStateOf(note.pinnedAt != null) }
    var attemptError by remember { mutableStateOf<String?>(null) }
    val titleFocus = remember { FocusRequester() }

    val projects = rememberLive { Backend.projects() }
    val index = rememberLive { Backend.noteIndex() }
    val links = rememberLive { Backend.noteLinks() }
    val cells = rememberLive(note.id) { Backend.cells(note.id) }
    var exporting by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val notesIndex = index.value.orEmpty()
    // The tree as it is now, with this note's parent as just chosen.
    val tree = notesIndex.map { if (it.id == note.id) it.copy(parentId = parentId) else it }
    val path = ancestors(note.id, tree)
    val parent = path.lastOrNull()
    // The experiment's Assistant memory is opened from the Assistant, not listed with the sub-notes.
    val children = childrenOf(note.id, tree)
    val memory = children.firstOrNull { app.pervestiga.core.isMemoryNote(it.title, it.parentId) }
    val subNotes = children.filterNot { app.pervestiga.core.isMemoryNote(it.title, it.parentId) }
    val linkedFrom = links.value?.let { backlinksTo(note.id, it, notesIndex) }.orEmpty()
    val origin = notesIndex.firstOrNull { it.id == note.derivedFrom }
    val attempts = notesIndex.filter { it.derivedFrom == note.id }
    val project = projects.value?.firstOrNull { it.id == projectId }

    val saver = remember(note.id) {
        Autosaver(Backend.scope, NoteText(note.title, note.notes), registry, describe = { Accounts.message(it, "save_note") }) { v ->
            Backend.updateNote(note.id) { title(v.title); notes(v.notes) }
        }
    }
    LaunchedEffect(title, body.text) { saver.update(NoteText(title, body.text)) }
    // Save whatever is pending when the note closes.
    DisposableEffect(note.id) { onDispose { Backend.scope.launch { registry.flushAll() } } }
    // A brand-new note starts with the cursor in the title.
    LaunchedEffect(note.id) { if (note.title.isEmpty() && note.notes.isEmpty()) runCatching { titleFocus.requestFocus() } }

    fun openNote(id: String) {
        scope.launch { registry.flushAll(); nav.navigate("note/$id") }
    }

    /** new_attempt() copies the note as saved, so pending edits are flushed first. */
    fun startAttempt() {
        attempting = true
        attemptError = null
        scope.launch {
            try {
                registry.flushAll()
                nav.navigate(noteRoute(Backend.newAttempt(note.id)))
            } catch (e: Exception) {
                attemptError = Accounts.message(e, "new_attempt")
                attempting = false
            }
        }
    }

    fun mark(next: Outcome?) {
        val previous = outcome
        outcome = next
        outcomeError = null
        scope.launch {
            try { Backend.updateNote(note.id) { outcome(next?.value) } } catch (e: Exception) { outcome = previous; outcomeError = Accounts.message(e, "outcome") }
        }
    }

    fun reparent(next: String?) {
        val previous = parentId
        picking = false
        parentId = next
        parentError = null
        scope.launch {
            try { Backend.updateNote(note.id) { parentId(next) } } catch (e: Exception) { parentId = previous; parentError = Accounts.message(e, "parent") }
        }
    }

    fun move(next: String?) {
        val previous = projectId
        projectId = next
        moveError = null
        scope.launch {
            try { Backend.updateNote(note.id) { projectId(next) } } catch (e: Exception) { projectId = previous; moveError = Accounts.message(e, "move") }
        }
    }

    val count = endPosition(cells.value.orEmpty()) // where a new cell goes: after the last one

    // The voice agent works on the cells through the same controls the user's taps use (CellControls,
    // handed over by each shown cell); a cell it adds is ready once the screen shows it.
    val controls = remember(note.id) { mutableMapOf<String, CellControls>() }
    // Run all (as on the web): every cell that can run, in order, stopping at the first that fails;
    // Stop ends the whole queue; then it says where it stopped. Each cell can be jumped to.
    var runAll by remember(note.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    var runAllFailed by remember(note.id) { mutableStateOf<Pair<String, Int>?>(null) }
    var runAllJob by remember(note.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val jumpTo = remember(note.id) { HashMap<String, androidx.compose.foundation.relocation.BringIntoViewRequester>() }
    fun goToCell(id: String) { scope.launch { jumpTo[id]?.bringIntoView() } }
    val bodyAt = remember(note.id) { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    // Opened from a search result at a cell: go to it once the cells are shown.
    var openedAt by remember(note.id) { mutableStateOf(false) }
    val onControls: (String, CellControls?) -> Unit = remember(note.id) { { sid, c -> if (c == null) controls.remove(sid) else controls[sid] = c } }
    fun control(sid: String) = controls[sid] ?: throw IllegalStateException("that cell isn't on the screen")
    val agentContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val agentNote = remember(note.id) {
        object : AgentNote {
            // Python checked with Ruff before the agent runs it, and try_code's throwaway runs.
            override suspend fun check(code: String) = app.pervestiga.run.DeviceRunner.ruff(agentContext).let { if (it.available) it.guard(code) else emptyList() }
            override suspend fun scratch(language: String, code: String, where: String) = app.pervestiga.run.Scratch.run(agentContext, language, code, where)
            override val id: String = note.id
            override suspend fun outcome(): String? = outcome?.value
            override suspend fun read(): Triple<String, String, List<Cell>> {
                registry.flushAll()
                return Triple(displayTitle(title), body.text, Backend.cells(note.id))
            }
            override suspend fun add(language: String, code: String): String {
                val at = endPosition(Backend.cells(note.id))
                val sid = Backend.createCells(note.id, at, listOf(CodeFile("", language, code))).firstOrNull() ?: throw IllegalStateException("the cell wasn't added")
                withTimeoutOrNull(15_000) { while (controls[sid] == null) delay(100) } ?: throw IllegalStateException("the new cell didn't appear")
                return sid
            }
            override suspend fun setCode(id: String, code: String) = control(id).setCode(code)
            // The agent's runs carry whether the user agreed to GPU use (the server refuses a GPU run without it).
            override suspend fun run(id: String, where: String?, gpuOk: Boolean) { app.pervestiga.run.AgentRuns.asAgent(id, gpuOk) { control(id).run(where) } }
            override suspend fun setBody(text: String) { body.replace(text, text.length) }
            override val models = object : app.pervestiga.core.AgentModels {
                override suspend fun find(query: String, task: String?) = app.pervestiga.data.WebApi.labModels(query, task)
                override suspend fun list() = app.pervestiga.data.WebApi.labList()
                override suspend fun get(repo: String) = app.pervestiga.data.WebApi.labGet(repo).let { it.path to it.bytes }
                override suspend fun tryModel(e: app.pervestiga.core.LabEntry, prompt: String) = app.pervestiga.data.WebApi.labTry(e.path, e.kind, e.base, prompt).let { it.reply to it.error }
                override suspend fun download(e: app.pervestiga.core.LabEntry) = app.pervestiga.data.WebApi.labDownload(e.path, e.kind)
                override suspend fun push(e: app.pervestiga.core.LabEntry, repo: String, private: Boolean) = app.pervestiga.data.WebApi.labPush(e, repo, private).let { it.repo to it.url }
            }
            override val files = app.pervestiga.data.PhoneStore
            override val papers: suspend (String, Int?) -> app.pervestiga.core.PaperFind = { q, since -> app.pervestiga.data.WebApi.papers(q, since) }
            override val data = object : app.pervestiga.core.AgentData {
                override suspend fun list(): List<Pair<String, Long>> {
                    app.pervestiga.data.DataLibrary.refresh()
                    return app.pervestiga.data.DataLibrary.files.value.orEmpty().map { it.name to it.size }
                }
                override suspend fun save(url: String, name: String?): Pair<String, Long> {
                    val got = app.pervestiga.data.WebApi.dataFetch(url, name)
                    runCatching { app.pervestiga.data.DataLibrary.refresh() }
                    return got.name to got.size
                }
                override suspend fun find(query: String): app.pervestiga.core.DatasetFind {
                    val ref = Regex("^(hf|zenodo|openml|dataverse|figshare):(.+)$").find(query.trim())
                    if (ref != null) {
                        val files = app.pervestiga.data.WebApi.dataFiles(ref.groupValues[1], ref.groupValues[2].trim()).files
                        return app.pervestiga.core.DatasetFind.Files(query.trim(), files.map { app.pervestiga.core.FoundData(it.name, it.url, it.size) })
                    }
                    val r = app.pervestiga.data.WebApi.dataSearch(query.trim())
                    val names = app.pervestiga.data.DATA_SOURCES
                    return app.pervestiga.core.DatasetFind.Datasets(
                        r.results.map { app.pervestiga.core.FoundRef("${it.source}:${it.id}", it.title, names[it.source] ?: it.source, it.detail) },
                        r.missed.map { names[it] ?: it },
                    )
                }
            }
            override val others = object : OtherNotes {
                override suspend fun find(query: String, from: SearchFrom?): List<OtherNote> = coroutineScope {
                    // Around the note asked (a question passed on), else this one.
                    val at = from ?: SearchFrom(note.id, note.parentId, body.text)
                    val matched = searchTerms(query).isNotEmpty()
                    // Words from the phone's copy (works offline); meaning from the server, when it answers.
                    val similar = async { WebApi.closeInMeaning(if (matched) query else "", at.id) }
                    val all = Backend.notes("", Backend.Scope()).map { OtherNoteRow(it.id, it.title, it.outcome, it.updatedAt, it.parentId) }
                    val close = similar.await()
                    if (!matched) return@coroutineScope rankOtherNotes(at.id, at.parentId, at.body, all, false, similar = close)
                    val words = Backend.notes(query, Backend.Scope()).take(OTHER_NOTES_MAX + 1).map { OtherNoteRow(it.id, it.title, it.outcome, it.updatedAt, it.parentId) }
                    val extra = all.filter { r -> r.id in close && words.none { it.id == r.id } }.map { it.copy(matched = false) }
                    rankOtherNotes(at.id, at.parentId, at.body, words + extra, true, similar = close)
                }
                override suspend fun open(id: String): SavedNote? {
                    val other = Backend.note(id)?.takeIf { it.deletedAt == null } ?: return null
                    return SavedNote(other.title, other.notes, Backend.cells(id), other.outcome, other.parentId)
                }
            }
            override val sees = true
            override suspend fun see(id: String) {
                val cell = Backend.cells(note.id).firstOrNull { it.id == id } ?: return
                val run = cell.lastRun ?: return
                val outputs = run.outputs ?: return
                val items = toSee(outputs)
                if (items.isEmpty()) return
                val reply = try {
                    WebApi.see(SeeRequest(outputs.dir, items, displayTitle(title).take(300), cell.content.take(3000), run.stdout.takeLast(1500)))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return
                }
                if (reply.seen.isEmpty()) return
                // Kept with that run only: a run made meanwhile has pictures the seer didn't look at.
                val now = Backend.cells(note.id).firstOrNull { it.id == id }?.lastRun ?: return
                val nowOutputs = now.outputs ?: return
                if (now.ranAt != run.ranAt) return
                try { Backend.saveLastRun(id, now.copy(outputs = withSeen(nowOutputs, reply.seen))) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
            override suspend fun remove(id: String) {
                val cell = Backend.cells(note.id).firstOrNull { it.id == id } ?: return
                controls[id]?.stop()
                Backend.deleteCell(id)
                OutputStore.delete(cell.lastRun?.outputs)
            }
        }
    }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val agent = remember(note.id) { AgentSession(scope, note.id, agentNote, appContext) { controls.values.forEach { it.stop() } } }
    // A request left mid-way on this note goes on once its cells are on the screen (they register as they appear).
    val cellsReady = cells.value != null
    androidx.compose.runtime.LaunchedEffect(note.id, cellsReady) {
        if (!cellsReady) return@LaunchedEffect
        kotlinx.coroutines.delay(600)
        agent.resumeIfKept()
    }
    val upload = rememberFilePicker(onError = { uploadError = it }) { files ->
        scope.launch { try { Backend.createCells(note.id, count, files) } catch (e: Exception) { uploadError = Accounts.message(e, "upload") } }
    }

    // [[ link autocomplete, pinned above the keyboard, in the Markdown block last typed in.
    val linkBlock = formatBar.last ?: body
    val caret = if (linkBlock.value.selection.collapsed) linkBlock.value.selection.start else -1
    val typing = if (caret >= 0 && !preview) linkQueryAt(linkBlock.text, caret) else null
    var dismissed by remember { mutableStateOf<Int?>(null) }
    val suggestions = if (typing != null && typing.start != dismissed) linkSuggestions(typing.query, notesIndex, note.id) else emptyList()

    CompositionLocalProvider(LocalCodeKeys provides keys, LocalFormatBar provides formatBar) {
        var assistantHeight by remember { mutableStateOf(0.dp) }
        Box(Modifier.fillMaxSize()) {
            // Room at the end for the Assistant's panel while it's open, so nothing stays hidden under it.
            PageColumn(Modifier.fillMaxSize().verticalScroll(rememberRestoredScrollState(note.id)).padding(bottom = 96.dp + if (assistant) assistantHeight else 0.dp)) {
                var isShared by remember(note.id) { mutableStateOf(false) }
                LaunchedEffect(note.id, sharing) {
                    isShared = runCatching { app.pervestiga.data.Shares.get(note.id) != null }.getOrDefault(false)
                }
                val width = screenWidthDp()
                TopBar(
                    { scope.launch { registry.flushAll(); nav.home() } },
                    back = project?.let { p -> p.name to { nav.project(p.id) } } ?: ("All notes" to { nav.home() }),
                    compactBack = true,
                ) {
                    SaveIndicator(registry, online, compact = width < 600) { scope.launch { registry.flushAll() } }
                    // Phones: the icon goes first below 400dp so the bar fits (the web hides it below 360px).
                    FilledBtn(
                        "Assistant", { assistant = true }, variant = ButtonVariant.Soft, small = true,
                        icon = if (width < 400) null else Icons.Chat,
                        padding = if (width >= 600) null else if (width < 360) 10.dp else 12.dp,
                    )
                    // Order matches web: SaveIndicator, Assistant, Share (with "Shared" indicator), Preview, Map view. Each named, never a bare icon.
                    LabeledAction(Icons.Link, if (isShared) "Shared" else "Share", { scope.launch { registry.flushAll(); sharing = true } }, tint = if (isShared) t.fg else t.muted)
                    LabeledAction(if (preview) Icons.Pen else Icons.Eye, if (preview) "Edit" else "Preview", { preview = !preview })
                    LabeledAction(Icons.Map, if (width < 600) "Map" else "Map view", { scope.launch { registry.flushAll(); nav.navigate(mapRoute(note.id, 1)) } }, description = "Map view")
                }

                if (path.isNotEmpty()) {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        path.forEachIndexed { i, n ->
                            if (i > 0) Text("›", style = Type.xs, color = t.faint)
                            TextBtn(displayTitle(n.title), { openNote(n.id) }, Modifier.widthIn(max = 220.dp), style = Type.xs)
                        }
                    }
                }

                BasicTextField(
                    value = title,
                    onValueChange = { title = it.replace("\n", " ").take(200) },
                    textStyle = Type.title.copy(color = t.fg),
                    cursorBrush = SolidColor(t.fg),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { runCatching { body.focus.requestFocus() } }),
                    modifier = Modifier.fillMaxWidth().padding(top = if (path.isEmpty()) 24.dp else 8.dp).focusRequester(titleFocus).semantics { contentDescription = "Title" },
                    decorationBox = { inner -> Box { if (title.isEmpty()) Text("Title", style = Type.title.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic), color = t.faint); inner() } },
                )

                // Compact horizontal metadata chip row under title (matching web's note-view.tsx): Outcome, Project, Parent (when set).
                var choosingOutcome by remember { mutableStateOf(false) }
                Row(
                    Modifier.padding(top = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Outcome chip dropdown with status dot
                    Box {
                        val outLabel = OUTCOME_CHOICES.firstOrNull { it.value == outcome }?.label ?: "Open"
                        Row(
                            Modifier.heightIn(min = 36.dp).plainClick { choosingOutcome = true }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            when (outcome) {
                                Outcome.Success -> OutcomeDot(true, "Success")
                                Outcome.Failed -> OutcomeDot(false, "Failed")
                                else -> Box(Modifier.size(6.dp).background(t.faint, androidx.compose.foundation.shape.CircleShape))
                            }
                            Text(outLabel, style = Type.xs, color = if (outcome != null) t.fg else t.muted)
                        }
                        DropdownMenu(expanded = choosingOutcome, onDismissRequest = { choosingOutcome = false }, containerColor = t.bg) {
                            OUTCOME_CHOICES.forEach { choice ->
                                DropdownMenuItem(
                                    text = { Text(choice.label, style = Type.sm, color = if (choice.value == outcome) t.fg else t.muted) },
                                    onClick = { choosingOutcome = false; mark(choice.value) },
                                )
                            }
                        }
                    }

                    // Project chip dropdown with folder icon
                    Box {
                        TextBtn(project?.name ?: "No project", { choosingProject = true }, Modifier.widthIn(max = 200.dp), style = Type.xs, icon = Icons.Folder)
                        DropdownMenu(expanded = choosingProject, onDismissRequest = { choosingProject = false }, containerColor = t.bg) {
                            DropdownMenuItem(text = { Text("None", style = Type.sm, color = if (projectId == null) t.fg else t.muted) }, onClick = { choosingProject = false; move(null) })
                            projects.value.orEmpty().forEach { p ->
                                DropdownMenuItem(text = { Text(p.name, style = Type.sm, color = if (p.id == projectId) t.fg else t.muted) }, onClick = { choosingProject = false; move(p.id) })
                            }
                        }
                    }

                    // Parent chip (shown only when a parent exists; otherwise set via bottom "Move" action)
                    if (parent != null) {
                        TextBtn("In ${displayTitle(parent.title)}", { picking = !picking }, Modifier.widthIn(max = 200.dp), style = Type.xs)
                    }
                }
                val metaError = moveError ?: parentError ?: outcomeError
                metaError?.let { Text(it, style = Type.xs, color = t.fail) }
                if (picking) ParentPicker(note.id, notesIndex, parentId, onPick = ::reparent, onClose = { picking = false })

                Box(Modifier.bringIntoViewRequester(bodyAt)) {
                    if (preview) {
                        RenderedBody(body.text, notesIndex) { openNote(it) }
                    } else {
                        MarkdownBlockEditor(body, NOTE_LABEL, Modifier.padding(top = 16.dp))
                    }
                }

                // Code
                Column(Modifier.padding(top = 40.dp).semantics { contentDescription = "Code" }) {
                    val shown = cells.value.orEmpty()
                    if (openAt != null && !openedAt && shown.any { it.id == openAt }) LaunchedEffect(openAt) {
                        kotlinx.coroutines.delay(150) // the cells are laid out
                        openedAt = true
                        jumpTo[openAt]?.bringIntoView()
                    }
                    if (shown.isNotEmpty()) CellsBar(
                        shown, runAll, runAllFailed,
                        onGo = ::goToCell,
                        onRunAll = {
                            runAllJob = scope.launch {
                                runAllFailed = null
                                val order = shown.withIndex().filter { (_, c) -> runsOnDevice(c.language) || runsOnServer(c.language) }
                                try {
                                    for ((k, iv) in order.withIndex()) {
                                        runAll = (k + 1) to order.size
                                        val c = controls[iv.value.id] ?: continue
                                        val ended = runCatching { c.run() }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; app.pervestiga.core.RunOutcome.Error }
                                        if (ended == app.pervestiga.core.RunOutcome.Error || ended == app.pervestiga.core.RunOutcome.Timeout) { runAllFailed = iv.value.id to (iv.index + 1); break }
                                        if (ended == app.pervestiga.core.RunOutcome.Stopped) break
                                    }
                                } finally {
                                    runAll = null
                                }
                            }
                        },
                        onStop = { runAllJob?.cancel(); controls.values.forEach { it.stop() } },
                        onDismissFailed = { runAllFailed = null },
                    )
                    // Contents, as Jupyter's: the headings written in the note's text and in each cell's notes.
                    NoteContents(app.pervestiga.core.contents(body.text, shown.map { Triple(it.id, it.noteBefore, it.noteAfter) }, shown.map { it.filename })) { item ->
                        scope.launch {
                            when (val p = item.place) {
                                is app.pervestiga.core.ContentsPlace.Body -> bodyAt.bringIntoView()
                                is app.pervestiga.core.ContentsPlace.InCell -> jumpTo[p.id]?.bringIntoView()
                            }
                        }
                    }
                    shown.forEachIndexed { i, s ->
                        androidx.compose.runtime.key(s.id) {
                            Box(Modifier.bringIntoViewRequester(jumpTo.getOrPut(s.id) { androidx.compose.foundation.relocation.BringIntoViewRequester() }))
                            CodeCell(s, i, outcome, registry, preview, notesIndex, ::openNote, { sid, n -> scope.launch { registry.flushAll(); nav.navigate(outputRoute(note.id, sid, n)) } }, onControls)
                        }
                    }
                    Row(Modifier.fillMaxWidth().topLine(t.line), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        TextBtn("Add code", { scope.launch { runCatching { Backend.createEmptyCell(note.id, count) }.onFailure { uploadError = Accounts.message(it, "upload") } } })
                        TextBtn("Upload file", upload)
                    }
                    ErrorLine(uploadError, onDismiss = { uploadError = null })
                }

                cells.value?.let { cs -> RunsSection(note.id, cs, onGoToCell = ::goToCell, onPutBack = { id, code -> controls[id]?.putBack(code); goToCell(id) }) }

                NoteList("Sub-notes", subNotes, empty = null, onOpen = ::openNote) {
                    TextBtn("New sub-note", {
                        scope.launch {
                            registry.flushAll()
                            runCatching { Backend.createNote("", projectId, note.id) }
                                .onSuccess { nav.navigate("note/${it.id}") }
                                .onFailure { attemptError = Accounts.message(it) }
                        }
                    })
                }
                NoteList("Linked from", linkedFrom, empty = "No notes link here.", onOpen = ::openNote)
                if (origin != null) NoteList("Derived from", listOf(origin), empty = null, onOpen = ::openNote)
                NoteList("Attempts", attempts, empty = null, onOpen = ::openNote) {
                    Column {
                        TextBtn("New attempt", ::startAttempt, enabled = !attempting)
                        ErrorLine(attemptError, Modifier.padding(top = 0.dp), onDismiss = { attemptError = null })
                    }
                }

                // The note's own actions, in the open at its end (as the web: Pin, Move, Export, Delete).
                Row(Modifier.padding(top = 40.dp).fillMaxWidth().topLine(t.line).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextBtn(if (pinned) "Unpin" else "Pin", {
                        val next = !pinned
                        pinned = next
                        scope.launch { try { Backend.setPinned(note.id, next) } catch (e: Exception) { pinned = !next; uploadError = Accounts.message(e, "pin") } }
                    }, icon = Icons.Pin)
                    TextBtn("Move", { picking = !picking }, icon = Icons.Folder)
                    TextBtn("Export", { scope.launch { registry.flushAll(); exporting = true } }, icon = Icons.Download)
                    // Deleting asks nothing: Undo shows for a few seconds, and the note waits 30 days in
                    // Recently Deleted, where it can be restored too.
                    TextBtn("Delete", {
                        scope.launch {
                            registry.flushAll()
                            val id = note.id
                            try {
                                Backend.deleteNote(id)
                                UndoOffers.offer("Note moved to Recently deleted.") {
                                    Backend.restoreNote(id)
                                    nav.navigate(noteRoute(id, null))
                                }
                                nav.leaveDeletedNote(projectId)
                            } catch (e: Exception) { uploadError = Accounts.message(e, "delete_note") }
                        }
                    }, icon = Icons.Trash)
                }

            }

            // Pinned above the keyboard: [[ suggestions while typing a link, the body's format bar, or the code symbol row.
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                if (suggestions.isNotEmpty() && typing != null) {
                    Column(Modifier.fillMaxWidth().topLine(t.line).then(Modifier.semantics { contentDescription = "Link suggestions" })) {
                        suggestions.forEach { n ->
                            PageColumn {
                                TextBtn(displayTitle(n.title), {
                                    val next = completeLink(linkBlock.text, typing.start, caret, n)
                                    linkBlock.replace(next.text, next.caret)
                                }, Modifier.fillMaxWidth(), strong = true, style = Type.body)
                            }
                        }
                        PageColumn { TextBtn("Close", { dismissed = typing.start }, style = Type.xs) }
                    }
                } else if (formatBar.target != null && !preview) {
                    formatBar.target?.let { b -> FormatBar(b, onMore = { sheetFor = b }) }
                } else if (keys.target != null) {
                    keys.target?.let { CodeKeysRow(it) }
                } else if (!assistant) {
                    AgentBar(agent, onOpen = { assistant = true })
                }
            }
            sheetFor?.let { b ->
                FormatSheet(
                    onPick = { f -> sheetFor = null; b.apply(f); runCatching { b.focus.requestFocus() } },
                    onDismiss = { sheetFor = null },
                )
            }
            if (assistant) {
                val code = cells.value.orEmpty()
                val lang = assistantLanguage(code.map { it.language })
                CompositionLocalProvider(LocalApplyProposal provides { p ->
                    // A change the Assistant proposed to another note, applied on the user's tap (never twice).
                    val other = Backend.note(p.noteId)?.takeIf { it.deletedAt == null } ?: throw IllegalStateException("That note is gone.")
                    if (other.notes.contains(p.text.trim())) "already"
                    else {
                        Backend.updateNote(p.noteId) { notes(placeNoteText(other.notes, NoteWrite(p.text, p.after)).first) }
                        "applied"
                    }
                }) {
                AssistantSheet(
                    noteId = note.id,
                    language = lang,
                    onInsertCode = { c, codeLanguage ->
                        scope.launch {
                            runCatching { Backend.createCells(note.id, count, listOf(CodeFile("", codeLanguage, c))) }
                                .onFailure { uploadError = Accounts.message(it, "upload") }
                        }
                        assistant = false
                    },
                    onDismiss = { assistant = false },
                    onOpenMemory = memory?.let { m -> { assistant = false; openNote(m.id) } },
                    agent = agent,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    onHeight = { assistantHeight = it },
                )
                }
            }
        }
    }

    if (exporting) ExportDialog(note, cells.value.orEmpty(), onDismiss = { exporting = false })
    if (sharing) ShareDialog(note.id, note.title.ifBlank { "Untitled" }, onDismiss = { sharing = false })
}

/** One row of the note's ⋮ menu: 48dp tall, named for TalkBack by its text. */
@Composable
private fun MenuItem(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, style = Type.sm, color = t.fg) },
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = text },
    )
}

/** Quiet status: "Saved" after a save, "Not saved" on failure, nothing otherwise. */
/**
 * The note body as rendered: the editor's Preview and the read-only landing preview (web: note-parts.tsx).
 * `reserve` keeps the editor's tap-to-type height; read-only views turn it off.
 */
@Composable
fun RenderedBody(text: String, notes: List<NoteIndexItem> = emptyList(), reserve: Boolean = true, onOpenNote: (String) -> Unit = {}) {
    Box(Modifier.padding(top = 16.dp).then(if (reserve) Modifier.heightIn(min = 96.dp) else Modifier)) {
        if (text.isNotBlank()) NoteMarkdown(text, notes, onOpenNote)
        else Text("Nothing written.", style = Type.body, color = t.faint)
    }
}

/**
 * The note's save status, quiet when all is well ("Saving…", "Saved"). A failed save says so with
 * Save now (it is retried by itself too, and as soon as the network is back); offline, it says the
 * edits wait.
 */
@Composable
private fun SaveIndicator(registry: SaveRegistry, online: Boolean, compact: Boolean = false, onSaveNow: () -> Unit) {
    val s by registry.summary.collectAsState()
    val waiting by app.pervestiga.data.Offline.waiting.collectAsState()
    val unsaved = s.state == SaveState.Error || s.state == SaveState.Pending || s.state == SaveState.Saving
    val describe = Modifier.semantics(mergeDescendants = true) { contentDescription = "Save status: " + when {
        waiting > 0 && !online -> "saved on this phone, syncs when online"
        s.state == SaveState.Error -> "not saved" + (s.error?.let { ", $it" } ?: "")
        s.state == SaveState.Saving -> "saving"
        s.state == SaveState.Saved -> "saved"
        else -> "nothing to save"
    } }
    Row(describe, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            // Saved on the phone first: offline, the changes wait there and sync when the network is back.
            waiting > 0 && !online && !unsaved -> {
                Box(Modifier.size(6.dp).background(t.muted, CircleShape))
                if (!compact) Text("Saved on this phone · syncs when online", style = Type.xs, color = t.muted)
            }
            waiting > 0 && !unsaved -> { Spinner(size = 12.dp); if (!compact) Text("Syncing…", style = Type.xs, color = t.faint) }
            s.state == SaveState.Error -> {
                Box(Modifier.size(6.dp).background(t.fail, CircleShape))
                if (!compact) Text("Not saved", style = Type.xs, color = t.fg)
                TextBtn("Save now", onSaveNow, strong = true, style = Type.xs)
            }
            s.state == SaveState.Saving -> { Spinner(size = 12.dp); if (!compact) Text("Saving…", style = Type.xs, color = t.faint) }
            s.state == SaveState.Saved -> if (!compact) Text("Saved", style = Type.xs, color = t.faint)
        }
    }
}

/** A titled list of notes (sub-notes, backlinks), each row a 48dp link. */
@Composable
private fun NoteList(title: String, notes: List<NoteIndexItem>, empty: String?, onOpen: (String) -> Unit, footer: (@Composable () -> Unit)? = null) {
    Column(Modifier.padding(top = 40.dp)) {
        Text(title, style = Type.xs, color = t.muted)
        notes.forEachIndexed { i, n ->
            if (i > 0) Hairline()
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).plainClick { onOpen(n.id) }, contentAlignment = Alignment.CenterStart) {
                Text(displayTitle(n.title), style = Type.body, color = if (n.title.isBlank()) t.muted else t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (notes.isEmpty() && empty != null) Text(empty, Modifier.padding(vertical = 12.dp), style = Type.sm, color = t.faint)
        if (footer != null) Box(Modifier.fillMaxWidth().topLine(t.line)) { footer() }
    }
}

/** Pick a note's parent: search, or choose None. Only notes that keep the tree a tree are offered. */
@Composable
private fun ParentPicker(noteId: String, notes: List<NoteIndexItem>, current: String?, onPick: (String?) -> Unit, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val terms = searchTerms(query)
    val matches = parentCandidates(noteId, notes).filter { n -> n.id != current && terms.all { n.title.lowercase().contains(it) } }.take(8)
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).topLine(t.line).bottomLine(t.line)) {
        UnderlineField(query, { query = it }, "Search notes", Modifier.focusRequester(focus))
        if (current != null) { TextBtn("None", { onPick(null) }, Modifier.fillMaxWidth()); Hairline() }
        matches.forEach { n -> TextBtn(displayTitle(n.title), { onPick(n.id) }, Modifier.fillMaxWidth(), strong = true); Hairline() }
        if (matches.isEmpty()) Text("No notes match.", Modifier.padding(vertical = 12.dp), style = Type.sm, color = t.muted)
        TextBtn("Cancel", onClose)
    }
}

/**
 * Above the cells (the web's CellsBar): each cell's state at a glance as a numbered chip that jumps
 * to it (how its last run ended, or that the code changed since), Run all with its progress and
 * Stop, and where Run all stopped.
 */
@Composable
private fun CellsBar(
    cells: List<app.pervestiga.core.Cell>,
    running: Pair<Int, Int>?,
    failed: Pair<String, Int>?,
    onGo: (String) -> Unit,
    onRunAll: () -> Unit,
    onStop: () -> Unit,
    onDismissFailed: () -> Unit,
) {
    val firstBad = app.pervestiga.core.firstFailed(cells.map { app.pervestiga.core.cellState(it.content, it.lastRun) })
    val runnable = cells.any { runsOnDevice(it.language) || runsOnServer(it.language) }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (firstBad != null && running == null && failed == null) {
                TextBtn("Cell $firstBad failed. Go to it", { onGo(cells[firstBad - 1].id) }, style = Type.sm)
            } else {
                Text("${cells.size} code ${if (cells.size == 1) "cell" else "cells"}", style = Type.xs, color = t.muted)
            }
            Spacer(Modifier.weight(1f))
            if (runnable) {
                if (running != null) FilledBtn("Stop", onStop, variant = ButtonVariant.Neutral, small = true, icon = Icons.Stop)
                else FilledBtn("Run all", onRunAll, variant = ButtonVariant.Soft, small = true, icon = Icons.Play)
            }
        }
        if (running != null) Working("Running cell ${running.first} of ${running.second}")
        if (failed != null && running == null) Notice(
            "Cell ${failed.second} failed, so the cells after it didn’t run.",
            actions = listOf(NoticeAction("Go to cell ${failed.second}") { onGo(failed.first) }),
            onDismiss = onDismissFailed,
        )
    }
}



/** The note's Contents: its headings (as Jupyter's) and every code cell under the heading above it; folded until tapped. */
@Composable
private fun NoteContents(items: List<app.pervestiga.core.ContentsItem>, onGo: (app.pervestiga.core.ContentsItem) -> Unit) {
    if (items.size < 2) return
    var open by remember { mutableStateOf(false) }
    val top = items.minOf { it.level }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).card(radius = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Contents", style = Type.sm, color = t.muted, modifier = Modifier.weight(1f))
            BjIcon(Icons.Chevron, tint = t.faint, size = 14.dp, modifier = Modifier.rotate(if (open) -90f else 90f))
        }
        if (open) Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
            for (it in items) {
                Row(
                    Modifier.fillMaxWidth().clickable { onGo(it) }.padding(start = (8 + (it.level - top) * 14).dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (it.cellId != null) {
                        Text("Cell ${it.n}", style = Type.output.copy(fontSize = Type.xs.fontSize), color = t.faint)
                        if (it.text.isNotEmpty()) Text("  ${it.text}", style = Type.sm, color = t.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    } else {
                        Text(it.text, style = Type.sm, color = if (it.level == top) t.fg else t.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
