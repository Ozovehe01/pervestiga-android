package app.pervestiga.engine

import app.pervestiga.core.gitAsk
import app.pervestiga.core.notAllowed
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors

/** The user's GitHub key, for as long as the app needs it, and the repositories ("owner/name", small letters) it may push to. */
class GitKey(val token: String, val repos: Set<String>)

/**
 * git's way out of the phone's Linux to GitHub (the web's /api/git does this for the cloud's machine). git
 * there asks this, on the phone itself, and the user's key is added here, outside: a program in the
 * Linux never sees it. The Assistant's push goes through only to a repository the user said yes to; what the
 * user runs themselves ([ownBase]) is up to them. Nothing else of GitHub is reachable. Its address holds a secret made anew each time the app starts, so another app on
 * the phone can't use it.
 */
class GitGate(
    /** Asked for each request; null: GitHub isn't connected, and public repositories can be read. */
    private val key: () -> GitKey?,
    /** Something was asked of GitHub that needs it connected, and it isn't: the app says so, besides git. [own]: by the user, not the Assistant. */
    private val needed: (repo: String, writes: Boolean, own: Boolean) -> Unit = { _, _, _ -> },
    /** Where a request goes: github.com, or a test's own server. */
    private val open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
) {
    private fun secret() = ByteArray(24).also(SecureRandom()::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private val secret = secret()
    private val ownSecret = secret()
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "git-gate").apply { isDaemon = true } }
    private var server: ServerSocket? = null

    /** The address git is given; the gate opens the first time it is asked for. */
    val base: String get() = at(secret)
    /** The one given to what the user runs themselves. */
    val ownBase: String get() = at(ownSecret)

    @Synchronized private fun at(secret: String): String {
        val s = server?.takeIf { !it.isClosed } ?: ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).also { s ->
            server = s
            threads.execute { while (!s.isClosed) try { s.accept().let { c -> threads.execute { c.use(::answer) } } } catch (_: IOException) { } }
        }
        return "http://127.0.0.1:${s.localPort}/$secret"
    }

    @Synchronized fun close() { server?.close(); server = null }

    private class Refused(val status: Int, message: String) : Exception(message)

    private fun answer(c: Socket) {
        c.soTimeout = 120_000
        val from = BufferedInputStream(c.getInputStream(), 64 * 1024)
        val to = c.getOutputStream().buffered(64 * 1024)
        try {
            pass(from, to)
        } catch (e: Refused) {
            // git shows a plain-text answer to whoever ran it.
            val said = "${e.message}\n".toByteArray()
            runCatching {
                to.write("HTTP/1.1 ${e.status} Refused\r\ncontent-type: text/plain; charset=utf-8\r\ncontent-length: ${said.size}\r\nconnection: close\r\n\r\n".toByteArray())
                to.write(said)
                to.flush()
                // What is still being sent is read first: closing on it would lose the answer.
                c.shutdownOutput(); c.soTimeout = 2_000
                val rest = ByteArray(64 * 1024); while (from.read(rest) >= 0) { /* dropped */ }
            }
        } catch (_: IOException) { /* git went away */ }
    }

    private fun pass(from: InputStream, to: OutputStream) {
        val first = line(from).split(" ")
        val heads = HashMap<String, String>()
        while (true) {
            val l = line(from).ifEmpty { break }
            if (heads.size > 100) throw Refused(431, "Too much was asked.")
            heads[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':', "").trim()
        }
        if (first.size < 2) throw Refused(400, "Not something git asks for.")
        val target = first[1]
        val path = target.substringBefore('?').removePrefix("/")
        val said = path.substringBefore('/').toByteArray()
        val own = MessageDigest.isEqual(said, ownSecret.toByteArray())
        if (!own && !MessageDigest.isEqual(said, secret.toByteArray())) throw Refused(403, "Not for this program.")
        val service = target.substringAfter('?', "").split("&").firstOrNull { it.startsWith("service=") }?.removePrefix("service=")
        val ask = gitAsk(first[0], path.substringAfter('/', ""), service) ?: throw Refused(404, "Not something git asks for.")
        val key = key()
        if (ask.writes && key == null) { needed(ask.repo, true, own); throw Refused(403, "GitHub isn't connected yet. Connect it in Pervestiga to use it in every note, or run gh auth login to use it in this one. Then run the command again.") }
        if (ask.writes && !own && ask.repo.lowercase() !in key!!.repos) throw Refused(403, notAllowed(ask.repo))

        val out = open(ask.to)
        out.requestMethod = first[0]
        out.connectTimeout = 20_000
        out.readTimeout = 120_000
        out.useCaches = false
        for (h in listOf("accept", "content-type", "content-encoding", "git-protocol", "user-agent")) heads[h]?.let { out.setRequestProperty(h, it) }
        out.setRequestProperty("accept-encoding", "identity")
        if (key != null) out.setRequestProperty("authorization", "Basic " + Base64.getEncoder().encodeToString("x-access-token:${key.token}".toByteArray()))
        try {
            val status = try {
                if (first[0] == "POST") {
                    out.instanceFollowRedirects = false // what is sent goes nowhere else
                    out.doOutput = true
                    if (heads["expect"]?.lowercase() == "100-continue") { to.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); to.flush() }
                    val size = heads["content-length"]?.toLongOrNull()
                    if (size != null) out.setFixedLengthStreamingMode(size) else out.setChunkedStreamingMode(64 * 1024)
                    out.outputStream.use { if (size != null) copy(from, it, size) else chunks(from, it) }
                }
                out.responseCode
            } catch (e: SocketTimeoutException) { throw Refused(504, "GitHub didn't answer in time. Try again.") } catch (e: IOException) { throw Refused(502, "GitHub can't be reached. Check the connection and try again.") }
            if (status == 401 && key == null) needed(ask.repo, false, own)
            if (status == 401) throw Refused(403, if (key == null) "${ask.repo} is private or doesn't exist, and GitHub isn't connected yet. Connect it in Pervestiga to use it in every note, or run gh auth login to use it in this one. Then run the command again." else "GitHub doesn't let this connection in there. Connect GitHub again in Settings.")
            if (status == 404) throw Refused(404, "There is no ${ask.repo} that ${if (key == null) "everyone" else "the user's GitHub account"} can open.")
            to.write("HTTP/1.1 $status OK\r\ncontent-type: ${out.contentType ?: "application/octet-stream"}\r\ncache-control: no-store\r\nconnection: close\r\n\r\n".toByteArray())
            // As it comes: git shows the far side's progress.
            (if (status >= 400) out.errorStream else out.inputStream)?.use { s ->
                val part = ByteArray(64 * 1024)
                while (true) { val n = s.read(part); if (n < 0) break; to.write(part, 0, n); to.flush() }
            }
            to.flush()
        } finally { out.disconnect() }
    }

    private fun line(from: InputStream): String {
        val b = StringBuilder()
        while (true) {
            val c = from.read()
            if (c < 0) throw IOException("ended")
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            if (b.length > 16_000) throw Refused(431, "Too much was asked.")
            b.append(c.toChar())
        }
    }

    private fun copy(from: InputStream, to: OutputStream, size: Long) {
        val part = ByteArray(64 * 1024)
        var left = size
        while (left > 0) { val n = from.read(part, 0, minOf(left, part.size.toLong()).toInt()); if (n < 0) throw IOException("ended"); to.write(part, 0, n); left -= n }
    }

    private fun chunks(from: InputStream, to: OutputStream) {
        while (true) {
            val size = line(from).substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("not a chunk")
            if (size == 0L) { while (line(from).isNotEmpty()) { /* trailers */ }; return }
            copy(from, to, size)
            line(from)
        }
    }
}
