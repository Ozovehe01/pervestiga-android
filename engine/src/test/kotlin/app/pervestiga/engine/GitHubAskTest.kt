package app.pervestiga.engine

import app.pervestiga.core.FriendlyException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The user's leave asked for on GitHub, with a gh here that says what GitHub's own says. */
class GitHubAskTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun box(login: String): LinuxBox = testBox(File(tmp.root, "linux")).apply {
        prepare()
        File(root, "usr/local/bin/gh").apply {
            writeText("#!/bin/sh\ncase \"$1 $2\" in\n'auth login') echo \"$*\" > /tmp/asked; $login ;;\n'auth token') cat \"\$GH_CONFIG_DIR/hosts.yml\" ;;\nesac\n".replace("\\$", "$"))
            setExecutable(true)
        }
    }
    private val says = "echo '! First copy your one-time code: AB12-CD34' >&2; echo 'Open this URL to continue in your web browser: https://github.com/login/device' >&2"

    @Test fun theKeyComesOutAndNothingStays() {
        val box = box("$says; sleep 1; echo gho_key > \"\$GH_CONFIG_DIR/hosts.yml\"")
        var code = ""
        val said = StringBuilder()
        assertEquals("gho_key", runBlocking { box.askGitHub({ said.append(it) }) { code = it } })
        assertEquals("AB12-CD34", code)
        assertFalse("gho_key" in said)
        assertFalse(File(tmp.root, "linux/github").exists())
        assertTrue("repo" in File(box.root, "tmp/asked").readText())
        assertTrue(File(box.root, "root").walk().filter { it.isFile }.none { "gho_key" in it.readText() })
    }

    @Test fun cancelledThereOrHere() {
        val no = runCatching { runBlocking { box("$says; echo 'failed to authenticate via web browser: access_denied' >&2; exit 1").askGitHub({}) {} } }.exceptionOrNull()
        assertTrue("$no", no is FriendlyException && "cancelled" in no.message!!)
        val box = box("$says; sleep 300")
        runBlocking {
            val shown = CompletableDeferred<String>()
            val asking = launch { box.askGitHub({}) { shown.complete(it) } }
            withTimeout(30_000) { shown.await(); asking.cancelAndJoin() }
        }
        assertFalse(File(tmp.root, "linux/github").exists())
    }
}
