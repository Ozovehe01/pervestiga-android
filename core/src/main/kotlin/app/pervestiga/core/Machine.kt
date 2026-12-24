package app.pervestiga.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// A computer the Assistant and the user share: one lasting shell with a folder of its own for each note
// (the web's lib/ai/machine.ts). There are two, answering the same questions: the cloud's, asked over
// POST /api/machine, and the Linux inside this phone (engine PhoneMachine). The Assistant's tools
// (AgentMachine.kt) and the terminal don't know which one they are talking to.

/** Longest a question waits for more output before it is answered with what there is, in seconds. */
const val MACHINE_WAIT_S = 45.0

object MachineLimits {
    /** A command's own time limit unless it asks for longer, in seconds. */
    const val COMMAND_S = 30 * 60
    const val COMMAND_MAX_S = 24 * 3600
    /** A command the user gave in the terminal: they decide when it has gone on too long. */
    const val TERMINAL_S = 24 * 3600
}

/** The size of the terminal a command runs in. */
data class Tty(val columns: Int, val lines: Int, /** It is drawn on a light ground, for a program that asks. */ val light: Boolean = false)

/** How a command ended. [why]: "" by itself, "stopped", "limit" (out of time), "output" (it printed too much), or words. */
@Serializable
data class JobEnd(val exit: Int? = null, val why: String = "", val seconds: Double = 0.0)

@Serializable
data class MachineFileChange(val path: String, val kind: String)

/** A command's state: the output from where it was read to ([at]), and how it ended once it has. */
@Serializable
data class ShellOutput(
    val job: String,
    val text: String = "",
    val at: Long = 0,
    val done: JobEnd? = null,
    val cwd: String = "",
    /** Jobs still going, this one included. */
    val running: List<String> = emptyList(),
    /** Once it is over: every file changed since the mark it was given. */
    val files: List<MachineFileChange>? = null,
    /** The terminal it runs in, as large as it is now. */
    val columns: Int? = null,
    val lines: Int? = null,
)

/** One command in the terminal, the user's or the agent's: the end of what it printed, and how it ended. */
@Serializable
data class TerminalJob(val job: String, val command: String, val text: String = "", val cut: Boolean = false, val done: JobEnd? = null,
    /** All it has printed, in bytes; and its terminal, when it runs in one. */
    val size: Long = 0, val columns: Int? = null, val lines: Int? = null, val tab: Int = 1,
)

/** Another of the note's terminals, and the folder it is in. */
@Serializable
data class TerminalTab(val tab: Int, val cwd: String = "")

/** The terminal as it stands. [tabs]: the ones open beside the first, whose folder is [cwd]. [asleep]: the machine isn't running, and wakes with the first command. */
@Serializable
data class TerminalNow(val jobs: List<TerminalJob> = emptyList(), val cwd: String = "", val asleep: Boolean = false, val tabs: List<TerminalTab> = emptyList())

@Serializable
data class MachineText(val text: String, val lines: Int, val path: String)
@Serializable
data class MachineWrote(val path: String, val made: Boolean, val before: String = "", val after: String = "", val lines: Int = 0)
@Serializable
data class MachineEdited(val path: String, val count: Int, val line: Int, val before: String = "", val after: String = "")

/** What Tab offers for a line: the word it is about, and each way it could go on. */
@Serializable
data class Completion(val word: String = "", val options: List<String> = emptyList())

/**
 * The machine, for one note. `tab`: which of its terminals, each a shell with a folder and variables of its own; the
 * first, when none is said, is the Assistant's too. Every question throws with words for whoever asked when it can't be done.
 */
interface Machine {
    /** Starts a command; its first output within [wait] seconds. [limit]: its own time limit in seconds. [mark]: say what changed since. [tty]: in a terminal, for a person to type in ([type]). [gpuOk]: from the Assistant, whether the user agreed to a GPU. */
    suspend fun run(command: String, wait: Double, limit: Int? = null, mark: String? = null, tty: Tty? = null, tab: Int = 1, gpuOk: Boolean? = null): ShellOutput
    /** Keys typed to a command that runs in a terminal, as a keyboard sends them (Enter is \r, Ctrl+C is \u0003). */
    suspend fun type(job: String, text: String)
    /** More of a job's output, from [at]. */
    suspend fun poll(job: String, at: Long, wait: Double, mark: String? = null): ShellOutput
    suspend fun stop(job: String): ShellOutput
    /** Looking never starts the machine or keeps it awake. */
    suspend fun jobs(): TerminalNow
    /** What Tab offers for a line being typed. Nothing runs or starts for it. */
    suspend fun complete(line: String, tab: Int = 1): Completion = Completion()
    /** What ended there isn't shown again; closed ([close]), what runs in it ends too, and it is as new. */
    suspend fun clear(tab: Int = 1, close: Boolean = false) {}
    suspend fun read(path: String, line: Int? = null): MachineText
    suspend fun write(path: String, text: String): MachineWrote
    suspend fun edit(path: String, find: String, replace: String, all: Boolean = false): MachineEdited
    /** Keeps every file as it is now; [undo] puts [only] these back as they were then. */
    suspend fun mark(label: String): String
    suspend fun undo(mark: String, only: List<String>)
    /** The path in the note's folder, as its changes are listed, of a file named as this machine names it; null: it is outside, and [undo] doesn't reach it. */
    fun inside(path: String): String? = IN_WORK.find(path)?.groupValues?.get(1)
    /** Its terminals answer by themselves what a program asks of one (where the cursor is, what it can do). */
    val answers: Boolean get() = false
    /** A cell has run: what it wrote is read again before the next command. */
    fun cellRan() {}
}

private val IN_WORK = Regex("^(?:/lab/work/[^/]+|/work)/(.+)$")

/** The cloud's machine for [note], over the app's own way of calling the server ([post]: the question in, the answer out). */
class CloudMachine(private val note: String, private val post: suspend (JsonObject) -> JsonElement) : Machine {
    @Volatile private var fresh = false

    private suspend fun <T> ask(op: String, answer: KSerializer<T>, body: JsonObjectBuilder.() -> Unit = {}): T {
        val again = fresh
        fresh = false
        try {
            return json.decodeFromJsonElement(answer, post(buildJsonObject { put("note", note); put("op", op); body(); if (again) put("fresh", true) }))
        } catch (e: Exception) {
            if (again) fresh = true
            throw e
        }
    }

    override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?) = ask("run", ShellOutput.serializer()) {
        put("command", command); put("wait", wait); limit?.let { put("limit", it) }; mark?.let { put("mark", it) }
        tty?.let { put("tty", buildJsonObject { put("columns", it.columns); put("lines", it.lines); if (it.light) put("light", true) }) }
        if (tab != 1) put("tab", tab)
        gpuOk?.let { put("gpuOk", it) }
    }.also(::elsewhere)
    override suspend fun type(job: String, text: String) { ask("type", JsonObject.serializer()) { put("job", job); put("text", text) } }
    override suspend fun poll(job: String, at: Long, wait: Double, mark: String?) = ask("poll", ShellOutput.serializer()) { put("job", job); put("at", at); put("wait", wait); mark?.let { put("mark", it) } }.also(::elsewhere)
    override suspend fun stop(job: String) = ask("stop", ShellOutput.serializer()) { put("job", job) }.also(::elsewhere)
    override suspend fun jobs() = ask("jobs", TerminalNow.serializer())
    override suspend fun complete(line: String, tab: Int) = ask("complete", Completion.serializer()) { put("line", line); if (tab != 1) put("tab", tab) }
    override suspend fun clear(tab: Int, close: Boolean) { ask("clear", JsonObject.serializer()) { put("tab", tab); put("close", close) } }
    override suspend fun read(path: String, line: Int?) = ask("read", MachineText.serializer()) { put("path", path); line?.let { put("line", it) } }
    override suspend fun write(path: String, text: String) = ask("write", MachineWrote.serializer()) { put("path", path); put("text", text) }
    override suspend fun edit(path: String, find: String, replace: String, all: Boolean) = ask("edit", MachineEdited.serializer()) { put("path", path); put("find", find); put("replace", replace); if (all) put("all", true) }
    override suspend fun mark(label: String) = ask("mark", Marked.serializer()) { put("label", label) }.mark
    override suspend fun undo(mark: String, only: List<String>) { ask("undo", JsonObject.serializer()) { put("mark", mark); put("only", kotlinx.serialization.json.JsonArray(only.map(::JsonPrimitive))) } }
    override fun cellRan() { fresh = true }
    /** What another machine of theirs wrote (its jobs are named 3@gpu) is read again too. */
    private fun elsewhere(r: ShellOutput) { if (r.done != null && "@" in r.job) fresh = true }

    @Serializable private data class Marked(val mark: String)
    private companion object { val json = Json { ignoreUnknownKeys = true } }
}

// ------------------------------------------------------------------ what is said of its output

// CSI and OSC sequences, and the other control characters a terminal acts on rather than shows.
private val ESCAPES = Regex("\u001b\\[[0-?]*[ -/]*[@-~]|\u001b\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|\u001b[@-Z\\\\\\-_()][0-9A-Za-z]?|[\u0000-\u0008\u000b\u000c\u000e-\u001a\u001c-\u001f\u007f]")

/** A folder as the terminal shows it: the note's own is ~. */
fun shortFolder(cwd: String): String = cwd.replace(Regex("^/lab/work/[^/]+"), "~").let { if (it == "/work" || it.startsWith("/work/")) "~" + it.removePrefix("/work") else it }

/** Output as a person reads it: no colour codes, and a progress bar redrawn on one line shown as it ended. */
fun plainOutput(raw: String): String = raw.replace("\r\n", "\n").replace(ESCAPES, "").split("\n")
    .joinToString("\n") { l -> if ('\r' in l) l.split("\r").lastOrNull { it.isNotEmpty() }.orEmpty() else l }

/** Long output, cut in the middle: how it started and how it ended are what matter. */
fun middleCut(text: String, max: Int): String {
    if (text.length <= max) return text
    val head = (max * 0.35).toInt()
    val tail = max - head - 60
    val from = text.lastIndexOf("\n", head).let { if (it > head / 2.0) it else head }
    val at = text.indexOf("\n", text.length - tail)
    val to = if (at > 0 && at < text.length - tail / 2.0) at + 1 else text.length - tail
    return "${text.take(from)}\n… ${text.substring(from, to).split("\n").size} lines not shown …\n${text.substring(to)}"
}
