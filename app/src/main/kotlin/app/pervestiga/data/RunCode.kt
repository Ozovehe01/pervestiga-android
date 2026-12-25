package app.pervestiga.data

import app.pervestiga.core.cellOnPhone
import app.pervestiga.core.codeHash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    /** The codes of a cell in a note on this phone alone, kept here. */
    @Serializable private data class Kept(val ran: RanCode, val code: String)
    private const val MOST = 50
    private fun file(cellId: String) = java.io.File(PhoneStore.context.filesDir, "run-code/${cellId.filter { it.isLetterOrDigit() || it == '-' }}.json")
    private val rows = kotlinx.serialization.builtins.ListSerializer(Kept.serializer())
    @Synchronized private fun here(cellId: String): List<Kept> = runCatching { Backend.json.decodeFromString(rows, file(cellId).readText()) }.getOrDefault(emptyList())
    @Synchronized private fun keepHere(cellId: String, code: String) {
        val hash = codeHash(code)
        val had = here(cellId)
        val now = RanCode(hash, java.time.Instant.now().toString(), (had.firstOrNull { it.ran.hash == hash }?.ran?.runs ?: 0) + 1)
        file(cellId).apply { parentFile?.mkdirs() }.writeText(Backend.json.encodeToString(rows, (listOf(Kept(now, code)) + had.filter { it.ran.hash != hash }).take(MOST)))
    }
    fun forget(cellIds: List<String>) = cellIds.forEach { file(it).delete() }

    /** Keeps the code a run is starting with. Never throws: a run must not wait on it or fail for it. */
    suspend fun keep(cellId: String, code: String) {
        if (code.isBlank()) return
        if (Offline.read().cellOnPhone(cellId) || !Backend.signedIn()) { withContext(Dispatchers.IO) { runCatching { keepHere(cellId, code) } }; return }
        runCatching { Backend.client.postgrest.rpc("keep_run_code", buildJsonObject { put("cell", cellId); put("hash", codeHash(code)); put("ran", code) }) }
            .onFailure { android.util.Log.w("RunCode", "run code not kept", it) }
    }

    /** The codes a cell ran, newest run first. */
    suspend fun list(cellId: String): List<RanCode> {
        val mine = withContext(Dispatchers.IO) { here(cellId) }.map { it.ran }
        if (Offline.read().cellOnPhone(cellId) || !Backend.signedIn()) return mine
        val there = Backend.client.from("run_code").select(Columns.list("code_hash", "last_ran_at", "runs")) {
            filter { eq("cell_id", cellId) }
            order("last_ran_at", Order.DESCENDING)
            limit(200)
        }.decodeList<RanCode>()
        // What ran before the note synced is on this phone.
        return there + mine.filter { m -> there.none { it.hash == m.hash } }
    }

    /** One of them, whole; null when it isn't kept. */
    suspend fun read(cellId: String, hash: String): String? = withContext(Dispatchers.IO) { here(cellId) }.firstOrNull { it.ran.hash == hash }?.code ?: Backend.client.from("run_code").select(Columns.list("code")) {
        filter { eq("cell_id", cellId); eq("code_hash", hash) }
    }.decodeList<Code>().firstOrNull()?.code
}
