package app.pervestiga.data

import android.content.Context
import app.pervestiga.core.CELLS_DIR
import app.pervestiga.core.Cell
import app.pervestiga.core.LastRun
import app.pervestiga.core.LocalData
import app.pervestiga.core.Note
import app.pervestiga.core.NOTE_FILE
import app.pervestiga.core.NoteBook
import app.pervestiga.core.Op
import app.pervestiga.core.RESULTS_DIR
import app.pervestiga.core.SubFolders
import app.pervestiga.core.cellsOf
import app.pervestiga.core.mainOf
import app.pervestiga.core.resultFiles
import app.pervestiga.core.subNotes
import app.pervestiga.core.subNotesBelow
import app.pervestiga.run.AutoRuns
import app.pervestiga.run.PhoneMachines
import app.pervestiga.ui.AgentSessions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Each note's folder on the phone (core NoteBook.kt says what is in it): where its cells run, and what
 * its terminal opens in as /work. Brought in step when the note is opened, around every run and
 * command, and a moment after the note changes.
 */
object NoteBooks {
    private lateinit var app: Context
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** How both sides looked when they last agreed, so a look that would find nothing costs almost nothing. */
    private class Seen(val note: Note, val cells: List<Cell>, val files: Map<String, Pair<Long, Long>>)
    private val seen = ConcurrentHashMap<String, Seen>()

    /** What each note's screen has to say of its folder, until it is dismissed ([dismiss]): a version put in kept/, a file too long to show. */
    val said = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    private val told = ConcurrentHashMap<String, MutableSet<String>>()
    fun dismiss(noteId: String) = said.update { it - noteId }

    private val tree by lazy { SubFolders(File(app.filesDir, "machines")) }

    /** The folders of the notes below this one, by where they are in its own. */
    fun subNotes(noteId: String): Map<String, File> = Offline.data.value.subNotesBelow(noteId).filterKeys { File(folder(app, noteId), it.substringBefore('/')).isDirectory }.mapValues { folder(app, it.value) }

    /** Where a path in the note's folder really is: in a sub-note's, perhaps. */
    fun at(noteId: String, path: String): File = tree.at(Offline.data.value, noteId, path)

    /**
     * Brings the note and those below it in step, with a place in its folder for each sub-note. [still]: no command
     * runs in it now, so what one did with the folders themselves can be told.
     */
    suspend fun allInStep(noteId: String, still: Boolean) {
        if (still) try {
            gathering.withLock {
                val ops = withContext(Dispatchers.IO) { tree.gather(Offline.read(), noteId, java.time.Instant.now().toString(), Backend.owner(), { UUID.randomUUID().toString() }, PhoneStore.connected.value.mapTo(HashSet()) { it.name }, held = noteId in lent) }
                for (op in ops) { Offline.change(op, notify = false); if (op is Op.CreateNote) seen.remove(op.note.id) }
                if (ops.isNotEmpty()) Backend.changed()
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Pervestiga", "the sub-notes' folders weren't looked at", e) }
        inStep(noteId)
        for (id in Offline.read().subNotesBelow(noteId).values) inStep(id)
        withContext(Dispatchers.IO) { runCatching { tree.show(Offline.read(), noteId) } }
    }
    private val gathering = Mutex()

    /** The files of sub-notes that [code] names are given to a run of the built-in Python, which sees only the note's own folder. */
    suspend fun lend(noteId: String, code: String): SubFolders.Lent? = withContext(Dispatchers.IO) {
        lent += noteId
        try { tree.lend(Offline.read(), noteId, code).also { if (it == null) lent -= noteId } } catch (e: Exception) { lent -= noteId; throw e }
    }
    suspend fun takeBack(l: SubFolders.Lent, whole: Boolean) = withContext(Dispatchers.IO) { try { tree.takeBack(Offline.read(), l, whole) } finally { lent -= l.id } }
    private val lent = ConcurrentHashMap.newKeySet<String>()

    /** The note's folder: the machine's /work. */
    fun folder(context: Context, noteId: String) = File(context.filesDir, "machines/$noteId/work/files")
    private fun record(noteId: String) = File(app.filesDir, "machines/$noteId/$RECORD")

    @OptIn(FlowPreview::class)
    fun init(context: Context) {
        app = context.applicationContext
        Backend.scope.launch {
            var before: LocalData? = null
            Offline.data.debounce(700).collect { d ->
                val was = before
                before = d
                // The first is only how things are: a note's folder is looked at when the note is used.
                if (was == null || (was.notes === d.notes && was.cells === d.cells)) return@collect
                for (id in d.notes.keys) if (locks.containsKey(id) && (was.notes[id] !== d.notes[id] || !same(was.cellsOf(id), d.cellsOf(id)))) inStep(id)
            }
        }
    }

    private fun same(a: List<Cell>, b: List<Cell>) = a.size == b.size && a.indices.all { a[it] === b[it] }

    private fun files(dir: File): Map<String, Pair<Long, Long>> =
        (listOf(File(dir, NOTE_FILE)) + listOf(CELLS_DIR, RESULTS_DIR).flatMap { File(dir, it).listFiles().orEmpty().toList() })
            .associate { it.path to (it.lastModified() to it.length()) }

    /** A new attempt has the files of the note it came from, those its code imports and reads. */
    suspend fun attempt(from: String, to: String) {
        inStep(from)
        val left = locks.getOrPut(to) { Mutex() }.withLock {
            withContext(Dispatchers.IO) { runCatching { NoteBook.bring(folder(app, from), folder(app, to).apply { mkdirs() }, Offline.read().subNotes(from).keys) } }
        }.onFailure { android.util.Log.w("Pervestiga", "an attempt's files weren't copied", it) }.getOrDefault(emptyList())
        if (left.isNotEmpty()) said.update { it + (to to it[to].orEmpty() + left) }
        inStep(to)
    }

    /** Whether the note's files are other than when this was last asked: a program still going may have changed them. */
    fun moved(noteId: String): Boolean { val now = files(folder(app, noteId)); val was = stood.put(noteId, now); return was != null && was != now }
    private val stood = ConcurrentHashMap<String, Map<String, Pair<Long, Long>>>()

    /** The cells whose code a program wrote, in the note's folder, since the app was opened. */
    fun written(noteId: String): Set<String> = written[noteId].orEmpty()
    private val written = ConcurrentHashMap<String, Set<String>>()

    /** Notes to look at again in a moment. */
    private val soon = ConcurrentHashMap.newKeySet<String>()

    /**
     * Brings the note and its folder in step, both ways. Quiet when it can't: the next time tries again.
     * A file still being written is looked at again by itself, so nobody waits for it (a command's end, say).
     */
    suspend fun inStep(noteId: String, tell: Boolean = true) = inStep(noteId, tell) {}

    /**
     * Puts what the cell's run made in the note's results/. [here] is a run in the folder itself, where the
     * files its code wrote already are. Called once the run is the cell's last.
     */
    suspend fun keepResults(noteId: String, cellId: String, run: LastRun, made: LocalOutputs, here: Boolean) =
        inStep(noteId, true) { it.keep(noteId, cellId, run.ranAt, resultFiles(made.manifest.items, here).map { (name, file) -> NoteBook.Result(name, made.file(file)) }) }

    /** Without the app's own files in results/, which another cell's end may have put there while this one ran. */
    fun ownOnly(noteId: String, made: LocalOutputs): LocalOutputs? {
        val book = NoteBook(folder(app, noteId), record(noteId))
        val items = made.manifest.items.filterNot { i -> i.source == "file" && i.name?.let { book.kept(noteId, it) } == true }
        return if (items.isEmpty()) null else LocalOutputs(made.manifest.copy(items = items), made.dir)
    }

    /** [tell]: the folder may have changed, and its copy in Documents follows. */
    private suspend fun inStep(noteId: String, tell: Boolean, then: (NoteBook) -> Unit) {
        try {
            val again = locks.getOrPut(noteId) { Mutex() }.withLock {
                // What is being typed is part of the note.
                withContext(Dispatchers.Main.immediate) { AgentSessions.screenOf(noteId) }?.flush()
                withContext(Dispatchers.IO) { look(noteId).also { then(NoteBook(folder(app, noteId), record(noteId))) } }
            }
            if (tell) NoteFolder.touched(noteId)
            if (again && soon.add(noteId)) Backend.scope.launch { delay(NoteBook.SETTLED_MS); soon.remove(noteId); inStep(noteId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Pervestiga", "a note's folder wasn't brought in step", e)
        }
    }

    /** One look; whether to look again, for a file that was still being written. */
    private suspend fun look(noteId: String): Boolean {
        val d = Offline.read()
        val note = d.notes[noteId]?.takeIf { it.deletedAt == null } ?: return false
        val cells = d.cellsOf(noteId)
        val dir = folder(app, noteId)
        // A command in a note above it took its folder away, perhaps to another place: [allInStep] tells once it is done.
        if (tree.lost(noteId) && generateSequence(d.mainOf(noteId)) { d.mainOf(it.id) }.any { PhoneMachines.busy(it.id) }) return false
        val now = files(dir)
        seen[noteId]?.let { if (it.note === note && same(it.cells, cells) && it.files == now) return false }
        val step = NoteBook(dir, record(noteId)).look(note, cells, java.time.Instant.now().toString(), { UUID.randomUUID().toString() })
        for (op in step.changes) Offline.change(op, notify = false)
        val new = step.changes.flatMap { op -> when (op) { is Op.CreateCells -> op.rows.map { it.id }; is Op.PatchCell -> listOfNotNull(op.id.takeIf { "content" in op.fields }); else -> emptyList() } }
        if (new.isNotEmpty()) written.merge(noteId, new.toSet()) { a, b -> a + b }
        step.finish()
        val lines = step.said.filter { told.getOrPut(noteId) { ConcurrentHashMap.newKeySet() }.add(it) }
        if (lines.isNotEmpty()) said.update { it + (noteId to it[noteId].orEmpty() + lines) }
        if (step.changes.isNotEmpty()) Backend.changed()
        if (step.quiet && !step.again) seen[noteId] = Seen(note, cells, now) else seen.remove(noteId)
        return step.again
    }

    /** The note was deleted for good: its folder goes with it. */
    suspend fun forget(noteId: String) {
        seen.remove(noteId)
        locks.remove(noteId)
        told.remove(noteId)
        written.remove(noteId)
        stood.remove(noteId)
        AutoRuns.forget(noteId)
        dismiss(noteId)
        PhoneMachines.drop(app, noteId)
    }

    /** The app's record of which file is which cell, beside the folder (core NoteBook.kt says why). */
    const val RECORD = "note.json"
}
