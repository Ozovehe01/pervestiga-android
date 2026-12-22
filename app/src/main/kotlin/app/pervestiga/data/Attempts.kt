package app.pervestiga.data

import app.pervestiga.core.AttemptRun
import app.pervestiga.core.Logged
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the experiment tree shows of each note in a family (the web's lib/data/attempts.ts): its text, its code, and what its runs logged. */
class AttemptFacts(val bodies: Map<String, String>, val cells: Map<String, List<String>>, val runs: List<AttemptRun>)

object Attempts {
    /** The most notes a tree shows. */
    const val SHOWN = 60

    @Serializable private data class Body(val id: String, val notes: String)
    @Serializable private data class Code(@SerialName("note_id") val noteId: String, val content: String)
    @Serializable private data class Ran(@SerialName("note_id") val noteId: String, @SerialName("ran_at") val ranAt: String, val outcome: String, val logged: Logged)

    suspend fun facts(ids: List<String>): AttemptFacts = coroutineScope {
        val db = Backend.client
        val notes = async { db.from("notes").select(Columns.list("id", "notes")) { filter { isIn("id", ids) } }.decodeList<Body>() }
        val cells = async { db.from("cells").select(Columns.list("note_id", "content")) { filter { isIn("note_id", ids) }; order("position", Order.ASCENDING); order("created_at", Order.ASCENDING); limit(1000) }.decodeList<Code>() }
        val runs = async { db.from("experiment_runs").select(Columns.list("note_id", "ran_at", "outcome", "logged")) { filter { isIn("note_id", ids) }; order("ran_at", Order.DESCENDING); limit(1000) }.decodeList<Ran>() }
        AttemptFacts(notes.await().associate { it.id to it.notes }, cells.await().groupBy({ it.noteId }, { it.content }), runs.await().map { AttemptRun(it.noteId, it.ranAt, it.outcome, it.logged) })
    }
}
