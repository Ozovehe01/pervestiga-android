package app.pervestiga.run

import android.content.Context
import app.pervestiga.data.Offline
import app.pervestiga.core.onPhone
import app.pervestiga.core.madeHere
import app.pervestiga.core.AgentData
import app.pervestiga.core.AgentModels
import app.pervestiga.core.AgentNote
import app.pervestiga.core.Cell
import app.pervestiga.core.CloudMachine
import app.pervestiga.core.CodeFile
import app.pervestiga.core.DatasetFind
import app.pervestiga.core.FoundData
import app.pervestiga.core.FoundRef
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.LabEntry
import app.pervestiga.core.Machines
import app.pervestiga.core.Note
import app.pervestiga.core.OTHER_NOTES_MAX
import app.pervestiga.core.OtherNote
import app.pervestiga.core.OtherNoteRow
import app.pervestiga.core.OtherNotes
import app.pervestiga.core.PaperFind
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.SavedNote
import app.pervestiga.core.SearchFrom
import app.pervestiga.core.SeeRequest
import app.pervestiga.core.displayTitle
import app.pervestiga.core.endPosition
import app.pervestiga.core.rankOtherNotes
import app.pervestiga.core.searchTerms
import app.pervestiga.core.toSee
import app.pervestiga.core.withSeen
import app.pervestiga.data.Backend
import app.pervestiga.data.DATA_SOURCES
import app.pervestiga.data.DataLibrary
import app.pervestiga.data.OutputStore
import app.pervestiga.data.PhoneStore
import app.pervestiga.data.WebApi
import app.pervestiga.data.WorkPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** What the agent can do to a code cell on the screen, as the user could: change its code, run it, stop it. */
interface CellControls {
    /** Replaces the code (as typing would) and saves it. */
    suspend fun setCode(code: String)
    /** Runs it on the phone (moving to the server by itself when it must), or on the server when [where] is "server"; returns how it ended once the run is saved. Throws when it can't run. */
    suspend fun run(where: String? = null): RunOutcome
    /** Runs it on the phone because what it runs on has changed; returns once the run is saved. */
    suspend fun runAgain()
    /** Whether the user's Run would send it to our cloud. */
    fun inCloud(): Boolean
    fun stop()
    /** Puts back code it ran before, exactly as it was (saved like typing). */
    fun putBack(code: String)
}

/** The note as it is open on a screen: what is typed there, and its cells' controls. */
interface OpenNote {
    /** Whether the screen is being drawn: with the app in the background, a cell added now has no controls until it is back. */
    val showing: Boolean
    fun title(): String
    fun body(): String
    fun outcome(): String?
    fun parentId(): String?
    /** Replaces the note's text there, and saves it. */
    suspend fun setBody(text: String)
    /** Replaces a cell's Note before run or Note after run there, and saves it; false when that cell isn't on the screen. */
    suspend fun setCellNote(cellId: String, side: app.pervestiga.core.CellNoteSide, text: String): Boolean
    /** Saves whatever is typed and not saved yet. */
    suspend fun flush()
    fun control(cellId: String): CellControls?
    fun stopCells()
}

/**
 * The note the Assistant works in, open on a screen or not. While it is open, the work goes through
 * the screen, so the user sees it and nothing typed is lost; once the note is left (another screen,
 * another app, the phone locked) it goes on through the saved note, with the same runs (CellRun).
 */
class LiveNote(private val context: Context, private val noteId: String) : AgentNote {
    var screen: OpenNote? = null
        private set
    /** What was typed as the note was left, being saved: read only after it. */
    private var leaving: Job? = null
    /** The cell the Assistant is running now. */
    var runningCell: String? = null
        private set

    fun open(s: OpenNote) { screen = s }

    /** The screen [s] is gone, saving what was typed there in [saving]. */
    fun close(s: OpenNote, saving: Job) {
        if (screen !== s) return
        screen = null
        leaving = saving
    }

    override val id: String = noteId

    private suspend fun saved(): Note {
        leaving?.join()
        return Backend.note(noteId)?.takeIf { it.deletedAt == null } ?: throw FriendlyException("The note was deleted, so the Assistant stopped.")
    }

    private suspend fun cell(id: String): Cell = Backend.cells(noteId).firstOrNull { it.id == id } ?: throw IllegalStateException("that cell isn't in the note any more")

    private suspend fun here(): SearchFrom = screen?.let { SearchFrom(noteId, it.parentId(), it.body()) } ?: saved().let { SearchFrom(noteId, it.parentId, it.notes) }

    /** The cell's controls once the screen shows it; null when it isn't on a screen. */
    private suspend fun control(id: String): CellControls? = withTimeoutOrNull(15_000) {
        while (true) {
            val s = screen ?: break
            s.control(id)?.let { return@withTimeoutOrNull it }
            if (!s.showing) break
            delay(100)
        }
        null
    }

    // Python checked with Ruff before the agent runs it, and try_code's throwaway runs.
    override suspend fun check(code: String) = DeviceRunner.ruff(context).let { if (it.available) it.guard(code) else emptyList() }
    override suspend fun scratch(language: String, code: String, where: String) = Scratch.run(context, language, code, where)

    override suspend fun outcome(): String? = screen.let { if (it != null) it.outcome() else saved().outcome }

    override suspend fun read(): Triple<String, String, List<Cell>> {
        screen?.let { s ->
            s.flush()
            return Triple(displayTitle(s.title()), s.body(), Backend.cells(noteId))
        }
        val n = saved()
        return Triple(displayTitle(n.title), n.notes, Backend.cells(noteId))
    }

    override suspend fun add(language: String, code: String): String {
        val at = endPosition(Backend.cells(noteId))
        val id = Backend.createCells(noteId, at, listOf(CodeFile("", language, code))).firstOrNull() ?: throw IllegalStateException("the cell wasn't added")
        control(id) // on a screen: ready once the screen shows it
        return id
    }

    override suspend fun setCode(id: String, code: String) {
        control(id)?.let { return it.setCode(code) }
        leaving?.join()
        val c = cell(id)
        Backend.updateCellCode(id, c.language, formatSource(context, c.language, code))
    }

    // The agent's runs carry whether the user agreed to GPU use (the server refuses a GPU run without it).
    override suspend fun run(id: String, where: String?, gpuOk: Boolean) {
        runningCell = id
        try {
            AgentRuns.asAgent(id, gpuOk) {
                val shown = control(id)
                if (shown != null) shown.run(where)
                else {
                    leaving?.join()
                    val c = cell(id)
                    (CellRuns.of(id) ?: CellRun(context, c)).runNow(c.language, c.content, where)
                }
            }
        } finally {
            runningCell = null
        }
    }

    override fun runsWhere(language: String, code: String, asked: String?, again: Boolean): String? = when {
        language != "python" || asked == "server" -> super.runsWhere(language, code, asked, again)
        // A cell that uses the note's other files can't go where they aren't.
        again -> if (LinuxRunner.usesOwn(context, noteId, code)) null else "server"
        else -> if (LinuxRunner.homeOf(context, noteId, code) == app.pervestiga.core.PythonHome.Server) "server" else asked
    }

    override suspend fun setBody(text: String) {
        screen?.let { return it.setBody(text) }
        leaving?.join()
        Backend.updateNote(noteId) { notes(text) }
    }

    override val writesCellNotes get() = true
    override suspend fun setCellNote(id: String, side: app.pervestiga.core.CellNoteSide, text: String) {
        control(id) // on a screen: ready once the screen shows it
        if (screen?.setCellNote(id, side, text) == true) return
        leaving?.join()
        val c = cell(id)
        val before = side == app.pervestiga.core.CellNoteSide.Before
        Backend.updateCellNotes(id, if (before) text else c.noteBefore, if (before) c.noteAfter else text)
    }

    /** Stops the runs of the note's cells: every one on the screen, and [cell]'s wherever it is. */
    fun stopCells(cell: String?) {
        screen?.stopCells()
        cell?.let { CellRuns.of(it)?.stop() }
    }

    override val models = object : AgentModels {
        override suspend fun find(query: String, task: String?) = WebApi.labModels(query, task)
        override suspend fun list() = WebApi.labList()
        override suspend fun get(repo: String) = WebApi.labGet(repo).let { it.path to it.bytes }
        override suspend fun tryModel(e: LabEntry, prompt: String) = WebApi.labTry(e.path, e.kind, e.base, prompt).let { it.reply to it.error }
        override suspend fun download(e: LabEntry) = WebApi.labDownload(e.path, e.kind)
        override suspend fun push(e: LabEntry, repo: String, private: Boolean) = WebApi.labPush(e, repo, private).let { it.repo to it.url }
    }
    override val files = PhoneStore
    /** The cloud's computer, and this phone's unless the user chose the cloud only: the same ones the note's terminal shows. */
    private val cloud = CloudMachine(noteId, WebApi::machine)
    override val machines get() = Machines(cloud, if (WorkPlace.current.value == WorkPlace.Choice.Both) PhoneMachines.of(context, noteId) else null)
    override val papers: suspend (String, Int?) -> PaperFind = { q, since -> WebApi.papers(q, since) }
    override val data = object : AgentData {
        override suspend fun list(): List<Pair<String, Long>> {
            DataLibrary.refresh()
            return DataLibrary.files.value.orEmpty().map { it.name to it.size }
        }
        override suspend fun save(url: String, name: String?): Pair<String, Long> {
            val got = WebApi.dataFetch(url, name)
            runCatching { DataLibrary.refresh() }
            return got.name to got.size
        }
        override suspend fun find(query: String): DatasetFind {
            val ref = Regex("^(hf|zenodo|openml|dataverse|figshare):(.+)$").find(query.trim())
            if (ref != null) {
                val files = WebApi.dataFiles(ref.groupValues[1], ref.groupValues[2].trim()).files
                return DatasetFind.Files(query.trim(), files.map { FoundData(it.name, it.url, it.size) })
            }
            val r = WebApi.dataSearch(query.trim())
            val names = DATA_SOURCES
            return DatasetFind.Datasets(
                r.results.map { FoundRef("${it.source}:${it.id}", it.title, names[it.source] ?: it.source, it.detail) },
                r.missed.map { names[it] ?: it },
            )
        }
    }
    override val others = object : OtherNotes {
        override suspend fun find(query: String, from: SearchFrom?): List<OtherNote> = coroutineScope {
            // Around the note asked (a question passed on), else this one.
            val at = from ?: here()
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

    // A note on this phone alone keeps its Assistant memory here, as a note under it like any other's.
    private fun memoryIn(d: app.pervestiga.core.LocalData) = d.notes.values.filter { it.parentId == noteId && it.deletedAt == null && app.pervestiga.core.isMemoryNote(it.title, it.parentId) }.minByOrNull { it.createdAt }
    override suspend fun keeps(): app.pervestiga.core.KeptMemory? = Offline.read().let { d -> if (d.onPhone(noteId)) app.pervestiga.core.KeptMemory(memoryIn(d)?.notes) else null }
    override suspend fun keep(memory: String) {
        val d = Offline.read()
        val id = memoryIn(d)?.id ?: Backend.createNote(app.pervestiga.core.MEMORY_TITLE, d.notes[noteId]?.projectId, noteId).id
        Backend.updateNote(id) { notes(memory) }
    }

    override val sees = true
    override suspend fun see(id: String) {
        val cell = Backend.cells(noteId).firstOrNull { it.id == id } ?: return
        val run = cell.lastRun?.takeIf { !it.madeHere() } ?: return // the seer reads pictures in the account only
        val outputs = run.outputs ?: return
        val items = toSee(outputs)
        if (items.isEmpty()) return
        val reply = try {
            val title = screen?.title() ?: saved().title
            WebApi.see(SeeRequest(outputs.dir, items, displayTitle(title).take(300), cell.content.take(3000), run.stdout.takeLast(1500)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        if (reply.seen.isEmpty()) return
        // Kept with that run only: a run made meanwhile has pictures the seer didn't look at.
        val now = Backend.cells(noteId).firstOrNull { it.id == id }?.lastRun ?: return
        val nowOutputs = now.outputs ?: return
        if (now.ranAt != run.ranAt) return
        try { Backend.saveLastRun(id, now.copy(outputs = withSeen(nowOutputs, reply.seen))) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    override suspend fun remove(id: String) {
        val cell = Backend.cells(noteId).firstOrNull { it.id == id } ?: return
        (screen?.control(id))?.stop() ?: CellRuns.of(id)?.stop()
        Backend.deleteCell(id)
        OutputStore.delete(cell.lastRun?.outputs)
    }
}
