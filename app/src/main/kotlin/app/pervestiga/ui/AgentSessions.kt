package app.pervestiga.ui

import android.content.Context
import app.pervestiga.core.AgentState
import app.pervestiga.core.awayText
import app.pervestiga.data.Backend
import app.pervestiga.run.AgentService
import app.pervestiga.run.LiveNote
import app.pervestiga.run.OpenNote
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
    private val _working = MutableStateFlow<List<AgentWork>>(emptyList())
    /** The requests going now; empty when there is nothing to keep the app awake for. */
    val working: StateFlow<List<AgentWork>> = _working

    fun of(context: Context, noteId: String): AgentSession {
        val app = context.applicationContext
        return sessions.getOrPut(noteId) { AgentSession(Backend.scope, noteId, LiveNote(app, noteId), app) { changed(app, it) } }
    }

    /** The note's screen is gone ([saving] what was typed). A request still going goes on; else the thread is the saved one next time. */
    fun left(noteId: String, screen: OpenNote, saving: Job) {
        val s = sessions[noteId] ?: return
        s.note.close(screen, saving)
        if (s.note.screen == null && !s.working) sessions.remove(noteId)
    }

    fun stop(noteId: String) { sessions[noteId]?.stop() }

    /** Signing out: nothing goes on for the account that was here. */
    fun forget() {
        val all = sessions.values.toList()
        sessions.clear()
        _working.value = emptyList()
        all.forEach { it.leave() }
    }

    private fun changed(context: Context, session: AgentSession) {
        if (sessions[session.noteId] !== session) return
        val before = _working.value.any { it.noteId == session.noteId }
        _working.value = sessions.values.mapNotNull { s ->
            val item = s.items.lastOrNull { it.state is AgentState.Working } ?: return@mapNotNull null
            AgentWork(s.noteId, item.request, (item.state as AgentState.Working).doing)
        }
        val now = _working.value.any { it.noteId == session.noteId }
        if (now && !before) AgentService.start(context)
        if (before && !now && session.note.screen?.showing != true) {
            val item = session.items.lastOrNull() ?: return
            awayText(item.request, item.state)?.let { (title, text) -> AgentService.tellDone(context, session.noteId, title, text) }
        }
    }
}
