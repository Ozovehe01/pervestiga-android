package app.pervestiga.engine

import app.pervestiga.core.FriendlyException
import kotlinx.coroutines.runBlocking
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64

/** What came of asking the phone: the exit code, and what is printed. */
data class PhoneSaid(val text: String = "", val exit: Int = 0)

/** Opens [what] on the phone: links, or files of the Linux ([file]: where one is on the phone). The app's run/PhoneActions.kt. */
fun interface PhoneOpens {
    suspend fun open(what: List<String>, file: (String) -> File): PhoneSaid
}

/**
 * One command's line to the phone, from inside the Linux (resources/linux/open): a port of this phone's own,
 * open only while the command runs, that answers only to this run's key.
 */
class PhoneBridge(private val opens: PhoneOpens, private val file: (String) -> File) : Closeable {
    private val key = ByteArray(24).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val address = "${server.localPort}:$key"

    init {
        Thread({
            while (true) {
                val s = try { server.accept() } catch (_: java.io.IOException) { return@Thread }
                Thread({ runCatching { s.use(::answer) } }, "phone-command").apply { isDaemon = true }.start()
            }
        }, "phone-bridge").apply { isDaemon = true }.start()
    }

    private fun answer(s: Socket) {
        s.soTimeout = 10_000
        val r = s.getInputStream().bufferedReader()
        if (line(r) != key) return
        val n = line(r).toIntOrNull()?.takeIf { it in 0..200 } ?: return
        val words = List(n + 1) { String(Base64.getDecoder().decode(line(r))) }
        val at = words.first()
        val said = try {
            runBlocking { opens.open(words.drop(1)) { p -> file(if (p.startsWith("/")) p else "$at/$p") } }
        } catch (e: FriendlyException) { PhoneSaid(e.message.orEmpty(), 1) } catch (e: Exception) { PhoneSaid("The phone couldn’t do that: ${e.message ?: "no reason given"}", 1) }
        s.getOutputStream().write(("${said.exit}\n" + said.text.let { if (it.isEmpty() || it.endsWith("\n")) it else "$it\n" }).toByteArray())
        s.getOutputStream().flush()
    }

    /** A line of at most 8 MB; an empty one when the other side went away. */
    private fun line(r: BufferedReader): String {
        val out = StringBuilder()
        while (true) {
            val c = r.read()
            if (c < 0 || c == '\n'.code) return out.toString()
            if (out.length > 8 * 1024 * 1024) throw java.io.IOException("too long")
            out.append(c.toChar())
        }
    }

    override fun close() { runCatching { server.close() } }
}
