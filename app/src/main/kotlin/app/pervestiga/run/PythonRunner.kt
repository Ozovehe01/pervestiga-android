package app.pervestiga.run

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.RUN_TIMEOUT_MS
import app.pervestiga.core.RunError
import app.pervestiga.core.RunEvents
import app.pervestiga.core.RunHandle
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.RunResult
import app.pervestiga.core.Stream
import app.pervestiga.core.deviceError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app side of PythonService. Runs go to the ":python" process one after the
 * other (like the web's single Pyodide worker); Stop and the time limit kill that
 * process. Everything here runs on the main thread.
 */
object PythonRunner {
    private class Conn(val context: Context, val connection: ServiceConnection, val messenger: CompletableDeferred<Messenger?>) {
        var pid = 0
    }

    private var conn: Conn? = null
    /** The process that went away by itself last. */
    private var gone = 0
    private val listeners = HashMap<Int, Channel<Message>>()
    private var nextId = 1
    private val replies = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == PyProtocol.PID) conn?.pid = msg.data.getInt(PyProtocol.PID_KEY)
        listeners[msg.arg1]?.trySend(Message.obtain(msg))
        true
    })

    private fun bind(context: Context): Conn = conn ?: run {
        val ready = CompletableDeferred<Messenger?>()
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) { ready.complete(service?.let(::Messenger)) }
            override fun onServiceDisconnected(name: ComponentName?) = died(this)
            override fun onBindingDied(name: ComponentName?) = died(this)
            override fun onNullBinding(name: ComponentName?) { ready.complete(null) }
        }
        Conn(context.applicationContext, c, ready).also {
            conn = it
            if (!context.applicationContext.bindService(Intent(context, PythonService::class.java), c, Context.BIND_AUTO_CREATE)) ready.complete(null)
        }
    }

    /** The Python process went away by itself (crash, out of memory): every run in it ends. */
    private fun died(c: ServiceConnection) {
        val current = conn ?: return
        if (current.connection !== c) return
        conn = null
        gone = current.pid
        // Unbind the dead connection too. Left bound, Android restarts the service for it and keeps it
        // alive past the next Stop / time limit (kill() unbinds only its own connection), so the run after
        // that was handed the killed process and failed with "Python stopped unexpectedly".
        runCatching { current.context.unbindService(c) }
        val gone = Message.obtain(null, GONE)
        listeners.values.forEach { it.trySend(gone) }
    }

    /** Kills the Python process (Stop / time limit). The next run starts a fresh one. */
    private fun kill(context: Context) {
        val c = conn ?: return
        conn = null
        runCatching { context.applicationContext.unbindService(c.connection) }
        if (c.pid != 0 && c.pid != Process.myPid()) Process.killProcess(c.pid)
        val gone = Message.obtain(null, GONE)
        listeners.values.forEach { it.trySend(gone) }
    }

    /** `outDir`: an empty folder pv_capture fills with the run's outputs and manifest.json. */
    fun run(context: Context, scope: CoroutineScope, code: String, events: RunEvents, timeoutMs: Long? = null, outDir: java.io.File? = null, noteId: String? = null): RunHandle {
        val note = noteId?.let { app.pervestiga.data.NoteBooks.folder(context, it) }
        val work = note ?: app.pervestiga.data.DataLibrary.workDir(context)
        val id = nextId++
        val inbox = Channel<Message>(Channel.UNLIMITED)
        listeners[id] = inbox
        val stop = Message.obtain(null, STOP)
        val done = scope.async(Dispatchers.Main) {
            var started = 0L
            fun elapsed() = if (started == 0L) 0L else System.currentTimeMillis() - started
            val turn = Any()
            var placed: app.pervestiga.data.PhoneStore.Placed? = null // files from the phone's folders this run was given
            var lent: app.pervestiga.core.SubFolders.Lent? = null // and of the note's sub-notes
            var whole = false // the code came to its end (or its own error), so what it wrote is whole
            try {
                // Runs take turns for the phone's memory (RunTurn); the time limit starts with the code.
                val mine = RunTurn.take(turn, { events.onStatus("Queued…") }) {
                    inbox.tryReceive().getOrNull()?.what == STOP
                }
                if (!mine) return@async RunResult(RunOutcome.Stopped, null, 0)
                // The note's folder says what the note says now: a cell can import another.
                noteId?.let { app.pervestiga.data.NoteBooks.allInStep(it, still = !PhoneMachines.busy(it)) }
                // The Data library files the code names, into Python's working folder first.
                runCatching { app.pervestiga.data.DataLibrary.place(context, code, work) { events.onStatus(it) } }
                // The phone's own files it names, from the folders the user connected.
                try {
                    placed = app.pervestiga.data.PhoneStore.place(code, work) { events.onStatus(it) }
                } catch (e: FriendlyException) {
                    events.onOutput(Stream.Stderr, "Couldn't get the phone's files for this run: ${e.message}\n")
                }
                try {
                    lent = noteId?.let { app.pervestiga.data.NoteBooks.lend(it, code) }
                    lent?.left?.takeIf { it > 0 }?.let { events.onOutput(Stream.Stderr, "Not every file of the sub-notes was given to this run. Name the files it needs one by one.\n") }
                } catch (e: java.io.IOException) {
                    events.onOutput(Stream.Stderr, "Couldn't get the sub-notes' files for this run: ${e.message}\n")
                }
                // A process that dies before this run's code starts ran none of it (one a Stop or the time limit
                // just killed can still be on its way out when the next run binds): run it once more, fresh.
                var attempt = 0
                while (true) {
                    attempt++
                    val c = bind(context)
                    val connected = withTimeoutOrNull(30_000) { c.messenger.await() ?: NO_BINDING }
                    if (connected == null) { kill(context); return@async RunResult(RunOutcome.Error, RunError("Python didn't start (no answer in 30 s).", null), 0) }
                    val messenger = (connected as? Messenger)
                        ?: run { kill(context); return@async RunResult(RunOutcome.Error, RunError("Python didn't start (the service refused to bind).", null), 0) }
                    PyProtocol.nativeStderr(context).delete() // an earlier run's; this run writes its own
                    val sent = runCatching {
                        messenger.send(Message.obtain(null, PyProtocol.RUN, id, 0).apply {
                            data = Bundle().apply {
                                putString(PyProtocol.CODE, code)
                                putString(PyProtocol.NOTE_DIR, note?.path)
                                putString(PyProtocol.OUT_DIR, (outDir ?: java.io.File(context.cacheDir, "py-out/$id")).path)
                            }
                            replyTo = replies
                        })
                    }.isSuccess
                    if (!sent) kill(context) // a dead process's binder: drop it (its GONE lands in the inbox)
                    receive@ while (true) {
                        val msg = if (started == 0L || timeoutMs == null) inbox.receive() else {
                            val left = started + timeoutMs - System.currentTimeMillis()
                            withTimeoutOrNull(left.coerceAtLeast(1)) { inbox.receive() }
                                ?: run { kill(context); return@async RunResult(RunOutcome.Timeout, null, elapsed(), limitMs = timeoutMs) }
                        }
                        when (msg.what) {
                            STOP -> { kill(context); return@async RunResult(RunOutcome.Stopped, null, elapsed()) }
                            GONE -> if (started == 0L && attempt == 1) break@receive
                                else return@async RunResult(RunOutcome.Error, RunError(if (forMemory(context, gone)) "The phone ran out of memory, so Android stopped Python." else stoppedUnexpectedly(PyProtocol.crashReport(context)), null), elapsed())
                            PyProtocol.STATUS -> events.onStatus(msg.data.getString(PyProtocol.TEXT).orEmpty())
                            PyProtocol.START -> { started = System.currentTimeMillis(); events.onStatus(""); events.onStart() }
                            PyProtocol.OUT -> events.onOutput(
                                if (msg.data.getString(PyProtocol.STREAM) == "stderr") Stream.Stderr else Stream.Stdout,
                                msg.data.getString(PyProtocol.TEXT).orEmpty(),
                            )
                            PyProtocol.DONE -> { whole = true; return@async RunResult(RunOutcome.Ok, null, elapsed()) }
                            PyProtocol.ERROR -> { whole = true; return@async RunResult(RunOutcome.Error, deviceError("python", msg.data.getString(PyProtocol.TEXT).orEmpty()), elapsed()) }
                        }
                    }
                    // The dead attempt's leftovers; a Stop pressed meanwhile still stops.
                    while (true) {
                        val left = inbox.tryReceive().getOrNull() ?: break
                        if (left.what == STOP) return@async RunResult(RunOutcome.Stopped, null, 0)
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                RunResult(RunOutcome.Error, null, 0)
            } finally {
                listeners.remove(id)
                // What it wrote in the phone's folders is saved there before the next run starts, even when the note was left.
                placed?.let { p ->
                    withContext(kotlinx.coroutines.NonCancellable) {
                        runCatching { if (whole) app.pervestiga.data.PhoneStore.collect(p) else app.pervestiga.data.PhoneStore.discard(p) }
                            .getOrDefault(emptyList()).forEach { (line, problem) -> events.onOutput(if (problem) Stream.Stderr else Stream.Stdout, line + "\n") }
                    }
                }
                lent?.let { l -> withContext(kotlinx.coroutines.NonCancellable) { runCatching { app.pervestiga.data.NoteBooks.takeBack(l, whole) } } }
                RunTurn.give(turn)
                // Code it wrote in the note's folder is in the note.
                noteId?.let { app.pervestiga.data.Backend.scope.launch { app.pervestiga.data.NoteBooks.allInStep(it, still = !PhoneMachines.busy(it)) } }
            }
        }
        return RunHandle(done) { inbox.trySend(stop) }
    }

    /**
     * A kept figure's SVG or PDF (pv_capture.render), made by the ":python" process after any run
     * already queued there. `madeWith`: the matplotlib version that kept it (from the manifest);
     * another version can't load it and says so. Throws [FriendlyException] with the user's message.
     */
    suspend fun renderFigure(context: Context, figure: ByteArray, format: String, madeWith: String?): ByteArray {
        val dir = java.io.File(context.cacheDir, "py-render").apply { mkdirs() }
        val id = withContext(Dispatchers.Main) { nextId++ }
        val src = java.io.File(dir, "$id.mpl")
        val dest = java.io.File(dir, "$id.$format")
        try {
            withContext(Dispatchers.IO) { src.writeBytes(figure) }
            val reply = withContext(Dispatchers.Main) {
                val inbox = Channel<Message>(Channel.UNLIMITED)
                listeners[id] = inbox
                try {
                    val messenger = withTimeoutOrNull(30_000) { bind(context).messenger.await() }
                        ?: throw FriendlyException("Python didn't start, so the file couldn't be made. Try again.")
                    messenger.send(Message.obtain(null, PyProtocol.RENDER, id, 0).apply {
                        data = Bundle().apply {
                            putString(PyProtocol.SRC, src.path)
                            putString(PyProtocol.FORMAT, format)
                            putString(PyProtocol.DEST, dest.path)
                            putString(PyProtocol.MADE_WITH, madeWith)
                        }
                        replyTo = replies
                    })
                    // Waits behind a run in progress too: that run's own time limit bounds it.
                    var msg = inbox.receive()
                    while (msg.what != PyProtocol.RENDERED && msg.what != PyProtocol.ERROR && msg.what != GONE) msg = inbox.receive()
                    msg
                } finally {
                    listeners.remove(id)
                }
            }
            return when (reply.what) {
                PyProtocol.RENDERED -> withContext(Dispatchers.IO) { dest.readBytes() }
                PyProtocol.ERROR -> throw FriendlyException(reply.data.getString(PyProtocol.TEXT).orEmpty().ifEmpty { "This figure's ${format.uppercase()} couldn't be made. Run the code again to make it." })
                else -> throw FriendlyException("Export interrupted. Try the download again.")
            }
        } finally {
            withContext(Dispatchers.IO) { src.delete(); dest.delete() }
        }
    }

    /** Whether Android ended the process to have its memory. Android writes that down a moment later. */
    private suspend fun forMemory(context: Context, pid: Int): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 30 || pid == 0) return false
        val m = context.getSystemService(android.app.ActivityManager::class.java)
        repeat(5) {
            val why = runCatching { m.getHistoricalProcessExitReasons(null, pid, 1) }.getOrDefault(emptyList()).firstOrNull()
            if (why != null) return why.reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY
            kotlinx.coroutines.delay(200)
        }
        return false
    }

    /** The error of a run whose process died by itself, with what native code said before it went. */
    internal fun stoppedUnexpectedly(report: String) =
        if (report.isEmpty()) "Python stopped unexpectedly." else "Python stopped unexpectedly:\n$report"

    private val NO_BINDING = Any()
    private const val STOP = -1
    private const val GONE = -2
}
