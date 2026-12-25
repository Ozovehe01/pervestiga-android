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
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZInputStream
import org.tukaani.xz.XZOutputStream

// The workspace's Linux with the build machine's PRoot and the same system the phone gets
// (scripts/fetch-linux.sh). The phone's own PRoot is tested on Android (androidTest LinuxTest).
class LinuxBoxTest {
    companion object {
        private val dir = Files.createTempDirectory("box").toFile()
        private lateinit var box: LinuxBox
        @BeforeClass @JvmStatic fun setUp() {
            box = testBox(File(dir, "linux"))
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
        val (out, end) = sh("echo hi > a.txt; cat a.txt; cat /etc/debian_version; echo oops >&2; exit 3")
        assertTrue(out, out.startsWith("hi\n13.") && out.endsWith("oops\n"))
        assertEquals(3, end.exit)
        assertEquals("hi\n", File(work, "a.txt").readText())
    }

    /** What a command left running ends with it, also what went its own way and what asks not to be looked into. */
    @Test fun nothingIsLeftRunning() {
        val (out, end) = sh("setsid sleep 71931 >/dev/null 2>&1 & (sleep 71932 >/dev/null 2>&1 &); python3 -c 'import ctypes,os,time; ctypes.CDLL(None).prctl(4,0); os.fork() or (os.setsid(), time.sleep(71933))' >/dev/null 2>&1 & sleep 1; echo done")
        assertEquals("done\n", out); assertEquals(0, end.exit)
        assertTrue(end.elapsedMs < 10_000)
        val left = File("/proc").list()!!.filter { it.toIntOrNull() != null }.mapNotNull { runCatching { File("/proc/$it/cmdline").readText().replace('\u0000', ' ') }.getOrNull() }.filter { "7193" in it }
        assertEquals(emptyList<String>(), left)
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

    @Test fun aProgramInATerminalTalksToAPerson() = runBlocking {
        val keys = Channel<String>(8); val out = StringBuilder()
        keys.send("Ada\r")
        val end = box.run("python3 -c 'import os,sys; print(sys.stdin.isatty(), os.get_terminal_size()); print(\"hello\", input(\"name? \"))'; cd /tmp; exit 3", work, timeoutMs = 20_000, input = keys, tty = app.pervestiga.core.Tty(61, 17)) { out.append(it) }
        assertTrue(out.toString(), "True os.terminal_size(columns=61, lines=17)" in out && "hello Ada" in out)
        assertEquals(3, end.exit); assertEquals("/tmp", end.cwd)
    }

    @Test fun controlCStopsWhatRunsInATerminal() = runBlocking {
        val keys = Channel<String>(8); val out = StringBuilder()
        val job = launch(Dispatchers.IO) { delay(1_500); keys.send("\u0003") }
        val end = box.run("sleep 30; echo after", work, timeoutMs = 20_000, input = keys, tty = app.pervestiga.core.Tty(80, 24)) { out.append(it) }
        job.join()
        assertTrue("$out $end", end.elapsedMs < 8_000 && !end.timedOut)
    }

    /** What a person sets up in one command is there in the next: folders, variables, functions and an environment. */
    @Test fun anEnvironmentIsMadeUsedAndLeft() {
        var kept = ""; var at = "/work"
        fun next(c: String): String = runBlocking {
            val out = StringBuilder(); val e = box.run(c, work, at, 60_000, kept = kept) { out.append(it) }
            assertEquals("$c: $out", 0, e.exit); kept = e.kept; at = e.cwd; out.toString()
        }
        next("python3 -m venv --without-pip env && . env/bin/activate && alias hi='echo hi there' && twice() { echo $1 $1; }")
        assertEquals("/work/env/bin/python3\nhi there\nx x\n", next("command -v python3; hi; twice x"))
        next("n=$'two\\nlines'; alone=5")
        assertEquals("two\nlines5\n", next("printf '%s%s\\n' \"\$n\" \"\$alone\""))
        assertEquals("/usr/local/bin/python3\n", next("deactivate; command -v python3"))
    }

    /** Needs the network. */
    @Test fun whatIsMissingInstallsItself() {
        File("/etc/ssl/certs/ca-certificates.crt").takeIf { it.isFile }?.copyTo(File(box.root, "etc/ssl/certs/ca-certificates.crt"), overwrite = true)
        val net = listOf("http_proxy", "https_proxy").mapNotNull { k -> System.getenv(k.uppercase())?.let { "export $k=$it; " } }.joinToString("")
        val (out, end) = sh(net + "pip install -q cowsay && python3 -c 'import cowsay; print(cowsay.__name__)' && sudo tree --version && command -v tree && nosuchthing", timeoutMs = 240_000)
        assumeTrue("no network: $out", "couldn't be reached" !in out && "Temporary failure" !in out)
        assertTrue(out, "cowsay\nInstalling tree…" in out && "/usr/bin/tree" in out && "nosuchthing: command not found" in out)
        assertEquals(127, end.exit)
    }

    /** Needs the network. npm comes with Node.js in one download, not as Debian's hundreds of packages, and says how far it is. */
    @Test fun npmIsOneDownload() {
        File("/etc/ssl/certs/ca-certificates.crt").takeIf { it.isFile }?.copyTo(File(box.root, "etc/ssl/certs/ca-certificates.crt"), overwrite = true)
        val net = listOf("http_proxy", "https_proxy").mapNotNull { k -> System.getenv(k.uppercase())?.let { "export $k=$it; " } }.joinToString("")
        val out = StringBuilder()
        val end = runBlocking { box.run(net + "npm --version && command -v node npm npx; cat /tmp/.pv-node; ls /var/lib/dpkg/info | grep -c '^node-'", work, timeoutMs = 240_000, input = Channel(1), tty = app.pervestiga.core.Tty(80, 24)) { synchronized(out) { out.append(it) } } }
        assumeTrue("no network: $out", "urlopen error" !in out && "Temporary failure" !in out)
        assertTrue("$out $end", "Installing npm… 50%" in out && "/usr/local/bin/node" in out && "/usr/local/bin/npx" in out && out.trim().endsWith("0"))
    }

    @Test fun aCommandThatReadsNothingEndsAtOnce() { assertEquals(0, sh("cat", timeoutMs = 10_000).second.exit) }

    private fun tar(vararg entries: Triple<String, Char, String>): ByteArray {
        val out = ByteArrayOutputStream()
        XZOutputStream(out, LZMA2Options(1)).use { gz ->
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

    /** Neither an update that packs the system another way nor the first one that writes its mark this way takes away what the user installed. */
    @Test fun anUpdateKeepsWhatWasInstalled() {
        val home = File(work, "machine")
        fun packed(level: Int) = File(work, "image-$level").apply { XZInputStream(tar(Triple("etc/apt/apt.conf.d/x", '0', "a".repeat(9000))).inputStream()).use { from -> XZOutputStream(outputStream(), LZMA2Options(level)).use { from.copyTo(it) } } }
        fun app(image: File) = LinuxBox(File("/bin/true"), emptyMap(), emptyList(), image, home, { _, _ -> })
        app(packed(1)).prepare()
        val installed = File(home, "root/usr/local/bin/mine").apply { parentFile.mkdirs(); writeText("x") }
        assertTrue(app(packed(4)).ready)
        File(home, "made").writeText("41263946-2") // as versions before wrote it
        app(packed(4)).run { assertTrue(ready); prepare() }
        assertTrue(installed.isFile)
        // Another system does come in place of it.
        // The files with several names stay where the notes' own folders have them, also when it was stopped half way or all was reset.
        File(home, "root/.l2s").mkdirs(); File(home, "root/.l2s/.l2s.a").writeText("a"); File(home, "shared").mkdirs(); File(home, "shared/.l2s.b").writeText("b")
        File(home, "made").writeText("system 1-2")
        app(packed(4)).run { assertFalse(ready); prepare(); assertTrue(ready) }
        assertFalse(installed.exists())
        fun shared() = File(home, "root/.l2s").list().orEmpty().sorted()
        assertEquals(listOf(".l2s.a", ".l2s.b"), shared())
        app(packed(4)).run { reset(); assertFalse(root.exists()); prepare() }
        assertEquals(listOf(".l2s.a", ".l2s.b"), shared())
    }

    /** Files with several names as earlier versions kept them, beside the first name: all of them in one place, with nothing lost when it is stopped anywhere. */
    @Test fun sharedFilesOfEarlierVersionsAreGathered() {
        val notes = File(work, "notes"); val store = File(work, "root/.l2s")
        fun link(at: String, to: String) { val p = File(work, at).apply { parentFile.mkdirs() }; assertEquals(0, ProcessBuilder("ln", "-s", to, p.path).start().waitFor()) }
        fun old(dir: String, name: String, text: String, count: String, vararg names: String) {
            File(work, dir).mkdirs(); File(work, "$dir/.l2s.$name.0002").writeText(text)
            link("$dir/.l2s.$name", "${work.canonicalPath}/$dir$count/.l2s.$name.0002")
            for (n in names) link(n, "${work.canonicalPath}/$dir/.l2s.$name")
        }
        old("notes/a/home/c", "x.1a0001", "x", "", "notes/a/home/c/x", "notes/a/work/x")
        old("notes/b", "y.2b0001", "y", "/.//.", "notes/b/y1", "notes/b/y2", "notes/b/y3", "root/usr/y4", "root/usr/y5")
        old("notes/b", "z.3c0001", "z", "/./", "notes/b/z1", "notes/b/z2")
        // Stopped before: the link is there and the file isn't yet; and the file is there and its names don't know yet.
        old("notes/c", "s.4d0001", "s", "", "notes/c/s1", "notes/c/s2"); link("root/.l2s/.l2s.s.4d0001", "${store.canonicalPath}/.l2s.s.4d0001.0002")
        old("notes/c", "t.5e0001", "t", "", "notes/c/t1", "notes/c/t2"); link("root/.l2s/.l2s.t.5e0001", "${store.canonicalPath}/.l2s.t.5e0001.0002"); File(work, "notes/c/.l2s.t.5e0001.0002").renameTo(File(store, ".l2s.t.5e0001.0002"))
        link("notes/b/mine", "y1"); link("notes/b/nowhere", "/not/there")
        repeat(2) {
            gatherShared(listOf(File(work, "root"), notes), store)
            assertEquals(listOf("s.4d0001.0002", "t.5e0001.0002", "x.1a0001.0002", "y.2b0001.0005", "z.3c0001.0002"), store.list()!!.filter { it.count { c -> c == '.' } == 4 }.map { it.removePrefix(".l2s.") }.sorted())
            assertEquals(emptyList<String>(), notes.walkTopDown().filter { it.name.startsWith(".l2s.") || it.name == ".pv-link" }.map { it.path }.toList())
        }
        File(work, "notes/a/home").deleteRecursivelyNoFollow()
        for (n in listOf("notes/a/work/x", "notes/b/y1", "notes/b/y2", "notes/b/y3", "root/usr/y4", "root/usr/y5", "notes/b/mine", "notes/b/z1", "notes/b/z2", "notes/c/s1", "notes/c/s2", "notes/c/t1", "notes/c/t2"))
            assertEquals(n, if (n.endsWith("mine")) "y" else n.substringAfterLast('/').take(1), File(work, n).readText())
    }

    @Test fun anArchiveCantWriteOutsideItsFolder() {
        val into = File(work, "into"); val outside = File(work, "outside").apply { mkdirs() }
        for (bad in listOf(tar(Triple("../x", '0', "a")), tar(Triple("l", '2', outside.path), Triple("l/x", '0', "a")))) {
            assertTrue(runCatching { untar(bad.inputStream(), into) }.exceptionOrNull() is IOException)
        }
        assertFalse(File(work, "x").exists()); assertEquals(0, outside.list()!!.size)
    }
}
