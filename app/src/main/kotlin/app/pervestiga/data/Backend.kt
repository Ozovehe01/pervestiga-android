package app.pervestiga.data

import app.pervestiga.BuildConfig
import app.pervestiga.core.Note
import app.pervestiga.core.allRows
import app.pervestiga.core.goneCells
import app.pervestiga.core.isCellFolder
import app.pervestiga.core.NoteListItem
import app.pervestiga.core.LastRun
import app.pervestiga.core.Limits
import app.pervestiga.core.NoteIndexItem
import app.pervestiga.core.NoteLinkRow
import app.pervestiga.core.Changes
import app.pervestiga.core.withServerChanges
import app.pervestiga.core.localLinks
import app.pervestiga.core.OutcomeFilter
import app.pervestiga.core.Project
import app.pervestiga.core.Cell
import app.pervestiga.core.SourcedLink
import app.pervestiga.core.DEFAULT_LANGUAGE
import app.pervestiga.core.CodeFile
import app.pervestiga.core.searchTerms
import app.pervestiga.core.AssistantReply
import app.pervestiga.core.SavedHistory
import app.pervestiga.core.SavedTurn
import app.pervestiga.core.stored
import app.pervestiga.core.NOTE_INDEX_COLUMNS
import app.pervestiga.core.BackgroundRun
import app.pervestiga.core.ServerRunResponse
import kotlinx.serialization.SerialName
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.github.jan.supabase.storage.Storage
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.LocalData
import app.pervestiga.core.PHONE_OWNER
import app.pervestiga.core.allToAccount
import app.pervestiga.core.apply
import app.pervestiga.core.attempt
import app.pervestiga.core.cellOnPhone
import app.pervestiga.core.displayTitle
import app.pervestiga.core.isMemoryNote
import app.pervestiga.core.madeHere
import app.pervestiga.core.onPhone
import app.pervestiga.core.otherVersion
import app.pervestiga.core.toAccount
import app.pervestiga.core.toPhone
import app.pervestiga.core.wanted
import app.pervestiga.core.Op
import app.pervestiga.core.cellsOf
import app.pervestiga.core.index
import app.pervestiga.core.recentlyDeleted
import app.pervestiga.core.isTransient
import app.pervestiga.core.search
import app.pervestiga.core.withServerAccount
import app.pervestiga.core.withServerNote
import app.pervestiga.core.withServerCells
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add

// Data access: the only module that talks to Supabase tables (the web's src/lib/data.ts).
// Every write validates its input first (core Limits, the web's zod contracts).
// Owner-only RLS on the server does the rest.
//
// The notes are on this phone (Offline.kt), with an account or without. The ones that sync are read
// from the server when there is a connection and nothing is waiting to be sent (and kept here as they
// come), and from the phone's copy otherwise. Every change is made on the phone first; one to a note
// that syncs is queued, and sendOp sends it. Ids are made here, so a note is the same one everywhere.

/** A failed call; status/code/retryAfter feed the shared error table (Accounts.message), never shown raw. */
class DataError(message: String, override val status: Int? = null, override val code: String? = null, override val retryAfter: Double? = null) : Exception(message), app.pervestiga.core.StatusFailure

@Serializable
private data class IdRow(val id: String)

@Serializable
private data class SummaryRow(val summary: String)

@Serializable
data class Profile(val username: String? = null)

/** A background server run as public.server_runs keeps it (owner only). */
@Serializable
private data class ServerRunRow(
    val id: String,
    val status: String,
    @SerialName("started_at") val startedAt: String,
    @SerialName("limit_sec") val limitSec: Int = 0,
    val notice: String? = null,
    val result: ServerRunResponse? = null,
    val error: String? = null,
    val meta: ServerRunMeta? = null,
)
/** What the run was started with (the web's RunMeta), the part the phone reads: which code it is a run of. */
@Serializable
private data class ServerRunMeta(val codeHash: String? = null)

/** What an account's own version of a note is called when both are kept (as on the computer). */
private const val CONFLICTED = " (Conflicted copy)"

object Backend {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** App-wide scope: saves run here so leaving a screen never cancels one half-way. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val client = createSupabaseClient(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY) {
        defaultSerializer = KotlinXSerializer(json)
        install(Auth) { enableLifecycleCallbacks = false } // SessionKeeper does it: the Assistant's work needs the login in the background too
        install(Postgrest)
        install(Storage)
    }

    val session: StateFlow<SessionStatus> get() = client.auth.sessionStatus

    /** Bumped after every write; lists reload on it (the web's SWR revalidation). */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()
    fun changed() { _version.value++ }

    fun userId(): String = client.auth.currentUserOrNull()?.id ?: throw DataError("Sign in first", status = 401)
    /** Whose copy of the notes is open: the account signed in, or the one whose login ran out here, or this phone's own. */
    fun owner(): String = client.auth.currentUserOrNull()?.id ?: Offline.remembered ?: PHONE_OWNER
    /** Whether there is an account to ask (its login may be waiting for a connection). */
    fun signedIn(): Boolean = client.auth.currentSessionOrNull() != null || renewing()
    fun email(): String = client.auth.currentUserOrNull()?.email.orEmpty()
    fun accessToken(): String? = client.auth.currentSessionOrNull()?.accessToken

    /** Renews the login now (it is renewed in the background too); false when it can't be (signed out for real). */
    suspend fun renewSession(): Boolean = runCatching { client.auth.refreshCurrentSession() }.isSuccess && accessToken() != null

    /** The login ran out and couldn't be renewed for want of a connection; it is tried again by itself, so this passes. */
    fun renewing(): Boolean = client.auth.sessionStatus.value is SessionStatus.RefreshFailure

    /** Renews a login that ran out while the app rested in the background (SessionKeeper). */
    suspend fun freshenSession() {
        val s = client.auth.currentSessionOrNull() ?: return
        if (s.expiresAt.toEpochMilliseconds() <= System.currentTimeMillis()) renewSession()
    }

    private fun requireRows(rows: List<IdRow>) { if (rows.isEmpty()) throw DataError("Not found", status = 404) }

    private fun newId() = java.util.UUID.randomUUID().toString()
    private fun now() = java.time.Instant.now().toString()

    /**
     * A read (web: read in lib/data): from the phone's copy once it is complete, online or not (a
     * sync follows if none ran lately), unless the copy doesn't have it (a null answer); else from the
     * server when there is a connection and the queued changes are sent (the copy takes what it
     * sends, [keep]); from the copy when the server can't be reached. So reads cost the server
     * nothing, however many people use it.
     */
    private suspend fun <T> read(server: suspend () -> T, keep: (LocalData, T) -> LocalData = { d, _ -> d }, local: (LocalData) -> T): T {
        val copy = Offline.read()
        if (!signedIn()) return local(copy)
        // The phone's own notes are nowhere else, so a list that isn't complete yet is the phone's, too.
        if (copy.syncedAt != null || copy.phone.isNotEmpty()) {
            val r = local(copy)
            if (r != null || !Offline.online) { Offline.syncSoon(60_000); return r }
        }
        if (!Offline.online || !Offline.send()) return local(Offline.read())
        return try {
            server().also { r -> Offline.update { keep(it, r) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isTransient(Accounts.facts(e))) local(Offline.read()) else throw e
        }
    }

    /** Said when something only the server can do is asked for offline. */
    internal fun needsConnection(what: String): Nothing = throw FriendlyException("$what needs a connection. Your notes are saved on this phone and sync when you’re back online.")

    private suspend fun allProjects() = client.from("projects").select(Columns.list("id", "name")) { order("name", Order.ASCENDING) }.decodeList<Project>()

    /** What changed in the account since [since] (sync_changes); null when the server can't say (not updated yet). */
    private suspend fun changesSince(since: String): Changes? = try {
        client.postgrest.rpc("sync_changes", buildJsonObject { put("since", since) }).decodeAs<Changes>()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Brings the phone's copy up to date (Offline.syncAccount; web: syncAccount). A copy that was
     * synced before asks only for what changed since; the first time, a copy away longer than the
     * server keeps deletions, or a server without sync_changes, reads the whole account (that last
     * case at most every [FULL_GAP_MS]). True when anything changed.
     */
    suspend fun syncCopy(): Boolean {
        val before = Offline.read()
        val since = before.syncedAt
        if (since != null) {
            val c = changesSince(since)
            if (c != null && c.complete) {
                val projects = allProjects()
                Offline.fromAccount { it.withServerChanges(c, projects) }
                val after = Offline.read()
                return after.notes !== before.notes || after.cells !== before.cells || after.projects != before.projects
            }
            if (c == null && System.currentTimeMillis() - lastFull < FULL_GAP_MS) return false
        }
        lastFull = System.currentTimeMillis()
        // The time the copy is "as of" is the server's (asked first, so nothing saved during the
        // download is missed next time), or a little before this phone's if it can't say.
        val at = changesSince(java.time.Instant.now().plusSeconds(86_400).toString())?.at ?: java.time.Instant.now().minusSeconds(300).toString()
        val notes = allRows { from, to -> client.from("notes").select { order("updated_at", Order.DESCENDING); order("id", Order.ASCENDING); range(from, to) }.decodeList<Note>() }
        val cells = allRows { from, to -> client.from("cells").select { order("note_id", Order.ASCENDING); order("position", Order.ASCENDING); order("id", Order.ASCENDING); range(from, to) }.decodeList<Cell>() }
        val projects = allProjects()
        Offline.fromAccount { it.withServerAccount(notes, cells, projects, at) }
        return true
    }
    @Volatile private var lastFull = 0L
    private const val FULL_GAP_MS = 10 * 60_000L

    /** Sends one queued change (Offline.send). A create the server already has counts as sent. */
    internal suspend fun sendOp(op: Op) {
        try {
            when (op) {
                is Op.JoinNote -> join(op)
                is Op.CreateNote -> client.from("notes").insert(buildJsonObject {
                    put("id", op.note.id)
                    put("title", op.note.title)
                    put("notes", op.note.notes)
                    put("project_id", op.note.projectId)
                    put("parent_id", op.note.parentId)
                    put("outcome", op.note.outcome)
                })
                is Op.PatchNote -> requireRows(client.from("notes").update(op.fields) { select(Columns.list("id")); filter { eq("id", op.id) } }.decodeList<IdRow>())
                is Op.DeleteNote -> {
                    // The note's cells go with it; then the figure and table files their runs saved
                    // (best effort: anything left behind is swept later, sweepLeftoverOutputs).
                    val cellIds = client.from("cells").select(Columns.list("id")) { filter { eq("note_id", op.id) } }.decodeList<IdRow>().map { it.id }
                    client.from("notes").delete { filter { eq("id", op.id) } }
                    if (cellIds.isNotEmpty()) runCatching { OutputStore.removeCellOutputs(cellIds) }
                }
                is Op.CreateCells -> client.from("cells").insert(op.rows.map(::row))
                is Op.PatchCell -> requireRows(client.from("cells").update(op.fields) { select(Columns.list("id")); filter { eq("id", op.id) } }.decodeList<IdRow>())
                is Op.DeleteCell -> client.from("cells").delete { filter { eq("id", op.id) } }
                is Op.CreateProject -> client.from("projects").insert(buildJsonObject { put("id", op.project.id); put("name", op.project.name) })
                is Op.RenameProject -> client.from("projects").update(buildJsonObject { put("name", op.name) }) { filter { eq("id", op.id) } }
                is Op.DeleteProject -> client.from("projects").delete { filter { eq("id", op.id) } }
            }
        } catch (e: Exception) {
            val created = op is Op.CreateNote || op is Op.CreateCells || op is Op.CreateProject
            if (created && app.pervestiga.core.errorKind(Accounts.facts(e)) == app.pervestiga.core.ErrorKind.Conflict) return
            throw e
        }
    }

    private fun row(s: Cell) = buildJsonObject {
        put("id", s.id)
        put("note_id", s.noteId)
        put("position", s.position)
        put("filename", s.filename)
        put("language", s.language)
        put("content", s.content)
        put("note_before", s.noteBefore)
        put("note_after", s.noteAfter)
        put("last_run", s.lastRun?.let { json.encodeToJsonElement(LastRun.serializer(), it) } ?: JsonNull)
    }

    /**
     * A note comes back to the account it once left, as it is on this phone now. Written there since in
     * another way: that version is kept beside it as a note of its own. Every step can be made again.
     */
    private suspend fun join(op: Op.JoinNote) {
        val there = client.from("notes").select { filter { eq("id", op.id) } }.decodeSingleOrNull<Note>()
        val was = client.from("cells").select { filter { eq("note_id", op.id) } }.decodeList<Cell>()
        val before = was.associateBy { it.id }
        // A run the account has still, with what it drew: that is it, and what was kept of it here goes.
        val own = Offline.read().cellsOf(op.id).mapNotNull { c -> before[c.id]?.lastRun?.takeIf { it.outputs != null && c.lastRun?.madeHere() == true && it.ranAt == c.lastRun?.ranAt }?.let { c to it } }
        if (own.isNotEmpty()) {
            Offline.update { now -> with(Offline) { now.withRuns(own.associate { (c, run) -> c.id to run }) } }
            own.forEach { (c, _) -> c.lastRun?.outputs?.let { OutputStore.delete(it) } }
        }
        val d = Offline.read()
        val note = d.notes[op.id] ?: return
        // What another run here drew follows by itself (OutputStore.uploadMade).
        val cells = d.cellsOf(op.id).map { c -> if (c.lastRun?.madeHere() == true) c.copy(lastRun = c.lastRun?.copy(outputs = null)) else c }
        if (there != null && d.otherVersion(op.id, there, was, op.since)) {
            val at = now()
            val copy = there.copy(id = newId(), title = Limits.title(displayTitle(there.title).take(200 - CONFLICTED.length) + CONFLICTED), createdAt = at, updatedAt = at, pinnedAt = null, deletedAt = null, parentId = there.parentId?.takeIf { it in d.notes && it !in d.phone })
            val rows = was.sortedBy { it.position }.map { it.copy(id = newId(), noteId = copy.id, createdAt = at, updatedAt = at, lastRun = it.lastRun?.copy(outputs = null)) }
            Offline.update { now ->
                val with = now.apply(Op.CreateNote(copy), at).let { if (rows.isEmpty()) it else it.apply(Op.CreateCells(rows), at) }
                // Kept once: asked again, that version is known.
                val seen = (was.map { it.updatedAt } + there.updatedAt).maxBy { java.time.OffsetDateTime.parse(it).toInstant() }
                with.copy(outbox = with.outbox.map { if (it == op) op.copy(since = seen) else it })
            }
        }
        val fields = buildJsonObject {
            put("title", note.title)
            put("notes", note.notes)
            put("project_id", note.projectId)
            put("parent_id", note.parentId?.takeIf { it !in d.phone })
            put("outcome", note.outcome)
            put("pinned_at", note.pinnedAt)
            put("deleted_at", note.deletedAt)
        }
        if (there == null) try {
            client.from("notes").insert(JsonObject(fields + ("id" to JsonPrimitive(op.id))))
        } catch (e: Exception) {
            if (app.pervestiga.core.errorKind(Accounts.facts(e)) != app.pervestiga.core.ErrorKind.Conflict) throw e
            throw FriendlyException("This note is in another Pervestiga account, so it stays on this phone.")
        } else if (listOf(there.title, there.notes, there.projectId, there.parentId, there.outcome, there.pinnedAt, there.deletedAt) != listOf(note.title, note.notes, note.projectId, note.parentId?.takeIf { it !in d.phone }, note.outcome, note.pinnedAt, note.deletedAt))
            requireRows(client.from("notes").update(fields) { select(Columns.list("id")); filter { eq("id", op.id) } }.decodeList<IdRow>())
        val known = was.mapTo(HashSet()) { it.id }
        cells.filter { it.id !in known }.let { new -> if (new.isNotEmpty()) client.from("cells").insert(new.map(::row)) }
        for (c in cells) if (c.id in known && row(c) != before[c.id]?.let(::row)) client.from("cells").update(JsonObject(row(c) - "id" - "note_id")) { filter { eq("id", c.id) } }
        val mine = cells.mapTo(HashSet()) { it.id }
        was.map { it.id }.filter { it !in mine }.let { gone -> if (gone.isNotEmpty()) client.from("cells").delete { filter { isIn("id", gone) } } }
    }

    // ------------------------------------------------------------------ sync, as its owner chose

    /** The note is kept in the account too from now on, as it is here (core toAccount). */
    suspend fun syncNote(id: String) {
        Offline.heard(id)
        Offline.update { it.toAccount(id) }
        changed()
        scope.launch { runCatching { Offline.syncAccount() } }
    }

    /** Every note on this phone is kept in the account too, and the ones still to come; or, off, only the ones that are already. */
    suspend fun syncAll(on: Boolean) {
        Offline.update { if (on) it.allToAccount() else it.copy(all = false) }
        changed()
        if (on) scope.launch { runCatching { Offline.syncAccount() } }
    }

    /**
     * The note stays on this phone alone from now on. What its runs drew and what was said with the
     * Assistant come here first. [delete]: its copy in the account goes to Recently Deleted there.
     */
    suspend fun unsyncNote(id: String, delete: Boolean) {
        val reached = Offline.online && signedIn() && runCatching { Offline.send() }.getOrDefault(false)
        if (delete && !reached) needsConnection("Deleting it from the cloud")
        val d = Offline.read()
        val brought = java.util.concurrent.ConcurrentHashMap<String, LastRun>()
        val memory = d.notes.values.filter { it.parentId == id && isMemoryNote(it.title, it.parentId) }.map { it.id }
        drawnHere((memory + id).flatMap { d.cellsOf(it) }, brought, all = delete)
        if (reached) {
            val history = runCatching { assistantHistory(id) }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (history != null) AssistantCache.keepHere(id, history)
            runCatching { Experiments.bringHere(id) }.onFailure { if (it is CancellationException) throw it }
        }
        val at = now()
        Offline.update { now ->
            with(Offline) { now.toPhone(id, delete, at).withRuns(brought) }
        }
        brought.keys.forEach { PendingOutputs.drop(it) }
        changed()
        Offline.kick()
    }

    /** Puts what the cells' runs drew in files of this phone's own, a few at a time, each into [to] once it is here. [all]: one that can't come is an error. */
    private suspend fun drawnHere(cells: List<Cell>, to: MutableMap<String, LastRun>, all: Boolean) = coroutineScope {
        val few = Semaphore(6)
        for (c in cells) launch {
            few.withPermit {
                val run = c.lastRun ?: return@withPermit
                val kept = PendingOutputs.of(c.id, run.ranAt)
                val here = try {
                    if (kept != null) OutputStore.keepHere(c.id, kept) else run.outputs?.takeIf { !run.madeHere() }?.let { OutputStore.bringHere(c.id, it) }
                } catch (e: CancellationException) { throw e } catch (e: Exception) { if (all) throw e else null }
                if (here != null) to[c.id] = run.copy(outputs = here)
            }
        }
    }

    /**
     * Before signing out: the notes stay on this phone, so what other devices wrote and what their runs
     * drew comes here first. What can't come within a minute is still in the account, for the next time.
     */
    suspend fun beforeSigningOut(): Map<String, LastRun> {
        val brought = java.util.concurrent.ConcurrentHashMap<String, LastRun>()
        withTimeoutOrNull(60_000) {
            runCatching { Offline.syncAccount() }.onFailure { if (it is CancellationException) throw it }
            val d = Offline.read()
            drawnHere(d.cells.values.filter { !d.onPhone(it.noteId) }, brought, all = false)
            if (Offline.online && signedIn()) for (n in d.notes.values) if (!d.onPhone(n.id) && d.cellsOf(n.id).any { it.lastRun?.logged != null })
                runCatching { Experiments.bringHere(n.id) }.onFailure { if (it is CancellationException) throw it }
        }
        return brought
    }

    /** A note of the account that isn't on this phone. */
    data class There(val id: String, val title: String, val project: String?)

    /** The notes in the account that aren't on this phone: they were left there when their sync was turned off, or deleted here. */
    suspend fun there(): List<There> {
        Offline.syncAccount()
        val d = Offline.read()
        if (d.apart.isEmpty()) return emptyList()
        return serverIndex().filter { it.id in d.apart && it.id !in d.notes && !isMemoryNote(it.title, it.parentId) }.map { n -> There(n.id, displayTitle(n.title), d.projects.firstOrNull { it.id == n.projectId }?.name) }.sortedWith(compareBy(nullsLast()) { it.project })
    }

    /** Brings a note of the account back to this phone; it syncs from then on. */
    suspend fun bring(id: String) {
        val notes = client.from("notes").select { filter { or { eq("id", id); eq("parent_id", id) } } }.decodeList<Note>()
        val wanted = notes.filter { it.id == id || isMemoryNote(it.title, it.parentId) }.map { it.id }
        if (id !in wanted) throw DataError("Not found", status = 404)
        val cells = client.from("cells").select { filter { isIn("note_id", wanted) } }.decodeList<Cell>()
        Offline.update { d -> wanted.fold(d) { a, w -> a.wanted(w).withServerNote(notes.first { it.id == w }).withServerCells(w, cells.filter { it.noteId == w }) } }
        changed()
    }

    // ------------------------------------------------------------------ profile
    suspend fun profile(): Profile? = read(
        { client.from("profiles").select(Columns.list("username")) { filter { eq("user_id", userId()) } }.decodeSingleOrNull<Profile>() },
        { d, p -> d.copy(username = p?.username ?: d.username) },
        { d -> d.username?.let { Profile(username = it) } },
    )

    suspend fun setUsername(name: String) {
        client.postgrest.rpc("set_username", buildJsonObject { put("name", name) })
    }

    // ------------------------------------------------------------------ projects
    suspend fun projects(): List<Project> = read(
        { client.from("projects").select(Columns.list("id", "name")) { order("name", Order.ASCENDING) }.decodeList<Project>() },
        { d, list -> d.copy(projects = list) },
        { d -> d.projects },
    )

    suspend fun createProject(name: String): Project {
        val p = Project(newId(), Limits.projectName(name))
        Offline.change(Op.CreateProject(p))
        return p
    }

    suspend fun renameProject(id: String, name: String) = Offline.change(Op.RenameProject(id, Limits.projectName(name)))

    /** Deletes the project; its notes stay, unfiled. */
    suspend fun deleteProject(id: String) = Offline.change(Op.DeleteProject(id))

    // ------------------------------------------------------------------ notes
    /** Which notes a list shows: one project's, only unfiled ones, or all; optionally one outcome. */
    data class Scope(val projectId: String? = null, val unfiled: Boolean = false, val outcome: OutcomeFilter = OutcomeFilter.All)

    suspend fun notes(query: String, scope: Scope): List<NoteListItem> = read(
        {
            allRows { from, to ->
                client.postgrest.rpc("search_notes", buildJsonObject {
                    putJsonArray("terms") { searchTerms(query).forEach { add(it) } }
                    put("p_project", scope.projectId)
                    put("p_unfiled", scope.unfiled)
                    put("p_outcome", scope.outcome.param)
                }) { range(from, to) }.decodeList<NoteListItem>()
            }
        },
        local = { d -> d.search(searchTerms(query), scope.projectId, scope.unfiled, scope.outcome.param) },
    )

    suspend fun note(id: String): Note? = read(
        { client.from("notes").select { filter { eq("id", id) } }.decodeSingleOrNull<Note>() },
        { d, e -> if (e != null) d.withServerNote(e) else d },
        { d -> d.notes[id] }, // not here: made elsewhere a moment ago, so the server is asked
    )

    /** Every note (NOTE_INDEX_COLUMNS), most recently edited first. */
    suspend fun noteIndex(): List<NoteIndexItem> = read({ serverIndex() }, local = { d -> d.index() })

    private suspend fun serverIndex(): List<NoteIndexItem> =
        allRows { from, to ->
            client.from("notes").select(Columns.list(*NOTE_INDEX_COLUMNS.toTypedArray())) { filter { exact("deleted_at", null) }; order("updated_at", Order.DESCENDING); order("id", Order.ASCENDING); range(from, to) }.decodeList<NoteIndexItem>()
        }

    /**
     * A new attempt of a note: new_attempt() (SQL, from the web's Research Map migration) copies its
     * title as "<title> (attempt N)", body, project, parent and code cells (not their runs or the
     * outcome) and sets derived_from, in one transaction. The one change it tries goes at the top of its
     * text, in place of the one the copy brought along. Returns the new note's id.
     */
    suspend fun newAttempt(fromId: String, change: String): String {
        val d = Offline.read()
        if (d.onPhone(fromId) || !signedIn()) {
            val ops = d.attempt(fromId, change, now(), ::newId)
            val made = (ops.firstOrNull() as? Op.CreateNote)?.note ?: throw DataError("Not found", status = 404)
            ops.forEach { Offline.change(it, notify = false) }
            NoteBooks.attempt(fromId, made.id)
            changed()
            return made.id
        }
        if (!Offline.online || !Offline.send()) needsConnection("A new attempt")
        val id = client.postgrest.rpc("new_attempt", buildJsonObject { put("p_from", fromId) }).decodeAs<String>()
        Offline.syncAccount() // the copy takes the new note and its cells before it opens
        // The attempt is made by now: failing to write its change in must not read as failing to make it.
        try {
            val made = note(id)
            if (made != null) app.pervestiga.core.withChange(made.notes, change).let { text -> if (text != made.notes) updateNote(id) { notes(text) } }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("Backend", "the attempt's change wasn't written in", e)
        }
        NoteBooks.attempt(fromId, id)
        changed()
        return id
    }

    /** Every [[link]] in the user's notes: worked out on the phone from its copy (as note_links() finds them), else by note_links(). */
    suspend fun noteLinks(): List<SourcedLink> = read(
        { client.postgrest.rpc("note_links").decodeList<NoteLinkRow>().map { SourcedLink(it.source, it.label.trim(), it.target) } },
        local = { d -> d.localLinks() },
    )

    suspend fun createNote(title: String = "", projectId: String? = null, parentId: String? = null): Note {
        val at = now()
        val e = Note(newId(), owner(), projectId, parentId, Limits.title(title), "", null, at, at)
        Offline.change(Op.CreateNote(e))
        return e
    }

    /** A partial update: only the keys present are written (null clears). */
    class NotePatch {
        internal val fields = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
        fun title(v: String) { fields["title"] = JsonPrimitive(Limits.title(v)) }
        fun notes(v: String) { fields["notes"] = JsonPrimitive(Limits.notes(v)) }
        fun projectId(v: String?) { fields["project_id"] = v?.let(::JsonPrimitive) ?: JsonNull }
        fun parentId(v: String?) { fields["parent_id"] = v?.let(::JsonPrimitive) ?: JsonNull }
        fun outcome(v: String?) { fields["outcome"] = v?.let(::JsonPrimitive) ?: JsonNull }
        fun pinnedAt(v: String?) { fields["pinned_at"] = v?.let(::JsonPrimitive) ?: JsonNull }
        fun deletedAt(v: String?) { fields["deleted_at"] = v?.let(::JsonPrimitive) ?: JsonNull }
    }

    suspend fun updateNote(id: String, patch: NotePatch.() -> Unit) =
        Offline.change(Op.PatchNote(id, JsonObject(NotePatch().apply(patch).fields)))

    /** Pins or unpins a note (pinned notes come first). Not an edit: its date stays. */
    suspend fun setPinned(id: String, pinned: Boolean) = updateNote(id) { pinnedAt(if (pinned) now() else null) }

    /** Moves a note to Recently Deleted: out of the lists, kept 30 days, restorable until then. */
    suspend fun deleteNote(id: String) = updateNote(id) { deletedAt(now()) }

    /** Brings a note back from Recently Deleted. */
    suspend fun restoreNote(id: String) = updateNote(id) { deletedAt(null) }

    /** Deletes notes for good, now (from Recently Deleted): their cells and shares go too. */
    suspend fun deleteNotesForever(ids: List<String>) = ids.forEach { id ->
        val d = Offline.read()
        val cells = d.cellsOf(id).map { it.id }
        Offline.change(Op.DeleteNote(id))
        // Nothing of a note on this phone alone is anywhere else to be cleared up later.
        OutputStore.forgetHere(cells)
        RunCode.forget(cells)
        if (d.onPhone(id)) { AssistantCache.forget(id); Experiments.forget(id) }
        NoteBooks.forget(id)
        NoteFolder.forget(id)
    }

    /** Notes on this phone alone that were deleted more than 30 days ago go for good, as the account's do there. */
    suspend fun emptyOld() {
        val before = java.time.Instant.now().minusSeconds(30L * 86_400)
        val d = Offline.read()
        deleteNotesForever(d.notes.values.filter { n -> d.onPhone(n.id) && n.deletedAt?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() < before }.getOrDefault(false) } == true }.map { it.id })
    }

    /**
     * Removes run files left behind by cells that are gone: notes emptied from Recently Deleted after
     * 30 days (by the database, which can't reach Storage), deleted on another device, or a removal that
     * failed. Cells of notes still in Recently Deleted exist, so their files stay. Returns files removed.
     */
    suspend fun sweepLeftoverOutputs(): Int {
        val folders = OutputStore.listOutputCells().filter(::isCellFolder)
        val existing = mutableSetOf<String>()
        for (chunk in folders.chunked(100)) {
            client.from("cells").select(Columns.list("id")) { filter { isIn("id", chunk) } }.decodeList<IdRow>().forEach { existing += it.id.lowercase() }
        }
        val gone = goneCells(folders, existing)
        return if (gone.isEmpty()) 0 else OutputStore.removeCellOutputs(gone, SWEEP_MIN_AGE_MS)
    }
    /** An hour: a run's files are uploaded just before its cell saves them, so younger files are left alone. */
    private const val SWEEP_MIN_AGE_MS = 60 * 60_000L

    /** Recently Deleted, from the phone's copy. */
    suspend fun recentlyDeleted(): List<Note> = Offline.read().recentlyDeleted()

    // ------------------------------------------------------------------ cells
    suspend fun cells(noteId: String): List<Cell> = read(
        {
            client.from("cells").select {
                filter { eq("note_id", noteId) }
                order("position", Order.ASCENDING)
                order("created_at", Order.ASCENDING)
            }.decodeList<Cell>()
        },
        { d, rows -> d.withServerCells(noteId, rows) },
        { d -> d.cellsOf(noteId) },
    )

    /** Adds code blocks to a note in one insert, positioned after `position`. */
    /** Adds code cells after [position], in one insert; their ids, in order. */
    suspend fun createCells(noteId: String, position: Int, items: List<CodeFile>): List<String> {
        val uid = owner()
        val at = now()
        val rows = items.mapIndexed { i, f ->
            Cell(newId(), uid, noteId, Limits.filename(f.filename), f.language, Limits.code(f.content), position + i, createdAt = at, updatedAt = at)
        }
        Offline.change(Op.CreateCells(rows))
        return rows.map { it.id }
    }

    suspend fun createEmptyCell(noteId: String, position: Int) {
        createCells(noteId, position, listOf(CodeFile("", DEFAULT_LANGUAGE, "")))
    }

    suspend fun updateCellCode(id: String, language: String, content: String) =
        Offline.change(Op.PatchCell(id, buildJsonObject { put("language", language); put("content", Limits.code(content)) }))

    /** Writes a code cell's two notes. Only the user's own typing reaches here (the assistant never writes notes). */
    suspend fun updateCellNotes(id: String, before: String, after: String) =
        Offline.change(Op.PatchCell(id, buildJsonObject { put("note_before", Limits.cellNote(before)); put("note_after", Limits.cellNote(after)) }))

    /** Stores (or, with null, clears) a code block's latest run. A saved run isn't an edit: lists don't reload. */
    suspend fun saveLastRun(id: String, run: LastRun?) {
        val value = run?.let { json.encodeToJsonElement(LastRun.serializer(), it) } ?: JsonNull
        Offline.change(Op.PatchCell(id, buildJsonObject { put("last_run", value) }), notify = false)
    }

    suspend fun deleteCell(id: String) = Offline.change(Op.DeleteCell(id))

    // ------------------------------------------------------------------ connections
    /** Removes the Hugging Face connection (a removal needs no secret: the database clears it). */
    suspend fun disconnectHf() {
        client.postgrest.rpc("set_data_tokens", buildJsonObject { put("hf_token", "") })
    }

    // ------------------------------------------------------------------ background server runs
    /** A cell's latest background run that still needs the app: going, or done with a result not yet saved. */
    suspend fun pendingServerRun(cellId: String): BackgroundRun? {
        if (!signedIn()) return null
        // A cell on this phone alone isn't known to the account: its run is found by its own id.
        CloudRuns.of(cellId)?.let { (id, hash) ->
            val run = WebApi.backgroundRun(id)
            if (run != null && (run.status == "running" || (run.status == "done" && run.result != null))) return run.copy(codeHash = hash)
            CloudRuns.drop(id)
        }
        if (Offline.read().cellOnPhone(cellId)) return null
        val row = client.from("server_runs").select(Columns.list("id", "status", "started_at", "limit_sec", "notice", "result", "error", "meta")) {
            filter { eq("cell_id", cellId) }
            order("started_at", Order.DESCENDING)
            limit(1)
        }.decodeList<ServerRunRow>().firstOrNull() ?: return null
        if (!(row.status == "running" || (row.status == "done" && row.result != null))) return null
        return BackgroundRun(row.id, row.status, row.startedAt, row.limitSec, row.notice, row.result, row.error, codeHash = row.meta?.codeHash)
    }

    /** Drops a background run's stored result once the cell saved it as its last run. */
    suspend fun clearServerRunResult(id: String) {
        CloudRuns.drop(id)
        client.from("server_runs").update(buildJsonObject { put("result", JsonNull) }) { filter { eq("id", id) } }
    }

    // ------------------------------------------------------------------ assistant history
    // The note's saved assistant turns (assistant_turns) and the summary the database condensed from older
    // ones (assistant_summaries). Owner only (RLS). The assistant writes only these, never the note.

    /** The conversation in a note on this phone alone stays on this phone too. */
    private suspend fun historyIsHere(noteId: String): Boolean = Offline.read().onPhone(noteId)

    private fun turnRow(noteId: String, task: String, request: String, answer: kotlinx.serialization.json.JsonElement, at: String? = null, id: String? = null) = buildJsonObject {
        id?.let { put("id", it) }
        put("note_id", noteId)
        put("task", task)
        put("request", request)
        put("answer", answer)
        at?.let { put("created_at", it) }
    }

    /** The note's summary and its saved turns, oldest first; rows the app can't read are skipped. */
    suspend fun assistantHistory(noteId: String): SavedHistory {
        if (historyIsHere(noteId)) return AssistantCache.here(noteId) ?: SavedHistory()
        if (!signedIn()) return AssistantCache.read(PhoneStore.context, noteId) ?: SavedHistory()
        // What was said while the note was on this phone alone joins it, now that it syncs.
        AssistantCache.here(noteId)?.let { kept ->
            for (turn in kept.turns.sortedBy { it.createdAt }) client.from("assistant_turns").upsert(turnRow(noteId, turn.task, turn.request, turn.answer.stored(), turn.createdAt, turn.id)) { onConflict = "id"; ignoreDuplicates = true }
            AssistantCache.dropHere(noteId)
        }
        val turns = allRows { from, to ->
            client.from("assistant_turns").select(Columns.list("id", "task", "request", "answer", "created_at")) {
                filter { eq("note_id", noteId) }
                order("created_at", Order.ASCENDING)
                order("id", Order.ASCENDING)
                range(from, to)
            }.decodeList<SavedTurn>()
        }
        val summary = client.from("assistant_summaries").select(Columns.list("summary")) { filter { eq("note_id", noteId) } }.decodeList<SummaryRow>().firstOrNull()?.summary.orEmpty()
        return SavedHistory(summary, turns.filter { it.readable })
    }

    /** Saves one answered turn with the note; returns the saved row. */
    suspend fun saveAssistantTurn(noteId: String, task: String, request: String, answer: AssistantReply): SavedTurn =
        if (historyIsHere(noteId)) SavedTurn(newId(), task, request, answer, now()).also { AssistantCache.addHere(noteId, it) }
        else client.from("assistant_turns").insert(turnRow(noteId, task, request, answer.stored())) { select(Columns.list("id", "task", "request", "answer", "created_at")) }.decodeSingle<SavedTurn>()

    /**
     * Saves a turn again with a new answer (Undo marks it undone), keeping when it was asked (the web's
     * resaveAssistantTurn): turns are never edited in place, so the new row goes in first and the old one goes.
     */
    suspend fun resaveAssistantTurn(noteId: String, turn: SavedTurn, answer: AssistantReply): SavedTurn {
        if (historyIsHere(noteId)) return turn.copy(answer = answer).also { AssistantCache.addHere(noteId, it) }
        val row = client.from("assistant_turns").insert(turnRow(noteId, turn.task, turn.request, answer.stored(), turn.createdAt)) { select(Columns.list("id", "task", "request", "answer", "created_at")) }.decodeSingle<SavedTurn>()
        runCatching { deleteAssistantTurn(noteId, turn.id) } // a leftover copy is shown once, never lost
        return row
    }

    /** Clear: deletes one saved turn. */
    suspend fun deleteAssistantTurn(noteId: String, id: String) {
        if (historyIsHere(noteId)) return AssistantCache.removeHere(noteId, id)
        client.from("assistant_turns").delete { filter { eq("id", id) } }
    }

    /** Clear on the summary: deletes the note's condensed earlier turns. */
    suspend fun deleteAssistantSummary(noteId: String) {
        if (historyIsHere(noteId)) return AssistantCache.noSummaryHere(noteId)
        client.from("assistant_summaries").delete { filter { eq("note_id", noteId) } }
    }
}
