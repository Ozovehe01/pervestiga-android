package app.pervestiga.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI

/** The end of a sign-in in the phone's browser reaches the program in the cloud, and nothing listens after it. */
class SignInReturnTest {
    private fun get(url: String) = (URI(url).toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection).run {
        connectTimeout = 2_000; readTimeout = 5_000
        responseCode to (if (responseCode < 400) inputStream else errorStream).readBytes().decodeToString()
    }

    @Test fun theBrowserComesBack() = runBlocking(Dispatchers.IO) {
        val port = ServerSocket(0).use { it.localPort }
        val given = mutableListOf<String>()
        lateinit var wait: kotlinx.coroutines.Job
        wait = launch { catchReturn(port) { a -> given += a; if ("bad" in a) "The program didn’t accept <this>." else { wait.cancel(); null } } }
        for (n in 0 until 100) { if (runCatching { get("http://127.0.0.1:$port/favicon.ico") }.getOrNull()?.first == 404) break; delay(20) }
        assertEquals(emptyList<String>(), given)
        assertTrue("accept &lt;this>." in get("http://127.0.0.1:$port/cb?code=bad").second)
        // Taken: the wait ends with it, and the browser still has its answer.
        val (code, page) = get("http://127.0.0.1:$port/cb?code=a%20b&state=c")
        assertEquals(200, code); assertTrue(page, "Signed in" in page && "You can close this page." in page)
        assertEquals(listOf("http://127.0.0.1:$port/cb?code=bad", "http://127.0.0.1:$port/cb?code=a%20b&state=c"), given)
        wait.cancelAndJoin()
        assertTrue(runCatching { get("http://127.0.0.1:$port/cb?x=1") }.isFailure)
    }

    @Test fun aSignInHereIsFollowedUntilItsProgramStopsListening() = runBlocking {
        val program = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        var left: Boolean? = null
        val wait = launch { left = untilLeft(program.localPort) }
        delay(1_500)
        assertTrue(wait.isActive)
        program.close()
        kotlinx.coroutines.withTimeout(3_000) { wait.join() }
        assertEquals(true, left)
    }

    @Test fun aPortInUseIsLeft() = runBlocking { ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { catchReturn(it.localPort) { null } } }
}
