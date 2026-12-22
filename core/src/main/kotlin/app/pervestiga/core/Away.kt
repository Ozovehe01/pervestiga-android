package app.pervestiga.core

// What the phone's notifications say about the Assistant's work, when its note isn't on the screen.

private const val TITLE_MAX = 60
private const val TEXT_MAX = 240

/** What was asked, on one short line. */
fun clipRequest(request: String): String = request.replace(Regex("\\s+"), " ").trim().let { if (it.length <= TITLE_MAX) it else it.take(TITLE_MAX - 1).trimEnd() + "…" }

/** How a request ended, as a title and a line: null when there is nothing to tell (still going, or stopped by the user). */
fun awayText(request: String, state: AgentState): Pair<String, String>? = when (state) {
    is AgentState.Working, is AgentState.Stopped -> null
    is AgentState.Failed -> "Couldn't finish: ${clipRequest(request)}" to state.message
    is AgentState.Done -> {
        val last = state.steps.lastOrNull()
        val said = last?.message.orEmpty()
        val ask = askIn(said)
        when {
            ask != null -> "It needs your answer: ${clipRequest(request)}" to ask.question
            last?.proposal == true -> "It needs your answer: ${clipRequest(request)}" to plainExcerpt(said, TEXT_MAX)
            else -> "Done: ${clipRequest(request)}" to plainExcerpt(said, TEXT_MAX)
        }
    }
}
