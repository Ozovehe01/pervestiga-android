package app.pervestiga.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

// The workspace's Linux with the build machine's PRoot and the same Alpine the phone gets
// (scripts/fetch-linux.sh). The phone's own PRoot is tested on Android (androidTest LinuxTest).
class LinuxBoxTest {
    companion object {
        private val dir = Files.createTempDirectory("box").toFile()
        private lateinit var box: LinuxBox
        @BeforeClass @JvmStatic fun setUp() {
            val image = File(System.getProperty("linux.image"))
            val proot = File(System.getProperty("linux.proot"))
            assumeTrue("needs scripts/fetch-linux.sh (and: host)", image.isFile && proot.canExecute())
            box = LinuxBox(proot, emptyMap(), listOf("--kill-on-exit"), image, File(dir, "linux"), { pid, s -> ProcessBuilder("kill", "-$s", "$pid").start().waitFor() })
        }
        @AfterClass @JvmStatic fun tearDown() = dir.deleteRecursivelyNoFollow()
    }

    private val work = Files.createTempDirectory(dir.toPath(), "work").toFile()
    private fun sh(command: String, cwd: String = "/work", timeoutMs: Long? = 60_000): Pair<String, CommandEnd> = runBlocking {
        val out = StringBuilder()
        val end = box.run(command, work, cwd, timeoutMs) { synchronized(out) { out.append(it) } }
        out.toString() to end
    }

    @Test fun deletesFoldersAProgramLocked() {
        sh("mkdir -p a/b; echo x > a/b/c; chmod 000 a/b; chmod 000 a")
        File(work, "a").deleteRecursivelyNoFollow()
        assertFalse(File(work, "a").exists())
    }

    @Test fun runsCommandsInTheWorkspace() {
        val (out, end) = sh("echo hi > a.txt; cat a.txt; cat /etc/alpine-release; echo oops >&2; exit 3")
        assertTrue(out, out.startsWith("hi\n3.") && out.endsWith("oops\n"))
        assertEquals(3, end.exit)
        assertEquals("hi\n", File(work, "a.txt").readText())
    }

    @Test fun theFolderCarriesOver() {
        val (_, end) = sh("mkdir -p 'my files' && cd 'my files'")
        assertEquals("/work/my files", end.cwd)
        assertEquals("/work/my files\n", sh("pwd", end.cwd).first)
        assertEquals("/work\n", sh("pwd", "/work/gone").first) // a folder that isn't there any more
        assertEquals("/work/my files", sh("cd 'my files'; exit 4").second.cwd)
    }

    @Test fun quotesNewlinesAndUnicodeArriveAsWritten() {
        assertEquals("it's \"ok\" \$HOME\nnaïve 日本 🎉\n", sh("cat <<'E'\nit's \"ok\" \$HOME\nnaïve 日本 🎉\nE").first)
    }

    @Test fun theRestOfTheMachineIsNotThere() {
        val secret = File(dir, "secret.txt").apply { writeText("token") }
        for (command in listOf("cat ${secret.path}", "cat /proc/self/root${secret.path}", "cat ../../..${secret.path}", "ln -s ${secret.path} l; cat l", "cat /proc/${ProcessHandle.current().pid()}/root${secret.path}")) {
            val (out, end) = sh(command)
            assertTrue("$command: $out", "token" !in out && end.exit != 0)
        }
    }

    @Test fun theTimeLimitStopsEverythingItStarted() {
        val (out, end) = sh("(sleep 40; echo late > late.txt) & echo started; sleep 41", timeoutMs = 1_500)
        assertEquals("started\n", out)
        assertTrue(end.timedOut); assertNull(end.exit)
        assertTrue("${end.elapsedMs}", end.elapsedMs < 6_000)
        val left = ProcessBuilder("pgrep", "-fx", "sleep 4[01]").start().inputStream.bufferedReader().readText()
        assertEquals("", left)
    }

    @Test fun aProgramThatIgnoresBeingAskedIsStoppedToo() {
        val (_, end) = sh("trap '' INT TERM HUP ABRT; (trap '' INT TERM HUP ABRT; sleep 44) & while :; do sleep 0.2; done", timeoutMs = 1_000)
        assertTrue(end.timedOut)
        assertEquals("", ProcessBuilder("pgrep", "-fx", "sleep 44").start().inputStream.bufferedReader().readText())
    }

    @Test fun cancellingStopsIt() = runBlocking {
        val job = launch(Dispatchers.IO) { box.run("sleep 43", work) {} }
        delay(1_000)
        val asked = System.nanoTime()
        job.cancel(); job.join()
        assertTrue("it waited for the command", System.nanoTime() - asked < 5_000_000_000L)
        assertEquals("", ProcessBuilder("pgrep", "-fx", "sleep 43").start().inputStream.bufferedReader().readText())
    }

    @Test fun typedLinesReachTheProgram() = runBlocking {
        val lines = Channel<String>(4); val out = StringBuilder()
        lines.send("Ada\n")
        val end = box.run("printf 'name? '; read n; echo \"hello \$n\"", work, timeoutMs = 20_000, input = lines) { out.append(it) }
        assertEquals("name? hello Ada\n", out.toString()); assertEquals(0, end.exit)
    }

    @Test fun aCommandThatReadsNothingEndsAtOnce() { assertEquals(0, sh("cat", timeoutMs = 10_000).second.exit) }

    private fun tar(vararg entries: Triple<String, Char, String>): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            for ((name, type, body) in entries) {
                val h = ByteArray(512)
                fun put(at: Int, s: String) = s.toByteArray().copyInto(h, at)
                put(0, name); put(100, "0000644"); put(156, type.toString()); put(257, "ustar")
                if (type == '2') put(157, body)
                val data = if (type == '2') ByteArray(0) else body.toByteArray()
                put(124, data.size.toString(8).padStart(11, '0'))
                gz.write(h); gz.write(data); gz.write(ByteArray((512 - data.size % 512) % 512))
            }
            gz.write(ByteArray(1024))
        }
        return out.toByteArray()
    }

    @Test fun anArchiveCantWriteOutsideItsFolder() {
        val into = File(work, "into"); val outside = File(work, "outside").apply { mkdirs() }
        for (bad in listOf(tar(Triple("../x", '0', "a")), tar(Triple("l", '2', outside.path), Triple("l/x", '0', "a")))) {
            assertTrue(runCatching { untar(bad.inputStream(), into) }.exceptionOrNull() is IOException)
        }
        assertFalse(File(work, "x").exists()); assertEquals(0, outside.list()!!.size)
    }
}
