package app.pervestiga.run

import android.content.Context
import android.content.SharedPreferences
import app.pervestiga.core.AutoRun
import app.pervestiga.core.RanOn
import app.pervestiga.core.cellsOf
import app.pervestiga.data.Backend
import app.pervestiga.data.NoteBooks
import app.pervestiga.data.Offline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs cells again when what they run on has changed, whoever changed it: the user here, or a program in the note's
 * terminal. core's AutoRun.kt says which. Only the open note's, and only on the phone: nothing goes to the cloud by itself.
 */
object AutoRuns {
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val json = Json { ignoreUnknownKeys = true }
    private val all = ConcurrentHashMap<String, AutoRun>()

    /** Notes whose cells run only when told to. */
    val manual: StateFlow<Set<String>> get() = off
    private val off = MutableStateFlow<Set<String>>(emptySet())
    /** The cells the user is in the middle of. */
    val writing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun init(context: Context) {
        app = context.applicationContext
        prefs = app.getSharedPreferences("auto", Context.MODE_PRIVATE)
        off.value = prefs.getStringSet(MANUAL, null).orEmpty().toSet()
    }

    fun set(noteId: String, on: Boolean) {
        off.value = if (on) off.value - noteId else off.value + noteId
        prefs.edit().putStringSet(MANUAL, off.value).apply()
    }

    private fun file(noteId: String) = File(app.filesDir, "auto/$noteId.json")

    /** Does something with what is known of the note, and keeps what came of it. */
    private suspend fun <T> with(noteId: String, then: (AutoRun) -> T): T? = withContext(Dispatchers.IO) {
        if (noteId !in Offline.data.value.notes) return@withContext null
        val a = all.getOrPut(noteId) { AutoRun(NoteBooks.folder(app, noteId), runCatching { json.decodeFromString(RanOn.serializer(), file(noteId).readText()) }.getOrNull()) { path -> NoteBooks.at(noteId, path) } }
        synchronized(a) {
            val was = a.kept
            then(a).also { if (a.kept != was) runCatching { file(noteId).run { parentFile?.mkdirs(); writeText(json.encodeToString(RanOn.serializer(), a.kept!!)) } } }
        }
    }

    /** Someone runs this cell. */
    fun asked(noteId: String, cellId: String) { asking[noteId] = Backend.scope.launch { with(noteId) { it.asked(Offline.data.value.cellsOf(noteId), cellId) } } }
    private val asking = ConcurrentHashMap<String, Job>()

    /** A run of it has ended, and is about to be saved. */
    suspend fun ended(noteId: String, cellId: String, at: String?) { asking.remove(noteId)?.join(); with(noteId) { it.ended(Offline.data.value.cellsOf(noteId), cellId, at) } }

    /** Written on another device: it runs there, not here at every letter. */
    fun elsewhere(noteIds: Set<String>) { for (id in noteIds) Backend.scope.launch { if (known(id)) { NoteBooks.inStep(id); with(id) { it.hold(Offline.data.value.cellsOf(id)) } } } }
    private fun known(noteId: String) = all.containsKey(noteId) || file(noteId).isFile

    fun forget(noteId: String) {
        all.remove(noteId)
        if (noteId in off.value) set(noteId, true)
        file(noteId).delete()
    }

    /** For as long as the note is open. [busy]: something else runs its cells now. [run] ends with the cell's run. */
    suspend fun follow(noteId: String, busy: () -> Boolean, run: suspend (String) -> Unit, stop: (String) -> Unit): Unit = coroutineScope {
        var runs: Job? = null
        while (true) {
            delay(LOOK)
            withContext(Dispatchers.IO) { if (NoteBooks.moved(noteId)) NoteBooks.inStep(noteId) }
            if (noteId in off.value || busy()) continue
            val going = Offline.data.value.cellsOf(noteId).mapNotNullTo(HashSet()) { c -> c.id.takeIf { CellRuns.of(it) != null } }
            if (going.isEmpty() && runs?.isActive == true) continue // between one and the next
            val step = with(noteId) { a -> val cells = Offline.data.value.cellsOf(noteId); a.look(cells, going, writing.toSet(), NoteBooks.written(noteId)) { CellRun.staysHere(app, noteId, it.language, it.content) } } ?: continue
            step.stop.forEach(stop)
            if (step.run.isNotEmpty()) runs = launch {
                for (id in step.run) try { run(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Pervestiga", "a cell didn't run again", e) }
            }
        }
    }

    private const val LOOK = 1_000L
    private const val MANUAL = "manual"
}
