package app.pervestiga.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

// What is kept of the runs of a note's cells, beyond each cell's last: the numbers those with log() logged, and the
// exact code of every one. Each app keeps them its own way; a note that syncs has them in its account.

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

/** Whether two rows are of the same run: the account gives each an id of its own, and writes the time its own way. */
fun sameRun(a: ExperimentRun, b: ExperimentRun): Boolean = a.cellId == b.cellId && at(a.ranAt) == at(b.ranAt)
private fun at(time: String): Any = runCatching { java.time.OffsetDateTime.parse(time).toInstant().toEpochMilli() }.getOrDefault(time)

/** A run as a new row of the account's. */
fun runRow(noteId: String, r: ExperimentRun): JsonObject = buildJsonObject {
    put("note_id", JsonPrimitive(noteId)); put("cell_id", JsonPrimitive(r.cellId)); put("ran_at", JsonPrimitive(r.ranAt)); put("outcome", JsonPrimitive(r.outcome))
    put("ms", JsonPrimitive(r.ms)); put("where", JsonPrimitive(r.where)); put("code_hash", JsonPrimitive(r.codeHash))
    put("logged", JsonObject(r.logged))
}

/** The word each outcome has in those rows. */
fun outcomeWord(o: RunOutcome): String = when (o) { RunOutcome.Ok -> "ok"; RunOutcome.Error -> "error"; RunOutcome.Timeout -> "timeout"; RunOutcome.Stopped -> "stopped" }

/** One code a cell ran: when it last did, and how many times. */
@Serializable
data class RanCode(@SerialName("code_hash") val hash: String, @SerialName("last_ran_at") val lastRanAt: String, val runs: Int = 1)

/** Every different code a cell ran. */
interface RanCodes {
    /** Newest run first. */
    suspend fun list(cellId: String): List<RanCode>
    /** One of them, whole; null when it isn't kept. */
    suspend fun read(cellId: String, hash: String): String?
}

/** What the attempts' tree shows of each note in a family (the web's lib/data/attempts.ts): its text, its code, and what its runs logged. */
class AttemptFacts(val bodies: Map<String, String>, val cells: Map<String, List<String>>, val runs: List<AttemptRun>)
/** The most notes a tree shows. */
const val ATTEMPTS_SHOWN = 60
