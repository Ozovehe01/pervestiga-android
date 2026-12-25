package app.pervestiga.data

import app.pervestiga.core.Logged
import app.pervestiga.core.onPhone
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One tracked run (the web's lib/data/experiments.ts; table experiment_runs, owner-only). */
@Serializable
data class ExperimentRun(
    val id: String,
    @SerialName("cell_id") val cellId: String,
    @SerialName("ran_at") val ranAt: String,
    val outcome: String,
    val ms: Long,
    val where: String,
    @SerialName("code_hash") val codeHash: String,
    val logged: Logged,
)

/**
 * Experiment tracking: each run whose code called log() is kept with what it logged, so a note shows
 * its runs side by side. Recorded after the run is saved, best effort: a run that couldn't be recorded
 * still shows in its cell.
 */
object Experiments {
    @Serializable private data class Id(val id: String)

    private val db get() = Backend.client
    private val byNote = mutableMapOf<String, MutableStateFlow<List<ExperimentRun>?>>()

    /** The note's runs, newest first; null until loaded. */
    fun runs(noteId: String): StateFlow<List<ExperimentRun>?> = byNote.getOrPut(noteId) { MutableStateFlow(null) }

    /** The runs of a note on this phone alone are in a file here. */
    private fun file(noteId: String) = java.io.File(PhoneStore.context.filesDir, "experiment-runs/${noteId.filter { it.isLetterOrDigit() || it == '-' }}.json")
    private val rowsOf = kotlinx.serialization.builtins.ListSerializer(ExperimentRun.serializer())
    @Synchronized internal fun here(noteId: String): List<ExperimentRun> = runCatching { Backend.json.decodeFromString(rowsOf, file(noteId).readText()) }.getOrDefault(emptyList())
    @Synchronized private fun keepHere(noteId: String, rows: List<ExperimentRun>) {
        file(noteId).apply { parentFile?.mkdirs() }.writeText(Backend.json.encodeToString(rowsOf, rows.sortedByDescending { it.ranAt }.take(500)))
    }

    /** The note stops syncing: its runs are kept here. */
    suspend fun bringHere(noteId: String) { refresh(noteId); keepHere(noteId, runs(noteId).value.orEmpty()) }
    fun forget(noteId: String) { file(noteId).delete() }

    private fun row(noteId: String, r: ExperimentRun) = buildJsonObject {
        put("note_id", noteId); put("cell_id", r.cellId); put("ran_at", r.ranAt); put("outcome", r.outcome)
        put("ms", r.ms); put("where", r.where); put("code_hash", r.codeHash)
        put("logged", kotlinx.serialization.json.JsonObject(r.logged))
    }

    suspend fun refresh(noteId: String) {
        if (Offline.read().onPhone(noteId)) { byNote.getOrPut(noteId) { MutableStateFlow(null) }.value = here(noteId); return }
        // Made while the note was on this phone alone: they join it, now that it syncs.
        val left = here(noteId)
        if (left.isNotEmpty() && Offline.send()) {
            val known = db.from("experiment_runs").select(Columns.list("id")) { filter { eq("note_id", noteId) } }.decodeList<Id>().mapTo(HashSet()) { it.id }
            left.filter { it.id !in known }.let { new -> if (new.isNotEmpty()) db.from("experiment_runs").insert(new.map { r -> kotlinx.serialization.json.JsonObject(row(noteId, r) + ("id" to kotlinx.serialization.json.JsonPrimitive(r.id))) }) }
            forget(noteId)
        }
        val rows = db.from("experiment_runs").select(Columns.list("id", "cell_id", "ran_at", "outcome", "ms", "where", "code_hash", "logged")) {
            filter { eq("note_id", noteId) }
            order("ran_at", Order.DESCENDING)
            limit(500)
        }.decodeList<ExperimentRun>()
        (byNote.getOrPut(noteId) { MutableStateFlow(null) }).value = rows
    }

    /** Keeps a finished run that logged something. Never throws: tracking must not break a run. */
    suspend fun record(noteId: String, cellId: String, run: app.pervestiga.core.LastRun) {
        val logged = run.logged ?: return
        runCatching {
            val outcome = when (run.outcome) { app.pervestiga.core.RunOutcome.Ok -> "ok"; app.pervestiga.core.RunOutcome.Error -> "error"; app.pervestiga.core.RunOutcome.Timeout -> "timeout"; app.pervestiga.core.RunOutcome.Stopped -> "stopped" }
            val r = ExperimentRun(java.util.UUID.randomUUID().toString(), cellId, run.ranAt, outcome, run.ms, if (run.where == "server") "server" else "phone", run.codeHash.orEmpty(), logged)
            if (Offline.read().onPhone(noteId)) keepHere(noteId, here(noteId) + r) else db.from("experiment_runs").insert(row(noteId, r))
            refresh(noteId)
        }.onFailure { android.util.Log.w("Experiments", "run not recorded", it) }
    }

    suspend fun delete(noteId: String, id: String) {
        if (Offline.read().onPhone(noteId)) keepHere(noteId, here(noteId).filter { it.id != id })
        else db.from("experiment_runs").delete { filter { eq("id", id) } }
        refresh(noteId)
    }
}
