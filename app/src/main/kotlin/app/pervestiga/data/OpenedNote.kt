package app.pervestiga.data

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A note to open, from a tap on one of the app's own notifications (run/AgentService.kt). */
object OpenedNote {
    private const val ACTION = "app.pervestiga.OPEN_NOTE"
    private const val NOTE = "note"
    private val UUID = Regex("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")
    private val _note = MutableStateFlow<String?>(null)
    val note: StateFlow<String?> = _note

    fun intent(context: Context, activity: Class<*>, noteId: String): Intent =
        Intent(context, activity).setAction(ACTION).putExtra(NOTE, noteId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Any app can send this, so only a note's id is taken, and it opens only what the signed-in user can see. */
    fun accept(intent: Intent?) {
        if (intent?.action == ACTION) _note.value = intent.getStringExtra(NOTE)?.takeIf(UUID::matches)
    }

    fun take(): String? = _note.value.also { _note.value = null }
}
