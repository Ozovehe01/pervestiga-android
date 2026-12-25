package app.pervestiga.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode

// The agent (the web's lib/ai/agent.ts): the one assistant in a note. Everything sent in the Assistant
// (typed or spoken) comes here. It answers questions, and does work with tools, one step at a time:
// each step is one call to the web's /api/agent (the user's own connected AI), which answers with the
// tool calls to make. The app makes them on the note (add, change, run or delete its own cells; write
// or change the note's text), reads back what each gave, and sends the next step, until the agent is
// done, the user stops it, or [AgentLimits.STEPS] run out. It never fakes a result: code that would is
// refused ([fakeSmell]), and "done" is checked ([unfinishedCells]). Undo puts everything back. It writes
// its cells' "Note before run" and "Note after run", never over the user's own words, and never touches
// the outcome. The parts the web also has are checked against its output (agent.json).

/** The web's AGENT_LIMITS. */
object AgentLimits {
    const val STEPS = 8
    const val CALLS_PER_STEP = 6
    const val MAX_CODE_CHARS = 30_000
    const val MAX_RESULT_CHARS = 3_000
    const val MAX_HISTORY_CODE_CHARS = 1_500
    const val MAX_MESSAGE_CHARS = 4_000
}

/** Dictation's limits (the web's VOICE_LIMITS): listening stops by itself at [MAX_SECONDS]. */
object VoiceLimits {
    const val MAX_SECONDS = 120
}

/**
 * One tool call, as the web sends and reads it: {"tool": "add_cell", "language", "code"},
 * {"tool": "edit_cell", "cell", "code"} or {"tool": "run_cell", "cell"} (absent fields left out).
 * Cells are numbered from 1 in the note's order.
 */
@Serializable
data class AgentCall(
    val tool: String,
    val language: String? = null,
    val code: String? = null,
    val cell: Int? = null,
    /** write_note: the note's line it goes under ('' for the end), and the text. */
    val after: String? = null,
    val text: String? = null,
    /** replace_note: the text found once in the note's text, and what replaces it ('' removes it). */
    val find: String? = null,
    val replace: String? = null,
    /** run_cell: "device" (the phone) or "server"; absent runs it on the phone, moving to the server by itself when it must. */
    val where: String? = null,
    /** run_cell: the agent's predicted run time in minutes; on the server it sets the run's limit (withTimeoutLine). */
    val minutes: Double? = null,
    /** find_notes: words to search the user's other notes for ('' for the linked, parent, children and newest). */
    val query: String? = null,
    /** read_note / ask_note: the note's reference from find_notes ("N2"), and ask_note's question. */
    val note: String? = null,
    val question: String? = null,
    /** save_data: the file's https address (delete_data: [name] alone), and the name to keep it under ('' for the address's own). */
    val url: String? = null,
    val name: String? = null,
    /** find_models: a Hugging Face task ('' for any). get_model: the model's id (owner/name). */
    val task: String? = null,
    val repo: String? = null,
    /** try_model, download_model, push_model: the model's path in the lab; try_model's prompt; push_model: public or not. */
    val model: String? = null,
    val prompt: String? = null,
    @kotlinx.serialization.SerialName("public") val isPublic: Boolean? = null,
    /** The phone's files (PhoneFiles.kt): the path, read_file's first line, and what connect_folder is for. */
    val path: String? = null,
    val line: Int? = null,
    val why: String? = null,
    /** find_papers: only papers from this year on. */
    val since: Int? = null,
    /** write_cell_note: "before" (above the code) or "after" (below the output); its words are [text]. */
    val side: String? = null,
    /** shell: the command, what it does in plain words, and whether it is left running; [where] is "phone" or "cloud". shell_more, shell_stop: the job. */
    val command: String? = null,
    val about: String? = null,
    val background: Boolean? = null,
    val job: String? = null,
    /** shell: it runs in a terminal to type in. shell_type: [text] is typed, then [keys] pressed. */
    val interactive: Boolean? = null,
    val keys: List<String>? = null,
    /** save_to_github: the folder, and what this save holds; [repo] is where it goes. */
    val folder: String? = null,
    val message: String? = null,
    /** edit_file on a machine: every place the text appears. */
    val all: Boolean? = null,
) {
    companion object {
        fun add(language: String, code: String) = AgentCall("add_cell", language = language, code = code)
        fun edit(cell: Int, code: String) = AgentCall("edit_cell", code = code, cell = cell)
        fun run(cell: Int) = AgentCall("run_cell", cell = cell)
        fun delete(cell: Int) = AgentCall("delete_cell", cell = cell)
        fun write(after: String, text: String) = AgentCall("write_note", after = after, text = text)
        fun cellNote(cell: Int, side: String, text: String) = AgentCall("write_cell_note", cell = cell, side = side, text = text)
        fun replaceText(find: String, replace: String) = AgentCall("replace_note", find = find, replace = replace)
    }
}

/** A step already taken, as sent back: what the agent said, its calls, and what each gave. */
@Serializable
data class AgentStep(val message: String, val calls: List<AgentCall>, val results: List<String>, val plan: List<String>? = null)

/** One step's request to /api/agent. */
@Serializable
data class AgentRequest(
    val request: String,
    val language: String,
    val title: String,
    val note: String,
    val steps: List<AgentStep>,
    val history: AssistantHistory = AssistantHistory(),
    /** The live conversation (the web's LIVE): Claude's own turns, sent back unchanged, with what its last calls gave. */
    val live: Boolean? = null,
    val transcript: List<JsonObject>? = null,
    val results: List<LiveResult>? = null,
    val notes: List<String>? = null,
    /** The note asked about: the server keeps its experiment memory by it (the web's noteId). */
    val noteId: String? = null,
    /** The phone's folders the Assistant may work in: the server offers its phone tools for it (the web's agentRequest.phone). */
    val phone: PhoneAccess? = null,
    /** This app can make find_papers (the web's agentRequest.papers). */
    val papers: Boolean? = null,
    /** This app can make write_cell_note (the web's agentRequest.cellNotes). */
    val cellNotes: Boolean? = null,
    /** This app has the cloud's machine (the web's agentRequest.machine), and the phone's own (agentRequest.phoneMachine). */
    val machine: Boolean? = null,
    val phoneMachine: Boolean? = null,
    /** This app can make shell_type (the web's agentRequest.typing). */
    val typing: Boolean? = null,
    /** What the user wrote while it worked, new with this step: read for what it allows, such as a GPU (the web's said). */
    val said: List<String>? = null,
    /** The user agreed to a GPU earlier in this request (the server said so). */
    val gpuOk: Boolean? = null,
    /** The app is on the user's own computer, where the note is a folder (the web's agentRequest.computer). */
    val computer: ComputerAccess? = null,
    /** The note is on this phone alone, so its memory is kept here (the web's agentRequest.keeps): the memory as it is now. */
    val keeps: KeptMemory? = null,
)

/** The memory of a note that isn't in the account; [memory] null when there is none yet. */
@Serializable
data class KeptMemory(val memory: String? = null)

/** What the agent is told of the computer the note is on: its system, the shell its commands run in, and the note's memory (its AGENTS.md). */
@Serializable
data class ComputerAccess(val system: String, val shell: String, val memory: String? = null)

/** One call's result in the live conversation, by Claude's id for the call. */
@Serializable
data class LiveResult(val id: String, val text: String)

/** What a step's calls gave, waiting to go with the next live step (the web's LivePending). */
@Serializable
data class LivePending(val results: List<LiveResult> = emptyList(), val notes: List<String> = emptyList())

/**
 * The live conversation's bounds (the web's LIVE): a call's result as sent, the whole conversation as
 * sent (characters of JSON; past it the request goes on the older way, rebuilt from the steps), and
 * the most kept on the phone to pick a request up again.
 */
object Live {
    const val MAX_RESULT_CHARS = 8_000
    const val MAX_CHARS = 1_500_000
    const val MAX_KEPT_CHARS = 1_000_000
}

internal fun jsonSize(messages: List<JsonObject>) = JsonArray(messages).toString().length

/** The results of a step's calls as one text (the web's resultsText). */
internal fun resultsText(results: List<String>) = if (results.isEmpty()) "You made no calls." else "Results of your calls:\n" + results.mapIndexed { i, r -> "${i + 1}. $r" }.joinToString("\n")

/** A step's results for the live conversation (the web's pendingOf): each call's by its id when every call has one; the rest as notes. */
fun pendingOf(ids: List<String>?, calls: Int, results: List<String>): LivePending {
    fun cut(t: String) = headCut(t, Live.MAX_RESULT_CHARS)
    if (calls > 0 && ids != null && ids.size == calls) return LivePending(ids.mapIndexed { i, id -> LiveResult(id, cut(results.getOrNull(i) ?: "No result.")) }, results.drop(calls).map(::cut))
    if (results.isEmpty()) return LivePending()
    return LivePending(notes = listOf(cut(if (calls > 0) resultsText(results) else results.joinToString("\n\n"))))
}

/** One step's answer from /api/agent: what the agent says, the calls to make, and whether it is done. */
@Serializable
data class AgentReply(
    val message: String = "",
    val calls: List<AgentCall> = emptyList(),
    val done: Boolean = true,
    /** The plan's steps (a checklist ticked off as it goes), when it sets or changes one. */
    val plan: List<String>? = null,
    /** How many plan steps are finished. */
    val planDone: Int? = null,
    /** The reply was cut off at the length limit before it was whole: its calls are lost, and it is told to write less. */
    val cut: Boolean = false,
    /** It called finish: it says the request is done (the loop still checks its work before ending). */
    val finished: Boolean = false,
    /** Calls that couldn't be made as written: told back to it with the step's results, not thrown. */
    val problems: List<String> = emptyList(),
    /** Claude's id for each call in [calls], so its result goes back to it. */
    val ids: List<String>? = null,
    /** Live conversation: the turns to add to it (what was asked this step and Claude's reply). */
    val turns: List<JsonObject>? = null,
    /** The reply is a proposal (the web's lib/ai/proposal.ts): kept with the turn, so the user's next message is the go. */
    val proposal: Boolean = false,
    /** On a request's first step: whether the user agreed to GPU use; sent with each run it starts. */
    val gpuOk: Boolean? = null,
    /** The standard the Referee researched, for an app that keeps the note's memory itself ([AgentRequest.computer]). */
    val standards: String? = null,
    /** The note's memory as this step left it, when it changed and the app keeps it ([AgentRequest.keeps]). */
    val memory: String? = null,
)

/** Said to the agent when its reply was cut off at the length limit (the web's CUT_RESULT). */
const val CUT_RESULT =
    "Your last reply was cut off at the length limit before it was complete, so none of its calls were made. Keep each reply short: code under about 120 lines (split bigger work across cells or steps), and plain strings in the code."

/** A failure from the web that says what it was: its HTTP status, error code and wait (the app's DataError is one). */
interface StatusFailure {
    val status: Int?
    val code: String?
    val retryAfter: Double? get() = null
}

/** A step's request that failed for a passing reason (slow, overloaded, dropped): waited out and asked again by itself (the web's passingFailure). */
fun passingFailure(e: Throwable): Boolean = when {
    e is CancellationException -> false
    // The server's own words (the AI isn't set up, its key was refused): final, not a hiccup.
    e is StatusFailure && e.code == "notice" -> false
    e is StatusFailure -> e.code == "timeout" || e.code == "server" || (e.status ?: 0) >= 500 || e.status == 408
    else -> e is java.io.IOException // the connection dropped, or the request timed out
}

/**
 * How a request rides out hiccups by itself, so the user never has to step in (the web's AGENT_PATIENCE):
 * a slow, busy or dropped AI is waited out, up to [MAX_TRIES] tries, about four minutes (Stop ends it sooner); an AI limit that
 * clears within a minute or two is waited out [LIMIT_TRIES] times; and work that needs more than
 * [AgentLimits.STEPS] steps goes on (the oldest drop out of what's sent back) up to [MAX_STEPS].
 */
object AgentPatience {
    val WAITS_S = listOf(5, 15, 30, 60)
    const val MAX_TRIES = 6
    const val LIMIT_TRIES = 2
    const val MAX_LIMIT_WAIT_S = 120
    const val MAX_STEPS = 40
}

/** Seconds to wait before asking again, or null when waiting won't help (a refusal, a daily limit). */
fun retryWait(e: Throwable, attempt: Int, limitTries: Int): Int? {
    // A hiccup is waited out, but not forever: after MAX_TRIES (about four minutes) the error shows.
    if (passingFailure(e)) return if (attempt + 1 < AgentPatience.MAX_TRIES) AgentPatience.WAITS_S[minOf(attempt, AgentPatience.WAITS_S.size - 1)] else null
    if (e is StatusFailure && e.status == 429 && limitTries < AgentPatience.LIMIT_TRIES) {
        // A per-minute limit clears by itself; a daily one (a long retryAfter) doesn't.
        val after = e.retryAfter?.toInt() ?: 60
        return if (after <= AgentPatience.MAX_LIMIT_WAIT_S) maxOf(after, 5) else null
    }
    return null
}

/** Working steps without a tick before the agent is reminded of its plan. */
const val PLAN_NUDGE_STEPS = 2

/** Told to the agent when its checklist hasn't moved for a while: the user watches it to see progress. */
fun planNudge(plan: AgentPlan): String =
    "Your plan shows ${plan.done} of ${plan.steps.size} steps done (next: \"${plan.steps.getOrNull(plan.done).orEmpty()}\"). The user watches this checklist: when a step is finished, call set_plan with the same steps and done = how many are finished, in the same reply as your other calls."

/** Told to the agent after its reply took too long to arrive: a shorter reply gets through. */
const val SLOW_RESULT = "Your last reply took too long to arrive and was lost, so none of its calls were made. Reply again, shorter: one small step, code under about 120 lines."

/** Told to the agent on its last step: it finishes with what it has instead of being cut off. */
const val LAST_STEP_RESULT = "This is your last step: call finish now with what you did, what the results show (with the numbers), and plainly what is left undone, if anything."

/** The clock the loop waits on (tests make it instant). */
object AgentClock {
    var sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }
}

/** The agent's plan as a checklist: its steps, and how many are finished. */
data class AgentPlan(val steps: List<String>, val done: Int)

/** The characters the earlier steps add to the request; the note gets the rest of the reading budget. */
fun stepsSize(steps: List<AgentStep>): Int =
    steps.sumOf { s -> s.message.length + s.calls.sumOf { callChars(it) + 40 } + s.results.sumOf { it.length } }

private fun callChars(c: AgentCall): Int = when {
    c.code != null -> c.code.length
    c.text != null -> c.text.length + (c.after?.length ?: 0)
    c.command != null -> c.command.length
    c.find != null -> c.find.length + (c.replace?.length ?: 0)
    else -> 0
}

/** A call as it goes back: what it wrote cut short (the whole of it is in the note). */
private fun sentCall(c: AgentCall): AgentCall {
    val cut = { t: String -> headCut(t, AgentLimits.MAX_HISTORY_CODE_CHARS) }
    return when (c.tool) {
        "write_note" -> c.copy(after = headCut(c.after.orEmpty(), 400), text = cut(c.text.orEmpty()))
        "replace_note", "edit_file" -> c.copy(find = cut(c.find.orEmpty()), replace = cut(c.replace.orEmpty()))
        "shell" -> c.copy(command = cut(c.command.orEmpty()))
        "write_file" -> c.copy(text = cut(c.text.orEmpty()))
        else -> c.code?.let { c.copy(code = cut(it)) } ?: c
    }
}

/** A step as it goes back: code cut short (the whole code is in the note), results cut to their budget. */
fun sentStep(message: String, calls: List<AgentCall>, results: List<String>, plan: List<String>? = null): AgentStep = AgentStep(
    headCut(message, AgentLimits.MAX_MESSAGE_CHARS),
    calls.take(AgentLimits.CALLS_PER_STEP).map(::sentCall),
    results.take(AgentLimits.CALLS_PER_STEP + 4).map { headCut(it, AgentLimits.MAX_RESULT_CHARS) },
    plan?.take(6)?.map { headCut(it, 200) },
)

/** The cells as the agent reads them: the Assistant's reading, each labelled with its number, and the ones it wrote itself said so (the web's agentCells). */
fun agentCells(cells: List<Cell>, mine: Set<String> = emptySet()): List<AssistantCell> =
    assistantCells(cells).mapIndexed { i, c -> c.copy(label = "[Cell ${i + 1}${if (cells[i].id in mine) " · you wrote this cell" else ""}]") }

/** A file's changes as one: from what it was at first to what it is now. One made and deleted again is none. */
internal fun shortest(changes: List<PhoneChange>): List<PhoneChange> =
    changes.groupBy { it.path }.values.map { all -> all.last().copy(original = all.first().original) }.filterNot { it.original == null && it.wrote.isEmpty() }

/** What Undo needs, as kept with the turn (the web's keptChanges). */
fun keptChanges(undo: AgentUndo) = KeptChanges(
    added = undo.added.toList(),
    changed = undo.changed.map { KeptChanged(it.first, it.second) },
    note = undo.note.map { KeptNoteEdit(it.wrote, it.replaced) },
    files = shortest(undo.files).take(600),
    cellNotes = undo.cellNotes.toList().ifEmpty { null },
    machine = undo.machines[Machines.CLOUD],
    phoneMachine = undo.machines[Machines.PHONE],
)

/** Undo from what was kept with the turn (the web's undoFromKept): text changes are taken back by what was written. */
fun undoFromKept(c: KeptChanges) = AgentUndo().apply {
    added += c.added
    changed += c.changed.map { it.id to it.code }
    note += c.note.map { NoteEdit("\u0000", "\u0000", it.wrote, it.replaced) }
    files += c.files
    cellNotes += c.cellNotes.orEmpty()
    c.machine?.let { machines[Machines.CLOUD] = it }
    c.phoneMachine?.let { machines[Machines.PHONE] = it }
}

/** A thing done, as kept with the turn, and back. */
fun AgentAction.kept() = KeptAction(text, tone, cellId, detail?.let { d ->
    when (d.kind) {
        "code" -> KeptDetail("code", language = d.language, code = d.text)
        "diff" -> KeptDetail("diff", before = d.before, after = d.text)
        "proposal" -> KeptDetail("proposal", text = d.text, noteId = d.noteId, title = d.title, after = d.after)
        "delete_data" -> KeptDetail("delete_data", name = d.text, size = d.size)
        "terminal" -> KeptDetail("terminal", command = d.command, output = d.text, exit = d.exit, cwd = d.cwd.ifEmpty { null })
        "github" -> KeptDetail("github", folder = d.text, repo = d.repo, message = d.title, where = d.where.ifEmpty { null })
        "connect_folder" -> null // a button for that moment only
        else -> KeptDetail(d.kind, text = d.text)
    }
}, after)
fun KeptAction.shown() = AgentAction(text, tone, cellId, detail?.let { d ->
    when (d.kind) {
        "code" -> ActionDetail("code", d.code.orEmpty(), language = d.language.orEmpty())
        "diff" -> ActionDetail("diff", d.after.orEmpty(), before = d.before.orEmpty())
        "proposal" -> ActionDetail("proposal", d.text.orEmpty(), noteId = d.noteId.orEmpty(), title = d.title.orEmpty(), after = d.after.orEmpty())
        "terminal" -> ActionDetail("terminal", d.output.orEmpty(), command = d.command.orEmpty(), exit = d.exit, cwd = d.cwd.orEmpty())
        "github" -> ActionDetail("github", d.folder.orEmpty(), repo = d.repo.orEmpty(), title = d.message.orEmpty(), where = d.where.orEmpty())
        "delete_data" -> ActionDetail("delete_data", d.name.orEmpty(), size = d.size ?: 0)
        else -> ActionDetail(d.kind, d.text.orEmpty())
    }
}, after)

/** What it said along the way (its last words are the answer once it is done), and what it did, each knowing the words it came after (the web's toldInOrder). While it works, all it said is read; the last of it is kept with the turn. */
fun toldInOrder(s: AgentState): Pair<List<String>, List<AgentAction>> {
    val said = s.steps.mapIndexedNotNull { i, st -> st.message.trim().takeIf { it.isNotEmpty() }?.let { i to it } }
    val kept = (if (s is AgentState.Done) said.dropLast(1) else said).let { if (s is AgentState.Working) it else it.takeLast(12) }
    val actions = s.steps.flatMapIndexed { i, st ->
        val after = kept.indexOfLast { it.first <= i }
        st.actions.map { if (after < 0) it else it.copy(after = after) }
    }
    return kept.map { it.second } to actions
}

/** A stretch of what the user reads: words, or the things done after them. */
sealed interface ToldPart {
    data class Words(val text: String) : ToldPart
    data class Did(val actions: List<AgentAction>) : ToldPart
}

/** The same as one list, for reading (the web's inOrder). Turns kept before `after` have their words first. */
fun toldParts(narration: List<String>, actions: List<AgentAction>): List<ToldPart> {
    val out = mutableListOf<ToldPart>()
    var said = 0
    fun say(upTo: Int) { while (said < minOf(upTo, narration.size)) out += ToldPart.Words(narration[said++]) }
    if (actions.none { it.after != null }) say(narration.size)
    for (a in actions) {
        a.after?.let { say(it + 1) }
        val last = out.lastOrNull()
        if (last is ToldPart.Did) out[out.lastIndex] = ToldPart.Did(last.actions + a) else out += ToldPart.Did(listOf(a))
    }
    say(narration.size)
    return out
}

/** Several things done one after the other, in one line (the web's didLine): "Ran 5 commands · changed 2 files · 1 failed". */
fun didLine(actions: List<AgentAction>): String {
    val kinds = listOf<Triple<(AgentAction) -> Boolean, String, String>>(
        Triple({ it.detail?.kind == "terminal" }, "ran", "command"),
        Triple({ it.text.startsWith("Ran cell ") }, "ran", "cell"),
        Triple({ it.text.startsWith("Read ") && !it.text.startsWith("Read note ") }, "read", "file"),
        Triple({ CHANGED_FILE.containsMatchIn(it.text) }, "changed", "file"),
    )
    val by = actions.groupingBy { a -> kinds.indexOfFirst { it.first(a) } }.eachCount()
    fun s(n: Int) = if (n == 1) "" else "s"
    val parts = kinds.mapIndexedNotNull { i, (_, did, what) -> by[i]?.let { "$did $it $what${s(it)}" } }.toMutableList()
    by[-1]?.let { parts += "$it ${if (parts.isEmpty()) "" else "other "}step${s(it)}" }
    actions.count { it.tone == "fail" }.let { if (it > 0) parts += "$it failed" }
    return parts.joinToString(" · ").replaceFirstChar { it.uppercaseChar() }
}
private val CHANGED_FILE = Regex("^(Created|Replaced|Rewrote|Edited|Changed) (?!cell |the note|note text)")

/** What a finished request keeps with its turn (the web's keptAnswer): the summary the history reads, its answer, how it went, and what Undo needs. */
fun keptReply(final: AgentState, undo: AgentUndo, secs: Long, language: String): AssistantReply {
    val said = final.steps.map { it.message.trim() }.filter { it.isNotEmpty() }
    val answer = when (final) { is AgentState.Done -> said.lastOrNull().orEmpty(); is AgentState.Failed -> final.message; else -> "Stopped." }
    val (words, did) = toldInOrder(final)
    val narration = words.map { headCut(it, 4_000) }
    val actions = did.takeLast(60).map { it.kept().let { k -> k.copy(text = headCut(k.text, 300)) } }.toMutableList()
    val plan = final.plan?.let { KeptPlan(it.steps, it.done) }
    val changes = keptChanges(undo)
    var log = KeptLog(secs.coerceIn(0, 86_400).toInt(), narration, actions, plan)
    // A turn is kept within 200 KB: the oldest steps' details go first when it would be more.
    var i = 0
    while (keptSize(log, changes) > 150_000 && i < actions.size) { actions[i] = actions[i].copy(detail = null); i++; log = log.copy(actions = actions.toList()) }
    return AssistantReply("prose", text = agentSummary(final.steps), language = language, answer = answer, log = log, changes = changes.takeIf { !it.isEmpty }, proposal = final.steps.lastOrNull()?.proposal == true)
}

private fun keptSize(log: KeptLog, changes: KeptChanges): Int =
    kotlinx.serialization.json.Json.encodeToString(KeptLog.serializer(), log).length + kotlinx.serialization.json.Json.encodeToString(KeptChanges.serializer(), changes).length

/** Seconds as the web's `(ms / 1000).toFixed(1)` writes them (the double's exact value, ties up). */
private fun seconds(ms: Long): String = BigDecimal(ms / 1000.0).setScale(1, RoundingMode.HALF_UP).toPlainString()

/** A finished run, as the agent reads it back: how it ended and in how long, then its output, what it made and its error. */
/** The longest a run may be given: the most the server's machines run for (a day, less their start-up). The web's MAX_RUN_MINUTES. */
const val MAX_RUN_MINUTES = 23 * 60 + 55
/** The time a server run needs around the code: the machine starting, packages, data arriving (minutes). */
const val RUN_SETUP_MINUTES = 5

private val TIMEOUT_LINE = Regex("""^\s*(?:#|//|--|%|!)\s*timeout\s*:\s*(\d+(?:\.\d+)?)\s*(s|sec|m|min|h|hr|hours?)?\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
private val ANY_TIMEOUT_LINE = Regex("""^[ \t]*(?:#|//|--|%|!)[ \t]*timeout[ \t]*:.*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

/** `# timeout:` (or `// timeout:`) in the code, in seconds: 600, 600s, 90m, 1.5h or 6h; null when none or unreadable (the web's timeoutLine). */
fun timeoutLine(code: String): Int? {
    val m = TIMEOUT_LINE.find(code) ?: return null
    val unit = m.groupValues[2].ifEmpty { "s" }.lowercase()
    return Math.round(m.groupValues[1].toDouble() * (if (unit.startsWith("h")) 3600 else if (unit.startsWith("m")) 60 else 1)).toInt()
}

/** The limit a predicted run gets: twice the prediction plus the setup, at least 10 minutes, so it isn't cut short. */
fun safeLimitMinutes(predicted: Double): Int = minOf(MAX_RUN_MINUTES, maxOf(10, Math.ceil(predicted * 2 + RUN_SETUP_MINUTES).toInt()))

/** The cell with a limit from the agent's prediction, or null when it needs no change: a long enough line stays; a shorter one is raised. */
fun withTimeoutLine(code: String, minutes: Double, language: String = "python"): String? {
    val safe = safeLimitMinutes(minutes)
    val own = timeoutLine(code)
    if (own != null && own >= safe * 60) return null
    val line = "${languageConfig(language).comment ?: "#"} timeout: ${safe}m"
    return if (ANY_TIMEOUT_LINE.containsMatchIn(code)) ANY_TIMEOUT_LINE.replaceFirst(code, line) else "$line\n$code"
}

private fun limitText(sec: Int): String = when {
    sec >= 3600 -> "${trimZero(sec / 3600.0)} h"
    sec >= 60 -> "${trimZero(sec / 60.0)} min"
    else -> "$sec s"
}
private fun trimZero(v: Double): String = "%.1f".format(java.util.Locale.US, v).removeSuffix(".0")

/** What a run that ran out of time tells the agent: the limit it hit, and how to get the work through (the web's timeoutAdvice). */
fun timeoutAdvice(code: String): String {
    val asked = timeoutLine(code)
    val limit = if (asked != null) "the ${limitText(asked)} its # timeout: line asked for" else "the default limit (it had no # timeout: line: 1 hour on the server)"
    return "It hit $limit. Don't run it again unchanged. From its output, work out the time per step (epoch, batch, iteration) and the steps it needs, then predict again from those real numbers and give run_cell \"minutes\" (the limit becomes twice it plus the setup; a server run allows nearly a day), or make the work fit: fewer epochs, a sample, a smaller model, or checkpoints in /lab and a run that resumes from the latest. Say your estimate."
}

private val API_DRIFT = Regex("""unexpected keyword argument|has no attribute|no longer|got multiple values for argument|missing \d+ required positional argument|is deprecated and (?:was|has been) removed|cannot import name""")
private val BLOCKED = Regex("Connection reset by peer|Connection refused|Network is unreachable|Temporary failure in name resolution|Name or service not known|Max retries exceeded|Could not find a version that satisfies the requirement|ProxyError|ConnectTimeout")
private val NETWORK_LINE = Regex("^\\s*(#|//|!|%)\\s*network\\s*:", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

/** A server run refused a connection: the site isn't on the default list and the code has no # network: line (the web's blockedSite). */
fun blockedSite(error: String, code: String): Boolean = BLOCKED.containsMatchIn(error) && !NETWORK_LINE.containsMatchIn(code)

/** try_code on the server reaches any site: its own # network: line is kept, else full access at the end (the web's withNetwork). */
fun withNetwork(language: String, code: String): String =
    if (NETWORK_LINE.containsMatchIn(code)) code else "$code\n${languageConfig(language).comment ?: "#"} network: on"

const val NETWORK_HINT =
    "This looks like a site the server doesn't reach by default (it reaches the dataset, package and research hosts). Add a line at the top of the cell: # network: on (any site) or # network: example.org, and run it again."

private val BUILTIN_ATTR = Regex("""'(?:NoneType|list|dict|str|int|float|tuple|bool)' object has no attribute""")

fun runReport(n: Int, s: Cell): String {
    val run = s.lastRun ?: return "Cell $n ran, but its result wasn't saved, so there is nothing to read."
    val secs = if (run.ms >= 1000) "${seconds(run.ms)} s" else "${run.ms} ms"
    val head = when (run.outcome) {
        RunOutcome.Ok -> "Cell $n ran without error in $secs."
        RunOutcome.Error -> "Cell $n failed after $secs."
        RunOutcome.Timeout -> "Cell $n ran out of time after $secs. ${timeoutAdvice(s.content)}"
        RunOutcome.Stopped -> "Cell $n was stopped after $secs."
    }
    val cell = assistantCells(listOf(s)).first()
    val room = AgentLimits.MAX_RESULT_CHARS - head.length - 40
    val parts = buildList {
        add(head)
        if (cell.stdout.isNotBlank()) add(tailBlock("Output", cell.stdout, room / 2))
        if (cell.produced.isNotEmpty()) add("Shown in the note: ${cell.produced.joinToString("; ")}.")
        if (cell.runNotes.isNotEmpty()) add("Notes from the run: ${cell.runNotes.joinToString(" ")}")
        cell.tables.firstOrNull()?.let(::add)
        if (cell.error.isNotBlank()) add(tailBlock("Error", cell.error, room / 2))
        // As the web's runReport: an error from calling a library the way an older version did.
        if (run.outcome == RunOutcome.Error && API_DRIFT.containsMatchIn(cell.error) && !BUILTIN_ATTR.containsMatchIn(cell.error))
            add(if (run.where == "computer") "This looks like a library API that changed: the installed version is newer than many examples. Check the real signature with the shell (inspect.signature or help) before fixing."
            else "This looks like a library API that changed: the server's library versions are newer than many examples (the library guide lists them). Check the real signature with try_code on the server (inspect.signature or help) before fixing.")
        if (run.outcome == RunOutcome.Error && run.where != "computer" && blockedSite(cell.error, s.content)) add(NETWORK_HINT)
        if (run.outcome == RunOutcome.Ok && cell.stdout.isBlank() && cell.produced.isEmpty()) add("It printed nothing.")
        // How much of its limit it used: what the next prediction is calibrated by.
        val limit = timeoutLine(s.content)
        if (run.outcome == RunOutcome.Ok && limit != null) {
            val share = run.ms / 1000.0 / limit
            add("It used ${Math.round(share * 100)}% of its ${limitText(limit)} limit${if (share > 0.6) ": close to it, so give a run of this size more room next time" else ""}.")
        }
        // Measured timings kept in the experiment's memory: the next prediction starts from them.
        if (run.outcome == RunOutcome.Ok && run.ms > 120_000) add("Keep its measured timing in memory (update_memory, a \"Run time:\" line) for the next prediction.")
    }
    return headCut(parts.joinToString("\n"), AgentLimits.MAX_RESULT_CHARS)
}

/** What a thing done looks like opened: "code" (language, text), "diff" (before, text), "output" or "text" (text). */
data class ActionDetail(
    val kind: String,
    val text: String,
    val before: String = "",
    val language: String = "",
    /** "proposal": the other note it is for, its title, and the line of it the text goes under ('' for the end). */
    val noteId: String = "",
    val title: String = "",
    val after: String = "",
    /** "delete_data": the file's size in bytes (its name is [text]). */
    val size: Long = 0,
    /** "terminal": what was typed (its output is [text]), how it ended (null: still going, or stopped), and the folder it left. */
    val command: String = "",
    val exit: Int? = null,
    val cwd: String = "",
    /** "github": the repository it is asked to go to, and the computer the folder ([text]) is on; [title] says what the save holds. */
    val repo: String = "",
    val where: String = "",
)

/** One thing done in the note: a line, whether it went well ("ok", "fail" or "plain"), the cell it's about, and what it looks like opened. */
data class AgentAction(val text: String, val tone: String = "plain", val cellId: String? = null, val detail: ActionDetail? = null, /** Which of the request's narration was said last before it, so what it said and what it did read in order. */ val after: Int? = null)

private fun clip(t: String) = headCut(t, 6_000)

/** What one step did, as the Assistant shows it. */
data class AgentDone(val message: String, val actions: List<AgentAction>, val proposal: Boolean = false)

sealed interface AgentState {
    val steps: List<AgentDone>
    val plan: AgentPlan?
    /** [step]: the step it is on, from 1. */
    data class Working(override val steps: List<AgentDone>, val doing: String, val step: Int = 1, override val plan: AgentPlan? = null, val live: LiveCommand? = null) : AgentState
    data class Done(override val steps: List<AgentDone>, override val plan: AgentPlan? = null) : AgentState
    data class Stopped(override val steps: List<AgentDone>, override val plan: AgentPlan? = null) : AgentState
    data class Failed(override val steps: List<AgentDone>, val message: String, override val plan: AgentPlan? = null) : AgentState
}

/** What the agent read in a step's failure: the steps shown so far and its plan go with it. */
class AgentFailure(val steps: List<AgentDone>, override val cause: Throwable, val plan: AgentPlan? = null) : Exception(cause.message, cause)

/** A change to the note's text: before and after, and what was written or replaced (to take it out if the user edited around it). */
data class NoteEdit(val before: String, val after: String, val wrote: String, val replaced: String? = null)

/** What Undo puts back: the cells the agent added, the code of each cell it changed as it was before, and its changes to the note's text. */
class AgentUndo {
    val added = mutableListOf<String>()
    val changed = mutableListOf<Pair<String, String>>()
    val note = mutableListOf<NoteEdit>()
    /** Files on the phone it created or changed, each with its original kept (PhoneFiles.kt). */
    val files = mutableListOf<PhoneChange>()
    /** What it wrote in cells' notes (write_cell_note): taken out again by what was written, the user's own words kept. */
    val cellNotes = mutableListOf<KeptCellNote>()
    /** What it changed on the cloud's and the phone's machine, by place (AgentMachine.kt). */
    val machines = mutableMapOf<String, KeptMachine>()
    val isEmpty get() = added.isEmpty() && changed.isEmpty() && note.isEmpty() && files.isEmpty() && cellNotes.isEmpty() && machines.values.all { it.files.isEmpty() }
}

/** The note as the agent changes it; the app owns the cells. */
interface AgentNote {
    /** The note's id: the server keeps this experiment's memory by it (the web's AgentNote.id). */
    val id: String? get() = null
    /** The note as saved now (pending edits saved first): its title, text and cells in order. */
    suspend fun read(): Triple<String, String, List<Cell>>
    /** The note's outcome ("success", "failed" or null), for the context graph. */
    suspend fun outcome(): String? = null
    /** Adds a code cell at the end; its id once the screen shows it. */
    suspend fun add(language: String, code: String): String
    /** Replaces a cell's code and saves it. */
    suspend fun setCode(id: String, code: String)
    /** Runs a cell on the phone (moving to the server by itself when it must), or on the server when [where] is "server"; returns once its run is saved. */
    suspend fun run(id: String, where: String? = null, gpuOk: Boolean = false)
    /** Where a cell with this code runs, "server" or null for here, when the agent asked for [asked]; [again]: it failed here for lack of a library. */
    fun runsWhere(language: String, code: String, asked: String?, again: Boolean = false): String? = if (again) "server" else runPlace(language, code, asked)
    /** Deletes a cell (cells the agent added: delete_cell, and Undo). */
    suspend fun remove(id: String)
    /** Replaces the note's text (write_note, replace_note, and Undo); saved like typing. */
    suspend fun setBody(text: String)
    /** Whether [setCellNote] works here (the web's AgentNote.setCellNote, absent where it can't). */
    val writesCellNotes: Boolean get() = false
    /** Replaces a cell's Note before run or Note after run (write_cell_note, and Undo); saved like typing. */
    suspend fun setCellNote(id: String, side: CellNoteSide, text: String) {}
    /** Whether [see] does anything (a screen with the seer). */
    val sees: Boolean get() = false
    /**
     * The seer: has a vision model look at the pictures of the cell's last run it hasn't described yet
     * and keeps what it says with that run. Best effort: returns either way.
     */
    suspend fun see(id: String) {}
    /** The user's other notes (find_notes, read_note, ask_note); null where they can't be reached. */
    val others: OtherNotes? get() = null
    /** The user's Data library (list_data, save_data, find_datasets); null where it can't be reached. */
    val data: AgentData? get() = null
    /** Searches the open paper indexes (find_papers; the web's /api/papers/search); null where it can't. Throws with words for the user. */
    val papers: (suspend (query: String, since: Int?) -> PaperFind)? get() = null
    /** The phone's files, in the folders the user connected (list_files … connect_folder); null where they can't be reached. */
    val files: AgentFiles? get() = null
    /** The computers with a lasting shell (shell …); null where there is none, and try_code runs throwaway code instead. */
    val machines: Machines? get() = null
    /** Said when the note is a folder on the user's own computer; asked at each step, so the memory in it is as it is now. */
    suspend fun computer(): ComputerAccess? = null
    /** Keeps what the Referee researched in the note's memory, where the app does that itself. */
    suspend fun standards(card: String) {}
    /** Said when the note is on this phone alone, not in the account: its memory, which is kept here too. */
    suspend fun keeps(): KeptMemory? = null
    /** Keeps the memory as the Assistant changed it ([keeps]). */
    suspend fun keep(memory: String) {}
    /** Asked right before a command or a cell runs, or a file is opened: whether the user lets it. [away]: the cell would run in the cloud. */
    suspend fun allows(call: AgentCall, cell: Cell? = null, away: Boolean = false): Boolean = true
    /** Where a run that isn't here took place, as the user reads it. */
    val elsewhere: String get() = "on the server"
    /** The user's models (find_models, list_models, get_model, try_model, download_model, push_model); null where they can't be reached. */
    val models: AgentModels? get() = null
    /**
     * The check before a Python run (the web's AgentNote.check): problems that would make it fail at
     * once (syntax errors, names no line defines), as line and message; empty when it looks runnable.
     */
    suspend fun check(code: String): List<Pair<Int, String>> = emptyList()
    /** try_code: runs throwaway code outside the note and gives back what it printed; null where it can't. */
    suspend fun scratch(language: String, code: String, where: String): ScratchRun? = null
}

/** What a try_code run gave (the web's ScratchRun); [where] is "device" or "server". */
data class ScratchRun(val outcome: RunOutcome, val stdout: String, val stderr: String, val ms: Long, val where: String)

/** The model lab, as the Models screen uses it (the web's ModelLab; the app's /api/lab routes). Each throws with words for the user. */
interface AgentModels {
    /** Whether there is a lab to keep them in (list_models … push_model). */
    val lab: Boolean get() = true
    suspend fun find(query: String, task: String?): List<FoundModel>
    suspend fun list(): List<LabEntry>
    /** Copies a Hugging Face model into the lab: its path there and its size in bytes. */
    suspend fun get(repo: String): Pair<String, Long>
    /** Tries a text-generation model on a GPU: its reply, or the error. */
    suspend fun tryModel(e: LabEntry, prompt: String): Pair<String?, String?>
    suspend fun download(e: LabEntry): String
    /** Pushes to the user's Hugging Face: the repo ("user/name") and its address. */
    suspend fun push(e: LabEntry, repo: String, private: Boolean): Pair<String, String>
}

/** The model tools (find_models … push_model). */
val MODEL_TOOLS = setOf("find_models", "list_models", "get_model", "try_model", "download_model", "push_model")

/** Said when try_model is asked for without the user's agreement to GPU use (the web's GPU_ASK). */
const val GPU_ASK = "Trying a model uses one of the user's daily GPU runs, and they haven't agreed to GPU use for this request. Ask them first (finish with the question)."

/** find_models, list_models, get_model, try_model, download_model and push_model (the web's modelCall). */
private suspend fun modelCall(call: AgentCall, lab: AgentModels?, gpuOk: Boolean): Pair<String, AgentAction> {
    if (lab == null) return "The model lab can't be reached here." to AgentAction("Model lab unavailable", "fail")
    fun failed(what: String, e: Exception): Pair<String, AgentAction> {
        if (e is kotlinx.coroutines.CancellationException) throw e
        val why = e.message ?: "It didn't work."
        return "$what: $why" to AgentAction(what, "fail", detail = ActionDetail("text", why))
    }
    val n = { k: Int, one: String -> "$k $one${if (k == 1) "" else "s"}" }
    if (call.tool == "find_models") {
        val q = call.query.orEmpty().trim()
        val task = call.task.orEmpty().trim()
        if (q.isEmpty() && task.isEmpty()) return "Give words, a task, or both." to AgentAction("Empty search", "plain")
        return try {
            val found = lab.find(q, task.ifEmpty { null })
            if (found.isEmpty()) "No models on Hugging Face for \"$q\"${if (task.isNotEmpty()) " ($task)" else ""}. Try other words or another task." to AgentAction("No models found", "plain")
            else {
                val lines = found.take(15).map { m -> "- ${m.id} — ${listOfNotNull(m.task, formatParams(m.params)?.let { "$it parameters" }, "${m.downloads} downloads", if (m.gated) "gated (access must be requested on its page)" else null).joinToString("; ")}" }
                "Models on Hugging Face, most downloaded first (${if (lab.lab) "load one in a server cell by its id, or get_model to keep a copy in the lab" else "a cell loads one by its id"}):\n${lines.joinToString("\n")}" to
                    AgentAction("Found ${n(found.size, "model")}", "plain", detail = ActionDetail("text", lines.joinToString("\n")))
            }
        } catch (e: Exception) { failed("Model search failed", e) }
    }
    if (call.tool == "get_model") {
        val repo = call.repo.orEmpty()
        return try {
            val (path, bytes) = lab.get(repo)
            "Copied $repo into the lab at $path (${labSize(bytes)}). A server cell loads it from f\"{os.environ['PV_LAB']}/$path\"." to AgentAction("Downloaded $repo · ${labSize(bytes)}", "plain")
        } catch (e: Exception) { failed("Couldn't get $repo", e) }
    }
    val entries = try { lab.list() } catch (e: Exception) { return failed("Couldn't read the lab", e) }
    if (call.tool == "list_models") {
        val models = entries.filter { it.kind != "folder" }
        val lines = models.map { e -> "- ${e.path} — ${LAB_KIND_LABEL[e.kind] ?: e.kind}${e.base?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""}, ${labSize(e.size)}${if (canTry(e)) ", can be tried" else ""}" }
        return (if (models.isEmpty()) "The lab has no models yet." else "Models in the lab:\n${lines.joinToString("\n")}") to
            AgentAction("Checked model lab · ${n(models.size, "model")}", "plain", detail = if (lines.isEmpty()) null else ActionDetail("text", lines.joinToString("\n")))
    }
    val want = call.model.orEmpty().trim().removePrefix("/").removePrefix("lab/").trimStart('/')
    val entry = entries.firstOrNull { it.path == want }
        ?: return "There's no ${call.model.orEmpty().trim()} in the lab. Call list_models for the paths." to AgentAction("Model not in lab", "plain")
    when (call.tool) {
        "try_model" -> {
            if (!canTry(entry)) return "${entry.path} isn't a text-generation model, so it can't be tried with a prompt. Load it in a server cell instead." to AgentAction("Not a text-generation model", "plain")
            if (!gpuOk) return failed("Couldn't try the model", IllegalStateException(GPU_ASK))
            return try {
                val (reply, error) = lab.tryModel(entry, call.prompt.orEmpty())
                if (reply != null) "${entry.path} replied: $reply" to AgentAction("Tested ${labName(entry.path)}", "plain", detail = ActionDetail("text", reply))
                else "It didn't reply: ${error ?: "no reply"}" to AgentAction("${labName(entry.path)} didn't reply", "fail", detail = ActionDetail("text", error.orEmpty()))
            } catch (e: Exception) { failed("Couldn't try the model", e) }
        }
        "download_model" -> return try {
            val url = lab.download(entry)
            "Download link for ${entry.path}, valid 30 minutes (give it to the user as a Markdown link): $url" to AgentAction("Download link for ${labName(entry.path)}", "plain")
        } catch (e: Exception) { failed("Couldn't make a download link", e) }
    }
    val repo = call.repo.orEmpty().trim().ifEmpty { repoNameFor(entry.path) }
    if (!validRepoName(repo)) return "\"$repo\" can't be a repo name: letters, digits, - _ and . only." to AgentAction("Invalid repository name", "plain")
    val public = call.isPublic == true
    return try {
        val (pushedRepo, url) = lab.push(entry, repo, !public)
        "Pushed ${entry.path} to $url (${if (public) "public" else "private"}), with a model card." to AgentAction("Pushed to $pushedRepo", "plain")
    } catch (e: Exception) { failed("Couldn't push to Hugging Face", e) }
}

/** The user's Data library, as the agent uses it (the web's DataLibrary in lib/ai/agent.ts). */
interface AgentData {
    /** The folder they are in, for a note that is a folder itself ("data"); null: the Data library, where a cell opens one by its name alone. */
    val folder: String? get() = null
    /** The library's files: name and size in bytes. */
    suspend fun list(): List<Pair<String, Long>>
    /** Downloads a public https file into the library (the web's /api/data/fetch); its name and size. Throws with words for the user. */
    suspend fun save(url: String, name: String?): Pair<String, Long>
    /** Datasets across public platforms for words; or, for a ref ("zenodo:123"), that dataset's files. */
    suspend fun find(query: String): DatasetFind
}

/** What find_datasets read: datasets (each with a ref, "source:id"), or one dataset's files with the address to save each. */
sealed interface DatasetFind {
    data class Datasets(val results: List<FoundRef>, val missed: List<String>) : DatasetFind
    data class Files(val ref: String, val files: List<FoundData>) : DatasetFind
}
data class FoundRef(val ref: String, val title: String, val source: String, val detail: String)
data class FoundData(val name: String, val url: String, val size: Long)

private fun sizeText(b: Long) = when {
    b >= 1_048_576 -> "%.1f MB".format(java.util.Locale.US, b / 1_048_576.0)
    b >= 1024 -> "${Math.round(b / 1024.0)} KB"
    else -> "$b B"
}

/** A web page or a README rather than data (save_data refuses it): by its name, or a GitHub page that isn't a raw file (the web's notData). */
fun notData(url: String, name: String = ""): Boolean {
    val file = name.ifEmpty { url.split('?', '#').first().substringAfterLast('/') }.lowercase()
    if (Regex("""\.(html?|md|markdown|rst|php|aspx?)$""").containsMatchIn(file) || Regex("""^readme(\.|$)""").containsMatchIn(file)) return true
    val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    return u.host == "github.com" && !Regex("""/(raw|releases/download)/""").containsMatchIn(u.path.orEmpty()) && !Regex("""(^|&)raw=(true|1)""").containsMatchIn(u.query.orEmpty())
}

/** What find_papers read, as /api/papers/search gives it: the text for the agent, and one reference per paper for the user. */
@Serializable data class PaperFind(val count: Int = 0, val result: String = "", val lines: List<String> = emptyList())

/** find_papers (the web's papersCall). */
private suspend fun papersCall(query: String, since: Int?, note: AgentNote): Pair<String, AgentAction> {
    val search = note.papers ?: return "Paper search can't be reached here. Use web_search." to AgentAction("Paper search unavailable", "fail")
    return try {
        val found = search(query, since)
        found.result to
            if (found.count > 0) AgentAction("Found ${found.count} paper${if (found.count == 1) "" else "s"} on \"${shortLine(query)}\"", "plain", detail = ActionDetail("text", found.lines.joinToString("\n") { "- $it" }))
            else AgentAction("No papers for \"${shortLine(query)}\"", "plain")
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        "Couldn't search for papers: ${e.message ?: "the search failed."} Use web_search instead." to AgentAction("Paper search failed", "fail")
    }
}

/** list_data, save_data, delete_data and find_datasets (the web's dataCall): what goes back to the agent, and the line the user reads. */
private suspend fun dataCall(call: AgentCall, data: AgentData?): Pair<String, AgentAction> {
    if (data == null) return "The Data library can't be reached here." to AgentAction("Data library unavailable", "fail")
    when (call.tool) {
        "list_data" -> {
            val files = data.list()
            val lines = files.map { (n, sz) -> "- $n (${sizeText(sz)})" }
            return (if (files.isEmpty()) "The Data library is empty." else "The Data library (a cell that names a file in quotes, like pd.read_csv(\"${files[0].first}\"), finds it in its working folder):\n${lines.joinToString("\n")}") to
                AgentAction("Checked Data library · ${files.size} file${if (files.size == 1) "" else "s"}", "plain", detail = if (lines.isEmpty()) null else ActionDetail("text", lines.joinToString("\n")))
        }
        "delete_data" -> {
            val want = call.name.orEmpty().trim()
            val file = data.list().firstOrNull { it.first == want }
                ?: return "There's no file \"${call.name.orEmpty()}\" in the Data library: call list_data for the exact names." to AgentAction("${call.name.orEmpty()} not found in Data library", "plain")
            return "Asked the user to delete ${file.first} (${sizeText(file.second)}) from the Data library. Nothing is deleted until they tap Delete; say in your answer which file and why, and don't count on the space until they do." to
                AgentAction("Requested deletion of ${file.first}", "plain", detail = ActionDetail("delete_data", file.first, size = file.second))
        }
        "find_datasets" -> {
            val q = call.query.orEmpty().trim()
            return try {
                when (val found = data.find(q)) {
                    is DatasetFind.Datasets -> {
                        val missed = if (found.missed.isNotEmpty()) " (${found.missed.joinToString(", ")} didn't answer this time)" else ""
                        if (found.results.isEmpty()) "No datasets match \"$q\" by title on Hugging Face, Zenodo, OpenML, Harvard Dataverse or figshare$missed. Try fewer or other words, or web_search." to AgentAction("No datasets for \"$q\"", "plain")
                        else {
                            val lines = found.results.take(15).map { r -> "- ${r.ref} — ${r.title} (${r.source}${if (r.detail.isNotEmpty()) "; ${r.detail}" else ""})" }
                            "Datasets for \"$q\"$missed (call find_datasets again with a ref, such as ${found.results[0].ref}, to see its files):\n${lines.joinToString("\n")}" to
                                AgentAction("Found ${found.results.size} dataset${if (found.results.size == 1) "" else "s"}", "plain", detail = ActionDetail("text", lines.joinToString("\n")))
                        }
                    }
                    is DatasetFind.Files -> {
                        if (found.files.isEmpty()) "${found.ref} has no data files (tables, arrays or data archives). Pick another dataset, or load it in a ${if (data.folder == null) "server " else ""}cell." to AgentAction("No data files in ${found.ref}", "plain")
                        else {
                            val lines = found.files.take(16).map { f -> "- ${f.name} — ${if (f.size > 0) sizeText(f.size) else "size not given"}${if (f.size > DATA_FILE_MAX && data.folder == null) " (over 50 MB — load it in a server cell instead)" else " — ${f.url}"}" }
                            "Files in ${found.ref} (pass a file's address to save_data to add it to ${data.folder?.let { "the note's $it folder" } ?: "the library"}):\n${lines.joinToString("\n")}" to
                                AgentAction("${found.files.size} file${if (found.files.size == 1) "" else "s"} in ${found.ref}", "plain", detail = ActionDetail("text", lines.joinToString("\n")))
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                "Couldn't search for datasets: ${e.message ?: "the search failed."}" to AgentAction("Dataset search failed", "fail")
            }
        }
        else -> { // save_data
            if (notData(call.url.orEmpty(), call.name.orEmpty())) return "That's a page, not a data file: the library is for datasets. Read pages and READMEs with web_fetch, and save the data files they point to." to AgentAction("Not a data file", "plain")
            return try {
                val (n, sz) = data.save(call.url.orEmpty().trim(), call.name?.trim()?.ifEmpty { null })
                val at = data.folder
                (if (at == null) "Saved $n (${sizeText(sz)}) in the Data library. Open it by that name in any cell, e.g. \"$n\"." else "Saved $n (${sizeText(sz)}) in the note's $at folder. A cell opens it as \"$at/$n\".") to AgentAction("Saved $n to ${at ?: "Data"} · ${sizeText(sz)}", "plain")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val why = e.message ?: "It couldn't be saved."
                "Couldn't save it: $why If the file needs a sign-in or a script to reach, download it in a ${if (data.folder == null) "server " else ""}cell instead (see the web rules)." to AgentAction("Couldn't save ${data.folder?.let { "to $it" } ?: "to Data library"}", "fail", detail = ActionDetail("text", why))
            }
        }
    }
}

/** The user's other notes, read only (the web's OtherNotes). */
interface OtherNotes {
    /** Notes matching the words; with none, the linked ones, the parent and children, then the most recent. Never this note. */
    suspend fun find(query: String, from: SearchFrom? = null): List<OtherNote>
    /** Another note as saved (title, text, cells, outcome), or null when it's gone. */
    suspend fun open(id: String): SavedNote?
}

/** A note as another note's agent reads it. */
data class SavedNote(val title: String, val body: String, val cells: List<Cell>, val outcome: String?, val parentId: String? = null)

/** A note find_notes searches around: its id, parent and text (for its links). */
data class SearchFrom(val id: String, val parentId: String?, val body: String)

/** A change proposed to another note: Markdown added to its text under one of its lines, applied only on the user's tap. */
data class NoteProposal(val noteId: String, val title: String, val after: String, val text: String)

// ------------------------------------------------------------------ other notes (the web's agent.ts)

/** Where a request is between steps (the web's AgentCheckpoint): enough to go on from there when the note was left mid-request. */
data class AgentCheckpoint(val step: Int, val sent: List<AgentStep>, val shown: List<AgentDone>, val checks: Int, val nudges: Int, val plan: AgentPlan?, val live: KeptLive? = null, val gpuOk: Boolean = false, val askedNotes: Boolean = false, /** What the user wrote while it worked, as far as it has read. */ val said: List<String> = emptyList())

/** The live conversation as kept to go on with: Claude's turns, the request's language, and what the last calls gave. */
@Serializable
data class KeptLive(val transcript: List<JsonObject>, val language: String, val pending: LivePending)

/** A checkpoint as kept on the phone (JSON). */
@Serializable
data class KeptCheckpoint(val step: Int, val sent: List<AgentStep>, val shown: List<KeptDone>, val checks: Int, val nudges: Int, val plan: KeptPlan? = null, val live: KeptLive? = null, val gpuOk: Boolean = false, val askedNotes: Boolean = false, val said: List<String> = emptyList())

@Serializable
data class KeptDone(val message: String, val actions: List<KeptAction>, val proposal: Boolean = false)

fun AgentCheckpoint.kept() = KeptCheckpoint(step, sent, shown.map { KeptDone(it.message, it.actions.map { a -> a.kept() }, it.proposal) }, checks, nudges, plan?.let { KeptPlan(it.steps, it.done) }, live, gpuOk, askedNotes, said)
fun KeptCheckpoint.shown() = AgentCheckpoint(step, sent, shown.map { AgentDone(it.message, it.actions.map { a -> a.shown() }, it.proposal) }, checks, nudges, plan?.let { AgentPlan(it.steps, it.done) }, live, gpuOk, askedNotes, said)

/** A request kept on the phone to be picked up again (the web's KeptRun). */
@Serializable
data class KeptRun(val request: String, val voice: Boolean, val language: String, val undo: KeptChanges, val history: AssistantHistory, val mine: List<String>, val checkpoint: KeptCheckpoint, val savedAt: Long, /** What the user wrote that it has yet to read. */ val waiting: List<String> = emptyList())

/** A request left longer than this isn't picked up again. */
const val RESUME_HOURS = 6

/** The AI requests asking other notes may use in one request, shared by every note asked (however deep). */
class AskBudget(var left: Int)

/**
 * How the loop reaches other notes in one request (the web's Reach): their references, the AI it asks
 * with, the budget asking shares, how deep in a chain of asks this note is, and the notes in that chain.
 */
class Reach(
    val others: OtherNotes,
    val ask: suspend (AgentRequest) -> AgentReply,
    val budget: AskBudget = AskBudget(NotesReach.BUDGET),
    val depth: Int = 0,
    val path: List<String> = emptyList(),
    val self: SearchFrom? = null,
) {
    val refs = LinkedHashMap<String, OtherNote>()
    var from = ""
}

/** FIND: notes per find_notes. ASK_STEPS: steps one asked note may take. BUDGET: AI requests all asking may use. DEPTH: how far a question may be passed on. */
object NotesReach {
    const val FIND = 8
    const val ASK_STEPS = 4
    const val BUDGET = 12
    const val DEPTH = 2
}

const val READ_ONLY_NOTE = "This note is read-only here: you are answering a question from another note. Answer from what it holds, and call finish with your answer."

/** The request a note's own agent gets when another note asks it something. */
fun askNoteRequest(question: String, from: String): String =
    "The assistant of another note${if (from.isNotBlank()) " (\"${headCut(from.trim(), 120)}\")" else ""} asks about this note: $question\nAnswer from this note only: what it found, with its numbers, and how sure the note is (its outcome, whether its cells ran with their current code). Don't change the note or run its cells; call finish with your answer."

private val OUTCOME_WORDS = mapOf("success" to "Successful", "failed" to "Failed")

/** Another note as its own agent works on it when asked: everything readable, nothing writable. */
private class ReadOnlyNote(private val saved: SavedNote, private val further: OtherNotes?) : AgentNote {
    override val others get() = further
    override suspend fun read() = Triple(saved.title, saved.body, saved.cells)
    override suspend fun outcome() = saved.outcome
    override suspend fun add(language: String, code: String): String = throw IllegalStateException(READ_ONLY_NOTE)
    override suspend fun setCode(id: String, code: String) = throw IllegalStateException(READ_ONLY_NOTE)
    override suspend fun run(id: String, where: String?, gpuOk: Boolean) = throw IllegalStateException(READ_ONLY_NOTE)
    override suspend fun remove(id: String) = throw IllegalStateException(READ_ONLY_NOTE)
    override suspend fun setBody(text: String) = throw IllegalStateException(READ_ONLY_NOTE)
}

/** find_notes, read_note and ask_note. */
private suspend fun notesCall(call: AgentCall, reach: Reach?): Pair<String, AgentAction> {
    if (reach == null) return "Other notes can't be reached from here; answer from this note." to AgentAction("Other notes unavailable", "fail")
    if (call.tool == "find_notes") {
        val query = call.query.orEmpty().trim()
        val found = reach.others.find(query, reach.self).filter { it.id !in reach.path }.take(NotesReach.FIND)
        val lines = found.map { n ->
            val ref = reach.refs.entries.firstOrNull { it.value.id == n.id }?.key ?: "N${reach.refs.size + 1}"
            reach.refs[ref] = n
            val bits = mutableListOf("$ref · \"${headCut(n.title.trim().ifEmpty { "Untitled" }, 120)}\"", OUTCOME_WORDS[n.outcome] ?: "not marked", "edited ${n.updatedAt.take(10)}")
            n.why?.let { bits += it }
            bits.joinToString(" · ")
        }
        val about = if (query.isNotEmpty()) " about \"${headCut(query, 60)}\"" else ""
        if (lines.isEmpty()) return "No other notes$about." to AgentAction("Searched notes$about · none found")
        return "Your other notes$about (use the N references with read_note, ask_note or propose_change):\n${lines.joinToString("\n")}" to AgentAction("Searched notes$about · ${lines.size} found", detail = ActionDetail("text", lines.joinToString("\n")))
    }
    val ref = call.note.orEmpty()
    val target = reach.refs[ref] ?: return "There is no note $ref: call find_notes first and use a reference it gives." to AgentAction("Note $ref not found", "fail")
    val name = "\"${headCut(target.title.trim().ifEmpty { "Untitled" }, 80)}\""
    val saved = reach.others.open(target.id) ?: return "Note $ref $name is gone." to AgentAction("Note $name no longer exists", "fail")
    if (call.tool == "read_note") {
        val graph = noteGraph(saved.title, saved.body, saved.outcome, saved.cells).ifEmpty { "It is empty." }
        return headCut("Note $ref $name:\n$graph", AgentLimits.MAX_RESULT_CHARS) to AgentAction("Read note $name", detail = ActionDetail("text", clip(graph)))
    }
    if (call.tool == "propose_change") {
        if (reach.depth > 0) return "Only the note the user is working in can propose changes; say what should change in your answer instead." to AgentAction("No change proposed to $name")
        val after = call.after.orEmpty().trim()
        if (after.isNotEmpty() && saved.body.split("\n").none { it.trim() == after })
            return "Note $ref has no line \"${headCut(after, 80)}\": read_note it and copy a line exactly, or leave after empty for the end." to AgentAction("Change to $name not placed", "fail")
        val p = NoteProposal(target.id, target.title.trim().ifEmpty { "Untitled" }, after, call.text.orEmpty().trim())
        return "Proposed adding it to note $ref $name. Nothing changes there until the user taps Apply; tell them in your answer what you proposed and why." to
            AgentAction("Proposed a change to $name", detail = ActionDetail("proposal", p.text, noteId = p.noteId, title = p.title, after = p.after))
    }
    if (target.id in reach.path) return "Note $ref $name is already part of this question; answer with what you have." to AgentAction("Note $name already queried")
    if (reach.budget.left < 2) return "The AI requests for asking other notes are used up for this request: answer with what you have." to AgentAction("Note $name not queried")
    // That note's own agent: the same loop and AI, on that note, read only. It may ask one note further
    // (NotesReach.DEPTH), never one already in this chain; every ask draws on the one budget.
    val counted: suspend (AgentRequest) -> AgentReply = { body ->
        if (reach.budget.left <= 0) throw IllegalStateException("The AI requests for asking other notes are used up.")
        reach.budget.left--
        reach.ask(body)
    }
    val deeper = reach.depth + 1 < NotesReach.DEPTH
    val final = try {
        runAgent(
            askNoteRequest(call.question.orEmpty(), reach.from), ReadOnlyNote(saved, if (deeper) reach.others else null), counted, {}, AgentUndo(),
            maxSteps = minOf(NotesReach.ASK_STEPS, reach.budget.left),
            parent = Reach(reach.others, counted, reach.budget, reach.depth + 1, reach.path + target.id, SearchFrom(target.id, saved.parentId, saved.body)),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AgentState.Failed(emptyList(), e.message ?: "It couldn't answer.")
    }
    val said = when (final) {
        is AgentState.Done -> final.steps.lastOrNull()?.message.orEmpty()
        is AgentState.Failed -> final.message
        else -> ""
    }
    val answer = said.trim().ifEmpty { "It couldn't answer." }
    return headCut("Note $ref $name answers: $answer", AgentLimits.MAX_RESULT_CHARS) to AgentAction("Queried note $name", if (final is AgentState.Done) "plain" else "fail", detail = ActionDetail("text", clip(answer)))
}

private fun doingText(call: AgentCall, data: String? = null): String = when (call.tool) {
    "shell" -> call.about.orEmpty().ifEmpty { "Running command…" }
    "shell_more" -> "Waiting for command…"
    "shell_type" -> "Typing in the terminal…"
    "shell_stop" -> "Stopping command…"
    "save_to_github" -> "Preparing GitHub save…"
    "find_notes" -> "Searching notes…"
    "read_note" -> "Reading note…"
    "ask_note" -> "Querying note…"
    "propose_change" -> "Drafting change…"
    "list_data" -> "Checking Data library…"
    "save_data" -> if (data == null) "Saving to Data library…" else "Saving to $data…"
    "delete_data" -> "Requesting file deletion…"
    "find_datasets" -> "Searching datasets…"
    "find_papers" -> "Searching papers…"
    "list_files" -> "Listing phone files…"
    "find_files" -> "Searching phone files…"
    "read_file" -> "Reading ${call.path.orEmpty().substringAfterLast('/')}…"
    "write_file" -> "Writing ${call.path.orEmpty().substringAfterLast('/')}…"
    "edit_file" -> "Editing ${call.path.orEmpty().substringAfterLast('/')}…"
    "copy_to_data" -> "Copying ${call.path.orEmpty().substringAfterLast('/')} to Data…"
    "connect_folder" -> "Requesting folder access…"
    "find_models" -> "Searching models…"
    "list_models" -> "Checking model lab…"
    "get_model" -> "Downloading ${call.repo.orEmpty()}…"
    "try_model" -> "Testing model…"
    "download_model" -> "Preparing download link…"
    "push_model" -> "Pushing to Hugging Face…"
    "add_cell" -> "Writing ${languageConfig(call.language ?: DEFAULT_LANGUAGE).label} cell…"
    "edit_cell" -> "Editing cell ${call.cell}…"
    "delete_cell" -> "Deleting cell ${call.cell}…"
    "try_code" -> if (call.where == "server") "Testing code on server…" else "Testing code…"
    "write_note", "replace_note" -> "Updating note…"
    "write_cell_note" -> "Documenting cell ${call.cell}…"
    else -> "Running cell ${call.cell}…"
}

/** An error in one line: its last line, where Python puts the exception, not the traceback's first (the web's shortLine). */
private fun shortLine(s: String): String {
    val line = s.split("\n").lastOrNull { it.isNotBlank() }?.trim().orEmpty()
    return if (line.length > 80) line.take(79) + "…" else line
}

private fun secs(ms: Long) = if (ms >= 1000) "${seconds(ms)} s" else "$ms ms"

private val PLACEHOLDER = Regex("\\b(placeholder|not computed|dummy (data|values|results)|fake (data|results))\\b", RegexOption.IGNORE_CASE)
private val SWALLOW_PASS = Regex("except\\b[^\\n]*:\\s*(\\n\\s*)?pass\\b")
private val SWALLOW_NONE = Regex("except\\s*(Exception|BaseException)?\\s*(as \\w+)?\\s*:\\s*(\\n\\s*)?(#[^\\n]*\\n\\s*)?(print\\([^)]*\\)\\s*\\n\\s*)?\\w+\\s*=\\s*None\\b")
private val OTHER_CELLS = Regex("\\b(globals|locals)\\(\\)\\s*\\.get\\(|\\bin\\s+(globals|locals)\\(\\)|\\bNameError\\b")

/**
 * Code that would pass a failure off as a result (the web's fakeSmell): placeholders, an error caught
 * and carried on from, or a lookup of another cell's variables. Such code isn't put in the note.
 */
fun fakeSmell(code: String): String? = when {
    PLACEHOLDER.containsMatchIn(code) -> "it draws or prints placeholders instead of real results"
    SWALLOW_PASS.containsMatchIn(code) || SWALLOW_NONE.containsMatchIn(code) -> "it catches an error and carries on as if nothing failed"
    OTHER_CELLS.containsMatchIn(code) -> "it checks for variables from other cells, which never exist here (each cell runs alone)"
    else -> null
}

/** Said to the agent when it tries to finish with a cell it wrote that hasn't run cleanly (the web's unfinishedCells). */
/** How many times a request is sent back: replies with no call and no finish, and finishes with work open (the web's AGENT_CHECKS). */
object AgentChecks {
    const val NUDGES = 3
    const val CHECKS = 3
}

/** Said to the agent when it replied without a tool call and without finish (the web's NO_CALL_RESULT). */
const val NO_CALL_RESULT =
    "You replied without a tool call and without calling finish. If you said you would do something (run, change or add a cell, write in the note), make that call now. If the request is truly finished and every cell you wrote or changed has run cleanly, call finish with your answer."

fun unfinishedCells(cells: List<Cell>, undo: AgentUndo): String? {
    val mine = (undo.added + undo.changed.map { it.first }).toSet()
    val bad = cells.mapIndexedNotNull { i, c ->
        if (c.id !in mine) return@mapIndexedNotNull null
        val r = c.lastRun ?: return@mapIndexedNotNull "cell ${i + 1} hasn't been run"
        // Its last run was of other code: the cell was changed after it (the reported failure).
        if (r.codeHash.isNotEmpty() && r.codeHash != codeHash(c.content)) return@mapIndexedNotNull "cell ${i + 1} was changed after its last run"
        when (r.outcome) {
            RunOutcome.Ok -> null
            RunOutcome.Error -> "cell ${i + 1}'s last run failed"
            RunOutcome.Timeout -> "cell ${i + 1}'s last run ran out of time"
            RunOutcome.Stopped -> "cell ${i + 1}'s last run was stopped"
        }
    }
    return if (bad.isEmpty()) null else "Not finished: ${bad.joinToString("; ")}. Run and fix ${if (bad.size == 1) "it" else "them"}, or if it can't work here, say so plainly and why."
}

/** Said to the agent when it tries to finish with a cell it added that ran but has no Note before run or no Note after run (the web's cellsWithoutNotes). */
fun cellsWithoutNotes(cells: List<Cell>, added: Collection<String>): String? {
    val bare = cells.mapIndexedNotNull { i, c ->
        if (c.id !in added || c.lastRun == null) return@mapIndexedNotNull null
        val none = CellNoteSide.entries.filter { it.of(c).isBlank() }.map { it.label }
        if (none.isEmpty()) null else "cell ${i + 1} has no ${none.joinToString(" and no ")}"
    }
    return if (bare.isEmpty()) null else "Before you finish: ${bare.joinToString("; ")}. Write ${if (bare.size == 1) "it" else "them"} with write_cell_note from what the cell does and what its output shows (it has already run, so a Note before run says what it does and why, not a prediction), then call finish with your whole answer again: the user hasn't seen it."
}

/** Told with a clean run of a cell it added: its Note after run is due, or was written for the run before (the web's words). */
const val NOTE_AFTER_DUE = "This cell's Note after run is empty: once you've read this, write it with write_cell_note."
const val NOTE_AFTER_AGAIN = "This cell's Note after run was written for an earlier run: if this one says something else, write it again with write_cell_note."

private fun sideOf(name: String?) = if (name == "after") CellNoteSide.After else CellNoteSide.Before

/** write_cell_note (the web's): only its own words from this request are replaced; anything else there is kept, with the new text under it. */
private suspend fun cellNoteCall(call: AgentCall, n: Int, cell: Cell, note: AgentNote, undo: AgentUndo): Pair<String, AgentAction> {
    if (!note.writesCellNotes) return "This cell's notes can't be written here." to AgentAction("Cell notes unavailable", "fail")
    val side = sideOf(call.side)
    val key = if (side == CellNoteSide.Before) "before" else "after"
    val text = call.text.orEmpty().trim()
    val now = side.of(cell).trimEnd()
    val own = undo.cellNotes.firstOrNull { it.id == cell.id && it.side == key }?.wrote
    val rest = if (!own.isNullOrEmpty() && now.endsWith(own)) now.dropLast(own.length).trimEnd() else now
    when {
        !rest.contains(text) -> note.setCellNote(cell.id, side, if (rest.isEmpty()) text else "$rest\n\n$text")
        rest != now -> note.setCellNote(cell.id, side, rest)
        else -> return "Cell $n's ${side.label} already says that." to AgentAction("Cell $n · ${side.label} unchanged", "plain", cell.id)
    }
    undo.cellNotes.removeAll { it.id == cell.id && it.side == key }
    undo.cellNotes += KeptCellNote(cell.id, key, text)
    return "Wrote cell $n's ${side.label}." to AgentAction("Documented cell $n · ${side.label}", "plain", cell.id, ActionDetail("text", clip(text)))
}

/** Makes one call on the note: what goes back to the agent, and the line the user reads. A failure is reported, not thrown. */
suspend fun makeCall(call: AgentCall, note: AgentNote, undo: AgentUndo, reach: Reach? = null, gpuOk: Boolean = false, onLive: ((LiveCommand) -> Unit)? = null): Pair<String, AgentAction> = try {
    callOnMachine(call, note, undo, onLive, gpuOk) ?: run {
    val smell = if (call.tool == "add_cell" || call.tool == "edit_cell") fakeSmell(call.code.orEmpty()) else null
    when {
        smell != null -> "Not put in the note: $smell. Write code that does the real work, or say plainly what can't be done." to AgentAction("Rejected code with placeholder results", "fail")
        call.tool == "add_cell" -> {
            val lang = call.language?.takeIf(::isLanguageId) ?: DEFAULT_LANGUAGE
            val id = note.add(lang, call.code.orEmpty())
            undo.added += id
            val n = note.read().third.indexOfFirst { it.id == id } + 1
            val label = languageConfig(lang).label
            "Added cell $n ($label)." to AgentAction("Added cell $n · $label", "plain", id, ActionDetail("code", clip(call.code.orEmpty()), language = lang))
        }
        call.tool == "write_note" || call.tool == "replace_note" -> noteCall(call, note, undo)
        call.tool == "find_notes" || call.tool == "read_note" || call.tool == "ask_note" || call.tool == "propose_change" -> notesCall(call, reach)
        call.tool == "list_data" || call.tool == "save_data" || call.tool == "delete_data" || call.tool == "find_datasets" -> {
            // Into the note's own folder: what it brings goes again with Undo.
            var r: Pair<String, AgentAction>? = null
            if (call.tool == "save_data" && note.data?.folder != null) runOnComputer(note.machines, undo) { r = dataCall(call, note.data) }
            r ?: dataCall(call, note.data)
        }
        call.tool == "find_papers" -> papersCall(call.query.orEmpty().trim(), call.since, note)
        call.tool in PHONE_TOOLS -> phoneCall(call, note.files, undo)
        call.tool in MODEL_TOOLS -> modelCall(call, note.models, gpuOk)
        call.tool == "try_code" -> tryCode(call, note, undo)
        else -> {
            val cells = note.read().third
            val n = call.cell ?: 0
            val cell = cells.getOrNull(n - 1)
            when {
                cell == null -> "There is no cell $n; the note has ${cells.size} code cell${if (cells.size == 1) "" else "s"}." to AgentAction("Cell $n not found", "fail")
                call.tool == "write_cell_note" -> cellNoteCall(call, n, cell, note, undo)
                call.tool == "edit_cell" -> {
                    if (cell.id !in undo.added && undo.changed.none { it.first == cell.id }) undo.changed += cell.id to cell.content
                    note.setCode(cell.id, call.code.orEmpty())
                    "Changed cell $n." to AgentAction("Edited cell $n", "plain", cell.id, ActionDetail("diff", clip(call.code.orEmpty()), before = clip(cell.content)))
                }
                call.tool == "delete_cell" -> if (cell.id !in undo.added) {
                    "Cell $n isn't one you added for this request, so it stays; the user can delete it (Remove on the cell)." to AgentAction("Cell $n kept", "plain", cell.id)
                } else {
                    note.remove(cell.id)
                    undo.added.remove(cell.id)
                    "Deleted cell $n. The cells after it are numbered one lower now." to AgentAction("Deleted cell $n")
                }
                // Checked before it runs: code that would fail at once (a syntax error, a name from another cell) isn't run.
                else -> guardRun(note, cell.language, cell.content)?.let { (text, count) ->
                    "Cell $n wasn't run: $text" to AgentAction("Cell $n check failed · not run, $count issue${if (count == 1) "" else "s"}", "fail", cell.id, ActionDetail("text", text))
                } ?: run {
                    var where = note.runsWhere(cell.language, cell.content, call.where)
                    // The phone's files aren't on the server: said before a run is spent finding out.
                    val phone = phonePathsIn(cell.content, note.files?.folders().orEmpty())
                    if (where == "server" && phone.isNotEmpty()) return "Cell $n wasn't run: it would run on the server. ${notOnServer(phone.first())}" to
                        AgentAction("Cell $n not run · the server can’t reach the phone’s files", "fail", cell.id)
                    if (!note.allows(call, cell, where == "server")) return notAllowed(call)
                    note.files?.changedByRun() // an earlier run's, not this request's
                    // The agent's own prediction sets a server run's limit: written into the cell, so the user sees it too.
                    val limited = if (where == "server") call.minutes?.takeIf { it > 0 }?.let { withTimeoutLine(cell.content, it, cell.language) } else null
                    if (limited != null) {
                        if (cell.id !in undo.added && undo.changed.none { it.first == cell.id }) undo.changed += cell.id to cell.content
                        note.setCode(cell.id, limited)
                    }
                    if (where == "server" || !runOnComputer(note.machines, undo) { note.run(cell.id, where, gpuOk) }) note.run(cell.id, where, gpuOk)
                    note.machines?.cloud?.cellRan() // what it saved in /lab is there for the shell
                    var after = note.read().third.firstOrNull { it.id == cell.id }
                    // A library the phone doesn't have: run again on the server by itself, without the model.
                    val failed = after?.lastRun?.takeIf { it.outcome == RunOutcome.Error }
                    if (where != "server" && phone.isEmpty() && after?.language == "python" && failed != null && failed.where != "server" && Regex("ModuleNotFoundError|No module named").containsMatchIn(failed.errorLine ?: failed.stderr) && note.runsWhere(cell.language, cell.content, null, again = true) == "server") {
                        where = "server"
                        note.run(cell.id, where, gpuOk)
                        after = note.read().third.firstOrNull { it.id == cell.id }
                    }
                    // The seer looks at what it showed, so the report says what the figure shows, not only that there is one.
                    if (note.sees && after?.lastRun?.outcome == RunOutcome.Ok && toSee(after.lastRun?.outputs).isNotEmpty()) {
                        note.see(cell.id)
                        after = note.read().third.firstOrNull { it.id == cell.id } ?: after
                    }
                    undo.files += note.files?.changedByRun().orEmpty()
                    val run = after?.lastRun
                    val result = after?.let { runReport(n, it) } ?: "Cell $n is gone from the note."
                    val detail = ActionDetail("output", clip(result.split("\n").drop(1).joinToString("\n").trim().ifEmpty { result }))
                    when {
                        run == null -> result to AgentAction("Ran cell $n · no result", "fail", cell.id, detail)
                        run.outcome == RunOutcome.Ok -> (if (!note.writesCellNotes || cell.id !in undo.added) result else "$result\n${if (after.noteAfter.isBlank()) NOTE_AFTER_DUE else NOTE_AFTER_AGAIN}") to AgentAction("Ran cell $n${if (run.where == "server" || where == "server") " ${note.elsewhere}" else ""} · ${secs(run.ms)}", "ok", cell.id, detail)
                        else -> {
                            val why = when (run.outcome) {
                                RunOutcome.Error -> "failed" + (run.errorLine?.let { ": ${shortLine(it)}" } ?: "")
                                RunOutcome.Timeout -> "timed out"
                                else -> "stopped"
                            }
                            result to AgentAction("Ran cell $n · $why", "fail", cell.id, detail)
                        }
                    }
                }
            }
        }
    }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    val why = e.message?.takeIf { it.isNotBlank() } ?: "it didn't work"
    // The reason goes on the step too, as on the web: "Running cell 3 failed" alone told the user nothing.
    "That call failed: $why" to AgentAction("${doingText(call).removeSuffix("…")} failed: ${shortLine(why)}", "fail", detail = ActionDetail("text", why))
}

/** The user said no: it is told so, and the line the user reads says so too. */
internal fun notAllowed(call: AgentCall): Pair<String, AgentAction> =
    "Not done: the user didn't allow it. Don't do the same another way. Go on without it, or finish and ask what they want instead." to AgentAction("${doingText(call).removeSuffix("…")} · not allowed", "plain", detail = (call.command ?: call.path)?.let { ActionDetail("text", it) })

/** Code refused before a run, once (the web's guarded): the same code asked for again runs anyway, so a wrong check never blocks the work. */
private val guarded = java.util.Collections.synchronizedSet(mutableSetOf<String>())

/** The pre-run check (the web's guardRun): the problems in plain words and how many, or null to run it. */
private suspend fun guardRun(note: AgentNote, language: String, code: String): Pair<String, Int>? {
    if (language != "python" || code in guarded) return null
    val problems = runCatching { note.check(code) }.getOrDefault(emptyList())
    if (problems.isEmpty()) return null
    if (guarded.size > 200) guarded.clear()
    guarded += code
    val lines = problems.joinToString("; ") { (line, message) -> "line $line: $message" }
    val undefinedName = problems.any { it.second.startsWith("Undefined name") }
    return "it would fail at once ($lines).${if (undefinedName) " Each cell is its own program in a fresh process: define, import or load the name in this code." else ""} Fix it and run again; if you're sure the check is wrong, run it again unchanged and it runs." to problems.size
}

private fun notOnServer(path: String) = "It can't reach the phone's files ($path): copy what it needs with copy_to_data and open that by its name alone, or, if the phone has every library it uses, run it on the device."

/** try_code (the web's tryCode): throwaway code run outside the note, its output read back; nothing in the note changes. */
private suspend fun tryCode(call: AgentCall, note: AgentNote, undo: AgentUndo): Pair<String, AgentAction> {
    val lang = call.language?.takeIf(::isLanguageId) ?: DEFAULT_LANGUAGE
    val label = languageConfig(lang).label
    val code = call.code.orEmpty()
    val where = if (lang == "python" || lang == "r") call.where ?: "device" else "server"
    guardRun(note, lang, code)?.let { (text, _) -> return "That code wasn't run: $text" to AgentAction("Code check failed · not run", "fail", detail = ActionDetail("text", text)) }
    val phone = phonePathsIn(code, note.files?.folders().orEmpty())
    if (phone.isNotEmpty() && (where == "server" || lang != "python" || serverOnlyImports(code).isNotEmpty()))
        return "That code wasn't run: it would run on the server. ${notOnServer(phone.first())}" to AgentAction("Code not run · the server can’t reach the phone’s files", "fail")
    note.files?.changedByRun()
    val run = note.scratch(lang, code, where) ?: return "try_code can't run here; put the code in a cell and run it." to AgentAction("Code testing unavailable", "fail")
    undo.files += note.files?.changedByRun().orEmpty()
    val on = if (run.where == "server") " on the server" else ""
    val head = when (run.outcome) {
        RunOutcome.Ok -> "The $label code ran without error$on in ${secs(run.ms)}."
        RunOutcome.Error -> "The $label code failed$on after ${secs(run.ms)}."
        RunOutcome.Timeout -> "The $label code ran out of time$on after ${secs(run.ms)}: try_code allows 4 minutes; put longer work in a cell."
        RunOutcome.Stopped -> "The code was stopped."
    }
    val room = AgentLimits.MAX_RESULT_CHARS - head.length - 40
    val parts = buildList {
        add(head)
        if (run.stdout.isNotBlank()) add(tailBlock("Output", run.stdout, (room * 0.6).toInt()))
        if (run.stderr.isNotBlank()) add(tailBlock(if (run.outcome == RunOutcome.Ok) "Warnings" else "Error", run.stderr, (room * 0.4).toInt()))
        if (run.outcome == RunOutcome.Ok && run.stdout.isBlank()) add("It printed nothing: print what you want to see.")
        if (run.outcome == RunOutcome.Error && API_DRIFT.containsMatchIn(run.stderr)) add("This looks like a library API that changed: the server's library versions are newer than many examples (the library guide lists them). Check the real signature (inspect.signature or help) before fixing.")
    }
    val result = headCut(parts.joinToString("\n"), AgentLimits.MAX_RESULT_CHARS)
    val shown = "$code\n\n${result.split("\n").drop(1).joinToString("\n").trim().ifEmpty { head }}"
    val errorLine = run.stderr.trim().split("\n").lastOrNull { it.isNotBlank() }.orEmpty()
    val text = when (run.outcome) {
        RunOutcome.Ok -> "Tested $label code$on · ${secs(run.ms)}"
        RunOutcome.Error -> "Tested $label code$on · failed${if (errorLine.isNotEmpty()) ": ${shortLine(errorLine)}" else ""}"
        RunOutcome.Timeout -> "Tested $label code$on · timed out"
        RunOutcome.Stopped -> "Tested $label code$on · stopped"
    }
    return result to AgentAction(text, if (run.outcome == RunOutcome.Ok) "ok" else "fail", detail = ActionDetail("output", clip(shown)))
}

/** write_note and replace_note: the note's text changed, with what Undo needs to take it back. */
private suspend fun noteCall(call: AgentCall, note: AgentNote, undo: AgentUndo): Pair<String, AgentAction> {
    val before = note.read().second
    if (call.tool == "write_note") {
        val text = call.text.orEmpty()
        val (body, under) = placeNoteText(before, NoteWrite(text, call.after.orEmpty()))
        note.setBody(body)
        undo.note += NoteEdit(before, body, text.trim())
        val where = under?.let { "under “${headCut(it.replace(Regex("[*_#>`]"), "").trim(), 60)}”" } ?: "at the end"
        return "Wrote it into the note's text $where." to AgentAction("Updated note $where", detail = ActionDetail("text", clip(text.trim())))
    }
    val find = call.find.orEmpty()
    val replace = call.replace.orEmpty()
    val count = if (find.isEmpty()) 0 else before.split(find).size - 1
    if (count != 1) return (if (count == 0) "That text isn't in the note's text; copy it exactly as the note has it." else "That text is in the note's text $count times; give a longer piece that appears once.") to AgentAction("Text not found in note", "fail")
    val after = before.replaceFirst(find, replace)
    note.setBody(after)
    undo.note += NoteEdit(before, after, replace, find)
    return (if (replace.isNotEmpty()) "Changed that part of the note's text." else "Removed that part of the note's text.") to
        AgentAction(if (replace.isNotEmpty()) "Edited note text" else "Removed note text", detail = ActionDetail("diff", clip(replace), before = clip(find)))
}

/**
 * Carries the request out (the web's runAgent): asks for a step, makes its calls in order, sends back
 * what each gave, until the agent is done. Stop is the coroutine's cancellation: [onState] hears
 * [AgentState.Stopped] and the cancellation goes on. A slow, busy or dropped AI is waited out by itself
 * ([retryWait]); only what waiting can't fix throws [AgentFailure].
 */
/** The most cells the seer looks at before the first step (each is one AI request). */
const val SEE_AT_START = 2

/** Before the first step: the newest current runs whose pictures the seer hasn't described yet (the web's seeFirst). */
private suspend fun seeFirst(note: AgentNote, onLook: () -> Unit) {
    if (!note.sees) return
    val unseen = note.read().third
        .filter { c -> c.lastRun?.let { it.outcome == RunOutcome.Ok && it.codeHash == codeHash(c.content) && toSee(it.outputs).isNotEmpty() } == true }
        .sortedByDescending { it.lastRun!!.ranAt }
        .take(SEE_AT_START)
    if (unseen.isNotEmpty()) onLook()
    for (c in unseen) {
        currentCoroutineContext().ensureActive()
        note.see(c.id)
    }
}

suspend fun runAgent(request: String, note: AgentNote, ask: suspend (AgentRequest) -> AgentReply, onState: (AgentState) -> Unit, undo: AgentUndo, history: AssistantHistory = AssistantHistory(), mine: Set<String> = emptySet(), maxSteps: Int = AgentPatience.MAX_STEPS, parent: Reach? = null, resume: AgentCheckpoint? = null, onCheckpoint: ((AgentCheckpoint) -> Unit)? = null, steer: Steer? = null): AgentState {
    // Other notes, reached by reference (N1, N2, …) for this request; a note asked by another shares its budget and chain.
    val reach = note.others?.let { o -> parent?.let { Reach(o, it.ask, it.budget, it.depth, it.path, it.self) } ?: Reach(o, ask) }
    // A request picked up again (the note was left mid-request): it goes on from the step it had reached.
    val shown = resume?.shown.orEmpty().toMutableList()
    val sent = resume?.sent.orEmpty().toMutableList()
    var checks = resume?.checks ?: 0
    var nudges = resume?.nudges ?: 0
    /** Whether its cells' missing notes were asked for (once a request). */
    var askedNotes = resume?.askedNotes ?: false
    val loops = LoopGuard()
    var plan: AgentPlan? = resume?.plan
    /** Working steps since the plan was last set or ticked (planNudge). */
    var untickedSteps = 0
    // The live conversation: Claude's own turns, kept and sent back unchanged; null once it's too big
    // (or a request was picked up without it), and the request goes on rebuilt from `sent`.
    var live: MutableList<JsonObject>? = if (resume != null) resume.live?.transcript?.toMutableList() else mutableListOf()
    var liveLanguage: String? = resume?.live?.language
    var pend = resume?.live?.pending ?: LivePending()
    // Whether the user agreed to GPU use for this request (the server says so on the first step); the runs it starts carry it.
    var gpuOk = resume?.gpuOk ?: false
    // What the user wrote while it works: read between calls, and part of what was asked from then on.
    val said = resume?.said.orEmpty().toMutableList()
    var unread = emptyList<String>()
    fun keep(step: AgentStep, ids: List<String>? = null) {
        sent += step
        pend = pendingOf(ids, step.calls.size, step.results)
    }
    fun withPlan(s: AgentState): AgentState = when (s) {
        is AgentState.Working -> s.copy(plan = plan)
        is AgentState.Done -> s.copy(plan = plan)
        is AgentState.Stopped -> s.copy(plan = plan)
        is AgentState.Failed -> s.copy(plan = plan)
    }
    fun report(s: AgentState) = withPlan(s).also(onState)
    try {
        if (resume == null) seeFirst(note) { report(AgentState.Working(emptyList(), "Looking at the figures…", 1)) }
        for (step in (resume?.step ?: 0) until maxSteps) {
            currentCoroutineContext().ensureActive()
            if (sent.isNotEmpty() && steer?.waiting() == true) {
                val wrote = steer.take()
                said += wrote
                unread = unread + wrote
                val notes = wrote.map(::wroteNote)
                sent += sentStep("", emptyList(), notes)
                pend = pend.copy(notes = pend.notes + notes)
            }
            // Where it is, kept before each step, so a request left mid-way can go on from here.
            val keptLive = live?.let { l -> liveLanguage?.takeIf { jsonSize(l) <= Live.MAX_KEPT_CHARS }?.let { KeptLive(l.toList(), it, pend) } }
            onCheckpoint?.invoke(AgentCheckpoint(step, sent.toList(), shown.toList(), checks, nudges, plan, keptLive, gpuOk, askedNotes, said.toList()))
            report(AgentState.Working(shown.toList(), if (resume != null && step == resume.step) "Resuming…" else if (sent.isEmpty()) "Reading the note…" else "Thinking…", sent.size + 1))
            val (title, body, cells) = note.read()
            reach?.from = title
            val language = assistantLanguage(cells.map { it.language })
            // As many steps as the work needs: the last ones go back; the note shows all it did.
            val recent = sent.takeLast(AgentLimits.STEPS - 1)
            val last = step == maxSteps - 1
            // Its last step: it's told to finish, so it ends with an answer rather than a "go on".
            val steps = if (last) recent.takeLast(AgentLimits.STEPS - 2) + sentStep("", emptyList(), listOf(LAST_STEP_RESULT)) else recent
            // The note's context graph goes first (built from the note, no AI request), then the note itself.
            val graph = noteGraph(title, body, note.outcome(), cells)
            val room = AssistantLimits.MAX_CONTEXT_CHARS - stepsSize(recent) - historySize(history) - SLOW_RESULT.length - 100 - graph.length
            val text = listOf(graph, noteContext(body, agentCells(cells, mine + undo.added), room).first).filter { it.isNotEmpty() }.joinToString("\n\n")
            val whole = wholeRequest(request, said)
            var asking = AgentRequest(whole, language, title, text, steps, history, noteId = note.id)
            live?.let { l ->
                // Live: the system prompt stays the same for the whole request; the note and the history go in once, with the first step.
                val lang = liveLanguage ?: language.also { liveLanguage = it }
                val notes = (pend.notes + if (last) listOf(LAST_STEP_RESULT) else emptyList()).takeLast(12)
                asking = AgentRequest(whole, lang, title, if (l.isEmpty()) text else "", emptyList(), if (l.isEmpty()) history else AssistantHistory(), live = true, transcript = l.toList(), results = pend.results, notes = notes, noteId = note.id)
            }
            asking = asking.copy(said = unread.takeLast(6).ifEmpty { null }, gpuOk = true.takeIf { gpuOk })
            if (note.papers != null) asking = asking.copy(papers = true)
            if (note.writesCellNotes) asking = asking.copy(cellNotes = true)
            note.files?.let { f -> asking = asking.copy(phone = PhoneAccess(f.folders())) }
            val computer = note.computer()
            if (computer != null) asking = asking.copy(computer = computer, typing = true)
            else note.machines?.let { m -> asking = asking.copy(machine = true.takeIf { m.cloud != null }, phoneMachine = true.takeIf { m.phone != null }, typing = true) }
            note.keeps()?.let { asking = asking.copy(keeps = it, noteId = null) }
            var reply: AgentReply? = null
            var attempt = 0
            var limitTries = 0
            while (reply == null) {
                try {
                    reply = ask(asking)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val wait = retryWait(e, attempt, limitTries) ?: throw e
                    attempt++
                    if (e is StatusFailure && e.status == 429) limitTries++
                    // A reply that took too long is asked for again, shorter.
                    if (e is StatusFailure && e.code == "timeout") {
                        if (asking.live == true) asking = asking.copy(notes = (asking.notes.orEmpty().filter { it != SLOW_RESULT } + SLOW_RESULT).takeLast(12))
                        else if (asking.steps.lastOrNull()?.results?.firstOrNull() != SLOW_RESULT) asking = asking.copy(steps = steps.takeLast(AgentLimits.STEPS - 1) + sentStep("", emptyList(), listOf(SLOW_RESULT)))
                    }
                    // A hiccup is the agent's business, not the user's: the line stays "Thinking…" while it waits.
                    report(AgentState.Working(shown.toList(), "Thinking…", sent.size + 1))
                    AgentClock.sleep(wait * 1000L)
                    currentCoroutineContext().ensureActive()
                }
            }
            val r = reply
            live?.let { l ->
                // Claude's turn (and what was asked) join the conversation; past its size the request goes on the older way.
                val turns = r.turns
                if (turns.isNullOrEmpty()) live = null else l += turns
                if (live != null && jsonSize(l) > Live.MAX_CHARS) live = null
                pend = LivePending()
            }
            unread = emptyList()
            r.gpuOk?.let { gpuOk = it }
            r.standards?.let { note.standards(it) }
            r.memory?.let { note.keep(it) }
            val newPlan = r.plan?.map { it.trim() }?.filter { it.isNotEmpty() }?.take(6)
            plan = when {
                newPlan != null && newPlan.size >= 2 -> AgentPlan(newPlan, (r.planDone ?: 0).coerceIn(0, newPlan.size))
                plan != null && r.planDone != null -> plan.copy(done = r.planDone.coerceIn(0, plan.steps.size))
                else -> plan
            }
            untickedSteps = if (r.plan != null || r.planDone != null) 0 else untickedSteps + (if (r.calls.isNotEmpty()) 1 else 0)
            if (last) {
                shown += AgentDone(r.message.ifBlank { "Step limit reached. Completed work is listed above." }, emptyList())
                return report(AgentState.Done(shown.toList()))
            }
            if (r.cut) {
                // Cut off before its calls were whole: nothing was made; it's told so and writes less. Its half
                // message isn't shown: the user reads the whole one that follows.
                keep(sentStep(r.message, emptyList(), listOf(CUT_RESULT)))
                continue
            }
            if (r.calls.isEmpty()) {
                // It stopped without calling finish. A plain answer to a question (nothing changed, nothing
                // wrong) is taken as it is; anything else, above all an announced action with no call, is
                // sent back to be done (the web's runAgent).
                val acted = !undo.isEmpty || sent.any { it.calls.isNotEmpty() }
                if (!r.finished && (acted || r.problems.isNotEmpty() || r.message.isBlank()) && nudges < AgentChecks.NUDGES) {
                    nudges++
                    keep(sentStep(r.message, emptyList(), r.problems + NO_CALL_RESULT))
                    continue
                }
                // Done is checked, not taken on its word: a cell it wrote or changed that hasn't run cleanly
                // with its current code sends it back, each time it tries to finish (up to AgentChecks.CHECKS).
                val open = unfinishedCells(note.read().third, undo)
                if (open != null && checks < AgentChecks.CHECKS) {
                    checks++
                    // Its "done" isn't shown yet: the work isn't, and the user reads the answer it gives after checking.
                    report(AgentState.Working(shown.toList(), "Verifying results…", sent.size + 1))
                    keep(sentStep(r.message, emptyList(), listOf(open)))
                    continue
                }
                // Its cells' notes are part of the work: missing ones are asked for once, before the answer is shown.
                val bare = if (open == null && note.writesCellNotes && !askedNotes) cellsWithoutNotes(note.read().third, undo.added) else null
                if (bare != null) {
                    askedNotes = true
                    report(AgentState.Working(shown.toList(), "Documenting cells…", sent.size + 1))
                    keep(sentStep(r.message, emptyList(), listOf(bare)))
                    continue
                }
                // Still not finished after every check: said plainly with its answer, never passed off as done.
                val answer = if (open == null) r.message else listOf(r.message, "**Not finished:** " + open.removePrefix("Not finished: ").replace(Regex(" Run and fix.*$"), "")).filter { it.isNotBlank() }.joinToString("\n\n")
                shown += AgentDone(answer, emptyList(), r.proposal)
                plan = plan?.let { it.copy(done = it.steps.size) } // finished: every step of its plan is done
                return report(AgentState.Done(shown.toList()))
            }
            shown += AgentDone(r.message, emptyList())
            // Written while it was thinking: read before any of these calls is made.
            val loopWhy = if (steer?.waiting() == true) null else loops.before(r.calls)
            val results = mutableListOf<String>()
            for (call in r.calls) {
                currentCoroutineContext().ensureActive() // Stop lands between calls, as on the web
                if (steer?.waiting() == true) {
                    loops.unmade(r.calls.drop(results.size))
                    while (results.size < r.calls.size) results += NOT_MADE
                    break
                }
                report(AgentState.Working(shown.toList(), doingText(call, note.data?.folder), sent.size + 1))
                val (result, action) = cuttable(steer, call) { makeCall(call, note, undo, reach, gpuOk) { report(AgentState.Working(shown.toList(), doingText(call), sent.size + 1, live = it)) } }
                    ?: (CUT_SHORT to AgentAction("${doingText(call).removeSuffix("…")} · interrupted", "plain"))
                results += result
                shown[shown.lastIndex] = shown.last().let { it.copy(actions = it.actions + action) }
            }
            // Calls it made that couldn't be made as written go back with the results, so it fixes them.
            results += r.problems
            // The checklist the user watches only moves when it's ticked: after a couple of working steps
            // without a tick, it's reminded where the plan stands (the web's planNudge).
            plan?.let { p -> if (p.done < p.steps.size && untickedSteps >= PLAN_NUDGE_STEPS) { results += planNudge(p); untickedSteps = 0 } }
            // Going in circles: told once; the second time it stops and asks the user, with what it tried.
            val why = loopWhy ?: loops.after(r.calls, results)
            if (why != null) {
                loops.hits++
                if (loops.hits >= 2) {
                    shown += AgentDone(stuckMessage(why, shown), emptyList())
                    return report(AgentState.Done(shown.toList()))
                }
                results += loopResult(why)
            }
            keep(sentStep(r.message, r.calls, results, newPlan?.takeIf { it.size >= 2 }), r.ids)
        }
        return report(AgentState.Done(shown.toList()))
    } catch (e: CancellationException) {
        report(AgentState.Stopped(shown.toList()))
        throw e
    } catch (e: Exception) {
        throw AgentFailure(shown.toList(), e, plan)
    }
}

/**
 * Notices the agent going in circles with no progress (the web's loopGuard): a cell set back to code it
 * already had in this request, the same calls giving the same results again, or a cell changed and run
 * again twice with its result coming out exactly the same. A sweep that changes the numbers is progress.
 */
class LoopGuard {
    var hits = 0
    private val codes = mutableMapOf<Int, MutableSet<String>>()
    private val lastResult = mutableMapOf<Int, String>()
    private val sameAgain = mutableMapOf<Int, Int>()
    private val steps = mutableSetOf<String>()
    private fun plain(r: String) = r.replace(Regex(" in [\\d.]+ m?s\\."), ".").replace(Regex(" after [\\d.]+ m?s\\."), ".")

    fun before(calls: List<AgentCall>): String? {
        for (c in calls) {
            if (c.tool != "edit_cell" || c.cell == null) continue
            val seen = codes.getOrPut(c.cell) { mutableSetOf() }
            if (!seen.add(codeHash(c.code.orEmpty()))) return "cell ${c.cell} was set back to code it already had earlier in this request"
        }
        return null
    }

    /** Calls that weren't made after all: making them later isn't going back. */
    fun unmade(calls: List<AgentCall>) {
        for (c in calls) if (c.tool == "edit_cell") codes[c.cell]?.remove(codeHash(c.code.orEmpty()))
    }

    fun after(calls: List<AgentCall>, results: List<String>): String? {
        val key = calls.joinToString("|") { "${it.tool}:${it.cell}:${it.code?.let(::codeHash)}:${it.text}:${it.find}:${it.replace}:${it.after}" } + "#" + results.joinToString("|")
        if (!steps.add(key)) return "the same calls gave the same results again"
        val edited = calls.filter { it.tool == "edit_cell" }.mapNotNull { it.cell }.toSet()
        var why: String? = null
        calls.forEachIndexed { i, c ->
            val cell = c.cell
            if (c.tool != "run_cell" || cell == null || i >= results.size) return@forEachIndexed
            val now = plain(results[i])
            if (cell in edited && lastResult[cell] == now) {
                val n = (sameAgain[cell] ?: 0) + 1
                sameAgain[cell] = n
                if (n >= 2 && why == null) why = "cell $cell was changed and run again twice and its result came out exactly the same"
            }
            lastResult[cell] = now
        }
        return why
    }
}

/** Told to the agent the first time it goes in circles (the web's loopResult). */
fun loopResult(why: String) =
    "You may be going in circles: $why. Whatever is listed as \"shown in the note\" is already displayed. Change your approach, or if the request is done, call finish; if you are stuck, call finish and say plainly what is blocking you."

/** What the user reads when it went in circles twice (the web's stuckMessage). */
fun stuckMessage(why: String, steps: List<AgentDone>): String {
    val tried = steps.flatMap { s -> s.actions.map { it.text } }.distinct().takeLast(6)
    return listOf("Stopped: repeated attempts made no progress ($why).", if (tried.isNotEmpty()) "Tried: ${tried.joinToString("; ")}." else "", "How would you like to proceed?")
        .filter { it.isNotEmpty() }.joinToString("\n\n")
}

/** Puts the note back as it was before the agent: its cells deleted, the cells it changed given their old code, its text changes taken back (the web's undoAgent). */
suspend fun undoAgent(note: AgentNote, undo: AgentUndo) {
    // Each change is dropped from [undo] as soon as it is put back, so an Undo that fails part way
    // (no connection) and is tapped again carries on where it stopped instead of failing for good.
    while (undo.added.isNotEmpty()) {
        note.remove(undo.added.last())
        undo.added.removeAt(undo.added.lastIndex)
    }
    val ids = note.read().third.map { it.id }.toSet()
    while (undo.changed.isNotEmpty()) {
        val (id, code) = undo.changed.first()
        if (id in ids) note.setCode(id, code) // a cell the user has deleted since: nothing to put back
        undo.changed.removeAt(0)
    }
    while (undo.cellNotes.isNotEmpty()) {
        val e = undo.cellNotes.first()
        val side = sideOf(e.side)
        val now = note.read().third.firstOrNull { it.id == e.id }?.let { side.of(it) }
        // Only its own words go; what the user wrote there, before or since, stays.
        if (now != null && now.contains(e.wrote)) note.setCellNote(e.id, side, removeNoteText(now, e.wrote).trim())
        undo.cellNotes.removeAt(0)
    }
    while (undo.note.isNotEmpty()) {
        val e = undo.note.last()
        val now = note.read().second
        when {
            now == e.after -> note.setBody(e.before)
            e.replaced == null -> note.setBody(removeNoteText(now, e.wrote))
            e.wrote.isNotEmpty() && now.split(e.wrote).size == 2 -> note.setBody(now.replaceFirst(e.wrote, e.replaced))
            e.wrote.isEmpty() && e.replaced.isNotEmpty() && !now.contains(e.replaced) && e.before != "\u0000" -> {
                // Text it deleted: put back where it was, after the text that came before it then.
                val at = e.before.indexOf(e.replaced)
                val lead = if (at > 0) e.before.substring(maxOf(0, at - 80), at) else ""
                val k = if (lead.isNotEmpty()) now.indexOf(lead) else -1
                if (k >= 0) note.setBody(now.substring(0, k + lead.length) + e.replaced + now.substring(k + lead.length))
            }
        }
        undo.note.removeAt(undo.note.lastIndex)
    }
    for (place in undo.machines.keys.toList()) {
        val u = undo.machines.getValue(place)
        if (u.files.isNotEmpty()) (note.machines?.at(place) ?: throw FriendlyException(if (place == Machines.PHONE) "What it changed on the phone it worked on can only be undone there." else "The cloud machine can’t be reached here.")).undo(u.mark, u.files)
        undo.machines.remove(place)
    }
    // The phone's files, newest change first, so each goes back through every version to the user's own.
    while (undo.files.isNotEmpty()) {
        note.files?.putBack(undo.files.last()) ?: break
        undo.files.removeAt(undo.files.lastIndex)
    }
}

/** What the Assistant's history keeps of a finished request: what was done and what the agent said last. */
fun agentSummary(steps: List<AgentDone>): String {
    // Each line once: a cell run five times is "Ran cell 2" once, with its last time.
    val byText = LinkedHashMap<String, String>()
    steps.flatMap { it.actions }.forEach { a ->
        val key = a.text.replace(Regex(" · [\\d.]+ m?s$"), "")
        byText.remove(key)
        byText[key] = a.text
    }
    val actions = byText.values.toList()
    val last = splitSummary(steps.lastOrNull { splitSummary(it.message).second.isNotEmpty() }?.message.orEmpty()).second
    return listOfNotNull(actions.takeIf { it.isNotEmpty() }?.let { "$DONE_PREFIX${it.joinToString("; ")}." }, last.takeIf { it.isNotEmpty() })
        .joinToString("\n\n").ifEmpty { "Nothing was changed." }
}

private const val DONE_PREFIX = "Done in the note: "

/** A kept answer split into what was done in the note (its "Done in the note: …" lines, all of them) and the rest (the web's splitSummary). */
fun splitSummary(text: String): Pair<String, String> {
    val did = mutableListOf<String>()
    val rest = text.split(Regex("\n{2,}")).filter { p ->
        val t = p.trim()
        if (!t.startsWith(DONE_PREFIX.trim())) true else {
            did += t.removePrefix(DONE_PREFIX.trim()).trim().removeSuffix(".")
            false
        }
    }.joinToString("\n\n").trim()
    return did.joinToString("; ") to rest
}
