package app.pervestiga.run

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.pervestiga.core.RunEvents
import app.pervestiga.core.RunHandle
import app.pervestiga.core.Stream
import app.pervestiga.core.deviceTimeoutMs
import app.pervestiga.engine.RuffProcess
import kotlinx.coroutines.CoroutineScope
import java.io.File

/** A run with the terminal's Python ([LinuxRunner.run]). */
class LinuxRun(val byUser: Boolean, val after: String? = null)

/**
 * Runs Python on the phone, for free, as the web does in the browser, with a native engine
 * (no WebView, no download): embedded CPython (PythonService, its own process). Events reach
 * the caller on the main thread, in order. Other languages run on the server (ServerRunner).
 */
object DeviceRunner {
    private val main = Handler(Looper.getMainLooper())

    /** Starts a run. Call from the main thread. */
    fun run(
        context: Context,
        scope: CoroutineScope,
        language: String,
        code: String,
        onStatus: (String) -> Unit,
        onOutput: (Stream, String) -> Unit,
        timeoutMs: Long? = deviceTimeoutMs(code),
        /** Python: where its figures, tables and charts go (see PythonRunner). */
        outDir: File? = null,
        /** The note it is a cell of: it runs in that note's folder (NoteBooks). */
        noteId: String? = null,
        /** Python: with the terminal's own (LinuxRunner), for the user or the Assistant; null: with the built-in one. */
        linux: LinuxRun? = null,
    ): RunHandle {
        val status = onStatus
        val output = onOutput
        val events = object : RunEvents {
            override fun onStatus(text: String) = onMain { status(text) }
            override fun onOutput(stream: Stream, text: String) = onMain { output(stream, text) }
        }
        return when (language) {
            "python" ->
                if (linux != null && noteId != null) LinuxRunner.run(context, scope, code, events, timeoutMs, outDir ?: File(context.cacheDir, "py-out/linux"), noteId, linux.byUser, linux.after)
                else PythonRunner.run(context, scope, code, events, timeoutMs, outDir, noteId)
            else -> throw IllegalArgumentException("$language doesn't run on the device")
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    /** Ruff, unpacked by the installer from lib/<abi>/libruff.so. */
    fun ruff(context: Context): RuffProcess = RuffProcess(File(context.applicationInfo.nativeLibraryDir, "libruff.so"))
}
