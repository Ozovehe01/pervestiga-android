package app.pervestiga.ui

import android.content.Context
import app.pervestiga.core.AgentState
import app.pervestiga.core.awayText
import app.pervestiga.core.displayTitle
import app.pervestiga.data.Backend
import app.pervestiga.data.Offline
import app.pervestiga.run.AgentService
import app.pervestiga.run.CellRuns
import app.pervestiga.run.LiveNote
import app.pervestiga.run.OpenNote
import app.pervestiga.run.PhoneMachines
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A request being worked on, for the notification: its note, what was asked, and what it's doing. */
data class AgentWork(val noteId: String, val request: String, val doing: String)

/**
 * The Assistant's work in every note, kept by the app rather than by a screen: opening a note again
 * finds its request as it is, still going or just finished. Main thread only.
 */
object AgentSessions {
    private val sessions = LinkedHashMap<String, AgentSession>()
    /** The notes with a request going. */
    private val asking = HashSet<String>()
    private val _working = MutableStateFlow<List<AgentWork>>(emptyList())
    /** The requests going now; empty when there is nothing to keep the app awake for. */
    val working: StateFlow<List<AgentWork>> = _working

    fun of(context: Context, noteId: String): AgentSession {
        val app = context.applicationContext
        return sessions.getOrPut(noteId) { AgentSession(Backend.scope, noteId, LiveNote(app, noteId), app) { changed(app, it) } }
    }

    /** The note as it is open on a screen now; null when it isn't. */
    fun screenOf(noteId: String): OpenNote? = sessions[noteId]?.note?.screen

    /** The note's screen is gone ([saving] what was typed). A request still going goes on; else the thread is the saved one next time. */
    fun left(noteId: String, screen: OpenNote, saving: Job) {
        val s = sessions[noteId] ?: return
        s.note.close(screen, saving)
        if (s.note.screen == null && !s.working) sessions.remove(noteId)
    }

    /** A cell of the note ran on the server: what it saved there is new to the cloud's terminal. */
    fun serverRan(noteId: String) { sessions[noteId]?.note?.machines?.cloud?.cellRan() }

    fun stop(noteId: String) {
        if (noteId == "github") return app.pervestiga.data.GitHub.cancel()
        sessions[noteId]?.stop()
        if (noteId in commands) PhoneMachines.stop(noteId)
        CellRuns.stop(noteId)
    }

    /** The notes whose terminal is running something on this phone. */
    private val commands = LinkedHashSet<String>()

    /** A command in the note's terminal goes on, on this phone, or none does any more: it keeps the app awake as a request does. */
    fun commands(context: Context, noteId: String, running: Boolean) {
        if (!(if (running) commands.add(noteId) else commands.remove(noteId))) return
        val before = _working.value.any { it.noteId == noteId }
        _working.value = all()
        if (running && !before) AgentService.start(context)
    }

    /** The cells running on this phone, and their notes. */
    private val cells = LinkedHashMap<String, String>()

    /** A cell goes on on this phone, or doesn't any more: it keeps the app awake as a request does. */
    fun cell(context: Context, noteId: String, cellId: String, running: Boolean) {
        if (running == (cellId in cells)) return
        val before = _working.value.any { it.noteId == noteId }
        if (running) cells[cellId] = noteId else cells -= cellId
        _working.value = all()
        if (running && !before) AgentService.start(context)
    }

    private fun all(): List<AgentWork> {
        val asked = sessions.values.mapNotNull { s ->
            val item = s.items.lastOrNull { it.state is AgentState.Working } ?: return@mapNotNull null
            AgentWork(s.noteId, item.request, (item.state as AgentState.Working).doing)
        }
        val typed = commands.filter { id -> asked.none { it.noteId == id } }.map { if (it == "github") AgentWork(it, "GitHub", "Waiting for you to allow Pervestiga on GitHub") else AgentWork(it, "Terminal", "Running a command on this phone") }
        val ran = cells.values.distinct().filter { id -> (asked + typed).none { it.noteId == id } }.map { id ->
            AgentWork(id, Offline.data.value.notes[id]?.title?.let(::displayTitle) ?: "Pervestiga", "Running code on this phone")
        }
        return ran + typed + asked
    }

    /** Signing out: nothing goes on for the account that was here. */
    fun forget() {
        val all = sessions.values.toList()
        sessions.clear()
        asking.clear()
        commands.clear()
        _working.value = all()
        all.forEach { it.leave() }
    }

    private fun changed(context: Context, session: AgentSession) {
        if (sessions[session.noteId] !== session) return
        val held = _working.value.any { it.noteId == session.noteId }
        val before = session.noteId in asking
        val now = session.items.any { it.state is AgentState.Working }
        if (now) asking += session.noteId else asking -= session.noteId
        _working.value = all()
        if (now && !held) AgentService.start(context)
        if (before && !now && session.note.screen?.showing != true) {
            val item = session.items.lastOrNull() ?: return
            awayText(item.request, item.state)?.let { (title, text) -> AgentService.tellDone(context, session.noteId, title, text) }
        }
    }
}
