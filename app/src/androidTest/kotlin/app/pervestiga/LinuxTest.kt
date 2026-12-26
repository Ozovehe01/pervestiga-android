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
    private val box = LinuxBox.android(File(context.applicationInfo.nativeLibraryDir), File(context.filesDir, "linux"), android.os.Process::sendSignal, files = android.os.Environment.getExternalStorageDirectory())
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

    /** Android has no files with two names; made here they are one file still, whichever folder goes, and a file to the app too. */
    @Test fun aFileWithTwoNamesOutlivesItsFirstFolder() {
        assertEquals("one two\n2\n", ok("mkdir q p && printf one > q/a && ln q/a p/b && ln q/a /root/c && printf ' two\n' >> /root/c && rm -rf q && cat p/b && stat -c %h p/b"))
        assertEquals("one two\n", File(work, "p/b").readText())
        assertTrue(!app.pervestiga.core.isLink(File(work, "p/b")) && File(work, "p").list()!!.toList() == listOf("b"))
        assertTrue(ok("rm /root/c && mv p p2 && cat p2/b && stat -c %h p2/b").endsWith("two\n1\n"))
    }

    @Test fun theAppsOwnFilesAreNotThere() {
        val secret = File(context.filesDir, "secret.txt").apply { writeText("token") }
        for (c in listOf("cat ${secret.path}", "cat /proc/self/root${secret.path}", "cat /proc/${android.os.Process.myPid()}/root${secret.path}", "ln -s ${secret.path} l; cat l")) {
            val (out, end) = sh(c)
            assertTrue("$c: $out", "token" !in out && end.exit != 0)
        }
        secret.delete()
    }

    /** GitHub itself gives a code for the user to allow Pervestiga with; asking stops when they change their mind. */
    @Test fun gitHubGivesACode() = runBlocking {
        val code = kotlinx.coroutines.CompletableDeferred<String>()
        val said = StringBuilder()
        val asking = async { runCatching { box.askGitHub({ said.append(it).append('\n') }) { code.complete(it) } }.also { r -> r.exceptionOrNull()?.let { code.completeExceptionally(AssertionError("$it: $said")) } } }
        assertTrue(Regex("[A-Z0-9]{4}-[A-Z0-9]{4}").matches(kotlinx.coroutines.withTimeout(300_000) { code.await() }))
        asking.cancel(); runCatching { asking.await() }
        assertTrue(!File(context.filesDir, "linux/github").exists())
    }

    /** GitHub's program goes to GitHub itself by the app's connection. The key here is nobody's, which is what GitHub answers. */
    @Test fun ghGoesByTheAppsConnection() {
        app.pervestiga.engine.GitGate({ app.pervestiga.engine.GitKey("gho_nobodys0000000000000000000000000000", emptySet()) }).let { gate ->
            try {
                val config = app.pervestiga.core.gitConfig(gate.ownBase, app.pervestiga.core.GitUser("nobody"))
                sh("cat > /tmp/gc <<'X'\n$config\nX\nexport GIT_CONFIG_SYSTEM=/tmp/gc PATH=/usr/local/lib/pervestiga/bin/.open:\$PATH; gh --version; gh api user; gh api -X PATCH user -f name=x; gh api -X POST user/repos -f name=x", timeoutMs = 300_000).first
                    .let { assertTrue(it, "gh version" in it && Regex("Bad credentials \\(HTTP 401\\)").findAll(it).count() == 3) }
            } finally { gate.close() }
        }
    }

    @Test fun stopsWhatItStarted() {
        val (_, end) = sh("(sleep 45) & sleep 46", timeoutMs = 2_000)
        assertTrue(end.timedOut && end.elapsedMs < 8_000)
        assertTrue(sh("cat /proc/[0-9]*/cmdline 2>/dev/null | tr '\\0' ' '").first.let { "sleep 45" !in it && "sleep 46" !in it })
    }

    /** Everything a person does at a terminal: installing with pip, apt and by just asking, an environment, git, a server. */
    @Test fun installsAndUsesEverything() {
        assertEquals("4950\n", ok("python3 -c 'print(sum(range(100)))'"))
        // What cells have, a program in the terminal has: installed the first time.
        ok("echo 'import numpy; print(numpy.arange(3).sum())' > sum.py && python3 sum.py", 400_000).let { assertTrue(it, it.trim().endsWith("3") && "Installing numpy (first use only)" in it) }
        ok("pip install modal && modal --version && python3 -c 'import modal, numpy; print(numpy.arange(4).sum())'", 400_000).let { assertTrue(it, it.trim().endsWith("6") && "Successfully installed" in it) }
        // git isn't there (another test may have had it): asking for it installs it (Debian's own installer, dpkg and all).
        sh("apt-get purge -y -qq git", timeoutMs = 200_000)
        ok("git init -q -b main . && git config user.name T && git config user.email t@example.com && echo one > f && git add f && git commit -qm first && echo two >> f && git diff --stat && git commit -qam second && git log --oneline", 400_000)
            .let { assertTrue(it, "Installing git…" in it && "first" in it && "second" in it) }
        assertTrue(ok("git clone -q --depth 1 https://github.com/octocat/Hello-World.git h && ls h", 120_000).contains("README"))
        ok("apt search ^cowsay && sudo apt install tree && tree --version", 300_000).let { assertTrue(it, "configurable talking cow" in it) }
        ok("python3 -m venv env && . env/bin/activate && pip install -q cowsay && python3 -c 'import cowsay, sys; print(sys.prefix)'", 200_000).let { assertTrue(it, "/work/env" in it) }
        // A page served in the workspace opens on the phone (the preview).
        assertTrue(ok("python3 -m http.server 8123 >/dev/null 2>&1 & sleep 3; python3 -c 'import urllib.request as u; print(u.urlopen(\"http://127.0.0.1:8123/f\").read().decode())'; kill %1").contains("two"))
        ok("python3 -c 'import multiprocessing as m; print(m.Lock())'; uptime || true")
    }

    private fun phone(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { s -> s.readBytes().decodeToString() } }
    private fun until(what: String, seconds: Int = 30, ok: () -> Boolean) { repeat(seconds * 4) { if (ok()) return; Thread.sleep(250) }; throw AssertionError("$what didn't happen in $seconds s") }

    /**
     * The user's own files, by just using them: Android's page opens by itself, what is already running has the
     * files the moment they are allowed, and the terminal is back in front. Allowed is not taken back here: Android
     * ends an app it takes that from.
     */
    @Test fun thePhonesFilesAreThereOnceAllowed() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        assumeTrue("allowed before", !android.os.Environment.isExternalStorageManager())
        phone("mkdir -p /sdcard/Download/pv-test"); phone("cp /system/etc/hosts /sdcard/Download/pv-test/theirs.txt")
        fun top() = phone("dumpsys activity activities").lineSequence().filter { "ResumedActivity" in it }.joinToString()
        val screen = android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        InstrumentationRegistry.getInstrumentation().startActivitySync(screen)
        val m = app.pervestiga.run.PhoneMachines.of(context, "files-test")!!
        val tty = app.pervestiga.core.Tty(80, 24)
        fun all(job: String): app.pervestiga.core.ShellOutput = runBlocking { m.poll(job, 0, 1.0) }
        runBlocking {
            // One that is running before anything is allowed, and looks for them by another way than their name.
            val going = m.run("cd /; while ! cat sdcar[d]/Download/pv-test/theirs.txt 2>/dev/null; do sleep 0.3; done; echo FOUND", 1.0, tty = tty)
            until("Android's page", 60) { "settings" in top() }
            assertTrue(all(going.job).done == null)
            val named = m.run("ls /sdcard/Download/pv-test && echo made here > /sdcard/Download/pv-test/ours.txt", 1.0, tty = tty, tab = 2)
            phone("appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
            until("the running program finding them") { all(going.job).let { it.done != null && "FOUND" in it.text } }
            until("the command that waited") { all(named.job).let { it.done?.exit == 0 && "theirs.txt" in it.text } }
            assertEquals("made here\n", phone("cat /sdcard/Download/pv-test/ours.txt"))
            until("the app in front again") { "MainActivity" in top() }
            // And it is a folder as on a computer: everything runs there, a large npm program too.
            suspend fun typed(command: String): String {
                val said = StringBuilder(); var r = m.run(command, 20.0, tty = tty, tab = 3)
                while (true) { said.append(r.text); if (r.done != null) break; r = m.poll(r.job, r.at, 20.0) }
                android.util.Log.i("LinuxTest", "$ $command\n$said\n-> ${r.done}")
                return said.toString()
            }
            assertEquals("/sdcard", typed("pwd").trim())
            for (f in listOf("phone-files.sh", "claude-code.sh", "claude-code.mjs")) m.write("/root/$f", javaClass.classLoader!!.getResource(f)!!.readText())
            typed("bash ~/phone-files.sh /sdcard/Download/pv-test/work").let { assertTrue(it, it.trim().endsWith("ALL GOOD")) }
            typed("bash ~/claude-code.sh /sdcard/Download/pv-test/claude").let { assertTrue(it, "ALL DONE" in it && it.trim().endsWith("print('two')")) }
            assertEquals("print('two')\n", phone("cat /sdcard/Download/pv-test/claude/made.py"))
        }
        phone("rm -r /sdcard/Download/pv-test")
    }

    /** What npm does with each file it stores, many at once: a file must never seem gone while it gets and loses a name. */
    @Test fun aFileKeepsItsNamesWhileManyUseIt() {
        File(work, "names.py").writeText(javaClass.classLoader!!.getResource("names.py")!!.readText())
        assertEquals("fine left: 0\nupdated: new new 2\n", ok("python3 names.py /work 1000", 200_000))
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
