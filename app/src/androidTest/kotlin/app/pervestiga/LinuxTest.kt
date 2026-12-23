package app.pervestiga

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pervestiga.engine.CommandEnd
import app.pervestiga.engine.LinuxBox
import app.pervestiga.engine.deleteRecursivelyNoFollow
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

// The workspace's Linux on real Android, as an ordinary app without root: the programs shipped in the
// APK (scripts/fetch-linux.sh) run, install others, use git and Python, and stop when told to.
@RunWith(AndroidJUnit4::class)
class LinuxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val box = LinuxBox.android(File(context.applicationInfo.nativeLibraryDir), File(context.filesDir, "linux"), android.os.Process::sendSignal)
    private val work = File(context.filesDir, "linux-test").apply { deleteRecursivelyNoFollow(); mkdirs() }

    // The CI's 32-bit run is ARM code translated on an x86 machine, where one program can't trace another.
    @Before fun realChip() = assumeTrue("translated ARM", !(Build.SUPPORTED_ABIS[0].startsWith("x86") && context.applicationInfo.nativeLibraryDir.endsWith("arm")))

    private fun sh(command: String, timeoutMs: Long = 60_000): Pair<String, CommandEnd> = runBlocking {
        val out = StringBuilder()
        val end = box.run(command, work, timeoutMs = timeoutMs) { out.append(it) }
        android.util.Log.i("LinuxTest", "$ $command\n$out\n-> $end")
        out.toString() to end
    }
    private fun ok(command: String, timeoutMs: Long = 60_000): String = sh(command, timeoutMs).let { (out, end) -> assertEquals("$command\n$out", 0, end.exit); out }

    @Test fun runsPrograms() {
        assertTrue(ok("cat /etc/os-release; uname -m; id -u").let { "Debian" in it && it.trim().endsWith("\n0") })
        ok("mkdir -p a/b && echo hi > a/b/c.txt && ln -s c.txt a/b/l && cat a/b/l && ln a/b/c.txt a/b/h && cat a/b/h && mv a/b/h a/x && chmod +x a/x")
        assertEquals("hi\n", File(work, "a/b/c.txt").readText())
        // A script and a program made here run: Android itself wouldn't start either from an app's folder.
        ok("printf '#!/bin/sh\\necho made here\\n' > s.sh && chmod +x s.sh && ./s.sh && cp /bin/echo ./own && ./own copied")
    }

    @Test fun theAppsOwnFilesAreNotThere() {
        val secret = File(context.filesDir, "secret.txt").apply { writeText("token") }
        for (c in listOf("cat ${secret.path}", "cat /proc/self/root${secret.path}", "cat /proc/${android.os.Process.myPid()}/root${secret.path}", "ln -s ${secret.path} l; cat l")) {
            val (out, end) = sh(c)
            assertTrue("$c: $out", "token" !in out && end.exit != 0)
        }
        secret.delete()
    }

    @Test fun stopsWhatItStarted() {
        val (_, end) = sh("(sleep 45) & sleep 46", timeoutMs = 2_000)
        assertTrue(end.timedOut && end.elapsedMs < 8_000)
        assertTrue(sh("cat /proc/[0-9]*/cmdline 2>/dev/null | tr '\\0' ' '").first.let { "sleep 45" !in it && "sleep 46" !in it })
    }

    /** Everything a person does at a terminal: installing with pip, apt and by just asking, an environment, git, a server. */
    @Test fun installsAndUsesEverything() {
        assertEquals("4950\n", ok("python3 -c 'print(sum(range(100)))'"))
        ok("pip install modal && modal --version && pip install numpy && python3 -c 'import modal, numpy; print(numpy.arange(4).sum())'", 400_000).let { assertTrue(it, it.trim().endsWith("6") && "Successfully installed" in it) }
        // git isn't there yet: asking for it installs it (Debian's own installer, dpkg and all).
        ok("git init -q -b main . && git config user.name T && git config user.email t@example.com && echo one > f && git add f && git commit -qm first && echo two >> f && git diff --stat && git commit -qam second && git log --oneline", 400_000)
            .let { assertTrue(it, "Installing git…" in it && "first" in it && "second" in it) }
        assertTrue(ok("git clone -q --depth 1 https://github.com/octocat/Hello-World.git h && ls h", 120_000).contains("README"))
        ok("sudo apt install tree && tree --version", 300_000)
        ok("python3 -m venv env && . env/bin/activate && pip install -q cowsay && python3 -c 'import cowsay, sys; print(sys.prefix)'", 200_000).let { assertTrue(it, "/work/env" in it) }
        // A page served in the workspace opens on the phone (the preview).
        assertTrue(ok("python3 -m http.server 8123 >/dev/null 2>&1 & sleep 3; python3 -c 'import urllib.request as u; print(u.urlopen(\"http://127.0.0.1:8123/f\").read().decode())'; kill %1").contains("two"))
        ok("python3 -c 'import multiprocessing as m; print(m.Lock())'; uptime || true")
    }

    /** A server started in the terminal is at this phone's own address, so its link opens in the phone's browser. */
    @Test fun aServerIsReachedFromThePhone() = runBlocking {
        val server = async(kotlinx.coroutines.Dispatchers.IO) { sh("echo from the terminal > page.txt; timeout 20 python3 -m http.server 8124") }
        val page = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            (0 until 80).firstNotNullOfOrNull {
                runCatching {
                    java.net.Socket("127.0.0.1", 8124).use { s -> s.getOutputStream().write("GET /page.txt HTTP/1.0\r\n\r\n".toByteArray()); s.getInputStream().readBytes().decodeToString() }
                }.getOrNull() ?: run { Thread.sleep(200); null }
            }
        }
        assertTrue("$page", page?.contains("from the terminal") == true)
        server.await(); Unit
    }

    @Test fun aProgramInATerminalAsksAndIsAnswered() = runBlocking {
        val keys = kotlinx.coroutines.channels.Channel<String>(8); val out = StringBuilder()
        keys.send("Ada\r")
        val end = box.run("python3 -c 'import os,sys; print(sys.stdin.isatty(), os.get_terminal_size().columns); print(\"hello\", input(\"name? \"))'", work, timeoutMs = 60_000, input = keys, tty = app.pervestiga.core.Tty(61, 17)) { out.append(it) }
        assertTrue("$out", "True 61" in out && "hello Ada" in out && end.exit == 0)
    }
}
