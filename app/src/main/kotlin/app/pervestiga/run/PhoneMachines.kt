package app.pervestiga.run

import android.content.Context
import android.net.ConnectivityManager
import app.pervestiga.data.Backend
import app.pervestiga.data.GitHub
import app.pervestiga.data.NoteBooks
import app.pervestiga.data.PhoneStore
import app.pervestiga.engine.LinuxBox
import app.pervestiga.engine.PhoneFilesHere
import app.pervestiga.engine.PhoneMachine
import app.pervestiga.engine.deleteRecursivelyNoFollow
import app.pervestiga.ui.AgentSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Deletes what is in [dir] but [stays] (and the folders they are in). */
internal fun keepOnly(dir: File, stays: List<File>) {
    for (f in dir.listFiles().orEmpty()) when {
        f in stays -> {}
        stays.any { it.startsWith(f) } -> keepOnly(f, stays)
        else -> runCatching { f.deleteRecursivelyNoFollow() }
    }
}

/**
 * This phone's own machine (engine PhoneMachine.kt), one for each note, kept by the app rather than by a
 * screen: a command goes on with its note closed, and the note finds it again. They share one Linux.
 */
object PhoneMachines {
    private val machines = HashMap<String, PhoneMachine>()
    private var box: LinuxBox? = null

    private fun home(app: Context) = File(app.filesDir, "linux")
    private fun notes(app: Context) = File(app.filesDir, "machines")

    @Synchronized
    private fun box(app: Context): LinuxBox = box ?: LinuxBox.android(
        File(app.applicationInfo.nativeLibraryDir), home(app), android.os.Process::sendSignal,
        names = { nameservers(app) }, files = android.os.Environment.getExternalStorageDirectory(), git = { own -> runCatching { GitHub.settings(own) }.getOrNull() },
    ).also { box = it }

    /** Whether this phone can have it. */
    fun available(context: Context) = box(context.applicationContext).available

    /** Whether it has been used, so something may be installed in it. */
    fun used(context: Context) = box(context.applicationContext).ready

    /** The note's; null when this phone can't have one. */
    @Synchronized
    fun of(context: Context, noteId: String): PhoneMachine? {
        val app = context.applicationContext
        machines[noteId]?.let { return it }
        val box = box(app).takeIf { it.available } ?: return null
        return PhoneMachine(box, File(notes(app), noteId), Backend.scope, PhoneStore::homes, Awake(app, noteId)::hold, PhoneActions(app), PhoneFilesHere(android.os.Environment.getExternalStorageDirectory(), { PhoneActions.allFiles(app) }) { needed, asking -> watch(app, box); asked = android.os.SystemClock.elapsedRealtime(); PhoneActions.askFiles(app, needed, asking); asked = android.os.SystemClock.elapsedRealtime() }) { NoteBooks.inStep(noteId) }.also { machines[noteId] = it }
    }

    /** A program that is already running looks for the phone's files: that asks the user for them too. */
    private var watcher: android.os.FileObserver? = null
    @Volatile private var asked = 0L
    @Synchronized
    private fun watch(app: Context, box: LinuxBox) {
        if (watcher != null || PhoneActions.allFiles(app)) return
        @Suppress("DEPRECATION")
        watcher = object : android.os.FileObserver(box.closed.path, OPEN) {
            override fun onEvent(event: Int, path: String?) {
                val now = android.os.SystemClock.elapsedRealtime()
                // Again after a while, not for each folder it walks through; and never for the app's own looking.
                if (PhoneActions.allFiles(app) || now - asked < 60_000) return
                asked = now
                Backend.scope.launch(Dispatchers.IO) { PhoneActions.askFiles(app, true) }
            }
        }.apply { startWatching() }
    }

    /** The user has opened the phone's files to the app, or closed them: what is running sees it too. */
    fun filesOpened(context: Context) { val app = context.applicationContext; box(app).takeIf { it.available }?.let { runCatching { it.phoneFiles(PhoneActions.allFiles(app)) } } }

    /** The network's own name servers: some networks answer only through theirs. */
    private fun nameservers(app: Context): List<String> = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.takeIf { a -> '%' !in a } }
    }.getOrDefault(emptyList())

    /** The commands running in the note are stopped. */
    fun stop(noteId: String) { synchronized(this) { machines[noteId] }?.stopAll() }

    /** The note was deleted for good: what runs in it is stopped, and its folder goes. */
    suspend fun drop(context: Context, noteId: String) = withContext(Dispatchers.IO) {
        val m = synchronized(this@PhoneMachines) { machines.remove(noteId) }
        m?.stopAll()
        repeat(60) { if (m?.busy == true) delay(100) }
        runCatching { File(notes(context.applicationContext), noteId).deleteRecursivelyNoFollow() }
    }

    /**
     * Signing out: what runs in the account's notes is stopped, and the sign-ins made in their terminals and the
     * commands' history go. Their own folders stay, for when the same person signs in again: what cells and commands
     * wrote there is nowhere else. [everything]: the account is deleted, and they go too. The notes that [stay] are
     * this phone's own and nothing of theirs changes; what is installed goes when there are none.
     */
    suspend fun forget(context: Context, stay: Set<String>, everything: Boolean = false) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val all = synchronized(this@PhoneMachines) { machines.keys.filter { it !in stay }.mapNotNull { machines.remove(it) } }
        all.forEach { it.stopAll() }
        repeat(60) { if (all.any { it.busy }) delay(100) }
        for (note in notes(app).listFiles().orEmpty()) if (note.name !in stay) {
            if (everything) runCatching { note.deleteRecursivelyNoFollow() }
            else keepOnly(note, listOf(NoteBooks.folder(app, note.name), File(note, NoteBooks.RECORD)))
        }
        if (stay.isEmpty()) runCatching { box(app).reset() }
    }

    /**
     * Keeps the app going while the note's commands run, once one has lasted a little: with the app closed
     * or the phone locked, Android would stop them.
     */
    private class Awake(private val app: Context, private val noteId: String) {
        private var running = 0
        private var soon: Job? = null

        fun hold(on: Boolean) {
            Backend.scope.launch(Dispatchers.Main) {
                running += if (on) 1 else -1
                if (running > 0 && soon == null) soon = launch { delay(2_500); AgentSessions.commands(app, noteId, true) }
                if (running == 0) { soon?.cancel(); soon = null; AgentSessions.commands(app, noteId, false) }
            }
        }
    }
}
