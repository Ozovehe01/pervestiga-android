package app.pervestiga.engine

import app.pervestiga.core.GitUser
import app.pervestiga.core.gitConfig
import app.pervestiga.core.openCommand
import app.pervestiga.core.saveScript
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Saving a folder from the phone to GitHub: the real git, through the real gate, to a git server standing in for github.com. */
class GitGateTest {
    private val dir = Files.createTempDirectory("gate").toFile()
    private val work = File(dir, "work").apply { mkdirs() }
    private val seen = CopyOnWriteArrayList<String?>()
    private val hub = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { x ->
            seen += x.requestHeaders.getFirst("authorization")
            val body = x.requestBody.readBytes()
            val p = ProcessBuilder("${run("git --exec-path").first.trim()}/git-http-backend").apply {
                environment().putAll(mapOf(
                    "GIT_PROJECT_ROOT" to File(dir, "hub").path, "GIT_HTTP_EXPORT_ALL" to "1", "PATH_INFO" to x.requestURI.path, "QUERY_STRING" to x.requestURI.query.orEmpty(),
                    "REQUEST_METHOD" to x.requestMethod, "CONTENT_TYPE" to x.requestHeaders.getFirst("content-type").orEmpty(), "REMOTE_USER" to "ada", "CONTENT_LENGTH" to "${body.size}",
                    "HTTP_CONTENT_ENCODING" to x.requestHeaders.getFirst("content-encoding").orEmpty(), "GIT_PROTOCOL" to x.requestHeaders.getFirst("git-protocol").orEmpty(),
                ))
            }.start()
            Thread { runCatching { p.outputStream.use { it.write(body) } } }.start()
            val all = p.inputStream.readBytes()
            val cut = String(all, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
            var status = 200
            String(all, 0, cut, Charsets.ISO_8859_1).split("\r\n").forEach { l -> val (k, v) = l.split(": ", limit = 2); if (k == "Status") status = v.take(3).toInt() else x.responseHeaders.add(k, v) }
            x.sendResponseHeaders(status, 0)
            x.responseBody.use { it.write(all, cut + 4, all.size - cut - 4) }
        }
        start()
    }
    private var key: GitKey? = GitKey(TOKEN, setOf("ada/notes"))
    private val needed = mutableListOf<String>()
    private val gate = GitGate({ key }, { repo, writes, own -> needed += "$repo ${if (writes) "save" else "open"} ${if (own) "user" else "assistant"}" }) { URL(it.replace("https://github.com", "http://127.0.0.1:${hub.address.port}")).openConnection() as HttpURLConnection }

    @After fun end() { gate.close(); hub.stop(0); dir.deleteRecursivelyNoFollow() }

    private fun run(command: String, env: Map<String, String> = emptyMap()): Pair<String, Int> {
        val p = ProcessBuilder("bash", "-c", command).directory(dir).redirectErrorStream(true).apply {
            environment().putAll(mapOf("HOME" to dir.path, "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_TERMINAL_PROMPT" to "0", "no_proxy" to "*", "PV_WORKDIR" to work.path) + env)
        }.start()
        val out = p.inputStream.bufferedReader().readText()
        return out to p.waitFor()
    }
    private fun git(command: String, base: String = gate.base): Pair<String, Int> {
        File(dir, "gitconfig").writeText(gitConfig(base, GitUser("Ada", 7)))
        return run(command, mapOf("GIT_CONFIG_SYSTEM" to File(dir, "gitconfig").path))
    }
    private fun there(path: String) = run("git -C hub/ada/notes.git show main:$path").let { (out, code) -> out.takeIf { code == 0 } }
    private fun save(base: String = gate.base) = git(saveScript(work.path, "ada/notes", "First save", skip = listOf("Thesis")), base)
    private fun hub() { assumeTrue("needs git", run("git --version").second == 0); run("git init -q --bare -b main hub/ada/notes.git") }

    @Test fun savesTheFolderAndAddsToWhatIsThere() {
        hub()
        File(work, "a.txt").writeText("one\n")
        File(work, "Thesis").mkdirs(); File(work, "Thesis/private.txt").writeText("mine\n")
        File(work, "large.bin").writeBytes(java.util.Random(1).let { r -> ByteArray(3_000_000).also(r::nextBytes) }) // sent in pieces, its size not said first
        val (out, code) = save()
        assertEquals(out, 0, code)
        assertEquals("one\n", there("a.txt"))
        assertEquals(3_000_000, run("git -C hub/ada/notes.git cat-file -s main:large.bin").first.trim().toInt())
        assertEquals("a connected folder isn't part of the note's", null, there("Thesis/private.txt"))
        run("git clone -q hub/ada/notes.git other && cd other && git config user.name B && git config user.email b@b && echo r > README.md && git add -A && git commit -qm r && git push -q")
        File(work, "a.txt").writeText("two\n")
        assertEquals(0, save().second)
        assertEquals("two\n" to "r\n", there("a.txt") to there("README.md"))
        assertTrue(File(work, "README.md").exists())
        // The key went to GitHub, and is nowhere git can read.
        assertTrue(seen.all { it == "Basic " + java.util.Base64.getEncoder().encodeToString("x-access-token:$TOKEN".toByteArray()) })
        assertEquals(1, run("grep -r '$TOKEN' work gitconfig").second)
    }

    @Test fun pushesOnlyWhereTheUserSaidYes() {
        hub()
        File(work, "a.txt").writeText("one\n")
        key = GitKey(TOKEN, setOf("ada/other"))
        save().let { (out, code) -> assertEquals(1, code); assertTrue(out, "hasn't said yet that Pervestiga may save to ada/notes" in out) }
        key = null
        save().let { (out, code) -> assertEquals(1, code); assertTrue(out, "GitHub isn't connected yet" in out && "Then run the command again." in out) }
        assertEquals(listOf("ada/notes save assistant"), needed)
        assertEquals(null, there("a.txt"))
        key = GitKey(TOKEN, setOf("ada/notes"))
        assertEquals(0, save().second)
        // Without a key, what everyone can read can still be opened.
        key = null
        assertEquals(0, git("${openCommand("ada/notes")}").second)
        assertEquals("one\n", File(work, "notes/a.txt").readText())
        assertEquals(null, seen.last())
    }

    @Test fun whatTheUserRunsPushesWhereTheirAccountMay() {
        hub()
        File(work, "a.txt").writeText("one\n")
        key = GitKey(TOKEN, emptySet())
        assertEquals(1, save().second)
        assertEquals(0, save(gate.ownBase).second)
        assertEquals("one\n", there("a.txt"))
        assertTrue(needed.isEmpty())
        key = null
        assertEquals(1, save(gate.ownBase).second)
        assertEquals(listOf("ada/notes save user"), needed)
    }

    /** One that isn't for everyone: GitHub answers 401 to who has no key. */
    @Test fun aPrivateOneSaysToConnect() {
        val closed = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> x.sendResponseHeaders(401, -1); x.close() }; start() }
        val gate = GitGate({ null }, { repo, writes, _ -> needed += "$repo $writes" }) { URL(it.replace("https://github.com", "http://127.0.0.1:${closed.address.port}")).openConnection() as HttpURLConnection }
        try {
            val (out, code) = git(openCommand("ada/secret"), gate.ownBase)
            assertTrue(out, code != 0 && "ada/secret is private or doesn't exist, and GitHub isn't connected yet" in out)
            assertEquals(listOf("ada/secret false"), needed)
        } finally { gate.close(); closed.stop(0) }
    }

    /** A phone between two networks finds nobody for a moment: what was asked is asked once, when there is one again. */
    @Test fun aMomentWithoutANetwork() {
        var away = 2
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val site = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> asked += x.requestMethod + " " + x.requestBody.readBytes().decodeToString(); x.sendResponseHeaders(201, 2); x.responseBody.use { it.write("{}".toByteArray()) } }; start() }
        val gate = GitGate({ key }) { at -> URL(at.replace(Regex("https://[^/]*"), if (away-- > 0) "http://nobody.invalid" else "http://127.0.0.1:${site.address.port}")).openConnection() as HttpURLConnection }
        fun ask() = (URL(gate.ownBase.trimEnd('/') + "/api.github.com/user/repos").openConnection() as HttpURLConnection).run { requestMethod = "POST"; doOutput = true; outputStream.use { it.write("{\"name\":\"x\"}".toByteArray()) }; responseCode }
        try {
            assertEquals(201, ask())
            assertEquals(listOf("POST {\"name\":\"x\"}"), asked)
            away = 99
            assertEquals(502, ask())
            assertEquals(1, asked.size)
        } finally { gate.close(); site.stop(0) }
    }

    @Test fun nobodyElseGetsThrough() {
        fun ask(url: String) = (URL(url).openConnection() as HttpURLConnection).responseCode
        val out = gate.base.substringBeforeLast('/')
        assertEquals(403, ask("$out/ada/notes.git/info/refs?service=git-upload-pack"))
        assertEquals(403, ask("$out/wrong/ada/notes.git/info/refs?service=git-upload-pack"))
        assertEquals(404, ask("${gate.base}/ada/notes/settings"))
        assertTrue(seen.isEmpty())
        assertFalse(gate.base == GitGate({ null }).base)
    }

    /** The same in the phone's own Linux, where git installs itself the first time. Needs the network, for git itself. */
    @Test fun worksInThePhonesLinux() {
        hub()
        val box = testBox(File(dir, "linux"), git = { gitConfig(gate.base, GitUser("Ada", 7)) })
        fun sh(command: String): Pair<String, CommandEnd> = runBlocking { val o = StringBuilder(); val e = box.run(command, work, timeoutMs = 120_000, env = mapOf("PV_WORKDIR" to "/work", "no_proxy" to "*") + listOf("http_proxy", "https_proxy").mapNotNull { k -> System.getenv(k.uppercase())?.let { k to it } }) { o.append(it) }; o.toString() to e }
        box.prepare()
        // A build machine behind a proxy: what it trusts, the box trusts.
        File("/etc/ssl/certs/ca-certificates.crt").takeIf { it.isFile }?.copyTo(File(box.root, "etc/ssl/certs/ca-certificates.crt"), overwrite = true)
        sh("git --version").let { (out, e) -> assumeTrue("no network for git: $out", e.exit == 0) }
        File(work, "it's (1).txt").writeText("one\n")
        sh(saveScript("", "ada/notes", "It's saved", install = true)).let { (out, e) -> assertEquals(out, 0, e.exit); assertTrue(out, out.trimEnd().endsWith("Saved to github.com/ada/notes")) }
        assertEquals("one\n", there("\"it's (1).txt\""))
        // A folder begun again, as after it was disconnected: what is on GitHub comes back, and what is new is added.
        File(work, ".git").deleteRecursivelyNoFollow(); File(work, "it's (1).txt").delete(); File(work, "b.txt").writeText("two\n")
        sh(saveScript("", "ada/notes", "Again", install = true)).let { (out, e) -> assertEquals(out, 0, e.exit) }
        assertEquals("two\n", there("b.txt"))
        assertEquals("one\n", File(work, "it's (1).txt").readText())
        sh(openCommand("ada/notes", install = true)).let { (out, e) -> assertEquals(out, 0, e.exit); assertEquals("/work/notes", e.cwd) }
    }

    private companion object { const val TOKEN = "gho_theUsersOwnKey" }
}
