package app.pervestiga.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Ruff, the same version the web loads as WASM, as its official static Linux
 * binary (musl, so it needs nothing from the system). On Android it ships as
 * lib/<abi>/libruff.so so the package manager unpacks it, executable, into the
 * app's native library directory. One short process per check, stdin to stdout.
 */
class RuffProcess(private val binary: File, private val timeoutMs: Long = 10_000) {
    val available: Boolean get() = binary.canExecute()

    suspend fun check(code: String): List<RuffDiagnostic> {
        val plain = withoutMagics(code)
        // An import after its own pip install is where it belongs.
        return run(RuffSettings.checkArgs(), plain).filter { plain == code || it.code != "E402" }
    }

    /** The Assistant's check before a Python run: problems that would make it fail at once (RuffSettings.guardArgs). */
    suspend fun guard(code: String): List<Pair<Int, String>> = terminalCommand(code)?.let { listOf(it.line to it.message) } ?: guardProblems(run(RuffSettings.guardArgs(), withoutMagics(code)))

    private suspend fun run(args: List<String>, code: String): List<RuffDiagnostic> = withContext(Dispatchers.IO) {
        check(available) { "Ruff isn’t here" }
        val p = ProcessBuilder(listOf(binary.absolutePath) + args)
            .redirectErrorStream(false)
            .apply { environment()["NO_COLOR"] = "1" }
            .start()
        val errors = StringBuilder()
        val stderr = Thread { errors.append(p.errorStream.bufferedReader().readText()) }.apply { start() }
        p.outputStream.bufferedWriter().use { it.write(code) }
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            error("Ruff took too long")
        }
        stderr.join(1_000)
        if (p.exitValue() != 0) error("Ruff failed (${p.exitValue()}): ${errors.toString().trim().take(300)}")
        parseRuffOutput(out)
    }

    suspend fun fixAll(code: String): String = ruffFixAll(code) { text ->
        // A shell line isn't Python: nothing on it is changed.
        val shell = shellLines(text).all.toSet()
        check(text).map { d -> d.copy(fix = d.fix?.takeIf { f -> f.edits.none { it.location.row - 1 in shell || it.endLocation.row - 1 in shell } }) }
    }

    /** Formats Python code using `ruff format` on stdin, returning the formatted source. */
    suspend fun format(code: String): String = withContext(Dispatchers.IO) {
        check(available) { "Ruff isn’t here" }
        val p = ProcessBuilder(listOf(binary.absolutePath) + RuffSettings.formatArgs())
            .redirectErrorStream(false)
            .apply { environment()["NO_COLOR"] = "1" }
            .start()
        val errors = StringBuilder()
        val stderr = Thread { errors.append(p.errorStream.bufferedReader().readText()) }.apply { start() }
        p.outputStream.bufferedWriter().use { it.write(code) }
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            error("Ruff took too long")
        }
        stderr.join(1_000)
        if (p.exitValue() != 0) error("Ruff format failed (${p.exitValue()}): ${errors.toString().trim().take(300)}")
        out
    }
}

/** Code as Format would leave it (Ruff for Python, indented JSON); as it is when it can't be formatted. */
suspend fun formatSource(ruff: RuffProcess, lang: String, src: String): String = when (lang) {
    "python" -> if (ruff.available) runCatching { ruff.format(src) }.getOrDefault(src) else src
    "json" -> runCatching { PRETTY.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), PRETTY.parseToJsonElement(src)) }.getOrDefault(src)
    else -> src
}
private val PRETTY = kotlinx.serialization.json.Json { prettyPrint = true }
