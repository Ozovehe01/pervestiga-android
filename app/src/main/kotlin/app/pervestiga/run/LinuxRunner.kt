package app.pervestiga.run

import android.content.Context
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.PythonHome
import app.pervestiga.core.RunError
import app.pervestiga.core.RunEvents
import app.pervestiga.core.RunHandle
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.RunResult
import app.pervestiga.core.Stream
import app.pervestiga.core.builtInPackages
import app.pervestiga.core.deviceError
import app.pervestiga.core.isOwnModule
import app.pervestiga.core.needsShell
import app.pervestiga.core.notBuiltIn
import app.pervestiga.core.pythonHome
import app.pervestiga.core.topLevelImports
import app.pervestiga.data.DataLibrary
import app.pervestiga.data.NoteBooks
import app.pervestiga.data.WorkPlace
import app.pervestiga.engine.CellEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Runs a note's Python cell with the terminal's own Python (engine PhoneMachine.cell), so what was installed in
 * the terminal can be imported, and commands in a cell (!pip install x) work as there. The built-in
 * Python (PythonRunner) starts sooner and takes every cell it can.
 */
object LinuxRunner {
    /** Whether cells can use it: the phone has it, and the user hasn't chosen to run nothing here. */
    fun has(context: Context) = WorkPlace.current.value == WorkPlace.Choice.Both && PhoneMachines.available(context)

    private fun own(context: Context, noteId: String): (String) -> Boolean = NoteBooks.folder(context, noteId).let { dir -> { isOwnModule(dir, it) } }

    /** What runs [code] in the note, when no place was chosen for it. */
    fun homeOf(context: Context, noteId: String, code: String): PythonHome = pythonHome(code, has(context), PhoneMachines.used(context), own(context, noteId))

    /** Whether [code] uses other files of the note, which only this phone has. */
    fun usesOwn(context: Context, noteId: String, code: String): Boolean = topLevelImports(code).any(own(context, noteId))

    /**
     * Starts a run; call from the main thread. [byUser]: not the Assistant's. [after]: the library the built-in
     * Python has just failed for lack of; when it is here, the cell is run again, saying so.
     */
    fun run(context: Context, scope: CoroutineScope, code: String, events: RunEvents, timeoutMs: Long?, outDir: File, noteId: String, byUser: Boolean, after: String? = null): RunHandle {
        val stop = CompletableDeferred<Unit>()
        val done = scope.async(Dispatchers.Main) {
            val turn = Any()
            try {
                val machine = PhoneMachines.of(context, noteId) ?: throw FriendlyException("This phone can’t run Linux programs.")
                if (!RunTurn.take(turn, { events.onStatus("Queued…") }) { stop.isCompleted }) return@async RunResult(RunOutcome.Stopped, null, 0)
                // The Data library files the code names, into the note's folder first.
                runCatching { DataLibrary.place(context, code, NoteBooks.folder(context, noteId)) { events.onStatus(it) } }
                val began = System.currentTimeMillis()
                // A cell with commands may install what it imports, so nothing is asked of it first.
                val needs = if (needsShell(code)) emptyList() else (notBuiltIn(code, own(context, noteId)) + listOfNotNull(after)).distinct()
                val get = builtInPackages(code).filterValues { !Regex("\\binstall\\b.*\\b${Regex.escape(it)}\\b").containsMatchIn(code) }
                val end: CellEnd? = coroutineScope {
                    val run = async(Dispatchers.IO) {
                        machine.cell(
                            code, outDir, needs, get, byUser, timeoutMs, say = after?.let { "Running again with the terminal’s Python (requires $it).\n" }, onStart = { events.onStatus(""); events.onStart() },
                            onError = { events.onOutput(Stream.Stderr, it) }, onOutput = { events.onOutput(Stream.Stdout, it) },
                        )
                    }
                    val stopping = launch { stop.await(); run.cancel() }
                    try {
                        run.await()
                    } catch (e: CancellationException) {
                        ensureActive() // stopped here or with everything in the note, not the screen that waits for it
                        null
                    } finally {
                        stopping.cancel()
                    }
                }
                val ms = end?.elapsedMs ?: (System.currentTimeMillis() - began)
                when {
                    end == null -> RunResult(RunOutcome.Stopped, null, ms)
                    end.timedOut -> RunResult(RunOutcome.Timeout, null, ms, limitMs = timeoutMs)
                    else -> end.error?.let { RunResult(RunOutcome.Error, deviceError("python", it), ms) } ?: RunResult(RunOutcome.Ok, null, ms)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RunResult(RunOutcome.Error, RunError(e.message ?: "The phone couldn’t run it.", null), 0)
            } finally {
                RunTurn.give(turn)
            }
        }
        return RunHandle(done) { stop.complete(Unit) }
    }
}
