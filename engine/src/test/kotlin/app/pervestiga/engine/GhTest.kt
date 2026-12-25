package app.pervestiga.engine

import app.pervestiga.core.GitUser
import app.pervestiga.core.gitConfig
import com.sun.net.httpserver.HttpServer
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

/** GitHub's real program, by way of the app's own (resources/linux/gh) and the real gate, to a server standing in for GitHub's. */
class GhTest {
    private val dir = Files.createTempDirectory("gh").toFile()
    private val seen = CopyOnWriteArrayList<String>()
    private val hub = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { x ->
            val body = x.requestBody.readBytes().decodeToString()
            seen += "${x.requestMethod} ${x.requestURI} ${x.requestHeaders.getFirst("authorization")} ${body.length}"
            val at = x.requestURI.toString()
            val page = Regex("page=(\\d)").findAll(at).lastOrNull()?.groupValues?.get(1)?.toInt() ?: 1
            if (at.startsWith("/user/repos") && page < 3) x.responseHeaders.add("Link", "<https://api.github.com/user/repos?page=${page + 1}>; rel=\"next\"")
            x.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            x.responseHeaders.add("X-Oauth-Scopes", "repo, workflow")
            val said = when {
                at == "/graphql" -> """{"data":{"repositoryOwner":{"login":"ada","repositories":{"nodes":[{"name":"n","nameWithOwner":"ada/n","description":"d","isPrivate":true}],"totalCount":1,"pageInfo":{"hasNextPage":false}}}}}"""
                at.startsWith("/user/repos") -> """[{"full_name":"ada/r$page"}]"""
                at == "/repos/ada/gone" -> """{"message":"Not Found"}"""
                else -> """{"login":"ada","id":7}"""
            }.toByteArray()
            // As GitHub does: with a length, and without one.
            x.sendResponseHeaders(if (at == "/repos/ada/gone") 404 else 200, if (seen.size % 2 == 0) said.size.toLong() else 0)
            x.responseBody.use { it.write(said) }
        }
        start()
    }
    private var key: GitKey? = GitKey(TOKEN, emptySet())
    private val needed = CopyOnWriteArrayList<String>()
    private val gate = GitGate({ key }, { repo, writes, own -> needed += "'$repo' $writes $own" }) { URL(it.replace(Regex("https://(api|uploads)\\.github\\.com"), "http://127.0.0.1:${hub.address.port}")).openConnection() as HttpURLConnection }
    private val program = File(dir, "app/gh").apply { parentFile.mkdirs(); writeText(File("src/main/resources/linux/gh").readText()); setExecutable(true) }

    @After fun end() { gate.close(); hub.stop(0); dir.deleteRecursivelyNoFollow() }

    private fun gh(command: String, base: String = gate.ownBase): Pair<String, Int> {
        File(dir, "gitconfig").writeText(gitConfig(base, GitUser("ada", 7)))
        val p = ProcessBuilder("bash", "-c", command).directory(dir).redirectErrorStream(true).apply {
            environment().keys.removeAll { it.startsWith("GH_") || it.startsWith("GITHUB_") || it == "XDG_CONFIG_HOME" }
            environment().putAll(mapOf("HOME" to dir.path, "GIT_CONFIG_SYSTEM" to File(dir, "gitconfig").path, "TMPDIR" to File(dir, "tmp").apply { mkdirs() }.path, "PATH" to "${program.parent}:${System.getenv("PATH")}"))
        }.start()
        // One that never ends is a failure, not a wait.
        val over = Thread { if (!p.waitFor(40, java.util.concurrent.TimeUnit.SECONDS)) { p.descendants().forEach { it.destroyForcibly() }; p.destroyForcibly() } }.apply { isDaemon = true; start() }
        val out = p.inputStream.bufferedReader().readText()
        return (out.trim() to p.waitFor()).also { over.interrupt() }
    }
    private fun real() = assumeTrue("needs gh", ProcessBuilder("bash", "-c", "type -P gh").start().waitFor() == 0)

    @Test fun theUsersConnectionIsGhs() {
        real()
        gh("gh auth status").let { (out, code) -> assertEquals(out, 0, code); assertTrue(out, "Logged in to github.com" in out && "ada" in out) }
        assertEquals("ada" to 0, gh("gh api user --jq .login"))
        gh("gh repo list").let { (out, code) -> assertEquals(out, 0, code); assertTrue(out, out.startsWith("ada/n")) }
        assertEquals("every page" , "ada/r1\nada/r2\nada/r3" to 0, gh("gh api --paginate user/repos --jq '.[].full_name'"))
        gh("gh api repos/ada/gone").let { (out, code) -> assertEquals(1, code); assertTrue(out, "Not Found" in out) }
        assertEquals(0, gh("gh api -X DELETE repos/ada/n").second)
        assertEquals(0, gh("head -c 3000000 /dev/zero | gh api -X POST repos/ada/n/issues --input -").second)
        assertTrue(seen.last(), seen.last().endsWith(" 3000000"))
        assertEquals("a change, by the user", 0, gh("gh api graphql -f query='mutation { a }'").second)
        // The key went to GitHub, and is nowhere in here; nothing is left behind.
        assertTrue(seen.toString(), seen.all { " token $TOKEN " in it })
        assertEquals(1, gh("env | grep $TOKEN || grep -r $TOKEN . --include='*'").second)
        assertEquals(emptyList<String>(), File(dir, "tmp").list()!!.toList())
        assertTrue(needed.isEmpty())
    }

    @Test fun theAssistantOnlyReadsWithIt() {
        real()
        assertEquals("ada" to 0, gh("gh api user --jq .login", gate.base))
        gh("gh repo list", gate.base).let { (out, code) -> assertEquals(out, 0, code); assertTrue(out, out.startsWith("ada/n")) }
        seen.clear()
        for (c in listOf("gh api -X DELETE repos/ada/n", "gh api repos/ada/n/issues -f title=x", "gh api -X PUT user/starred/a/b", "gh api graphql -f query='mutation { a }'", "gh api graphql -f query='query A { a } mutation B { b }' -f operationName=B", "gh repo create ada/x --private"))
            gh(c, gate.base).let { (out, code) -> assertTrue("$c: $out", code != 0 && "the Assistant only reads GitHub" in out) }
        assertFalse(seen.toString(), seen.any { !it.startsWith("POST /graphql") && !it.startsWith("GET ") })
    }

    @Test fun notConnectedSaysSoAndTheAppAsks() {
        real()
        key = null
        gh("gh repo list").let { (out, code) -> assertTrue(out, code != 0 && "GitHub isn't connected yet" in out) }
        assertEquals("'' false true", needed.first())
        assertTrue(seen.isEmpty())
    }

    /** A sign-in made in one note is that note's, and comes first; so does a token the user set. */
    @Test fun theUsersOwnSignInComesFirst() {
        File(dir, "bin").mkdirs()
        File(dir, "bin/gh").apply { writeText("#!/bin/bash\necho \"real: \$* config=\${GH_CONFIG_DIR:-none}\"; exit 3\n"); setExecutable(true) }
        val by = "PATH=${program.parent}:${dir.path}/bin:\$PATH"
        assertTrue(gh("$by gh repo list").let { it.second == 3 && "real: repo list config=${dir.path}/tmp/gh-" in it.first })
        assertEquals("real: auth login config=none" to 3, gh("$by gh auth login"))
        assertEquals("real: repo list config=none" to 3, gh("$by GH_TOKEN=x gh repo list"))
        File(dir, ".config/gh").mkdirs(); File(dir, ".config/gh/hosts.yml").writeText("github.com:\n    oauth_token: mine\n")
        assertEquals("real: repo list config=none" to 3, gh("$by gh repo list"))
        assertEquals("the child ended by a signal", 143, File(dir, ".config/gh/hosts.yml").delete().let { File(dir, "bin/gh").writeText("#!/bin/bash\nkill -TERM \$\$; sleep 1\n"); gh("$by gh repo list").second })
    }

    private companion object { const val TOKEN = "gho_SecretOfTheUser0123456789" }
}
