package app.pervestiga.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// What the user writes while the Assistant is working: read between two calls, so the work changes
// course without being stopped (the web's lib/ai/steer.ts; agent.json holds its words).

/** The messages waiting for the loop ([runAgent]), and what it tells of the call it is making. */
interface Steer {
    fun waiting(): Boolean

    /** The messages waiting, oldest first; each is given once. */
    fun take(): List<String>

    /** The call being made now can be cut short with [cut]; null when there is none to cut. */
    fun call(cut: (() -> Unit)?) = Unit
}

/** A message as the agent reads it, with its calls' results. */
fun wroteNote(text: String) =
    "The user wrote this to you while you were working:\n\"\"\"\n$text\n\"\"\"\nIt comes before what you had planned: answer it in a line of your text if it asks something, change what you are doing if it says so, and leave the rest of the request as it was. If it says to stop, call finish now with where things stand."

/** The result of a call that wasn't made because the user had written meanwhile. */
const val NOT_MADE = "Not made: the user wrote to you first (below). Make this call again only if it still fits what they say."

/** The result of a call the user cut short to be read at once. */
const val CUT_SHORT = "The user ended this early so you would read their message (below) now."

/** The calls worth cutting short: the ones that take time. A change to the note or a file is let finish, so Undo knows of it. */
val CAN_CUT = setOf("run_cell", "try_code", "try_model", "shell", "shell_more", "ask_note", "find_papers", "find_notes", "find_models", "find_datasets")

/** What was asked in one request, its later messages included, within what a kept turn holds (the first words are cut before the newest). */
fun wholeRequest(request: String, said: List<String> = emptyList()): String {
    if (said.isEmpty()) return request
    val max = AssistantLimits.MAX_REQUEST_CHARS
    val later = said.joinToString("\n\n")
    val room = max - later.length - 2
    if (room >= request.length) return "$request\n\n$later"
    val kept = maxOf(200, room)
    return "${if (request.length > kept) request.take(kept - 1) + "…" else request}\n\n${later.takeLast(max - 2 - minOf(kept, request.length))}"
}

/** Makes one call, which [steer] may cut short: null when it was. */
internal suspend fun <T : Any> cuttable(steer: Steer?, call: AgentCall, make: suspend () -> T): T? {
    if (steer == null || call.tool !in CAN_CUT) return make()
    return coroutineScope {
        val work = async { make() }
        steer.call { work.cancel() }
        try {
            work.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive() // Stop: the request ends, not only the call
            null
        } finally {
            steer.call(null)
        }
    }
}
