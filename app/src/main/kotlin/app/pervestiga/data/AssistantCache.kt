package app.pervestiga.data

import android.content.Context
import app.pervestiga.core.SavedHistory
import app.pervestiga.core.SavedTurn
import java.io.File

// The phone's copy of each note's assistant history (summary and saved turns) as last read from
// Supabase, so reopening the Assistant shows them at once, and offline. Supabase stays the record:
// every open reads it again and replaces this copy. One small JSON file per note, in app storage.
// In a note on this phone alone the conversation is here and nowhere else, in a file of its own.
object AssistantCache {
    private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** Only a note id names a file: no other text reaches the path. */
    private fun file(context: Context, noteId: String): File? =
        if (UUID.matches(noteId)) File(context.filesDir, "assistant-history/$noteId.json") else null

    fun read(context: Context, noteId: String): SavedHistory? = runCatching {
        file(context, noteId)?.takeIf { it.isFile }?.readText()?.let { Backend.json.decodeFromString(SavedHistory.serializer(), it) }
    }.getOrNull()

    fun write(context: Context, noteId: String, history: SavedHistory) {
        val f = file(context, noteId) ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(Backend.json.encodeToString(SavedHistory.serializer(), history))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }.onFailure { android.util.Log.w("AssistantCache", "couldn't write the Assistant history copy", it) }
    }

    // ------------------------------------------------------------------ on this phone alone

    /** The most turns kept for a note here; the account condenses older ones, this phone lets them go. */
    private const val KEPT = 200

    private fun hereFile(noteId: String): File? = if (UUID.matches(noteId)) File(PhoneStore.context.filesDir, "assistant-here/$noteId.json") else null

    @Synchronized fun here(noteId: String): SavedHistory? = runCatching {
        hereFile(noteId)?.takeIf { it.isFile }?.readText()?.let { Backend.json.decodeFromString(SavedHistory.serializer(), it) }
    }.getOrNull()

    @Synchronized fun keepHere(noteId: String, history: SavedHistory) {
        val f = hereFile(noteId) ?: return
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, "${f.name}.tmp")
        tmp.writeText(Backend.json.encodeToString(SavedHistory.serializer(), history.copy(turns = history.turns.takeLast(KEPT))))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        NoteFolder.touched(noteId)
    }

    /** Adds a turn, or keeps it as it is now. */
    @Synchronized fun addHere(noteId: String, turn: SavedTurn) {
        val h = here(noteId) ?: SavedHistory()
        keepHere(noteId, h.copy(turns = if (h.turns.any { it.id == turn.id }) h.turns.map { if (it.id == turn.id) turn else it } else h.turns + turn))
    }

    @Synchronized fun removeHere(noteId: String, id: String) { here(noteId)?.let { h -> keepHere(noteId, h.copy(turns = h.turns.filter { it.id != id })) } }

    @Synchronized fun noSummaryHere(noteId: String) { here(noteId)?.let { keepHere(noteId, it.copy(summary = "")) } }

    @Synchronized fun dropHere(noteId: String) { hereFile(noteId)?.delete() }

    /** The note was deleted for good. */
    fun forget(noteId: String) { dropHere(noteId); file(PhoneStore.context, noteId)?.delete() }
}
