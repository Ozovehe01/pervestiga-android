package app.pervestiga.run

import java.util.concurrent.ConcurrentHashMap

/**
 * The cells the Assistant is running right now, and whether the user agreed to GPU use for its
 * request (the web's AgentRun). A run of such a cell tells the server so, and the server refuses a
 * GPU run the user didn't agree to. Keyed by cell, so a run the user starts themselves meanwhile
 * isn't taken for the Assistant's.
 */
object AgentRuns {
    private val running = ConcurrentHashMap<String, Boolean>()

    /** Runs [block] (the cell's run) as the Assistant's, with [gpuOk]. */
    suspend fun <T> asAgent(cellId: String, gpuOk: Boolean, block: suspend () -> T): T {
        running[cellId] = gpuOk
        try {
            return block()
        } finally {
            running.remove(cellId)
        }
    }

    /** Whether the Assistant is running [cellId] now. */
    fun running(cellId: String): Boolean = running.containsKey(cellId)

    /** Whether the user agreed to GPU use, when the Assistant is running [cellId]; null for a run of the user's own. */
    fun gpuOk(cellId: String?): Boolean? = cellId?.let { running[it] }
}
