package app.pervestiga.run

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pervestiga.data.Offline
import app.pervestiga.core.cellOnPhone
import app.pervestiga.core.BackgroundRun
import app.pervestiga.core.Cell
import app.pervestiga.core.Chunk
import app.pervestiga.core.LastRun
import app.pervestiga.core.Logged
import app.pervestiga.core.OutputBuffer
import app.pervestiga.core.PlaceKind
import app.pervestiga.core.PythonHome
import app.pervestiga.core.RunHandle
import app.pervestiga.core.RunLive
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.RunResult
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.Stream
import app.pervestiga.core.codeHash
import app.pervestiga.core.fromLastRun
import app.pervestiga.core.isTransient
import app.pervestiga.core.missingOnDevice
import app.pervestiga.core.phonePathsIn
import app.pervestiga.core.readPlace
import app.pervestiga.core.runsOnDevice
import app.pervestiga.core.runsOnServer
import app.pervestiga.core.serverOnlyImports
import app.pervestiga.core.RunError
import app.pervestiga.core.terminalCommand
import app.pervestiga.core.toLastRun
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.data.DataLibrary
import app.pervestiga.data.Experiments
import app.pervestiga.data.LocalOutputs
import app.pervestiga.data.NoteBooks
import app.pervestiga.data.OutputStore
import app.pervestiga.data.PendingOutputs
import app.pervestiga.data.PhoneStore
import app.pervestiga.data.RunCode
import app.pervestiga.ui.AgentSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * One cell's run: what it shows while it goes (status, output, figures, how it ended) and everything
 * a run does, from choosing where to saving it as the cell's last run. The cell on the screen shows
 * this (ui/Cell.kt); the Assistant runs cells through it too, on the screen or not, so a run it
 * started goes on when the note is left and is found again, still going, when the note is opened.
 * Main thread only.
 */
class CellRun(private val context: Context, private val cellId: String, internal val noteId: String, last: LastRun?) {
    constructor(context: Context, cell: Cell) : this(context, cell.id, cell.noteId, cell.lastRun)

    // Its own scope, not the screen's: [leave] ends a run of the user's own with the screen, as ever.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saved = last?.let(::fromLastRun)

    var running by mutableStateOf(false)
    var status by mutableStateOf("")
    /** A background run's live progress (logged numbers, progress bar, GPU use) while it goes. */
    var liveRun by mutableStateOf<RunLive?>(null)
    val output = mutableStateListOf<Chunk>().apply { saved?.first?.let(::addAll) }
    var hasOutput by mutableStateOf(saved != null)
    var result by mutableStateOf(saved?.second)
    var ranHash by mutableStateOf(last?.codeHash)
    var saveError by mutableStateOf<String?>(null)
    // Figures, tables and charts: the live run's until it's saved, then the stored run's.
    // A run made offline shows the figures kept on the phone until they are uploaded (PendingOutputs).
    var live by mutableStateOf(last?.takeIf { it.outputs == null }?.let { PendingOutputs.of(cellId, it.ranAt) })
    var savedOutputs by mutableStateOf(last?.outputs)
    var hideSaved by mutableStateOf(false)
    /** What the latest run logged with log() (experiment tracking), shown under its output. */
    var loggedNow by mutableStateOf(last?.logged)
    var handle by mutableStateOf<RunHandle?>(null)
        private set
    /** The run going now, until it is saved. */
    private var going: Job? = null

    fun stop() { handle?.stop?.invoke() }

    /** The cell left the screen: its run goes on, and is found again when the note is opened. One that is still being asked about isn't started. */
    fun leave() { if (going == null) scope.coroutineContext.cancelChildren() }

    /** Kept where the next screen (or the Assistant) finds it, until it is saved. [here]: it runs on this phone, which is kept awake for it. */
    private fun track(job: Job, here: Boolean = false): Job {
        going = job
        CellRuns.going[cellId] = this
        // Most runs are over at once, and need no notification.
        val soon = if (here) scope.launch { delay(1_000); AgentSessions.cell(context, noteId, cellId, true) } else null
        job.invokeOnCompletion {
            if (CellRuns.going[cellId] === this) CellRuns.going.remove(cellId)
            Backend.scope.launch(Dispatchers.Main) {
                if (going === job) going = null
                soon?.cancel()
                if (here && CellRuns.of(cellId) == null) AgentSessions.cell(context, noteId, cellId, false)
            }
        }
        return job
    }

    /** Uploads the run's outputs, saves the run, then deletes the run it replaced (the web's persistRun). */
    private fun persistRun(chunks: List<Chunk>, r: RunResult, where: String, src: String, local: LocalOutputs?, logged: Logged? = null): Job {
        saveError = null
        val previous = savedOutputs
        return Backend.scope.launch {
            var uploaded: SavedOutputs? = null
            // Offline, the figures stay on the phone and upload with the next sync (PendingOutputs).
            var keepHere = false
            if (local != null) {
                try {
                    if (Offline.read().cellOnPhone(cellId)) uploaded = OutputStore.keepHere(cellId, local)
                    else if (!Backend.signedIn()) keepHere = true
                    else uploaded = OutputStore.upload(cellId, local)
                } catch (e: Exception) {
                    if (isTransient(Accounts.facts(e))) keepHere = true else saveError = Accounts.message(e, "save_figures")
                }
            }
            try {
                val run = toLastRun(chunks, r, where, src, outputs = uploaded, logged = logged)
                AutoRuns.ended(noteId, cellId, run.ranAt)
                Backend.saveLastRun(cellId, run)
                if (local != null) NoteBooks.keepResults(noteId, cellId, run, local, here = where == "browser")
                // Experiment tracking: a run that logged something joins the note's Runs table.
                if (run.logged != null) Experiments.record(noteId, cellId, run)
                if (keepHere && local != null) {
                    PendingOutputs.keep(cellId, run, local)
                    savedOutputs = null; hideSaved = false // the live outputs stay on screen, from the kept copy next time
                    return@launch
                }
                savedOutputs = uploaded; live = null; hideSaved = false
                if (previous != null && previous.dir != uploaded?.dir) OutputStore.delete(previous)
                if (uploaded != null) local?.dir?.deleteRecursively() // the cache holds a copy now
                // A background run's stored result is no longer needed once the cell keeps it.
                r.serverRunId?.let { id -> runCatching { Backend.clearServerRunResult(id) } }
            } catch (e: Exception) {
                saveError = Accounts.message(e, "save_output")
                OutputStore.delete(uploaded) // the live outputs stay on screen from their folder
            }
        }
    }

    /** Shows a finished run and saves it as the cell's last run. */
    private fun finish(buffer: OutputBuffer, r: RunResult, onDevice: Boolean, src: String, outDir: File, serverOutputs: LocalOutputs?): Job {
        handle = null
        status = ""
        result = r
        running = false
        if (!onDevice) app.pervestiga.ui.AgentSessions.serverRan(noteId)
        val local = if (onDevice) runCatching { LocalOutputs.read(outDir)?.let { NoteBooks.ownOnly(noteId, it) } }.getOrNull() else serverOutputs
        live = local
        loggedNow = LocalOutputs.readLogged(outDir)
        val saves = if (onDevice) LocalOutputs.readSaved(outDir) else emptyList()
        if (saves.isEmpty()) return persistRun(buffer.chunks, r, if (onDevice) "browser" else "server", src, local, loggedNow)
        // Files the code saved with save_data(): into the Data library first, so the saved run says how each went.
        return Backend.scope.launch {
            for (f in saves) {
                try {
                    val bytes = withContext(Dispatchers.IO) { File(f.path).readBytes() }
                    DataLibrary.add(f.name, bytes)
                    buffer.add(Stream.Stdout, "Saved ${f.name} to your Data library.\n")
                } catch (e: Exception) {
                    buffer.add(Stream.Stderr, "Couldn't save ${f.name} to your Data library: ${(e as? app.pervestiga.core.FriendlyException)?.message ?: Accounts.message(e, "save_output")}\n")
                }
            }
            persistRun(buffer.chunks, r, "browser", src, local, loggedNow).join()
        }
    }

    /** Server events for this cell: its status, output in order, and its figures, tables and charts unpacked into [outDir]. */
    private fun serverEvents(buffer: OutputBuffer, outDir: File, onOutputs: (LocalOutputs?) -> Unit) = ServerRunner.Events(
        onStatus = { status = it },
        onChunk = { buffer.add(it.stream, it.text) },
        onOutputs = { o -> onOutputs(runCatching { LocalOutputs.fromServer(o, outDir) }.getOrElse { e -> saveError = Accounts.message(e, "load_figures"); null }) },
        onLive = { liveRun = it },
    )

    /** What the cell shows now, to put back when a run asked for doesn't happen (the user said no to its cost). */
    private fun shown(): () -> Unit {
        val chunks = output.toList()
        val had = hasOutput; val ended = result; val ran = ranHash
        val figures = live; val hidden = hideSaved; val logged = loggedNow
        return {
            handle = null; status = ""; running = false
            output.clear(); output.addAll(chunks)
            hasOutput = had; result = ended; ranHash = ran
            live = figures; hideSaved = hidden; loggedNow = logged
        }
    }

    private fun newOutDir() = File(context.cacheDir, "py-out/${UUID.randomUUID()}")

    /** The user chose a machine or a time limit for the run: the cell's code with it at the top. */
    var onChosen: (String) -> Unit = {}

    /** Whether [src], run by the user, goes to our cloud. One on their own account asks what it costs instead. */
    fun inCloud(lang: String, src: String, asked: String = if (runsOnDevice(lang)) "browser" else "server"): Boolean =
        src.isNotBlank() && runsOnServer(lang) && readPlace(lang, src).kind != PlaceKind.Own && (lang != "python" || terminalCommand(src) == null) && whereFor(lang, src, asked) == "server"

    /** Runs [src]; the returned job ends once the run is saved (null when it can't run there). [ask]: a run that goes to the cloud is asked about first. [auto]: nobody asked for it (AutoRuns.kt), and it stays on the phone. */
    fun start(lang: String, src: String, asked: String, ask: Boolean = false, auto: Boolean = false): Job? {
        if (src.isBlank() && !runsOnDevice(lang)) return null
        if (ask && inCloud(lang, src, asked)) {
            if (!app.pervestiga.data.SignIn.has(app.pervestiga.data.SignIn.CLOUD)) return null
            val needs = if (homeFor(lang, src, asked) == PythonHome.Server) serverOnlyImports(src) else emptyList()
            return scope.launch {
                val chosen = CloudQuestions.ask(lang, src, needs.takeIf { it.isNotEmpty() }?.let(CloudQuestions::lacks)) ?: return@launch
                if (chosen != src) onChosen(chosen)
                start(lang, chosen, "server")?.join()
            }
        }
        if (!auto) AutoRuns.asked(noteId, cellId)
        // A command meant for a terminal isn't run by a cell, as in Jupyter: it says so (core terminalCommand).
        if (lang == "python") terminalCommand(src)?.let { c ->
            scope.launch { RunCode.keep(cellId, src) }
            output.clear(); hasOutput = true; ranHash = codeHash(src)
            live = null; hideSaved = true; loggedNow = null
            val said = RunResult(RunOutcome.Error, RunError(c.message, c.line), 0)
            result = said
            return track(persistRun(emptyList(), said, "browser", src, null))
        }
        // A Python cell importing a library the phone hasn't got (PyTorch, XGBoost, transformers, …) runs on
        // the server straight away, for Run, Run all and the Assistant alike (the web's cell-block run()).
        val home = homeFor(lang, src, asked)
        val serverLibs = if (home == PythonHome.Server) serverOnlyImports(src) else emptyList()
        val where = whereFor(lang, src, asked)
        val onDevice = where == "browser" && runsOnDevice(lang)
        if (auto && !onDevice) return null
        if (!onDevice && !(where == "server" && runsOnServer(lang))) return null
        if (!onDevice && !app.pervestiga.data.SignIn.has(app.pervestiga.data.SignIn.CLOUD)) return null
        scope.launch { RunCode.keep(cellId, src) }
        val before = shown()
        output.clear(); hasOutput = true; ranHash = codeHash(src); result = null; running = true
        live = null; hideSaved = true; loggedNow = null
        val buffer = OutputBuffer { output += it }
        if (serverLibs.isNotEmpty()) buffer.add(Stream.Stderr, "Running in the cloud (requires ${serverLibs.take(3).joinToString(", ")}).\n")
        fun awayFromFiles() = phonePathsIn(src, PhoneStore.connected.value).firstOrNull()?.let { p ->
            buffer.add(Stream.Stderr, "This runs in the cloud, which can't open files on the phone ($p). Add the file under Data and open it by its name.\n")
        }
        if (!onDevice) awayFromFiles()
        // pv_capture writes figures, tables and charts here (device runs) / server runs' are unpacked here.
        val outDir = newOutDir()
        var serverOutputs: LocalOutputs? = null
        val byUser = !AgentRuns.running(cellId)
        fun here(linux: LinuxRun?) = DeviceRunner.run(context, scope, lang, src, onStatus = { status = it }, onOutput = { s, txt -> buffer.add(s, txt) }, outDir = outDir, noteId = noteId, linux = linux)
        val h = if (onDevice) {
            here(if (home == PythonHome.Linux) LinuxRun(byUser) else null)
        } else {
            ServerRunner.run(scope, lang, src, cellId, serverEvents(buffer, outDir) { serverOutputs = it })
        }
        handle = h
        return track(scope.launch {
            var r = h.done.await()
            if (r.declined) return@launch before()
            // A library the code needs only at run time (pandas' to_excel needs openpyxl), or that isn't installed
            // in the terminal: the phone's other Python may have it, and the server does, so it goes on there by
            // itself (the web's cell-block run()). A cell that uses the note's own files stays with them.
            fun lacking(of: RunResult) = if (onDevice && lang == "python" && of.outcome == RunOutcome.Error) missingOnDevice(of.error?.text) else null
            lacking(r)?.takeIf { home == PythonHome.BuiltIn && LinuxRunner.has(context) && PhoneMachines.used(context) }?.let { library ->
                val again = here(LinuxRun(byUser, library))
                handle = again
                val it = again.done.await()
                if (lacking(it) != library) r = it
            }
            var lacking = lacking(r)?.takeIf { runsOnServer(lang) }
            if (lacking != null && LinuxRunner.usesOwn(context, noteId, src)) {
                buffer.add(Stream.Stderr, "This cell uses the note’s own files, so it runs on the phone. Install $lacking in the Terminal to run it.\n")
                lacking = null
            }
            if (lacking != null && !Backend.signedIn()) {
                buffer.add(Stream.Stderr, "Install $lacking in the Terminal to run this cell on the phone, or sign in to run it in the cloud.\n")
                lacking = null
            }
            if (lacking != null && auto) {
                buffer.add(Stream.Stderr, "Install $lacking in the Terminal to run this cell on the phone, or run it in the cloud.\n")
                lacking = null
            }
            var ran = src
            if (lacking != null && byUser && CloudQuestions.on) {
                status = ""
                val chosen = CloudQuestions.ask(lang, src, CloudQuestions.lacks(listOf(lacking)))
                if (chosen == null) {
                    buffer.add(Stream.Stderr, "Install $lacking in the Terminal to run this cell on the phone, or run it in the cloud.\n")
                    lacking = null
                } else if (chosen != src) {
                    ran = chosen
                    onChosen(ran); ranHash = codeHash(ran)
                    RunCode.keep(cellId, ran)
                }
            }
            if (lacking == null) return@launch finish(buffer, r, onDevice, src, outDir, serverOutputs).join()
            buffer.add(Stream.Stderr, "Running in the cloud (requires $lacking).\n")
            awayFromFiles()
            val s = ServerRunner.run(scope, lang, ran, cellId, serverEvents(buffer, outDir) { serverOutputs = it })
            handle = s
            val sr = s.done.await()
            if (sr.declined) return@launch before()
            finish(buffer, sr, false, ran, outDir, serverOutputs).join()
        }, here = onDevice)
    }

    /** Follows a background run of this cell that was already going (or ended while nobody watched), and shows and saves it. */
    fun follow(run: BackgroundRun, src: String): Job {
        output.clear(); hasOutput = true; ranHash = run.codeHash ?: codeHash(src); result = null; running = true
        live = null; hideSaved = true
        val buffer = OutputBuffer { output += it }
        val outDir = newOutDir()
        var serverOutputs: LocalOutputs? = null
        val h = ServerRunner.follow(scope, run, serverEvents(buffer, outDir) { serverOutputs = it })
        handle = h
        return track(scope.launch { finish(buffer, h.done.await(), false, src, outDir, serverOutputs).join() })
    }

    /**
     * Runs the cell and says how it ended, once the run is saved (the Assistant, Run all). The same
     * code already on its way (found again after the app was closed) is waited for, never started twice.
     * Throws when it can't run.
     */
    suspend fun runNow(lang: String, src: String, where: String?, auto: Boolean = false): RunOutcome {
        check(runsOnDevice(lang) || runsOnServer(lang)) { if (lang == "text") "plain text doesn't run" else "this language doesn't run" }
        val asked = if ((where == "server" && runsOnServer(lang)) || !runsOnDevice(lang)) "server" else "browser"
        val hash = codeHash(src)
        if (handle == null && AgentRuns.running(cellId) && whereFor(lang, src, asked) == "server") {
            val left = runCatching { Backend.pendingServerRun(cellId) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
            if (left?.codeHash == hash && handle == null) {
                follow(left, src).join()
                return result?.outcome ?: RunOutcome.Stopped
            }
        }
        if (handle != null) {
            check(ranHash == hash) { "it is already running" }
            going?.join()
        } else start(lang, src, asked, auto = auto)?.join()
        return result?.outcome ?: RunOutcome.Stopped
    }

    /** What runs a Python cell asked for on the phone; null for anything else, and when the cell says where itself (Where it runs…). */
    private fun homeFor(lang: String, src: String, asked: String): PythonHome? = homeFor(context, noteId, lang, src, asked)

    /** Where a run asked for on [asked] really goes: the server for its libraries, or because the cell says so. */
    private fun whereFor(lang: String, src: String, asked: String): String = whereFor(context, noteId, lang, src, asked)

    companion object {
        private fun homeFor(context: Context, noteId: String, lang: String, src: String, asked: String): PythonHome? =
            if (lang != "python" || asked != "browser" || !runsOnServer(lang) || readPlace(lang, src).kind != PlaceKind.Auto) null else LinuxRunner.homeOf(context, noteId, src)

        private fun whereFor(context: Context, noteId: String, lang: String, src: String, asked: String): String {
            val chosen = runsOnServer(lang) && readPlace(lang, src).kind != PlaceKind.Auto
            return if (chosen || homeFor(context, noteId, lang, src, asked) == PythonHome.Server) "server" else asked
        }

        /** Whether [src] runs on the phone, as far as can be said before it does. */
        fun staysHere(context: Context, noteId: String, lang: String, src: String) = runsOnDevice(lang) && whereFor(context, noteId, lang, src, "browser") == "browser"
    }
}

/** The cells' runs going now, by cell, so whoever shows or runs a cell next joins the run instead of starting over. */
object CellRuns {
    /** Seen by screens: what they say of a cell follows it. */
    internal val going = androidx.compose.runtime.mutableStateMapOf<String, CellRun>()
    fun of(cellId: String): CellRun? = going[cellId]
    /** Stops what runs in a note. */
    fun stop(noteId: String) = going.values.filter { it.noteId == noteId }.forEach { it.stop() }
}

/** Code as Format would leave it (Ruff for Python, indented JSON); as it is when it can't be formatted. */
suspend fun formatSource(context: Context, lang: String, src: String): String = when (lang) {
    "python" -> DeviceRunner.ruff(context).let { if (it.available) runCatching { it.format(src) }.getOrDefault(src) else src }
    "json" -> runCatching {
        val pretty = kotlinx.serialization.json.Json { prettyPrint = true }
        pretty.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), pretty.parseToJsonElement(src))
    }.getOrDefault(src)
    else -> src
}
