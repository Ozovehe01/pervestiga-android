package app.pervestiga.engine

import app.pervestiga.core.ChangeKind
import app.pervestiga.core.Completion
import app.pervestiga.core.FileChange
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.HomeFolder
import app.pervestiga.core.JobEnd
import app.pervestiga.core.MachineEdited
import app.pervestiga.core.MachineFileChange
import app.pervestiga.core.MachineLimits
import app.pervestiga.core.MachineText
import app.pervestiga.core.MachineWrote
import app.pervestiga.core.PhoneChange
import app.pervestiga.core.PhoneShell
import app.pervestiga.core.ShellOutput
import app.pervestiga.core.TerminalAnswers
import app.pervestiga.core.TerminalJob
import app.pervestiga.core.TerminalNow
import app.pervestiga.core.TerminalTab
import app.pervestiga.core.Tty
import app.pervestiga.core.Workspace
import app.pervestiga.core.leftOut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One of the user's connected folders, as the phone's machine works with it. */
class PhoneHome(
    /** Its name in every path: "Thesis" is /work/Thesis. */
    val name: String,
    val canEdit: Boolean,
    /** Its working copy, shared by every note. */
    val workspace: Workspace,
    val folder: HomeFolder,
    /** Whether it is quick to bring in whole; a large one is, once a command names it. */
    val small: () -> Boolean,
)

/** How a cell's run ended: [error] is its traceback, or what went wrong; null when it came to its end. */
class CellEnd(val error: String?, val timedOut: Boolean, val elapsedMs: Long)

/** The phone's own files: where they are ([at]), and whether the user has opened them to the app now. */
class PhoneFilesHere(
    val at: File,
    val open: () -> Boolean,
    /**
     * Has Android ask the user, and waits for the answer ([asking] is called as it asks): always when what comes next
     * needs them, otherwise once, ever, when they first use the terminal.
     */
    val ask: suspend (needed: Boolean, asking: () -> Unit) -> Unit = { _, _ -> },
)

/**
 * The phone's own machine for one note (core Machine.kt), answering as the cloud's does (the web's
 * pv_machine.py): lasting shells in the Linux inside the app, one for each of its terminals (the first is
 * the Assistant's too). The note's folder is /work, its home folder (sign-ins, settings) is its own, and each
 * folder the user connected is in it under its own name, as a working copy: what is new in the user's
 * folder is there before a command runs, and what the command changed is saved to it afterwards, each
 * original kept first. Something changed on both sides is never written over; it is said.
 */
class PhoneMachine(
    private val box: LinuxBox,
    /** The note's own part: work/ (its workspace), jobs/, shell.json, and shell-2.json … for its other terminals. */
    private val dir: File,
    private val scope: CoroutineScope,
    /** The connected folders now; every change made in one is given to [onChange]. */
    private val folders: suspend (onChange: (PhoneChange) -> Unit) -> List<PhoneHome>,
    /** Held while a command runs, so the phone doesn't stop the app under it. */
    private val awake: (Boolean) -> Unit = {},
    /** Opens a page or a file on the phone ([PhoneBridge]); null when nothing does. */
    private val phone: PhoneOpens? = null,
    /** The phone's own files, seen in /sdcard once the user has opened them; null where there are none. */
    private val phoneFiles: PhoneFilesHere? = null,
    /** Brings the note and its folder (/work) in step: before a command, every little while as it runs, and after it. */
    private val note: suspend () -> Unit = {},
) : PhoneShell {
    @Serializable
    private data class Shell(val cwd: String = LinuxBox.WORK, val env: String = "", /** The user has been in it. */ val used: Boolean = false)
    @Serializable
    private data class Past(val jobs: List<TerminalJob> = emptyList())

    private class Task(val id: String, val command: String, val out: File, /** As large as it is now. */ @Volatile var tty: Tty?, val tab: Int, /** Typed by the user, not run by the Assistant. */ val own: Boolean) {
        /** What is typed to it; a command without a terminal reads nothing. */
        val keys = if (tty == null) null else Channel<String>(Channel.UNLIMITED)
        @Volatile var end: JobEnd? = null
        @Volatile var stopped = false
        /** Put away: it isn't shown again. */
        @Volatile var gone = false
        @Volatile var why = ""
        lateinit var work: Job
        var size = 0L
    }

    /** What is about to be done names the phone's files, or the user is at the terminal: Android asks for them if it hasn't. */
    private suspend fun openFor(named: String, atTerminal: Boolean = false, say: (String) -> Unit = {}) {
        val files = phoneFiles ?: return
        if (!files.open()) {
            box.phoneFiles(false)
            val needed = PHONE_PATH.containsMatchIn(named)
            if (needed || atTerminal) files.ask(needed) { say("Allow file access on the Android screen. This continues automatically.\n") }
        }
        box.phoneFiles(files.open())
    }
    private fun more(): Map<String, File> = phoneFiles?.let { mapOf(LinuxBox.PHONE to it.at) }.orEmpty()
    private val work = Workspace(File(dir, "work"))
    private suspend fun inStep() { try { note() } catch (e: CancellationException) { throw e } catch (_: Exception) {} }
    private val own = File(dir, "home")
    private val jobsDir = File(dir, "jobs").apply { deleteRecursively(); mkdirs() } // their programs ended with the app
    private val pastFile = File(dir, "terminal.json")
    @Volatile private var past = runCatching { json.decodeFromString(Past.serializer(), pastFile.readText()).jobs }.getOrDefault(emptyList())
    private val shells = java.util.concurrent.ConcurrentHashMap<Int, Shell>()
    private fun shellFile(tab: Int) = File(dir, if (tab == 1) "shell.json" else "shell-$tab.json")
    private fun shell(tab: Int = 1): Shell = shells.getOrPut(tab) { runCatching { json.decodeFromString(Shell.serializer(), shellFile(tab).readText()) }.getOrDefault(Shell()) }
    /** The terminals beside the first. */
    private fun others(): List<Int> = dir.list().orEmpty().mapNotNull { Regex("shell-(\\d+)\\.json").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }.sorted()
    private val tasks = java.util.concurrent.ConcurrentSkipListMap<Int, Task>()
    private var last = past.mapNotNull { it.job.removePrefix("p").toIntOrNull() }.maxOrNull() ?: 0

    /** The large folders a command has named: brought up to date before each command from then on. */
    private val opened = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val sync = Mutex()
    private val changed = mutableListOf<PhoneChange>()
    private fun took(c: PhoneChange) { synchronized(changed) { changed += c } }
    override fun changedOnPhone(): List<PhoneChange> = synchronized(changed) { changed.toList().also { changed.clear() } }

    private suspend fun homes() = folders(::took).filter { ':' !in it.name }

    /**
     * Until a command has left the shell somewhere, it is in the user's folder when they connected one. The user's
     * own terminal opens in the phone's files, as a computer's does in theirs, unless something was made for them
     * in the note's folder. The Assistant, working by itself, stays in the note's folder: what it makes along the way isn't left among theirs.
     */
    private suspend fun settle(tab: Int = 1, own: Boolean = false) {
        val homes = homes()
        if (!shellFile(tab).exists()) shells[tab] = Shell(homes.singleOrNull()?.let { "${LinuxBox.WORK}/${it.name}" } ?: LinuxBox.WORK)
        if (own) shells[tab] = start(shell(tab), homes)
    }
    private fun start(s: Shell, homes: List<PhoneHome>): Shell {
        val bare = work.files.list().orEmpty().all { n -> homes.any { it.name == n } }
        return if (!s.used && s.cwd == LinuxBox.WORK && bare && phoneFiles?.open() == true) s.copy(cwd = PHONE_FILES) else s
    }

    // ------------------------------------------------------------------ jobs

    override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?): ShellOutput {
        if (command.isBlank()) throw FriendlyException("Give a command to run.")
        if (!box.available) throw FriendlyException("This phone can’t run Linux programs.")
        val t = synchronized(tasks) { val n = ++last; Task("p$n", command, File(jobsDir, "$n"), tty, tab, own = tty != null && gpuOk == null).also { it.out.createNewFile(); tasks[n] = it } }
        forget()
        // It is one of the note's terminals from its first command.
        if (tab != 1 && !shellFile(tab).exists()) { settle(tab); keep(tab, shell(tab)) }
        t.work = scope.launch(Dispatchers.IO) { carryOut(t, limit?.coerceIn(1, MachineLimits.COMMAND_MAX_S)) }
        return poll(t.id, 0, wait, mark)
    }

    override suspend fun type(job: String, text: String) {
        val t = task(job)
        if (t.end != null) return
        LinuxBox.SIZE.matchEntire(text)?.let { m -> t.tty = t.tty?.copy(columns = m.groupValues[2].toInt(), lines = m.groupValues[1].toInt()) }
        (t.keys ?: throw FriendlyException("That command isn’t waiting for typing.")).trySend(text)
    }

    /** Words of the app's own, among what the command prints. */
    private fun Task.say(text: String) = put(if (tty == null) text else text.replace("\n", "\r\n"))

    private fun Task.put(text: String) {
        val bytes = text.toByteArray()
        synchronized(out) {
            if (size > MAX_OUT) return
            out.appendBytes(bytes)
            size += bytes.size
        }
        if (size > MAX_OUT) { why = "output"; work.cancel() }
    }

    private suspend fun carryOut(t: Task, limit: Int?) {
        val began = System.nanoTime()
        fun seconds() = Math.round((System.nanoTime() - began) / 1e7) / 100.0
        var exit: Int? = null
        try {
            var at = shell(t.tab)
            amid({ "${t.command}\n${at.cwd}" }, t.own, { settle(t.tab, t.own); at = shell(t.tab) }, { t.say(it) }, t) { here, folders, env ->
                // Someone at the terminal decides how long their own command goes on.
                val time = if (t.tty != null) null else (limit ?: MachineLimits.COMMAND_S) * 1000L
                // An answer goes in two pieces: whole, one about its size would be taken for a new size (LinuxBox.SIZE).
                val answers = TerminalAnswers()
                val end = box.run(
                    t.command, work.files, at.cwd, time, (if (t.tty != null) env - "CI" + mapOf("GIT_TERMINAL_PROMPT" to "1", "COLORTERM" to "truecolor") else env), at.env,
                    folders, input = t.keys, tty = t.tty, onOutput = { text -> t.put(text); t.tty?.let { answers.to(text, it) }?.takeIf { it.isNotEmpty() }?.let { said -> said.chunked(maxOf(2, said.length - 1)).forEach { t.keys?.trySend(it) } } },
                )
                exit = end.exit
                if (end.timedOut) t.why = "limit"
                if (exit == LinuxBox.KILLED) t.say(ENDED_BY_PHONE)
                if (!t.gone) keep(t.tab, Shell(end.cwd, end.kept, at.used || t.own))
            }
        } catch (e: CancellationException) {
            if (t.why.isEmpty()) t.why = "stopped"
        } catch (e: Throwable) {
            t.why = (e as? FriendlyException)?.message ?: e.message ?: "the phone couldn’t run it"
        } finally {
            t.keys?.close()
            t.end = JobEnd(exit.takeIf { t.why.isEmpty() }, t.why, seconds())
            withContext(NonCancellable) { runCatching { remember() } }
        }
    }

    /**
     * What a command and a cell have around them. The phone is kept awake; the phone's files are asked for when
     * [named] names them; the note and the user's folders are as they are now before [block], which is given the
     * places and settings to run with; and what it changed is saved after it. [ready] is done once the note is in step.
     */
    private suspend fun amid(named: () -> String, own: Boolean, ready: suspend () -> Unit, say: (String) -> Unit, task: Task? = null, block: suspend (here: List<PhoneHome>, folders: Map<String, File>, env: Map<String, String>) -> Unit) {
        awake(true)
        try {
            if (!box.ready) { say("Setting up Linux (first use only)…\n"); box.prepare() }
            openFor(named(), task?.own == true, say)
            inStep()
            ready()
            val here = sync.withLock { bringIn(named(), say) }
            val bridge = phone?.let { PhoneBridge(it) { p -> place(whole(p), here) } }
            // A long one (an editor, Claude Code) changes the note as it goes, and sees what the user changes.
            val going = scope.launch(Dispatchers.IO) { while (true) { delay(NOTE_EVERY_MS); inStep() } }
            try {
                block(
                    here, here.associate { "${LinuxBox.WORK}/${it.name}" to it.workspace.files } + more() + ("/root" to box.homeAt(this.own)),
                    ENV + bridge?.let { mapOf("PV_PHONE" to it.address) }.orEmpty() + (if (own) mapOf("PV_OWN" to "1") else emptyMap()),
                )
            } finally {
                going.cancel()
                bridge?.close()
                // Also when it was stopped: what it had finished writing is the user's.
                withContext(NonCancellable) { sync.withLock { saveOut(here, say, task) }; inStep() }
            }
        } finally {
            awake(false)
        }
    }

    /** The user's folders as they are now: small ones always, a large one once something names it. */
    private suspend fun bringIn(named: String, say: (String) -> Unit): List<PhoneHome> {
        val all = homes()
        for (h in all) {
            File(work.files, h.name).mkdirs() // its place, where it is seen
            if (h.name !in opened && h.name !in named && !h.small()) continue
            val first = opened.add(h.name)
            try {
                // What an earlier command left unsaved (the app was closed under it) goes out first.
                if (first && h.canEdit) h.workspace.saveTo(h.folder)
                val b = h.workspace.bring(h.folder)
                if (first && b.brought.size > 200) say("Opened ${h.name}: ${b.brought.size} files.\n")
                if (first && b.tooBig.isNotEmpty()) say("Not opened here, too large: ${some(b.tooBig.map { "${h.name}/$it" })}\n")
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                opened.remove(h.name)
                say("${h.name} couldn’t be opened: ${e.message ?: "the phone gave an error"}\n")
            }
        }
        return all
    }

    /** What the command changed in the user's folders is saved there. */
    private fun saveOut(here: List<PhoneHome>, say: (String) -> Unit, t: Task?) {
        // A program still running may be in the middle of a file: that one goes with the next command, or when it ends.
        val settled = if (tasks.values.any { it !== t && it.end == null } || cells.size > (if (t == null) 1 else 0)) System.currentTimeMillis() - 2_000 else null
        for (h in here) if (h.name in opened) try {
            if (!h.canEdit) {
                val made = h.workspace.changes()
                if (made.isNotEmpty()) say("${h.name} is connected for reading only, so this isn’t saved on the phone: ${some(made.map { "${h.name}/${it.path}" })}\n")
                continue
            }
            val s = h.workspace.saveTo(h.folder, before = settled)
            if (s.clashes.isNotEmpty()) say("Changed on the phone meanwhile, so not saved over: ${some(s.clashes.map { "${h.name}/$it" })}\n")
        } catch (e: Exception) {
            say("Not everything was saved in ${h.name} on the phone: ${e.message ?: "it gave an error"}\n")
        }
    }

    private fun some(names: List<String>) = names.take(6).joinToString(", ") + if (names.size > 6) " and ${names.size - 6} more" else ""

    private fun task(job: String): Task = tasks[job.removePrefix("p").toIntOrNull() ?: -1] ?: throw FriendlyException("There is no job $job: it ended when the app was closed.")

    override suspend fun poll(job: String, at: Long, wait: Double, mark: String?): ShellOutput = withContext(Dispatchers.IO) {
        val t = task(job)
        val began = System.nanoTime()
        var had = -1L
        var grew = began
        var new: Long? = null
        fun waited() = (System.nanoTime() - began) / 1e9
        val from = at.coerceAtLeast(0)
        while (true) {
            if (t.size != had) { had = t.size; grew = System.nanoTime() }
            val quiet = (System.nanoTime() - grew) / 1e9
            if (t.size > from && new == null) new = System.nanoTime()
            // A quick command answers whole; a long one as soon as it has said something new, and paused.
            // In a terminal someone is watching: at once, and one that never pauses (an animation) isn't waited for.
            val news = t.size > from && if (t.tty != null) quiet > 0.03 || (System.nanoTime() - (new ?: began)) / 1e9 > 0.12 else waited() > 1.5 && (quiet > 0.15 || waited() > 3)
            if (t.end != null || t.size - from >= CHUNK || waited() >= wait.coerceIn(0.0, 50.0) || news) break
            delay(if (t.tty == null) 40 else if (quiet < 3) 15 else 60)
        }
        val end = t.end
        val size = t.size
        val raw = part(t.out, from, CHUNK, whole = end != null)
        val done = end.takeIf { from + raw.size >= size }
        val files = if (done != null && mark != null) mark.toLongOrNull()?.let { work.changedSince(it) }?.take(400)?.map { MachineFileChange(it.path, it.said()) } else null
        ShellOutput(t.id, String(raw), from + raw.size, done, shell(t.tab).cwd, going(), files, t.tty?.columns, t.tty?.lines)
    }

    private fun FileChange.said() = when (kind) { ChangeKind.Added -> "added"; ChangeKind.Changed -> "changed"; ChangeKind.Deleted -> "deleted" }
    private fun going() = tasks.values.filter { it.end == null }.map { it.id }

    // ------------------------------------------------------------------ cells

    private val cells = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

    /**
     * Runs a Python cell of the note as the terminal would, in the same folder and with the same Python, so what was
     * installed there can be imported ([cell.py][LinuxBox.CELL]). Its figures, tables and numbers are put in [out], as
     * pv_capture does. [needs]: the libraries it can't do without; when one isn't installed nothing runs, and the error
     * says which. [get]: others it uses, each with the name it is installed by when missing. [say]: said among its errors once it has all
     * it needs. [own]: the user runs it, not the Assistant.
     */
    suspend fun cell(
        code: String, out: File, needs: List<String> = emptyList(), get: Map<String, String> = emptyMap(), own: Boolean = true, timeoutMs: Long? = null, say: String? = null,
        onStart: () -> Unit = {}, onError: (String) -> Unit = {}, onOutput: (String) -> Unit,
    ): CellEnd = coroutineScope {
        if (!box.available) throw FriendlyException("This phone can’t run Linux programs.")
        val me = coroutineContext[Job]!!
        cells += me
        val job = File(jobsDir, "cell-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        try {
            File(job, "code").writeText(code)
            File(job, "needs").writeText(needs.joinToString("\n"))
            File(job, "get").writeText(get.entries.joinToString("\n") { (name, package_) -> "$name $package_" })
            File(job, "say").writeText(say.orEmpty())
            out.mkdirs()
            var end: CellEnd? = null
            amid({ code }, own, {}, onError) { here, folders, env ->
                onStart()
                val r = box.run(
                    // An environment made in the note's folder is the note's.
                    "p=.venv/bin/python3; [ -x \$p ] || p=python3; exec \$p ${LinuxBox.CELL} ${LinuxBox.CELL_JOB} ${LinuxBox.CELL_OUT}",
                    work.files, LinuxBox.WORK, timeoutMs, env - "CI" + CELL_ENV, folders = folders + mapOf(LinuxBox.CELL_JOB to job, LinuxBox.CELL_OUT to out), onError = onError, onOutput = onOutput,
                )
                savedFrom(out, here)
                val said = runCatching { File(job, "end").readText() }.getOrNull()
                end = CellEnd(if (r.timedOut) null else said?.ifEmpty { null } ?: if (said != null) null else if (r.exit == LinuxBox.KILLED) ENDED_BY_PHONE.trim() else "Python stopped unexpectedly (exit ${r.exit}).", r.timedOut, r.elapsedMs)
            }
            end!!
        } finally {
            cells -= me
            job.deleteRecursivelyNoFollow()
        }
    }

    /** The files a cell gave to save_data(), named as the phone finds them. */
    private fun savedFrom(out: File, here: List<PhoneHome>) {
        val f = File(out, "manifest.json").takeIf { it.isFile } ?: return
        val all = runCatching { json.parseToJsonElement(f.readText()).jsonObject }.getOrNull() ?: return
        val saved = (all["saved"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: return
        f.writeText(JsonObject(all + ("saved" to JsonArray(saved.map { s ->
            val path = (s as? JsonObject)?.get("path")?.jsonPrimitive?.contentOrNull ?: return@map s
            JsonObject(s + ("path" to JsonPrimitive(place(normal(path), here).path)))
        }))).toString())
    }

    /** Whether a command or a cell is running. */
    val busy get() = cells.isNotEmpty() || tasks.values.any { it.end == null }

    /** Stops every command and cell that is running. */
    fun stopAll() { for (t in tasks.values) if (t.end == null) { t.stopped = true; t.work.cancel() }; for (c in cells) c.cancel() }

    override suspend fun stop(job: String): ShellOutput {
        val t = task(job)
        if (t.end == null) { t.stopped = true; t.work.cancel() }
        val until = System.nanoTime() + 8_000_000_000L
        while (t.end == null && System.nanoTime() < until) delay(40)
        return poll(job, (t.size - CHUNK).coerceAtLeast(0), 0.0)
    }

    private fun shown(t: Task): TerminalJob {
        val from = (t.size - TAIL).coerceAtLeast(0)
        var text = String(part(t.out, from, TAIL, true)).trimStart('\uFFFD')
        // From where a code or a line begins, never within one; with what still holds of what it had told its terminal.
        if (from > 0 && t.end == null && t.tty != null) text = modesIn(t.out, from) + text.drop(text.indexOfFirst { it == '\u001b' || it == '\n' }.coerceAtLeast(0))
        return TerminalJob(t.id, t.command.take(4_000), text, from > 0, t.end, t.size, t.tty?.columns, t.tty?.lines, t.tab)
    }

    override suspend fun jobs(): TerminalNow = withContext(Dispatchers.IO) {
        settle()
        val homes = homes()
        TerminalNow((past + tasks.values.filter { !it.gone }.map(::shown)).takeLast(SHOWN_JOBS), start(shell(), homes).cwd, tabs = others().map { TerminalTab(it, start(shell(it), homes).cwd) })
    }

    override suspend fun clear(tab: Int, close: Boolean) = withContext(Dispatchers.IO) {
        val mine = tasks.values.filter { it.tab == tab }
        // In the one the Assistant shares, its own commands (which have no terminal to type in) go on.
        val going = if (close) mine.filter { it.end == null && (tab != 1 || it.tty != null) } else emptyList()
        for (t in mine) if (t.end != null || t in going) t.gone = true
        for (t in going) { t.stopped = true; t.work.cancel() }
        val until = System.nanoTime() + 8_000_000_000L
        while (going.any { it.end == null } && System.nanoTime() < until) delay(40)
        if (close) { shellFile(tab).delete(); shells.remove(tab) }
        past = past.filter { it.tab != tab }
        remember()
    }

    override suspend fun complete(line: String, tab: Int): Completion = withContext(Dispatchers.IO) {
        if (!box.available || !box.ready) return@withContext Completion()
        settle(tab)
        val at = start(shell(tab), homes())
        val said = StringBuilder()
        val end = box.run(COMPLETE, work.files, at.cwd, 6_000, ENV + mapOf("PV_LINE" to line), at.env, homes().associate { "${LinuxBox.WORK}/${it.name}" to it.workspace.files } + more() + ("/root" to box.homeAt(own)), onOutput = { said.append(it) })
        if (end.timedOut) return@withContext Completion()
        said.split("\n").let { Completion(it[0], it.drop(1).filter(String::isNotEmpty)) }
    }

    private fun keep(tab: Int, s: Shell) { shells[tab] = s; put(shellFile(tab), json.encodeToString(Shell.serializer(), s)) }

    /** The terminal reads the same after the app is closed and opened. */
    private fun remember() = synchronized(pastFile) {
        put(pastFile, json.encodeToString(Past.serializer(), Past((past + tasks.values.filter { it.end != null && !it.gone }.map(::shown)).takeLast(SHOWN_JOBS))))
    }

    /** Old commands' output goes, so a long day doesn't fill the phone. */
    private fun forget() { for ((n, t) in tasks.entries.filter { it.value.end != null }.dropLast(KEPT_JOBS)) { tasks.remove(n); t.out.delete() } }

    // ------------------------------------------------------------------ files

    private fun normal(path: String): String {
        val out = ArrayDeque<String>()
        for (p in path.split('/')) when (p) { "", "." -> {}; ".." -> out.removeLastOrNull(); else -> out += p }
        return "/" + out.joinToString("/")
    }

    /** The path as the shell takes it: from its folder unless it is whole. */
    private fun whole(path: String): String {
        if (path.isBlank()) throw FriendlyException("Give the file’s path.")
        val p = path.trim()
        return normal(if (p.startsWith("/")) p else if (p == "~" || p.startsWith("~/")) "/root" + p.drop(1) else "${shell().cwd}/$p")
    }

    /** Where a place in the machine is on the phone. A link leads where it would inside the machine, never out of it. */
    private fun place(path: String, homes: List<PhoneHome>): File {
        fun host(p: String): File {
            homes.firstOrNull { p == "${LinuxBox.WORK}/${it.name}" || p.startsWith("${LinuxBox.WORK}/${it.name}/") }?.let { return File(it.workspace.files, p.removePrefix("${LinuxBox.WORK}/${it.name}")) }
            more().entries.firstOrNull { (at, _) -> p == at || p.startsWith("$at/") }?.let { (at, f) -> return File(f, p.removePrefix(at)) }
            if (p == "/root" || p.startsWith("/root/")) return File(own, p.removePrefix("/root"))
            return if (p == LinuxBox.WORK || p.startsWith("${LinuxBox.WORK}/")) File(work.files, p.removePrefix(LinuxBox.WORK)) else File(box.root, p)
        }
        var at = ""
        val rest = ArrayDeque(path.split('/').filter { it.isNotEmpty() })
        var hops = 0
        while (rest.isNotEmpty()) {
            val next = "$at/${rest.removeFirst()}"
            val f = host(next)
            if (!Files.isSymbolicLink(f.toPath())) { at = next; continue }
            if (hops++ > 40) throw IOException("$path is a link to itself")
            val to = Files.readSymbolicLink(f.toPath()).toString()
            val full = normal((if (to.startsWith("/")) to else "$at/$to") + "/" + rest.joinToString("/"))
            at = ""; rest.clear(); rest += full.split('/').filter { it.isNotEmpty() }
        }
        return host(at)
    }

    override suspend fun onPhone(path: String): String? {
        val homes = homes()
        val named = normal(path.trim())
        fun of(p: String): String? = homes.firstOrNull { p == it.name || p.startsWith("${it.name}/") }?.let { h ->
            p.takeUnless { p != h.name && leftOut(p.removePrefix("${h.name}/")) } // made by tools: only in the working copy
        }
        if (!path.trim().startsWith("/")) of(named.drop(1))?.let { return it }
        settle()
        return whole(path).takeIf { it.startsWith("${LinuxBox.WORK}/") }?.let { of(it.removePrefix("${LinuxBox.WORK}/")) }
    }

    private fun load(path: String, f: File): String {
        if (f.isDirectory) throw FriendlyException("$path is a folder: list it with ls.")
        if (!f.isFile) {
            val near = f.parentFile?.list().orEmpty().firstOrNull { it.equals(f.name, true) || it.substringBeforeLast('.') == f.name.substringBeforeLast('.') }
            throw FriendlyException("There is no $path." + if (near != null) " Did you mean $near?" else "")
        }
        if (f.length() > MAX_FILE) throw FriendlyException("$path is too large to read whole (${f.length() / 1_048_576} MB): use head, sed -n or grep.")
        val raw = f.readBytes()
        if (raw.take(8_000).any { it == 0.toByte() }) throw FriendlyException("$path isn’t text.")
        val text = String(raw)
        if (!text.toByteArray().contentEquals(raw)) throw FriendlyException("$path isn’t UTF-8 text: use sed or iconv in the shell.")
        return text
    }

    override suspend fun read(path: String, line: Int?): MachineText = withContext(Dispatchers.IO) {
        settle()
        val p = whole(path)
        openFor(p)
        val t = load(path, place(p, homes()))
        val lines = t.split("\n").let { if (it.last().isEmpty()) it.dropLast(1) else it }
        val first = (line ?: 1).coerceAtLeast(1)
        if (first > lines.size) return@withContext MachineText(if (lines.isEmpty()) "The file is empty." else "The file has ${lines.size} lines.", lines.size, p)
        val out = mutableListOf<String>()
        var room = PAGE
        var n = first
        while (n <= lines.size) {
            val s = lines[n - 1]
            val row = "$n\t${s.take(1_500)}${if (s.length > 1_500) "…" else ""}"
            room -= row.length + 1
            if (room < 0 && out.isNotEmpty()) break
            out += row
            n++
        }
        if (n <= lines.size) out += "… ${lines.size - n + 1} more lines: read again from line $n."
        MachineText(out.joinToString("\n"), lines.size, p)
    }

    private fun save(f: File, text: String) {
        f.parentFile?.mkdirs()
        val exec = f.isFile && f.canExecute()
        val part = File(f.path + ".pv-part")
        part.writeText(text)
        if (exec) part.setExecutable(true)
        Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    override suspend fun write(path: String, text: String): MachineWrote = withContext(Dispatchers.IO) {
        if (!box.ready) box.prepare()
        settle()
        val p = whole(path)
        openFor(p)
        val f = place(p, homes())
        if (f.isDirectory) throw FriendlyException("$path is a folder.")
        val made = !f.exists()
        val before = if (made) "" else try { load(path, f) } catch (_: FriendlyException) { "" }
        save(f, text)
        inStep()
        MachineWrote(p, made, before.take(SHOWN), text.take(SHOWN), text.count { it == '\n' } + if (text.isNotEmpty() && !text.endsWith("\n")) 1 else 0)
    }

    override suspend fun edit(path: String, find: String, replace: String, all: Boolean): MachineEdited = withContext(Dispatchers.IO) {
        settle()
        val p = whole(path)
        val f = place(p, homes())
        val t = load(path, f)
        val crlf = "\r\n" in t && "\r\n" !in find
        val body = if (crlf) t.replace("\r\n", "\n") else t
        val n = if (find.isEmpty()) 0 else body.split(find).size - 1
        if (n == 0) {
            val close = if (find.isBlank()) -1 else body.split("\n").indexOfFirst { it.trim() == find.trim().substringBefore('\n').trim() }
            throw FriendlyException("That text isn’t in $path, so nothing changed." + if (close >= 0) " Line ${close + 1} is close: check the spaces, and read the file again." else " Read the file again and copy the text exactly.")
        }
        if (n > 1 && !all) throw FriendlyException("That text is in $path $n times, so nothing changed. Give more of the lines around it, or set all to change every one.")
        val new = body.replace(find, replace)
        save(f, if (crlf) new.replace("\n", "\r\n") else new)
        inStep()
        val at = body.substring(0, body.indexOf(find)).count { it == '\n' }
        val span = maxOf(find.count { it == '\n' }, replace.count { it == '\n' }) + 4
        fun around(s: String) = s.split("\n").drop((at - 3).coerceAtLeast(0)).take(at + span - (at - 3).coerceAtLeast(0)).joinToString("\n").take(SHOWN)
        MachineEdited(p, n, at + 1, around(body), around(new))
    }

    // ------------------------------------------------------------------ keeping and undoing the note's own files

    override suspend fun mark(label: String): String = withContext(Dispatchers.IO) { work.checkpoint(label).id.toString() }

    override suspend fun undo(mark: String, only: List<String>) = withContext(Dispatchers.IO) {
        work.putBack(mark.toLongOrNull() ?: throw FriendlyException("What it changed isn’t kept any more."), only.toSet())
        inStep()
    }

    companion object {
        private const val CHUNK = 60_000L
        private const val NOTE_EVERY_MS = 1_500L
        private const val MAX_OUT = 50L * 1024 * 1024
        private const val MAX_FILE = 8L * 1024 * 1024
        private const val PAGE = 9_000
        private const val SHOWN = 12_000
        private const val SHOWN_JOBS = 40
        private const val KEPT_JOBS = 100
        private const val TAIL = 12_000L
        private val json = Json { ignoreUnknownKeys = true }
        /** Android ends an app's programs when they are many (32 across the phone, from Android 12) or take much memory; it doesn't say so itself. */
private const val ENDED_BY_PHONE = "\nProcess killed, most likely by Android's memory or process limit. Run it in the cloud or in smaller parts, or, on Android 14 and later, turn on “Disable child process restrictions” in the phone's Developer options.\n"

/** Where the user's terminal opens: the phone's own files. */
private const val PHONE_FILES = "/sdcard"

/** Where Android's programs know the phone's files to be. */
private val PHONE_PATH = Regex("(?<![\\w./-])/(?:sdcard|storage|mnt/phone)(?![\\w.-])")

/** What Tab offers (the web's pv_complete.sh). */
private val COMPLETE by lazy { PhoneMachine::class.java.getResourceAsStream("/linux/complete")!!.use { it.reader().readText() } }
private val ENV = mapOf("PV_WORKDIR" to LinuxBox.WORK, "PYTHONUNBUFFERED" to "1", "PYTHONDONTWRITEBYTECODE" to "1", "CI" to "1")
/** For cells: Android keeps an app from choosing its processors (pv_runner.py), and matplotlib's list of fonts is made once, not in every note. */
private val CELL_ENV = mapOf("KMP_AFFINITY" to "disabled", "MPLCONFIGDIR" to "/var/cache/matplotlib")

        private fun put(f: File, text: String) {
            f.parentFile?.mkdirs()
            val part = File(f.path + ".part")
            part.writeText(text)
            Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }

        /** [max] bytes from [from]; never half a letter at its end unless it is [whole]. */
        private val MODES = Regex("\u001b(?:\\[\\?([\\d;]+)([hl])|c)")
        private val SCREENS = setOf("1049", "1047", "47")
        /**
         * What a program had told its terminal in the first [end] bytes that still holds, told again: that it has
         * the whole screen, whether the cursor shows, how keys, pastes and the mouse come (as pv_machine.py modes()).
         */
        internal fun modesIn(f: File, end: Long): String {
            val on = HashMap<String, String>()
            RandomAccessFile(f, "r").use { r ->
                var at = 0L
                var before = ""
                while (at < end) {
                    val raw = ByteArray(minOf(end - at, 1L shl 20).toInt())
                    r.readFully(raw)
                    at += raw.size
                    val s = before + String(raw, Charsets.ISO_8859_1)
                    var past = 0
                    for (m in MODES.findAll(s)) {
                        past = m.range.last + 1
                        if (m.groupValues[2].isEmpty()) on.clear()
                        for (n in m.groupValues[1].split(";")) if (n in SCREENS) on["1049"] = m.groupValues[2] else on[n] = m.groupValues[2]
                    }
                    before = s.substring(maxOf(past, s.length - 32)) // one that goes on in the next part
                }
            }
            return listOf("1049" to "h", "1" to "h", "7" to "l", "25" to "l", "1000" to "h", "1002" to "h", "1003" to "h", "1006" to "h", "1007" to "l", "2004" to "h").filter { (n, to) -> on[n] == to }.joinToString("") { (n, to) -> "\u001b[?$n$to" }
        }

        private fun part(f: File, from: Long, max: Long, whole: Boolean): ByteArray = RandomAccessFile(f, "r").use { r ->
            val left = r.length() - from
            if (left <= 0) return ByteArray(0)
            val raw = ByteArray(minOf(left, max).toInt())
            r.seek(from)
            r.readFully(raw)
            if (whole && raw.size.toLong() == left) return raw
            for (back in 1..minOf(3, raw.size)) {
                val b = raw[raw.size - back].toInt() and 0xFF
                if (b and 0xC0 == 0xC0) {
                    val need = if (b < 0xE0) 2 else if (b < 0xF0) 3 else 4
                    return if (need > back) raw.copyOf(raw.size - back) else raw
                }
            }
            raw
        }
    }
}
