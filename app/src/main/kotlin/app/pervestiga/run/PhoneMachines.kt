package app.pervestiga.run

import android.content.Context
import android.net.ConnectivityManager
import app.pervestiga.data.Backend
import app.pervestiga.data.GitHub
import app.pervestiga.data.PhoneStore
import app.pervestiga.engine.LinuxBox
import app.pervestiga.engine.PhoneMachine
import app.pervestiga.engine.deleteRecursivelyNoFollow
import app.pervestiga.ui.AgentSessions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
        names = { nameservers(app) }, git = { own -> runCatching { GitHub.settings(own) }.getOrNull() },
    ).also { box = it }

    /** Whether this phone can have it. */
    fun available(context: Context) = box(context.applicationContext).available

    /** The note's; null when this phone can't have one. */
    @Synchronized
    fun of(context: Context, noteId: String): PhoneMachine? {
        val app = context.applicationContext
        machines[noteId]?.let { return it }
        val box = box(app).takeIf { it.available } ?: return null
        return PhoneMachine(box, File(notes(app), noteId), Backend.scope, PhoneStore::homes, Awake(app, noteId)::hold, PhoneActions(app)) { if (PhoneActions.allFiles(app)) mapOf("/sdcard" to android.os.Environment.getExternalStorageDirectory()) else emptyMap() }.also { machines[noteId] = it }
    }

    /** The network's own name servers: some networks answer only through theirs. */
    private fun nameservers(app: Context): List<String> = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.takeIf { a -> '%' !in a } }
    }.getOrDefault(emptyList())

    /** The commands running in the note are stopped. */
    fun stop(noteId: String) { synchronized(this) { machines[noteId] }?.stopAll() }

    /** Signing out: what runs is stopped, and the notes' files here and everything installed go. */
    suspend fun forget(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val all = synchronized(this@PhoneMachines) { machines.values.toList().also { machines.clear() } }
        all.forEach { it.stopAll() }
        repeat(60) { if (all.any { it.busy }) delay(100) }
        runCatching { notes(app).deleteRecursivelyNoFollow() }
        runCatching { box(app).reset() }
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
