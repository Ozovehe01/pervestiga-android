package app.pervestiga.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import app.pervestiga.core.KeptNote
import app.pervestiga.core.KeptProjects
import app.pervestiga.core.LocalData
import app.pervestiga.core.NOTES_FOLDER
import app.pervestiga.core.NoteKeeper
import app.pervestiga.core.Project
import app.pervestiga.core.isMemoryNote
import app.pervestiga.core.onPhone
import app.pervestiga.core.safeName
import app.pervestiga.core.toAccount
import app.pervestiga.core.withKept
import app.pervestiga.run.PhoneActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

/**
 * Every note, with its files, in the phone's Documents too, where uninstalling the app leaves it (core
 * NoteKeeper.kt says what is there and how): kept up to date a moment after anything changes, and
 * looked through when the app opens, so an app installed again has its notes by itself.
 *
 * From Android 11 an app writes there without asking, but to read what it left before it was
 * uninstalled it needs the user's yes, once ([PhoneActions.askFiles]): until then only how many notes
 * there are can be told ([waiting]). Before Android 11 the same yes is needed to write there at all.
 */
object NoteFolder {
    private const val PREFS = "note-folder"
    private const val KEY_ON = "on"
    /** The notes earlier versions left, as one Markdown file each, have been looked for. */
    private const val KEY_LOOKED = "looked"
    private const val KEY_ASKED = "asked"
    private const val KEY_LATER = "later"
    /** Notes that were synced, each with whose account it was: they sync again when that account is signed in to. */
    private const val KEY_REJOIN = "rejoin"
    private const val KEY_ALL = "all"

    /** There are notes, and Android doesn't let their number be told yet. */
    const val SOME = -1

    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val root by lazy { @Suppress("DEPRECATION") File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), NOTES_FOLDER) }
    private val keeper by lazy { NoteKeeper(root, app.filesDir, File(app.filesDir, "kept")) }
    private val lock = Mutex()

    /** Where the notes are, as the user finds them. */
    const val LOCATION = "Documents/Pervestiga"

    private val _waiting = MutableStateFlow(0)
    /** How many notes from before the app was uninstalled are there and can't be opened yet ([SOME] when that isn't known). */
    val waiting: StateFlow<Int> = _waiting.asStateFlow()

    private val _barred = MutableStateFlow(false)
    /** Whether Android has to be asked before what is there can be kept up to date (NoteKeeper.keep). */
    val barred: StateFlow<Boolean> = _barred.asStateFlow()

    private val _left = MutableStateFlow(0)
    /** How many files the phone has no room to keep twice. */
    val left: StateFlow<Int> = _left.asStateFlow()

    val isOn: Boolean get() = prefs.getBoolean(KEY_ON, true)
    private val writes get() = isOn && (Build.VERSION.SDK_INT >= 30 || PhoneActions.allFiles(app))

    fun setOn(on: Boolean) {
        prefs.edit().putBoolean(KEY_ON, on).apply()
        Backend.scope.launch { if (on) { quietly { find() }; everything() } else quietly { locked { keeper.stop(); _barred.value = false } } }
    }

    // ------------------------------------------------------------------ keeping them there

    private val due = LinkedHashSet<String>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Something of the note changed, or a file in its folder. */
    fun touched(noteId: String) { synchronized(due) { due += noteId }; wake.trySend(Unit) }

    private suspend fun everything() = Offline.read().notes.keys.forEach(::touched)

    fun init(context: Context) {
        app = context.applicationContext
        Backend.scope.launch {
            quietly { fromEarlier() }
            quietly { find() }
            quietly { locked { keeper.tidy() } }
            var was = Offline.read()
            everything()
            launch { for (x in wake) { delay(1_500); quietly { bringUpToDate() } } }
            Offline.data.collect { d ->
                val before = was
                was = d
                // At once: a note deleted for good must never come back.
                for (id in before.notes.keys) if (id !in d.notes) quietly { locked { keeper.forget(id) } }
                val here = before.phone != d.phone
                val filed = before.projects != d.projects
                val cells = if (before.cells === d.cells) emptySet() else (d.cells.values.filter { before.cells[it.id] !== it } + before.cells.values.filter { it.id !in d.cells }).mapTo(HashSet()) { it.noteId }
                for ((id, n) in d.notes) if (before.notes[id] !== n || id in cells || (here && before.onPhone(id) != d.onPhone(id)) || (filed && n.projectId != null)) touched(id)
                if (filed) wake.trySend(Unit)
            }
        }
    }

    private suspend fun bringUpToDate() {
        val ids = synchronized(due) { due.toList().also { due.clear() } }
        if (!writes) return
        for (id in ids) {
            val note = Offline.read().notes[id] ?: continue
            // Its folder says what the note says, whether it was opened or not.
            if (note.deletedAt == null && !isMemoryNote(note.title, note.parentId)) NoteBooks.inStep(id, tell = false)
            quietly { locked { val d = Offline.read(); if (id in d.notes && !keeper.keep(d, id, account())) _barred.value = true } }
        }
        // Not over the projects of notes that are still to be found.
        locked { if (_waiting.value == 0) keeper.keepProjects(Offline.read(), account()); _left.value = keeper.left }
    }

    private fun account() = if (Offline.remembered == null) null else Backend.owner()

    /** The note was deleted for good. */
    suspend fun forget(noteId: String) = quietly { locked { keeper.forget(noteId) } }

    // ------------------------------------------------------------------ finding them again

    /** Takes the notes that are there and not in the app back into it, those Android lets it read. */
    suspend fun find() = locked {
        if (!isOn) return@locked
        val here = Offline.read()
        val ids = keeper.found(here.notes.keys)
        val open = PhoneActions.allFiles(app)
        val kept = ids.mapNotNull(keeper::read)
        val there = keeper.readProjects()
        for (k in kept) quietly { keeper.bring(k) }
        if (open) ids.filter { id -> kept.none { it.note.id == id } }.forEach(keeper::unreadable)
        if (kept.isNotEmpty() || there.projects.isNotEmpty()) take(kept) { it.withKept(kept, there) }
        prefs.edit().apply {
            val synced = kept.mapNotNull { k -> k.account?.let { "${k.note.id} $it" } }
            if (synced.isNotEmpty()) putStringSet(KEY_REJOIN, prefs.getStringSet(KEY_REJOIN, null).orEmpty() + synced)
            if (kept.isNotEmpty() && there.all != null) putString(KEY_ALL, there.all)
        }.apply()
        if (!prefs.getBoolean(KEY_LOOKED, false)) {
            if (!root.isDirectory || ids.isNotEmpty()) prefs.edit().putBoolean(KEY_LOOKED, true).apply()
            else if (open) { fromMarkdown(); prefs.edit().putBoolean(KEY_LOOKED, true).apply() }
        }
        _waiting.value = if (open) 0 else (ids.size - kept.size).takeIf { it > 0 } ?: if (prefs.getBoolean(KEY_LOOKED, false)) 0 else SOME
        _barred.value = barredNow()
    }

    private fun barredNow() = Build.VERSION.SDK_INT >= 30 && isOn && !PhoneActions.allFiles(app) && keeper.barred()

    private suspend fun take(kept: List<KeptNote>, f: (LocalData) -> LocalData) {
        Offline.update(f)
        Backend.changed()
        kept.forEach { touched(it.note.id) }
    }

    /** The notes earlier versions kept as one Markdown file each. */
    private suspend fun fromMarkdown() {
        val old = keeper.old()
        if (old.isEmpty()) return
        val projects = HashMap<String, Project>()
        val had = Offline.read().projects
        val kept = old.map { o ->
            val project = o.project?.let { name -> projects.getOrPut(name) { had.firstOrNull { safeName(it.name, "Project") == name } ?: Project(UUID.randomUUID().toString(), name) } }
            KeptNote(o.note.copy(projectId = project?.id), o.cells, project)
        }
        take(kept) { it.withKept(kept, KeptProjects()) }
        old.forEach { o -> quietly { keeper.taken(o) } }
    }

    /** Asks for Android's yes, waits for the answer, and opens what is there. */
    suspend fun open() {
        PhoneActions.askFiles(app, needed = true)
        find()
        if (writes) everything()
    }

    /** The app is in front: the user may have said yes on Android's own page. */
    fun look() {
        Backend.scope.launch {
            quietly {
                if (!PhoneActions.allFiles(app)) locked { _barred.value = barredNow() }
                else if (_waiting.value != 0 || _barred.value) { find(); everything() }
            }
        }
    }

    /** Before Android 11, asks once, when there is something to keep or to find: a note is only safe there. */
    suspend fun askOnce() {
        if (Build.VERSION.SDK_INT >= 30 || !isOn || PhoneActions.allFiles(app) || prefs.getBoolean(KEY_ASKED, false)) return
        if (_waiting.value == 0 && Offline.read().notes.isEmpty()) return
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
        open()
    }

    /** The question on the list of notes was put away; Settings still has it. */
    val later: Boolean get() = prefs.getBoolean(KEY_LATER, false)
    fun later() = prefs.edit().putBoolean(KEY_LATER, true).apply()

    /** Signed in: the notes that were synced with this account sync with it again. */
    suspend fun rejoin() {
        val all = prefs.getStringSet(KEY_REJOIN, null).orEmpty()
        val me = Backend.owner()
        val mine = all.filter { it.endsWith(" $me") }
        val every = prefs.getString(KEY_ALL, null) == me
        if (mine.isEmpty() && !every) return
        Offline.update { d -> mine.map { it.substringBefore(' ') }.filter { it in d.notes && d.onPhone(it) }.fold(d) { a, id -> a.toAccount(id) }.let { if (every) it.copy(all = true) else it } }
        prefs.edit().putStringSet(KEY_REJOIN, all - mine.toSet()).apply { if (every) remove(KEY_ALL) }.apply()
        Backend.changed()
    }

    // ------------------------------------------------------------------ from versions before this one

    @Serializable private data class Written(val uri: String)
    @Serializable private data class Earlier(val notes: Map<String, Written> = emptyMap())

    /** This app's own Markdown files from before each note had its folder there: the folders take their place. */
    private suspend fun fromEarlier() = locked {
        val f = File(app.filesDir, "note-folder.json").takeIf { it.isFile } ?: return@locked
        // The notes are in the app: there is nothing to find.
        prefs.edit().putBoolean(KEY_LOOKED, true).apply()
        val was = runCatching { Backend.json.decodeFromString(Earlier.serializer(), f.readText()) }.getOrDefault(Earlier())
        for (w in was.notes.values) runCatching { if (w.uri.startsWith("content:")) app.contentResolver.delete(Uri.parse(w.uri), null, null) else File(w.uri).delete() }
        root.listFiles().orEmpty().filter { it.isDirectory }.forEach { it.delete() } // the folders that are empty now
        f.delete()
    }

    private suspend fun <T> locked(f: suspend () -> T): T = lock.withLock { withContext(Dispatchers.IO) { f() } }

    private suspend fun quietly(f: suspend () -> Unit) {
        try { f() } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Pervestiga", "the notes in Documents weren't brought up to date", e) }
    }
}
