package app.pervestiga.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

// The agent at a computer (Machine.kt): how its shell and file calls are made and shown (the web's
// lib/ai/agent-machine.ts, which also holds the tools and what the agent is told of them).

/** The computers the Assistant may use in this note. With [phone], it works on the phone and in the cloud; without, in the cloud only. */
class Machines(val cloud: Machine?, val phone: PhoneShell?) {
    val any get() = cloud != null || phone != null
    fun at(place: String): Machine? = if (place == PHONE) phone else cloud
    companion object { const val PHONE = "phone"; const val CLOUD = "cloud" }
}

/** The phone's own machine: also where a path leads, since the connected folders are in it under their own names. */
interface PhoneShell : Machine {
    /** The path on the phone ("Thesis/a.csv") a path in the shell means; null when it's the machine's own file. */
    suspend fun onPhone(path: String): String?
    /** Files in the connected folders the commands changed since last asked, in order; asking takes them. */
    fun changedOnPhone(): List<PhoneChange>
}

/**
 * The user's own computer, where the note is a folder: its cells run there too, and what a run changes in the
 * folder is taken back by Undo as a command's changes are.
 */
interface OwnComputer : PhoneShell {
    override suspend fun onPhone(path: String): String? = null
    override fun changedOnPhone(): List<PhoneChange> = emptyList()
    /** Lets a cell [run]: every file that is changed since [mark], and was by it. */
    suspend fun during(mark: String?, run: suspend () -> Unit): List<MachineFileChange>
}

/** Runs a cell on the user's own computer, its changes kept for Undo as a command's are; false when it isn't one. */
internal suspend fun runOnComputer(all: Machines?, undo: AgentUndo, run: suspend () -> Unit): Boolean {
    val m = all?.phone as? OwnComputer ?: return false
    val keep = Keeping(undo, Machines.PHONE, m)
    keep.newly(m.during(keep.first(), run))
    return true
}

/** What a request changed on a machine: its files as kept before the first change, and the ones changed since. */
@Serializable
data class KeptMachine(val mark: String, val files: List<String> = emptyList())

/** The command running now, and the end of what it has printed. */
data class LiveCommand(val command: String, val output: String)

val SHELL_TOOLS = setOf("shell", "shell_more", "shell_type", "shell_stop")
private val FILE_TOOLS = setOf("read_file", "write_file", "edit_file")

private const val FOREGROUND_S = 240
private const val BACKGROUND_S = 4.0
/** How long the first answer is waited for: short, since until the command has its number it can't be stopped. */
private const val FIRST_S = 3.0
private const val RESULT_CHARS = 9_000
private const val SHOWN_CHARS = 5_900
/** The most output held while a command runs; the middle of more than this is dropped. */
private const val HELD_CHARS = 400_000
private const val LIVE_CHARS = 3_000

private fun jsRound(x: Double) = Math.floor(x + 0.5).toLong()
internal fun timeText(s: Double): String = if (s < 60) "${if (s < 10) java.math.BigDecimal(s).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString() else jsRound(s)} s" else "${(s / 60).toInt()} min ${jsRound(s % 60)} s"

internal fun firstLine(s: String, max: Int = 70): String {
    val l = s.trim().substringBefore('\n').trim()
    return if (l.length > max) l.take(max - 1) + "…" else l + if ('\n' in s.trim()) " …" else ""
}

/** The name at the end of a path. */
internal fun fileName(p: String) = p.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifEmpty { p }

/** Jobs the agent left running, by machine: what was asked, and how far their output was read. */
private class Left(val command: String, val about: String, val at: Long, val screen: Screen? = null)
private val left = java.util.WeakHashMap<Machine, MutableMap<String, Left>>()
private fun jobsOf(m: Machine) = synchronized(left) { left.getOrPut(m) { java.util.concurrent.ConcurrentHashMap() } }

private class Told(val last: ShellOutput, val output: String)

/** One request's changes on the machine at [place], for Undo. */
private class Keeping(val undo: AgentUndo, val place: String, val m: Machine) {
    val mark get() = undo.machines[place]?.mark

    /** The files as they are before the request's first change. Without it the work goes on. */
    suspend fun first(): String? {
        if (mark == null) try {
            undo.machines[place] = KeptMachine(m.mark("before the Assistant's request"))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { currentCoroutineContext().ensureActive() }
        return mark
    }

    /** The files changed for the first time in this request, now remembered. */
    fun newly(files: List<MachineFileChange>?): List<MachineFileChange> {
        val u = undo.machines[place] ?: return emptyList()
        val fresh = files.orEmpty().filter { it.path !in u.files }
        if (fresh.isNotEmpty()) undo.machines[place] = u.copy(files = (u.files + fresh.map { it.path }).take(400))
        return fresh
    }

    fun wrote(path: String) {
        val inside = m.inside(path) ?: return
        val u = undo.machines[place] ?: return
        if (inside !in u.files && u.files.size < 400) undo.machines[place] = u.copy(files = u.files + inside)
    }
}

/** Reads a command's output to its end, or for as long as it is waited for; Stop stops the command too. */
private suspend fun follow(m: Machine, first: ShellOutput, command: String, seconds: Int, mark: String?, onLive: ((LiveCommand) -> Unit)?): Told {
    val until = System.nanoTime() + seconds * 1_000_000_000L
    fun left() = (until - System.nanoTime()) / 1e9
    var last = first
    var raw = first.text
    fun show() = onLive?.invoke(LiveCommand(command, plainOutput(raw.takeLast(LIVE_CHARS * 3)).takeLast(LIVE_CHARS)))
    try {
        show()
        while (last.done == null && left() > 0) {
            currentCoroutineContext().ensureActive()
            last = m.poll(first.job, last.at, left().coerceIn(1.0, 20.0), mark)
            if (last.text.isEmpty()) continue
            raw += last.text
            if (raw.length > HELD_CHARS) raw = "${raw.take(HELD_CHARS / 4)}\n… output not kept …\n${raw.takeLast(HELD_CHARS / 2)}"
            show()
        }
    } catch (e: CancellationException) {
        withContext(NonCancellable) { runCatching { m.stop(first.job) } }
        throw e
    }
    return Told(last, plainOutput(raw).trimEnd())
}

private fun lastLine(output: String) = output.split("\n").lastOrNull { it.isNotBlank() }?.trim()?.let { ": ${firstLine(it, 80)}" }.orEmpty()

/** The keys by name, as a keyboard gives them; f1 to f12 besides. */
private val KEYS = mapOf("enter" to "Enter", "tab" to "Tab", "esc" to "Escape", "backspace" to "Backspace", "delete" to "Delete", "insert" to "Insert", "up" to "ArrowUp", "down" to "ArrowDown", "right" to "ArrowRight", "left" to "ArrowLeft", "home" to "Home", "end" to "End", "pageup" to "PageUp", "pagedown" to "PageDown", "space" to " ")
private val OTHER_NAMES = mapOf("return" to "enter", "escape" to "esc", "del" to "delete", "ins" to "insert", "pgup" to "pageup", "pgdn" to "pagedown")
private val HELD_KEYS = Regex("(?is)^((?:(?:ctrl|control|c|shift|alt|option|meta)[-+ ])*)(.+)$")
private val F_KEY = Regex("f(?:[1-9]|1[0-2])")
/** How far one scroll goes, in lines. */
private const val SCROLL = 10
private val SCROLLS = Regex("(?i)^scroll[-_ ]?(up|down)$")
private val CLICKS = Regex("(?is)^click:\\s*(.+)$")
/** The keys as a terminal sends them; [app]: the program asked for the arrows in their other form. [screen]: what it shows, to scroll and click in. */
fun typed(text: String, keys: List<String> = emptyList(), app: Boolean = false, screen: Screen? = null): String = text.replace("\r\n", "\n").replace('\n', '\r') + keys.joinToString("") { k ->
    SCROLLS.find(k.trim())?.let { m ->
        val way = m.groupValues[1].lowercase()
        return@joinToString screen?.wheel(if (way == "up") -SCROLL else SCROLL) ?: keyBytes(KeyPress(if (way == "up") "PageUp" else "PageDown"))!!
    }
    CLICKS.find(k.trim())?.let { m ->
        val words = m.groupValues[1]
        val (row, column) = screen?.find(words) ?: throw FriendlyException("“$words” isn’t on its screen. Copy the words exactly as they show there.")
        return@joinToString screen.click(row, column) ?: throw FriendlyException("This program doesn’t take clicks. Use the keys.")
    }
    val (first, last) = HELD_KEYS.find(k.trim().ifEmpty { k })?.destructured ?: throw FriendlyException("There is no key “$k”. What is to be typed goes in text.")
    val held = first.lowercase().split('-', '+', ' ')
    val ctrl = held.any { it.startsWith("c") }
    val shift = "shift" in held
    val name = last.lowercase()
    val key = if (last.codePointCount(0, last.length) == 1) last else KEYS[OTHER_NAMES[name] ?: name] ?: name.takeIf(F_KEY::matches)?.uppercase()
    key?.let { keyBytes(KeyPress(it, ctrl, held.any { h -> h == "alt" || h == "option" || h == "meta" }, shift), app) ?: if (ctrl) null else if (shift) it.uppercase() else it }
        ?: throw FriendlyException("There is no key “$k”. What is to be typed goes in text.")
}

/** The terminal a program the agent types to is given. */
private val AGENT_TTY = Tty(100, 30)
/** Once it has drawn nothing for this long, it is waiting for someone. */
private const val SETTLED_S = 1.5

/** Reads a program's screen until it ends or waits to be typed to. */
private suspend fun watch(m: Machine, first: ShellOutput, command: String, screen: Screen, mark: String?, onLive: ((LiveCommand) -> Unit)?): ShellOutput {
    val until = System.nanoTime() + 60_000_000_000L
    var last = first
    suspend fun take() {
        // The user's own terminal shows it too, and may have made it another size.
        val (columns, lines) = last.columns to last.lines
        if (columns != null && lines != null) screen.resize(columns, lines)
        screen.feed(last.text)
        onLive?.invoke(LiveCommand(command, screen.text().takeLast(LIVE_CHARS)))
        if (m.answers) screen.replies = ""
        if (screen.replies.isEmpty() || last.done != null) return
        try { m.type(first.job, screen.replies) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        screen.replies = ""
    }
    take()
    while (last.done == null && System.nanoTime() < until) {
        currentCoroutineContext().ensureActive()
        last = m.poll(first.job, last.at, SETTLED_S, mark)
        if (last.text.isEmpty() && last.done == null) break
        take()
    }
    return last
}

/** What a person at the screen sees that its words alone don't say. */
private fun beside(screen: Screen): String {
    val said = mutableListOf<String>()
    val bright = screen.highlighted.distinct().take(6).map { "\"${headCut(it, 90)}\"" }
    if (bright.isNotEmpty()) said += "Highlighted: ${bright.joinToString(", ")}"
    if (screen.whole && screen.cursorShown) said += "Cursor: line ${screen.cursorRow + 1}, column ${screen.cursorColumn + 1}"
    screen.asked?.let { said += "It asks to open $it. You can't: the user has the button for it in Terminal, so finish and tell them." }
    screen.copied?.let { said += "It copied: ${headCut(it, 500)}" }
    screen.copied = null
    return if (said.isEmpty()) "" else "\n" + said.joinToString("\n")
}

/** A command's outcome: for the agent in full, for the user as one line that opens to the terminal. */
private fun told(job: String, command: String, about: String, last: ShellOutput, output: String, fresh: List<MachineFileChange>, background: Boolean, open: Screen? = null): Pair<String, AgentAction> {
    val d = last.done
    val ok = d?.exit == 0
    val how = when {
        d == null && open != null -> "Open in a terminal as job $job. Its screen is below. Type to it with shell_type; shell_stop ends it.${beside(open)}"
        d == null -> "${if (background) "Running in the background" else "Still running"} as job $job. Its output so far is below; call shell_more with job $job for the rest, or shell_stop."
        d.why == "stopped" -> "Stopped after ${timeText(d.seconds)}."
        d.why == "restarted" -> "Ended: the machine restarted. Files are kept; run it again if it is still needed."
        d.why == "limit" -> "Ended at its time limit, after ${timeText(d.seconds)}. Give minutes for longer work, or run it with background."
        d.why == "output" -> "Ended: it printed more than 50 MB. Send its output to a file."
        d.why.isNotEmpty() -> "Ended: ${d.why}"
        else -> "Exit code ${d.exit} after ${timeText(d.seconds)}."
    }
    val files = if (fresh.isEmpty()) "" else "\nFiles: ${fresh.take(20).joinToString(", ") { "${it.kind} ${it.path}" }}${if (fresh.size > 20) " and ${fresh.size - 20} more" else ""}"
    val others = last.running.filter { it != job }
    val result = "$how\nFolder: ${last.cwd}$files${if (others.isEmpty()) "" else "\nAlso running: job ${others.joinToString(", ")}"}\n${if (output.isEmpty()) "It printed nothing." else "Output:\n${middleCut(output, RESULT_CHARS - 1_500)}"}"
    val end = when {
        d == null -> "running"
        ok -> timeText(d.seconds)
        d.why == "stopped" -> "stopped"
        d.why == "limit" -> "timed out"
        else -> "failed${lastLine(output)}"
    }
    val changed = if (fresh.isEmpty()) "" else " · ${fresh.size} file${if (fresh.size == 1) "" else "s"} changed"
    return headCut(result, RESULT_CHARS) to AgentAction(
        headCut("${about.ifEmpty { firstLine(command) }} · $end$changed", 300), if (d == null) "plain" else if (ok) "ok" else "fail",
        detail = ActionDetail("terminal", middleCut(output, SHOWN_CHARS), command = headCut(command, SHOWN_CHARS), exit = d?.exit, cwd = headCut(last.cwd, 1_000)),
    )
}

/** Makes one call on the machine at [place]: what goes back to the agent, and the line the user reads. Throws with words when it can't. */
internal suspend fun machineCall(call: AgentCall, m: Machine, place: String, undo: AgentUndo, onLive: ((LiveCommand) -> Unit)? = null, gpuOk: Boolean = false): Pair<String, AgentAction> {
    val keep = Keeping(undo, place, m)
    val jobs = jobsOf(m)
    /** What the command changed: in the note's folder, and in the phone's connected ones (undone by their kept originals). */
    fun changed(files: List<MachineFileChange>?): List<MachineFileChange> {
        val phone = (m as? PhoneShell)?.changedOnPhone().orEmpty()
        undo.files += phone
        return keep.newly(files) + phone.groupBy { it.path }.map { (path, all) -> MachineFileChange(path, if (all.last().gone) "deleted" else if (all.first().original == null) "added" else "changed") }
    }
    val command = call.command.orEmpty()
    val job = call.job.orEmpty()
    when (call.tool) {
        "shell" -> {
            val mark = keep.first()
            val background = call.background == true
            if (call.interactive == true) {
                (m as? PhoneShell)?.changedOnPhone()
                val screen = Screen(AGENT_TTY.columns, AGENT_TTY.lines)
                val first = m.run(command, 1.0, MachineLimits.COMMAND_MAX_S, mark, AGENT_TTY, gpuOk = gpuOk)
                val last = watch(m, first, command, screen, mark, onLive)
                if (last.done == null) jobs[first.job] = Left(command, call.about.orEmpty(), last.at, screen)
                return told(first.job, command, call.about.orEmpty(), last, screen.text().trimEnd(), changed(last.files), background = false, open = screen)
            }
            (m as? PhoneShell)?.changedOnPhone() // the user's own commands', not this request's
            val first = m.run(command, if (background) BACKGROUND_S else FIRST_S, call.minutes?.let { Math.ceil(it * 60).toInt() } ?: if (background) MachineLimits.COMMAND_MAX_S else null, mark, gpuOk = gpuOk)
            val t = follow(m, first, command, if (background) 0 else FOREGROUND_S, mark, onLive)
            if (t.last.done == null) jobs[first.job] = Left(command, call.about.orEmpty(), t.last.at)
            return told(first.job, command, call.about.orEmpty(), t.last, t.output, changed(t.last.files), background)
        }
        "shell_more", "shell_type", "shell_stop" -> {
            val stop = call.tool == "shell_stop"
            val known = jobs[job] ?: Left("job $job", "", 0)
            if (call.tool == "shell_type" || known.screen != null) {
                val screen = known.screen ?: Screen(AGENT_TTY.columns, AGENT_TTY.lines)
                if (stop) m.stop(job)
                if (call.tool == "shell_type") typed(call.text.orEmpty(), call.keys.orEmpty(), screen.appKeys, screen).takeIf { it.isNotEmpty() }?.let { m.type(job, it) }
                val last = watch(m, m.poll(job, known.at, if (call.tool == "shell_more") 20.0 else 1.0, keep.mark), known.command, screen, keep.mark, onLive)
                if (last.done != null) jobs.remove(job) else jobs[job] = Left(known.command, known.about, last.at, screen)
                return told(job, known.command, known.about, last, screen.text().trimEnd(), changed(last.files), background = false, open = screen)
            }
            if (stop) m.stop(job)
            val first = m.poll(job, known.at, if (stop) 0.0 else 20.0, keep.mark)
            val t = follow(m, first, known.command, if (stop) 5 else FOREGROUND_S, keep.mark, onLive)
            if (t.last.done != null) jobs.remove(job) else jobs[job] = Left(known.command, known.about, t.last.at)
            return told(job, known.command, known.about, t.last, t.output, changed(t.last.files), false)
        }
        "read_file" -> {
            val r = m.read(call.path.orEmpty(), call.line)
            return headCut("${r.path} (${r.lines} lines):\n${r.text}", RESULT_CHARS + 1_000) to
                AgentAction("Read ${fileName(r.path)}${call.line?.let { " from line $it" }.orEmpty()}", "plain", detail = ActionDetail("output", headCut(r.text, SHOWN_CHARS)))
        }
    }
    keep.first()
    if (call.tool == "write_file") {
        val w = m.write(call.path.orEmpty(), call.text.orEmpty())
        keep.wrote(w.path)
        return "${if (w.made) "Created" else "Replaced"} ${w.path} (${w.lines} lines)." to
            AgentAction("${if (w.made) "Created" else "Replaced"} ${fileName(w.path)} · ${w.lines} line${if (w.lines == 1) "" else "s"}", "plain", detail = ActionDetail("diff", headCut(w.after, SHOWN_CHARS), before = headCut(w.before, SHOWN_CHARS)))
    }
    val e = m.edit(call.path.orEmpty(), call.find.orEmpty(), call.replace.orEmpty(), call.all == true)
    keep.wrote(e.path)
    return "Changed ${e.path} at line ${e.line}${if (e.count > 1) ", and in ${e.count - 1} more place${if (e.count == 2) "" else "s"}" else ""}." to
        AgentAction("Edited ${fileName(e.path)} · line ${e.line}", "plain", detail = ActionDetail("diff", headCut(e.after, SHOWN_CHARS), before = headCut(e.before, SHOWN_CHARS)))
}

/** save_to_github: the button, for the user to tap. */
internal fun askToSave(call: AgentCall): Pair<String, AgentAction> {
    val folder = call.folder.orEmpty().trim()
    val repo = repoName(call.repo.orEmpty()) ?: repoSlug(call.repo.orEmpty())
    return "Asked the user to save ${folder.ifEmpty { "the note's folder" }} to GitHub as $repo. Nothing is sent until they tap Save to GitHub: finish now, and don't say it was saved." to
        AgentAction("Ready to save to GitHub · $repo", "plain", detail = ActionDetail("github", folder, repo = repo, title = call.message.orEmpty().trim().ifEmpty { "Saved from Pervestiga" }, where = call.where.orEmpty()))
}

/** `gpu …` and `on test1 …` are asked of the cloud, which has those machines (the web's elsewhere). */
private val OTHER_MACHINE = Regex("^\\s*(gpu|on[ \\t]+[a-z][a-z0-9]{0,9})(\\s|$)")

/** A job's number says where it runs: the phone's start with a p. */
fun placeOfJob(job: String) = if (job.startsWith("p")) Machines.PHONE else Machines.CLOUD

/**
 * A shell or file call, made where it belongs; null when it isn't one for a machine (the phone's own file
 * tools make it). /lab is the cloud's; a connected folder is the phone's by whatever path it is named.
 */
internal suspend fun callOnMachine(call: AgentCall, note: AgentNote, undo: AgentUndo, onLive: ((LiveCommand) -> Unit)?, gpuOk: Boolean = false): Pair<String, AgentAction>? {
    val all = note.machines ?: return null
    if ((call.tool in SHELL_TOOLS || call.tool in FILE_TOOLS) && !note.allows(call)) return notAllowed(call)
    if (call.tool == "save_to_github") return askToSave(call)
    if (call.tool in SHELL_TOOLS) {
        val place = if (call.tool != "shell") placeOfJob(call.job.orEmpty()) else if (all.cloud == null || (all.phone != null && call.where != Machines.CLOUD && !OTHER_MACHINE.containsMatchIn(call.command.orEmpty()))) Machines.PHONE else Machines.CLOUD
        val m = all.at(place) ?: throw FriendlyException(if (place == Machines.PHONE) "This phone’s own machine isn’t used in this note." else "The cloud machine isn’t used in this note.")
        return machineCall(call, m, place, undo, onLive, gpuOk)
    }
    if (call.tool !in FILE_TOOLS) return null
    val path = call.path.orEmpty().trim()
    if (all.cloud != null && (path == "/lab" || path.startsWith("/lab/") || (all.phone == null && (note.files == null || path.startsWith("/"))))) return machineCall(call, all.cloud, Machines.CLOUD, undo, onLive)
    val phone = all.phone ?: return null
    val there = phone.onPhone(path) ?: return machineCall(call, phone, Machines.PHONE, undo, onLive)
    return phoneCall(call.copy(path = there), note.files, undo)
}
