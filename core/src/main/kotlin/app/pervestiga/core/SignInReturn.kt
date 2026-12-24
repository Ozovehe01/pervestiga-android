package app.pervestiga.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/** Longest request line read; a sign-in's address is a few thousand letters at most. */
private const val LINE = 16_384

/**
 * A program in the cloud waits for a sign-in that ends at this computer's own address, [port]. The browser is
 * on this phone, so the app listens there for as long as this runs, and gives the address to [take], which
 * says what went wrong (null: nothing). Only this phone can reach it. When the port is in use it does nothing.
 */
suspend fun catchReturn(port: Int, take: suspend (String) -> String?): Unit = withContext(Dispatchers.IO) {
    val server = try { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port)) } } catch (_: IOException) { return@withContext }
    coroutineScope {
        launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { server.close() } }
        while (true) {
            val s = try { server.accept() } catch (_: IOException) { break }
            // Taking it ends the wait for it; the browser is still answered.
            withContext(NonCancellable) { try { s.use { answer(it, port, take) } } catch (_: IOException) {} }
        }
    }
}

/**
 * A program on this phone waits for a sign-in at this phone's own address, [port], for as long as it listens there.
 * Returns when it no longer does: signed in, or given up; false when it wasn't seen listening at all (over before
 * this looked). Nothing is said to it; the port is only looked at.
 */
suspend fun untilLeft(port: Int): Boolean = withContext(Dispatchers.IO) {
    for (n in 0 until 14) { if (isHeard(port)) { while (isHeard(port)) delay(700); return@withContext true }; delay(700) }
    false
}
/** Whether a program listens at [port], on either of the names of this phone's own address. */
private fun isHeard(port: Int) = listOf("127.0.0.1", "::1").any { at ->
    try { ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress(InetAddress.getByName(at), port)) }; false } catch (e: IOException) { "in use" in e.message.orEmpty() }
}

private suspend fun answer(s: Socket, port: Int, take: suspend (String) -> String?) {
    s.soTimeout = 5_000
    val from = s.getInputStream().buffered()
    fun line() = buildString { while (length < LINE) { val c = from.read(); if (c < 0 || c == '\n'.code) break; append(c.toChar()) } }.trimEnd('\r')
    val path = Regex("GET (/\\S*) HTTP/1\\.[01]").matchEntire(line())?.groupValues?.get(1)
    for (n in 0 until 100) if (line().isEmpty()) break
    val address = "http://127.0.0.1:$port$path"
    val taken = path != null && isHandBack(address)
    val why = if (taken) take(address) else "There is nothing at this address."
    val title = if (why == null) "Signed in" else if (taken) "Sign-in didn’t finish" else "Page not found"
    val said = (why ?: "You can close this page.").replace("&", "&amp;").replace("<", "&lt;")
    val page = """<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Pervestiga</title><body style="margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0b0d0f;color:#eef2f4;font-family:system-ui,sans-serif"><main style="max-width:420px;padding:32px 24px;text-align:center"><h1 style="font-size:22px;font-weight:600;margin:0 0 12px">$title</h1><p style="font-size:15px;line-height:1.5;color:#b9b7b3;margin:0">$said</p></main>""".toByteArray()
    s.getOutputStream().run {
        write("HTTP/1.1 ${if (taken) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${page.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        write(page); flush()
    }
}
