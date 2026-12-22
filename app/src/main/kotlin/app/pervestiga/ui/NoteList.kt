package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import app.pervestiga.core.plainExcerpt
import app.pervestiga.core.searchHit
import app.pervestiga.core.liveNotes
import app.pervestiga.core.recentlyDeleted
import app.pervestiga.core.searchTerms
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.CodeFile
import app.pervestiga.core.KnotState
import app.pervestiga.core.Outcome
import app.pervestiga.core.OutcomeFilter
import app.pervestiga.core.Project
import app.pervestiga.core.displayTitle
import app.pervestiga.core.listDate
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import kotlinx.coroutines.launch

/**
 * Home (no project): project rows, then unfiled notes; search covers every note.
 * Project page: that project's notes; new notes are filed in it. As the web's note-list.tsx.
 */
@Composable
fun NoteListScreen(
    projectId: String?,
    onOpenNote: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onHome: () -> Unit,
    onSettings: () -> Unit,
    onProjectGone: () -> Unit,
    /** Opens a note at a cell (a search result found its words there). */
    onOpenNoteAt: (String, String?) -> Unit = { id, _ -> onOpenNote(id) },
    onOpenRecentlyDeleted: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val charge = rememberRowCharge()
    val openUri = androidx.compose.ui.platform.LocalUriHandler.current
    // Shared with me: read when home shows and whenever the notes change (online; nothing offline).
    val version by app.pervestiga.data.Backend.version.collectAsState()
    var sharedWithMe by remember { mutableStateOf<List<app.pervestiga.data.SharedWithMe>>(emptyList()) }
    if (projectId == null) androidx.compose.runtime.LaunchedEffect(version) { runCatching { app.pervestiga.data.Shares.sharedWithMe() }.onSuccess { sharedWithMe = it } }
    var query by rememberSaveable { mutableStateOf("") }
    var outcome by rememberSaveable { mutableStateOf(OutcomeFilter.All) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf<String?>(null) } // "new" | "rename"
    var confirmDelete by remember { mutableStateOf(false) }

    // Searching or filtering on Home looks across every note, not just the unfiled ones.
    val searching = query.isNotBlank() || outcome != OutcomeFilter.All
    val listScope = when {
        projectId != null -> Backend.Scope(projectId = projectId, outcome = outcome)
        searching -> Backend.Scope(outcome = outcome)
        else -> Backend.Scope(unfiled = true, outcome = outcome)
    }
    val notes = rememberLive(query, listScope) { Backend.notes(query, listScope) }
    val projects = rememberLive { Backend.projects() }
    val index = rememberLive { Backend.noteIndex() }
    val titleOf = index.value.orEmpty().associate { it.id to displayTitle(it.title) }
    val project: Project? = projectId?.let { id -> projects.value?.firstOrNull { it.id == id } }
    // The phone's copy gives each row its opening words and cell count, and each project its note count.
    val copy by app.pervestiga.data.Offline.data.collectAsState()
    // Each note's excerpt is worked out once per version of the note, so a change re-reads one.
    val excerpts = remember { HashMap<String, Pair<app.pervestiga.core.Note, String>>() }
    val details = remember(copy) {
        val cells = copy.cells.values.groupingBy { it.noteId }.eachCount()
        copy.notes.mapValues { (id, e) ->
            val kept = excerpts[id]?.takeIf { it.first === e }?.second ?: plainExcerpt(e.notes, 140).also { excerpts[id] = e to it }
            kept to (cells[id] ?: 0)
        }
    }
    val perProject = remember(copy) { copy.liveNotes().groupingBy { it.projectId }.eachCount() }
    val projectName = projects.value.orEmpty().associate { it.id to it.name }

    fun act(action: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { action() } catch (e: Exception) { error = Accounts.message(e) } finally { busy = false }
        }
    }

    val newNote = { act { onOpenNote(Backend.createNote("", projectId).id) } }
    val upload = rememberFilePicker(onError = { error = it }) { files: List<CodeFile> ->
        act {
            val note = Backend.createNote(files.joinToString(", ") { it.filename }.take(200), projectId)
            Backend.createCells(note.id, 0, files)
            onOpenNote(note.id)
        }
    }
    val showProjects = projectId == null && !searching

    // An experiment's Assistant memory is opened from the Assistant, not listed as a note of its own.
    val list = notes.value?.filterNot { app.pervestiga.core.isMemoryNote(it.title, it.parentId) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 64.dp)) {
        item {
            PageColumn {
                TopBar(onHome = onHome, back = if (projectId != null) "All notes" to onHome else null) {
                    // The main places are in the tab bar (TabBar); Settings is the avatar.
                    AccountButton(onSettings)
                }
                if (projectId != null) Eyebrow("Project", Modifier.padding(top = 8.dp))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(if (projectId != null) project?.name.orEmpty() else "All notes", Modifier.weight(1f), style = Type.h1, color = t.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (projectId != null) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TextBtn("Rename", { prompt = "rename" })
                        TextBtn("Delete", { confirmDelete = true })
                    }
                }
                val liveOwnCount = copy.notes.values.count { it.deletedAt == null && !app.pervestiga.core.isMemoryNote(it.title, it.parentId) }
                val count = when {
                    searching -> list?.size ?: 0
                    projectId != null -> perProject[projectId] ?: 0
                    else -> liveOwnCount
                }
                if (liveOwnCount > 0 || searching) Muted(
                    when {
                        searching -> "$count ${if (count == 1) "note matches" else "notes match"}"
                        else -> "$count ${if (count == 1) "note" else "notes"}" + if (projectId == null && copy.projects.isNotEmpty()) " · ${copy.projects.size} ${if (copy.projects.size == 1) "project" else "projects"}" else ""
                    },
                    Modifier.padding(top = 4.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledBtn("New note", { newNote() }, Modifier.weight(1f), enabled = !busy, icon = Icons.Plus)
                    FilledBtn("Import", upload, variant = ButtonVariant.Soft, icon = Icons.Upload)
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BjIcon(Icons.Search, tint = t.faint)
                    UnderlineField(
                        query, { query = it },
                        if (project != null) "Search ${project.name}" else "Search titles, notes and code",
                        Modifier.weight(1f),
                        keyboard = KeyboardOptions(imeAction = ImeAction.Search),
                    )
                }
                Segmented(OutcomeFilter.entries.map { it to it.label }, outcome, { outcome = it }, Modifier.padding(top = 8.dp))
                ErrorLine(
                    error ?: notes.error,
                    actions = if (error == null && notes.error != null) listOf(NoticeAction("Try again") { Backend.changed() }) else emptyList(),
                    onDismiss = if (error != null) ({ error = null }) else null,
                )
            }
        }
        if (showProjects) {
            item { PageColumn { Eyebrow("Projects", Modifier.padding(top = 28.dp, bottom = 10.dp)); Hairline() } }
            items(projects.value.orEmpty(), key = { "project-" + it.id }) { p -> PageColumn { ProjectRow(p.name, perProject[p.id] ?: 0) { onOpenProject(p.id) } } }
            item { PageColumn { NewProjectRow(enabled = !busy) { prompt = "new" } } }
            // Notes others shared with you (added by username, or opened through their link signed in): they open at their shared page.
            val invites = sharedWithMe.filter { it.pending }
            if (invites.isNotEmpty()) {
                item { PageColumn { Eyebrow("Invitations", Modifier.padding(top = 18.dp, bottom = 6.dp)) } }
                items(invites, key = { "invite-" + it.noteId }) { n ->
                    PageColumn {
                        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).card().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text("${n.author?.let { "@$it" } ?: "Someone"} shared “${n.title.ifBlank { "Untitled" }}” with you", Modifier.plainClick { openUri.openUri(app.pervestiga.data.Shares.link(n.token)) }, style = Type.sm, color = t.fg)
                            var answering by remember { mutableStateOf<Boolean?>(null) }
                            var inviteErr by remember { mutableStateOf<String?>(null) }
                            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                FilledBtn("Accept", {
                                    answering = true; inviteErr = null
                                    scope.launch {
                                        try {
                                            app.pervestiga.data.Shares.respond(n.noteId, true)
                                            runCatching { app.pervestiga.data.Shares.sharedWithMe() }.onSuccess { sharedWithMe = it }
                                        } catch (e: Exception) {
                                            inviteErr = Accounts.message(e, "share")
                                        } finally { answering = null }
                                    }
                                }, small = true, loading = answering == true, enabled = answering == null)
                                TextBtn(if (answering == false) "Declining…" else "Decline", {
                                    answering = false; inviteErr = null
                                    scope.launch {
                                        try {
                                            app.pervestiga.data.Shares.respond(n.noteId, false)
                                            runCatching { app.pervestiga.data.Shares.sharedWithMe() }.onSuccess { sharedWithMe = it }
                                        } catch (e: Exception) {
                                            inviteErr = Accounts.message(e, "share")
                                        } finally { answering = null }
                                    }
                                }, enabled = answering == null)
                            }
                            inviteErr?.let { Notice(it, Modifier.padding(top = 8.dp), onDismiss = { inviteErr = null }) }
                        }
                    }
                }
            }
            val kept = sharedWithMe.filter { !it.pending }
            if (kept.isNotEmpty()) {
                item { PageColumn { Eyebrow("Shared with me", Modifier.padding(top = 18.dp, bottom = 2.dp)) } }
                items(kept, key = { "shared-" + it.noteId }) { n ->
                    PageColumn {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).plainClick { openUri.openUri(app.pervestiga.data.Shares.link(n.token)) }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(n.title.ifBlank { "Untitled" }, style = Type.body, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(n.author?.let { "@$it" } ?: "Someone", style = Type.xs, color = t.faint, maxLines = 1)
                            }
                            BjIcon(Icons.Chevron, tint = t.faint, size = 14.dp)
                        }
                    }
                }
            }
        }
        if (list != null && list.isEmpty()) {
            item {
                PageColumn {
                    if (searching) {
                        Muted("Nothing matches.", Modifier.padding(vertical = 40.dp))
                    } else {
                        Column(Modifier.padding(vertical = 40.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(if (projectId != null) "No notes in this project yet." else "Your first experiment starts here.", style = Type.xl.copy(fontSize = 26.sp), color = t.fg)
                            Muted("A note is one experiment: what you expect, the code, its output, and what happened. Start with New note, or Import to begin from a script or notebook you already have.")
                        }
                    }
                }
            }
        }
        val sections = if (searching) listOf("" to list.orEmpty()) else app.pervestiga.core.listSections(list.orEmpty())
        // One line runs down through every note (the web's Conductor), and how its branch ends says how that
        // note went: reached, broken off, or not said yet. It's as heavy as what still hangs from it.
        val total = sections.sumOf { it.second.size }
        var passed = 0
        var row = 0
        sections.forEach { (heading, rows) ->
        val before = passed
        if (heading.isNotEmpty()) {
            val i = row++
            item(key = "heading-$heading") { PageColumn { Eyebrow(heading, Modifier.fillMaxWidth().wired(i, null, total - before, charge).padding(top = if (before == 0) 28.dp else 34.dp, bottom = 6.dp)) } }
        }
        val first = row
        passed += rows.size
        row += rows.size
        itemsIndexed(rows, key = { _, it -> it.id }) { n, e ->
            PageColumn {
                val (excerpt, cellCount) = details[e.id] ?: ("" to 0)
                val pid = copy.notes[e.id]?.projectId
                // Searching: where this note matched (the line, and the cell it's in).
                val hit = if (query.isBlank()) null else remember(copy, query, e.id) { copy.searchHit(e.id, searchTerms(query)) }
                val went = Outcome.of(e.outcome)
                Column(
                    Modifier.fillMaxWidth().plainClick { onOpenNoteAt(e.id, hit?.cellId) }
                        .semantics(mergeDescendants = true) { went?.let { stateDescription = it.label } } // said in words for TalkBack
                        .wired(first + n, when (went) { Outcome.Success -> KnotState.Ok; Outcome.Failed -> KnotState.Failed; null -> KnotState.None }, total - before - n, charge, line = 22.dp, top = 16.dp)
                        .padding(vertical = 16.dp),
                ) {
                    val parent = e.parentId?.let(titleOf::get)
                    Text(
                        buildAnnotatedString {
                            if (parent != null) withStyle(SpanStyle(color = t.faint)) { append("$parent › ") }
                            append(displayTitle(e.title))
                        },
                        style = Type.body.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = if (e.title.isBlank()) FontWeight.Normal else FontWeight.Medium),
                        color = if (e.title.isBlank()) t.faint else t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (hit != null) HitLine(hit, searchTerms(query))
                    else if (excerpt.isNotEmpty()) Text(excerpt, Modifier.padding(top = 3.dp), style = Type.sm, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (projectId == null && pid != null && projectName[pid] != null) Meta(Icons.Folder, projectName[pid]!!)
                        if (cellCount > 0) Meta(Icons.Code, "$cellCount ${if (cellCount == 1) "cell" else "cells"}")
                        Text(listDate(e.updatedAt), style = Type.xs, color = t.faint, maxLines = 1)
                    }
                }
            }
        }
        }
        // Recently Deleted, only when something is in it (as Apple Notes shows its folder).
        val deletedCount = copy.recentlyDeleted().size
        if (projectId == null && !searching && deletedCount > 0) item(key = "recently-deleted") {
            PageColumn { TextBtn("Recently deleted · $deletedCount", onOpenRecentlyDeleted, modifier = Modifier.padding(top = 28.dp)) }
        }
    }

    when (prompt) {
        "new" -> PromptDialog("Project name", "") { name ->
            prompt = null
            if (!name.isNullOrBlank()) act { Backend.createProject(name) }
        }
        "rename" -> PromptDialog("Rename project", project?.name.orEmpty()) { name ->
            prompt = null
            if (project != null && !name.isNullOrBlank() && name.trim() != project.name) act { Backend.renameProject(project.id, name) }
        }
    }
    if (confirmDelete && project != null) {
        ConfirmDialog("Delete “${project.name}”? Its notes stay, unfiled.") { ok ->
            confirmDelete = false
            if (ok) act { Backend.deleteProject(project.id); onProjectGone() }
        }
    }
}

/** A small fact under a note's title: an icon and a few words. */
@Composable
private fun Meta(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        BjIcon(icon, tint = t.faint, size = 13.dp)
        Text(text, style = Type.xs, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A project: a folder, its name, how many notes. */
@Composable
private fun ProjectRow(name: String, notes: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).plainClick(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BjIcon(Icons.Folder, size = 17.dp, tint = t.muted)
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.body.copy(lineHeight = 19.sp, fontWeight = FontWeight.Medium), color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$notes ${if (notes == 1) "note" else "notes"}", Modifier.padding(top = 2.dp), style = Type.xs, color = t.faint)
        }
        BjIcon(Icons.Chevron, tint = t.faint, size = 15.dp)
    }
    Hairline()
}

/** After the projects: plain words that make a new project. */
@Composable
private fun NewProjectRow(enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).plainClick(enabled = enabled, onClick = onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BjIcon(Icons.Plus, tint = t.muted, size = 17.dp)
        Text("New project", style = Type.sm, color = t.muted)
    }
    Hairline()
}

/** Where a search matched (the web's HitLine): which cell and line, then the line with the words marked. */
@Composable
private fun HitLine(hit: app.pervestiga.core.SearchHit, terms: List<String>) {
    val words = terms.map { it.lowercase() }.filter { it.isNotEmpty() }
    val where = if (hit.where == "note") "Note, line ${hit.lineNo}" else "Cell ${hit.cell}" + (if (hit.filename.isNotEmpty()) " · ${hit.filename}" else "") + (if (hit.where == "cell note") " · its notes" else "") + ", line ${hit.lineNo}"
    val mark = t.fg.copy(alpha = 0.15f)
    val fg = t.fg
    val text = buildAnnotatedString {
        val low = hit.line.lowercase()
        var i = 0
        while (i < hit.line.length) {
            val next = words.map { it to low.indexOf(it, i) }.filter { it.second >= 0 }.minByOrNull { it.second }
            if (next == null) { append(hit.line.substring(i)); break }
            if (next.second > i) append(hit.line.substring(i, next.second))
            withStyle(SpanStyle(background = mark, color = fg)) { append(hit.line.substring(next.second, next.second + next.first.length)) }
            i = next.second + next.first.length
        }
    }
    Column(Modifier.padding(top = 4.dp)) {
        Text(where, style = Type.xs.copy(fontSize = 11.sp), color = t.faint)
        Text(
            text,
            Modifier.padding(top = 2.dp).fillMaxWidth().background(t.raise, CutMd).border(1.dp, t.line, CutMd).padding(horizontal = 8.dp, vertical = 4.dp),
            style = if (hit.where == "code") Type.code.copy(fontSize = 12.sp) else Type.sm.copy(fontSize = 13.sp), color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

