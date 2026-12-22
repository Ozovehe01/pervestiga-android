package app.pervestiga.data

import app.pervestiga.core.codeHash
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One code a cell ran: when it last did, and how many times. */
@Serializable
data class RanCode(@SerialName("code_hash") val hash: String, @SerialName("last_ran_at") val lastRanAt: String, val runs: Int = 1)

/**
 * The exact code of every run (the web's lib/data/run-code.ts; table run_code, owner-only): kept as a
 * run starts, once per different code, so any result can be traced to what made it and put back.
 */
object RunCode {
    @Serializable private data class Code(val code: String)

    /** Keeps the code a run is starting with. Never throws: a run must not wait on it or fail for it. */
    suspend fun keep(cellId: String, code: String) {
        if (code.isBlank()) return
        runCatching { Backend.client.postgrest.rpc("keep_run_code", buildJsonObject { put("cell", cellId); put("hash", codeHash(code)); put("ran", code) }) }
            .onFailure { android.util.Log.w("RunCode", "run code not kept", it) }
    }

    /** The codes a cell ran, newest run first. */
    suspend fun list(cellId: String): List<RanCode> = Backend.client.from("run_code").select(Columns.list("code_hash", "last_ran_at", "runs")) {
        filter { eq("cell_id", cellId) }
        order("last_ran_at", Order.DESCENDING)
        limit(200)
    }.decodeList()

    /** One of them, whole; null when it isn't kept. */
    suspend fun read(cellId: String, hash: String): String? = Backend.client.from("run_code").select(Columns.list("code")) {
        filter { eq("cell_id", cellId); eq("code_hash", hash) }
    }.decodeList<Code>().firstOrNull()?.code
}
