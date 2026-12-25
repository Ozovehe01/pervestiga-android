package app.pervestiga.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Offline first, the pure part. The phone keeps its own copy of the account's notes, code cells
// and projects (LocalData), and every change is made there first and queued (the outbox) to be
// sent to the server in order when there is a connection. So a note opens, changes and saves with
// no network at all; nothing waits on the server. What the server sends back replaces the copy,
// except for anything a queued change still has to reach it with (the phone's edit wins until it
// is sent: one person's account, the latest edit is the one they made). The app keeps LocalData in
// a file and sends the outbox (app/data/Offline.kt).
//
// Only what its owner chose to sync is in the account. Every other note is the phone's own
// (LocalData.phone), with an account or without: it is never queued, nothing from the server touches
// it, and it stays that way after signing in and out. It joins the account when its owner says so
// (toAccount), and leaves it again the same way (toPhone).

/** Who a note made without an account belongs to: this phone. */
const val PHONE_OWNER = "00000000-0000-0000-0000-000000000000"

/** A change waiting to reach the server, in the order it was made. Ids are made on the phone. */
@Serializable
sealed interface Op {
    @Serializable @SerialName("note.create") data class CreateNote(val note: Note) : Op
    /** Only the keys present are written (title, notes, project_id, parent_id, outcome, pinned_at, deleted_at; null clears). */
    @Serializable @SerialName("note.patch") data class PatchNote(val id: String, val fields: JsonObject) : Op
    @Serializable @SerialName("note.delete") data class DeleteNote(val id: String) : Op
    @Serializable @SerialName("cells.create") data class CreateCells(val rows: List<Cell>) : Op
    /** language, content, note_before, note_after or last_run. */
    @Serializable @SerialName("cell.patch") data class PatchCell(val id: String, val fields: JsonObject) : Op
    @Serializable @SerialName("cell.delete") data class DeleteCell(val id: String) : Op
    @Serializable @SerialName("project.create") data class CreateProject(val project: Project) : Op
    @Serializable @SerialName("project.rename") data class RenameProject(val id: String, val name: String) : Op
    @Serializable @SerialName("project.delete") data class DeleteProject(val id: String) : Op
    /** A note that left the account comes back to it, as it is here when this is sent. [since]: until when its copy there was known. */
    @Serializable @SerialName("note.join") data class JoinNote(val id: String, val since: String) : Op
}

/** The phone's copy of the account, and the changes still to send. */
@Serializable
data class LocalData(
    val notes: Map<String, Note> = emptyMap(),
    val cells: Map<String, Cell> = emptyMap(),
    val projects: List<Project> = emptyList(),
    val username: String? = null,
    val outbox: List<Op> = emptyList(),
    /** When the whole account was last read from the server (ISO); null before the first time. */
    val syncedAt: String? = null,
    /** The notes and projects that are on this phone alone, by id. */
    val phone: Set<String> = emptySet(),
    /** Notes that no longer sync though the account has a copy of them, and until when that copy was known. The copy is left alone, and not shown here. */
    val apart: Map<String, String> = emptyMap(),
    /** Every note on this phone syncs, the ones still to come too. */
    val all: Boolean = false,
)

/** Whether a note is on this phone alone. */
fun LocalData.onPhone(noteId: String): Boolean = noteId in phone

/** Whether the account's copy of a note is nothing to this phone. */
private fun LocalData.aside(noteId: String) = noteId in phone || noteId in apart

/** Whether a cell's note is on this phone alone. */
fun LocalData.cellOnPhone(cellId: String): Boolean = cells[cellId]?.noteId in phone

private val opJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { this[key] !is JsonNull }?.contentOrNull

/** The ids a queued change is about (a note, a cell, a project), and the note a cell change is in. */
fun Op.ids(data: LocalData): Set<String> = when (this) {
    is Op.CreateNote -> setOf(note.id)
    is Op.PatchNote -> setOf(id)
    is Op.DeleteNote -> setOf(id)
    is Op.CreateCells -> rows.flatMap { listOf(it.id, it.noteId) }.toSet()
    is Op.PatchCell -> setOfNotNull(id, data.cells[id]?.noteId)
    is Op.DeleteCell -> setOfNotNull(id, data.cells[id]?.noteId)
    is Op.CreateProject -> setOf(project.id)
    is Op.RenameProject -> setOf(id)
    is Op.DeleteProject -> setOf(id)
    is Op.JoinNote -> setOf(id)
}

/** Every id a queued change still has to reach the server with; a cell whose run's files are still on their way there is one. */
fun LocalData.pendingIds(): Set<String> =
    outbox.flatMapTo(HashSet()) { it.ids(this) }.also { ids -> cells.values.forEach { if (it.lastRun?.madeHere() == true && it.noteId !in phone) ids += it.id } }

/** Whether something of a note is still on its way to the account. */
fun LocalData.waits(noteId: String): Boolean = outbox.any { noteId in it.ids(this) }

/** Keys that change where a note shows, not what it says: they leave its edit time (as the server's notes_touch). */
private val NOT_EDITS = setOf("pinned_at", "deleted_at")

private fun Note.patched(f: JsonObject, now: String) = copy(
    title = if ("title" in f) f.str("title").orEmpty() else title,
    notes = if ("notes" in f) f.str("notes").orEmpty() else notes,
    projectId = if ("project_id" in f) f.str("project_id") else projectId,
    parentId = if ("parent_id" in f) f.str("parent_id") else parentId,
    outcome = if ("outcome" in f) f.str("outcome") else outcome,
    pinnedAt = if ("pinned_at" in f) f.str("pinned_at") else pinnedAt,
    deletedAt = if ("deleted_at" in f) f.str("deleted_at") else deletedAt,
    updatedAt = if (f.keys.all { it in NOT_EDITS }) updatedAt else now,
)

private fun Cell.patched(f: JsonObject, now: String) = copy(
    language = if ("language" in f) f.str("language") ?: language else language,
    content = if ("content" in f) f.str("content").orEmpty() else content,
    noteBefore = if ("note_before" in f) f.str("note_before").orEmpty() else noteBefore,
    noteAfter = if ("note_after" in f) f.str("note_after").orEmpty() else noteAfter,
    lastRun = if ("last_run" in f) f["last_run"].let { v -> if (v == null || v is JsonNull) null else opJson.decodeFromJsonElement(LastRun.serializer(), v) } else lastRun,
    updatedAt = now,
)

/**
 * Makes a change on the phone's copy and queues it. A patch right after another patch of the same
 * note or cell joins it (typing makes many; one send is enough). What is on this phone alone isn't
 * queued: with [here], a note or project made now is one of those, as is a note made under another
 * or in a project that is.
 */
fun LocalData.apply(op: Op, now: String, here: Boolean = false): LocalData {
    val changed = when (op) {
        is Op.CreateNote -> copy(notes = notes + (op.note.id to op.note))
        is Op.PatchNote -> notes[op.id]?.let { copy(notes = notes + (op.id to it.patched(op.fields, now))) } ?: this
        is Op.DeleteNote -> copy(
            notes = (notes - op.id).mapValues { (_, e) -> if (e.parentId == op.id) e.copy(parentId = null) else e },
            cells = cells.filterValues { it.noteId != op.id },
        )
        is Op.CreateCells -> copy(cells = cells + op.rows.associateBy { it.id })
        is Op.PatchCell -> cells[op.id]?.let { copy(cells = cells + (op.id to it.patched(op.fields, now))) } ?: this
        is Op.DeleteCell -> copy(cells = cells - op.id)
        is Op.CreateProject -> copy(projects = (projects + op.project).sortedBy { it.name.lowercase() })
        is Op.RenameProject -> copy(projects = projects.map { if (it.id == op.id) it.copy(name = op.name) else it }.sortedBy { it.name.lowercase() })
        is Op.DeleteProject -> copy(
            projects = projects.filter { it.id != op.id },
            notes = notes.mapValues { (_, e) -> if (e.projectId == op.id) e.copy(projectId = null) else e },
        )
        is Op.JoinNote -> this
    }
    val mine = when (op) {
        // The Assistant's memory of a note is where the note is.
        is Op.CreateNote -> if (isMemory(op.note) && op.note.parentId in notes) { if (op.note.parentId in phone) phone + op.note.id else phone }
            else if (here || op.note.parentId in phone || op.note.projectId in phone) phone + op.note.id else phone
        is Op.CreateProject -> if (here) phone + op.project.id else phone
        is Op.DeleteNote -> phone - op.id
        is Op.DeleteProject -> phone - op.id
        else -> phone
    }
    return when (op) {
        is Op.CreateNote -> op.note.id in mine
        is Op.PatchNote -> op.id in phone
        is Op.DeleteNote -> op.id in phone
        is Op.CreateCells -> op.rows.all { it.noteId in phone }
        is Op.PatchCell -> cellOnPhone(op.id)
        is Op.DeleteCell -> cellOnPhone(op.id)
        is Op.CreateProject -> op.project.id in mine
        is Op.RenameProject -> op.id in phone
        is Op.DeleteProject -> op.id in phone
        is Op.JoinNote -> false
    }.let { only -> changed.copy(phone = mine).let { if (only) it else if (op is Op.PatchNote) it.queuePatch(op) else it.queue(op) } }
}

private fun LocalData.queue(op: Op): LocalData {
    val last = outbox.lastOrNull()
    return copy(outbox = when {
        op is Op.PatchNote && last is Op.PatchNote && last.id == op.id -> outbox.dropLast(1) + Op.PatchNote(op.id, JsonObject(last.fields + op.fields))
        op is Op.PatchCell && last is Op.PatchCell && last.id == op.id -> outbox.dropLast(1) + Op.PatchCell(op.id, JsonObject(last.fields + op.fields))
        else -> outbox + op
    })
}

/**
 * A change to a note of the account that points at something on this phone alone: a project it is
 * filed in joins the account first (a name, nothing more), and the note it is put under stays a
 * matter of this phone.
 */
private fun LocalData.queuePatch(op: Op.PatchNote): LocalData {
    val with = op.fields.str("project_id")?.let { projectToAccount(it) } ?: this
    val fields = if (op.fields.str("parent_id") in phone) JsonObject(op.fields - "parent_id") else op.fields
    return if (fields.isEmpty()) with else with.queue(Op.PatchNote(op.id, fields))
}

private fun LocalData.projectToAccount(id: String): LocalData =
    projects.firstOrNull { it.id == id && id in phone }?.let { copy(phone = phone - id).queue(Op.CreateProject(it)) } ?: this

private fun isMemory(n: Note) = isMemoryNote(n.title, n.parentId)

/** A note, and what the Assistant remembers of it: where one goes, the other goes too. */
private fun LocalData.withMemory(noteId: String): List<String> = listOf(noteId) + notes.values.filter { it.parentId == noteId && isMemory(it) }.map { it.id }

/** The files a run made are kept on this phone, not in the account. */
fun LastRun.madeHere(): Boolean = outputs?.dir?.startsWith("$PHONE_OWNER/") == true

/**
 * The note joins the account, at its owner's word: it and its cells are queued as they are now. What
 * its runs drew is kept as files on the phone, which the account can't reach, so those are left out
 * here and sent after it (app/data/Backend.kt). A note the account has a copy of already is compared
 * with it when it is sent (JoinNote).
 */
fun LocalData.toAccount(noteId: String): LocalData = withMemory(noteId).fold(this) { d, id -> d.join(id) }.let { d ->
    // The account's notes that were put under it here are under it there too, now that it is there.
    if (noteId !in phone || noteId !in notes) return d
    d.notes.values.filter { it.parentId == noteId && it.id !in d.phone && it.id !in phone }.fold(d) { a, n -> a.queue(Op.PatchNote(n.id, JsonObject(mapOf("parent_id" to JsonPrimitive(noteId))))) }
}

private fun LocalData.join(noteId: String): LocalData {
    val note = notes[noteId]?.takeIf { noteId in phone } ?: return this
    val with = (note.projectId?.let { projectToAccount(it) } ?: this).let { it.copy(phone = it.phone - noteId) }
    apart[noteId]?.let { return with.copy(apart = apart - noteId).queue(Op.JoinNote(noteId, it)) }
    val rows = cellsOf(noteId).map { c -> if (c.lastRun?.madeHere() == true) c.copy(lastRun = c.lastRun.copy(outputs = null)) else c }
    var d = with.queue(Op.CreateNote(note.copy(parentId = note.parentId?.takeIf { it !in with.phone })))
    if (rows.isNotEmpty()) d = d.queue(Op.CreateCells(rows))
    // A new note is made without these.
    val more = listOfNotNull(
        note.pinnedAt?.let { "pinned_at" to JsonPrimitive(it) },
        note.deletedAt?.let { "deleted_at" to JsonPrimitive(it) },
        note.derivedFrom?.takeIf { it !in phone && it in notes }?.let { "derived_from" to JsonPrimitive(it) },
    )
    return if (more.isEmpty()) d else d.queue(Op.PatchNote(noteId, JsonObject(more.toMap())))
}

/** Every note here joins the account, and the ones still to come do too. */
fun LocalData.allToAccount(): LocalData = phone.fold(this) { d, id -> if (id in notes) d.toAccount(id) else d.projectToAccount(id) }.copy(all = true)

/**
 * The note stays on this phone and no longer syncs. Its copy in the account is left as it is, or goes
 * to Recently Deleted there when its owner asked for that ([delete]).
 */
fun LocalData.toPhone(noteId: String, delete: Boolean, now: String): LocalData =
    if (noteId !in notes || noteId in phone) this else withMemory(noteId).fold(copy(all = false)) { d, id -> d.leave(id, delete, now) }

private fun LocalData.leave(id: String, delete: Boolean, now: String): LocalData {
    val mine = cellsOf(id).mapTo(HashSet()) { it.id } + id
    val never = outbox.any { it is Op.CreateNote && it.note.id == id } // it isn't there yet
    val waits = outbox.filterNot { op -> op !is Op.CreateProject && op.ids(this).any { it in mine } }
    val joining = outbox.firstNotNullOfOrNull { op -> (op as? Op.JoinNote)?.takeIf { it.id == id }?.since }
    val d = copy(phone = phone + id, outbox = waits, apart = if (never) apart else apart + (id to (joining ?: syncedAt ?: now)))
    return if (delete && !never) d.queue(Op.PatchNote(id, JsonObject(mapOf("deleted_at" to JsonPrimitive(now))))) else d
}

/**
 * Signing out: every note and project stays, this phone's own from now on. What is left to send is only
 * what isn't about one of them (a note deleted here); the notes themselves join again ([joinAgain]).
 */
fun LocalData.staying(now: String): LocalData = notes.keys.filter { it !in phone }.fold(this) { d, id -> d.leave(id, false, now) }.let { d ->
    d.copy(phone = d.phone + d.projects.map { it.id }, outbox = d.outbox.filterNot { it is Op.CreateProject })
}

/** Signed in to their account again: these notes and projects sync with it as before. */
fun LocalData.joinAgain(ids: Collection<String>): LocalData = ids.fold(this) { d, id -> if (id in d.notes) d.toAccount(id) else d.projectToAccount(id) }

/** The account's copy of a note that isn't on this phone is wanted here again. */
fun LocalData.wanted(noteId: String): LocalData = if (noteId in notes) this else copy(apart = apart - noteId)

/** Signing in: what is on this phone alone is there beside the account's own, and stays the phone's. */
fun LocalData.withPhone(p: LocalData): LocalData = if (p.notes.isEmpty() && p.projects.isEmpty() && p.apart.isEmpty()) this else copy(
    notes = notes.filterKeys { it !in p.apart } + p.notes,
    cells = cells.filterValues { it.noteId !in p.apart && it.noteId !in p.notes } + p.cells,
    projects = (projects + p.projects.filter { mine -> projects.none { it.id == mine.id } }).sortedBy { it.name.lowercase() },
    phone = phone + p.phone,
    apart = apart + p.apart,
)

/** What is on this phone alone, without the account's. */
fun LocalData.phoneOnly(): LocalData = LocalData(
    notes = notes.filterKeys { it in phone },
    cells = cells.filterValues { it.noteId in phone },
    projects = projects.filter { it.id in phone },
    phone = phone,
    apart = apart,
).settled()

/** What is left of an account's copy when its notes [stay] elsewhere: what still waits to be sent. The account is read as a whole the next time. */
fun LocalData.accountOnly(): LocalData = LocalData(username = username, outbox = outbox)

/** The phone's own notes never point at a note or project that is gone from the copy: they would be in no list. */
internal fun LocalData.settled(): LocalData {
    if (phone.isEmpty()) return this
    val filed = projects.mapTo(HashSet()) { it.id }
    val loose = notes.values.filter { it.id in phone && ((it.projectId != null && it.projectId !in filed) || (it.parentId != null && it.parentId !in notes)) }
    return if (loose.isEmpty()) this else copy(notes = notes + loose.associate { n -> n.id to n.copy(projectId = n.projectId?.takeIf { it in filed }, parentId = n.parentId?.takeIf { it in notes }) })
}

/**
 * Whether the account's copy of a note was written since [since] in a way that isn't here: then it has
 * to be kept too (JoinNote). A change that says what the note here says is no other version.
 */
fun LocalData.otherVersion(noteId: String, there: Note, cells: List<Cell>, since: String): Boolean {
    val here = notes[noteId] ?: return false
    fun later(at: String) = runCatching { java.time.OffsetDateTime.parse(at).toInstant() > java.time.OffsetDateTime.parse(since).toInstant() }.getOrDefault(true)
    if (later(there.updatedAt) && (there.title != here.title || there.notes != here.notes)) return true
    val ours = cellsOf(noteId).associateBy { it.id }
    return cells.any { c -> later(c.updatedAt) && ours[c.id].let { it == null || it.content != c.content || it.noteBefore != c.noteBefore || it.noteAfter != c.noteAfter } }
}

/** A note from the server, still under the note of this phone's it was put under here (the server knows nothing of that one). */
private fun LocalData.placed(e: Note): Note {
    val under = notes[e.id]?.parentId
    return if (e.parentId == null && under != null && under in phone) e.copy(parentId = under) else e
}

/** The projects as the server has them now, with this phone's own. */
private fun LocalData.withServerProjects(projects: List<Project>): List<Project> =
    if (projectsWait()) this.projects else (projects + this.projects.filter { mine -> mine.id in phone && projects.none { it.id == mine.id } }).sortedBy { it.name.lowercase() }

/** The projects as the server has them now, in the copy. */
fun LocalData.takeProjects(projects: List<Project>): LocalData = copy(projects = withServerProjects(projects))

/**
 * What makes a new attempt of a note on this phone (the server's new_attempt() for the account's):
 * its title as "<title> (attempt N)", its text with the one change it tries on top, its place and its
 * code, without the runs or the outcome.
 */
fun LocalData.attempt(fromId: String, change: String, now: String, newId: () -> String): List<Op> {
    val from = notes[fromId] ?: return emptyList()
    val suffix = " (attempt ${family(fromId, notes.values.map { NoteIndexItem(it.id, it.title, it.parentId, it.outcome, it.projectId, it.createdAt, it.derivedFrom) }).size + 1})"
    val base = from.title.replace(Regex("""\s*\(attempt \d+\)\s*$"""), "").trim().ifEmpty { "Untitled" }.take(200 - suffix.length)
    val id = newId()
    val note = Note(id, from.userId, from.projectId, from.parentId, base + suffix, withChange(from.notes, change), null, now, now, derivedFrom = fromId)
    val rows = cellsOf(fromId).mapIndexed { i, c -> Cell(newId(), c.userId, id, c.filename, c.language, c.content, i, createdAt = now, updatedAt = now) }
    return listOfNotNull(Op.CreateNote(note), rows.takeIf { it.isNotEmpty() }?.let { Op.CreateCells(it) })
}

/**
 * [op], the first queued change, reached the server (or can never): it leaves the queue. One that took
 * in a later change while it was on its way is not what was sent any more, so it stays and is sent again.
 */
fun LocalData.sent(op: Op): LocalData = if (outbox.firstOrNull() === op) copy(outbox = outbox.drop(1)) else this

/** A note as the server has it now; kept unless a queued change still has to reach it. */
fun LocalData.withServerNote(e: Note): LocalData =
    if (e.id in pendingIds() || aside(e.id)) this else copy(notes = notes + (e.id to placed(e)))

/** A note's cells as the server has them now; kept unless a queued change touches that note or its cells. */
fun LocalData.withServerCells(noteId: String, rows: List<Cell>): LocalData {
    val pending = pendingIds()
    if (noteId in pending || aside(noteId) || cells.values.any { it.noteId == noteId && it.id in pending }) return this
    return copy(cells = cells.filterValues { it.noteId != noteId } + rows.associateBy { it.id })
}

/**
 * The whole account as the server has it now (every note, cell and project). Anything a queued
 * change still has to reach it with is kept as the phone has it. A row the copy already has at the
 * same edit time stays the same object, so the store writes only rows that changed (web: the same).
 */
fun LocalData.withServerAccount(notes: List<Note>, cells: List<Cell>, projects: List<Project>, at: String): LocalData {
    val pending = pendingIds()
    val keptNotes = this.notes.filterKeys { it in pending || it in phone }
    val keptCells = this.cells.filter { (id, s) -> id in pending || s.noteId in pending || s.noteId in phone }
    val deletedHere = outbox.mapNotNull { (it as? Op.DeleteNote)?.id ?: (it as? Op.DeleteCell)?.id }.toSet()
    val have = this
    return copy(
        notes = notes.filter { it.id !in deletedHere && !have.aside(it.id) }.associate { e -> e.id to (have.notes[e.id]?.takeIf { it.updatedAt == e.updatedAt } ?: have.placed(e)) } + keptNotes,
        cells = cells.filter { it.id !in deletedHere && it.noteId !in deletedHere && !have.aside(it.noteId) }.associate { s -> s.id to (have.cells[s.id]?.takeIf { it.updatedAt == s.updatedAt } ?: s) } + keptCells,
        projects = withServerProjects(projects),
        syncedAt = at,
    ).settled()
}

private fun LocalData.projectsWait() = outbox.any { it is Op.CreateProject || it is Op.RenameProject || it is Op.DeleteProject }

/** What changed in the account since the copy was last synced (the server's sync_changes). */
@Serializable
data class Changes(
    val at: String,
    val complete: Boolean = true,
    val notes: List<Note> = emptyList(),
    val cells: List<Cell> = emptyList(),
    val deleted: List<Deleted> = emptyList(),
) {
    @Serializable data class Deleted(val kind: String, val id: String)
}

/**
 * The account's changes since the last sync, applied to the copy (web: withServerChanges): changed
 * rows replace theirs, deleted ones go (a note's cells with it), and anything a queued change still
 * has to reach the server with stays as it is here. Projects come whole. Costs what changed.
 */
fun LocalData.withServerChanges(c: Changes, projects: List<Project>): LocalData {
    val pending = pendingIds()
    val gone = c.deleted.filter { it.kind != "project" && it.id !in pending && it.id !in phone && !cellOnPhone(it.id) }.mapTo(HashSet()) { it.id }
    val notes = if (c.notes.isEmpty() && gone.isEmpty()) this.notes else HashMap(this.notes).apply {
        gone.forEach { remove(it) }
        for (e in c.notes) if (e.id !in pending && e.id !in gone && !aside(e.id)) put(e.id, this@withServerChanges.notes[e.id]?.takeIf { it.updatedAt == e.updatedAt } ?: placed(e))
    }
    val cells = if (c.cells.isEmpty() && gone.isEmpty()) this.cells else HashMap(this.cells).apply {
        gone.forEach { remove(it) }
        if (gone.isNotEmpty()) values.removeAll { it.noteId in gone && it.id !in pending }
        for (s in c.cells) if (s.id !in pending && s.noteId !in pending && s.id !in gone && s.noteId !in gone && !aside(s.noteId)) put(s.id, this@withServerChanges.cells[s.id]?.takeIf { it.updatedAt == s.updatedAt } ?: s)
    }
    return copy(notes = notes, cells = cells, projects = withServerProjects(projects), syncedAt = c.at).settled()
}

// Every note's cells, grouped once per version of the cells (the map is replaced, never changed in
// place, so the object is the version). Without it, reading one note's cells scanned every cell in
// the account, and anything done per note (search, the notes folder) grew with notes × cells.
private object Grouped {
    private var of: Map<String, Cell>? = null
    private var groups: Map<String, List<Cell>> = emptyMap()
    @Synchronized fun get(cells: Map<String, Cell>): Map<String, List<Cell>> {
        if (of !== cells) {
            groups = cells.values.groupBy { it.noteId }.mapValues { (_, v) -> v.sortedWith(compareBy<Cell>({ it.position }, { it.createdAt })) }
            of = cells
        }
        return groups
    }
}

/** A note's cells in order. */
fun LocalData.cellsOf(noteId: String): List<Cell> = Grouped.get(cells)[noteId] ?: emptyList()

// Per note, kept until the note or one of its cells changes: what a search looks in, and its links.
private class PerNote(val note: Note, val cells: List<Cell>) {
    val text: String by lazy {
        buildString {
            append(note.title).append('\n').append(note.notes)
            cells.forEach { append('\n').append(it.content).append('\n').append(it.noteBefore).append('\n').append(it.noteAfter).append('\n').append(it.filename) }
        }.lowercase()
    }
    val links: List<SourcedLink> by lazy { noteLinksOf(note.id, note.notes, cells) }
}
private val perNote = java.util.concurrent.ConcurrentHashMap<String, PerNote>()
private fun LocalData.perNote(e: Note): PerNote {
    val cells = cellsOf(e.id)
    val kept = perNote[e.id]
    if (kept != null && kept.note === e && kept.cells.size == cells.size && kept.cells.indices.all { kept.cells[it] === cells[it] }) return kept
    if (perNote.size > 2 * notes.size + 64) perNote.keys.retainAll(notes.keys)
    return PerNote(e, cells).also { perNote[e.id] = it }
}

/** The notes not in Recently Deleted: everything but that one screen sees only these. */
fun LocalData.liveNotes(): Sequence<Note> = notes.values.asSequence().filter { it.deletedAt == null }

/** Recently Deleted: the notes waiting to be removed for good, most recently deleted first. */
fun LocalData.recentlyDeleted(): List<Note> =
    notes.values.filter { it.deletedAt != null }.sortedWith(compareByDescending<Note> { it.deletedAt }.thenBy { it.id })

/** Every [[link]] in the copy, as the server's note_links() finds them: in note text and cell notes (web: localLinks). */
fun LocalData.localLinks(): List<SourcedLink> = liveNotes().flatMap { perNote(it).links }.toList()

/** Every note for the tree, links and map, most recently edited first (as Backend.noteIndex). */
fun LocalData.index(): List<NoteIndexItem> =
    liveNotes().sortedWith(compareByDescending<Note> { it.updatedAt }.thenBy { it.id })
        .map { NoteIndexItem(it.id, it.title, it.parentId, it.outcome, it.projectId, it.createdAt, it.derivedFrom) }
        .toList()

/**
 * The list a search shows, from the phone's copy (as search_notes): every term in the title, the
 * note or a cell's code or notes (any case), in the scope, pinned first (latest pin on top), then
 * most recently edited first. Recently Deleted's notes aren't in it.
 */
fun LocalData.search(terms: List<String>, projectId: String?, unfiled: Boolean, outcome: String?): List<NoteListItem> {
    val words = terms.map { it.lowercase() }
    return liveNotes()
        .filter { e -> projectId == null || e.projectId == projectId }
        .filter { e -> !unfiled || e.projectId == null }
        .filter { e ->
            when (outcome) {
                null -> true
                "unmarked" -> e.outcome == null
                else -> e.outcome == outcome
            }
        }
        .filter { e ->
            if (words.isEmpty()) return@filter true
            val text = perNote(e).text
            words.all { it in text }
        }
        .sortedWith(compareBy<Note> { it.pinnedAt == null }.thenByDescending { it.pinnedAt }.thenByDescending { it.updatedAt }.thenBy { it.id })
        .map { NoteListItem(it.id, it.title, it.outcome, it.parentId, it.updatedAt, it.pinnedAt) }
        .toList()
}

/** Whether a failure only means "not now" (no connection, timeout, the server busy): the change waits and is sent again. */
fun isTransient(f: ErrorFacts): Boolean = when (errorKind(f)) {
    ErrorKind.Offline, ErrorKind.Timeout, ErrorKind.Server, ErrorKind.RateLimited, ErrorKind.Session -> true
    else -> false
}

/** Where a search found a note, to show under it (the web's SearchHit): the line, and the cell it's in (null: the note's own text). */
data class SearchHit(val where: String, val cellId: String?, val cell: Int?, val filename: String, val lineNo: Int, val line: String)

private const val HIT_MAX = 120
private fun cutAround(line: String, at: Int): String {
    val t = line.trim()
    if (t.length <= HIT_MAX) return t
    val start = maxOf(0, minOf(at - 30, t.length - HIT_MAX))
    return (if (start > 0) "…" else "") + t.substring(start, start + HIT_MAX).trim() + (if (start + HIT_MAX < t.length) "…" else "")
}

/**
 * Where a search matched a note (web: searchHit): the first line with one of the words in the code
 * cells, else in the note, else in a cell's notes. Null when only the title matched. Any case.
 */
fun LocalData.searchHit(noteId: String, terms: List<String>): SearchHit? {
    val words = terms.map { it.lowercase() }.filter { it.isNotEmpty() }
    val e = notes[noteId] ?: return null
    if (words.isEmpty()) return null
    fun find(text: String): Pair<Int, String>? {
        text.split("\n").forEachIndexed { i, l ->
            val low = l.lowercase()
            val at = words.map { low.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: return@forEachIndexed
            return (i + 1) to cutAround(l, at - (l.length - l.trimStart().length))
        }
        return null
    }
    val cells = cellsOf(noteId)
    cells.forEachIndexed { i, s -> find(s.content)?.let { (n, l) -> return SearchHit("code", s.id, i + 1, s.filename, n, l) } }
    find(e.notes)?.let { (n, l) -> return SearchHit("note", null, null, "", n, l) }
    cells.forEachIndexed { i, s -> find("${s.noteBefore}\n${s.noteAfter}")?.let { (n, l) -> return SearchHit("cell note", s.id, i + 1, s.filename, n, l) } }
    return null
}

