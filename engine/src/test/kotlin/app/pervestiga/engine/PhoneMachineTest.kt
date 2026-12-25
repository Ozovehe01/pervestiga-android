package app.pervestiga.engine

import app.pervestiga.core.apply
import app.pervestiga.core.subNotesBelow
import app.pervestiga.core.AgentCall
import app.pervestiga.core.AgentUndo
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.HomeFolder
import app.pervestiga.core.PhoneChange
import app.pervestiga.core.ShellOutput
import app.pervestiga.core.Stamp
import app.pervestiga.core.Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files

// The phone's machine for a note, with the real Linux (this computer's PRoot) and folders on disk standing in for the phone's.
class PhoneMachineTest {
    companion object {
        private val dir = Files.createTempDirectory("machine").toFile()
        private lateinit var box: LinuxBox
        @BeforeClass @JvmStatic fun setUp() {
            val image = File(System.getProperty("linux.image"))
            val proot = File(System.getProperty("linux.proot"))
            assumeTrue("needs scripts/fetch-linux.sh (and: host)", image.isFile && proot.canExecute())
            box = LinuxBox(proot, emptyMap(), listOf("--kill-on-exit"), image, File(dir, "linux"), { pid, s -> ProcessBuilder("kill", "-$s", "$pid").start().waitFor() }, git = { own -> "[user]\n\tname = ${if (own) "Ada" else "gate"}\n" })
            box.prepare()
        }
        /** A command that was just stopped may still be putting its last words away. */
        @AfterClass @JvmStatic fun tearDown() { for (n in 1..20) { if (runCatching { dir.deleteRecursivelyNoFollow() }.isSuccess) return; Thread.sleep(100) }; dir.deleteRecursivelyNoFollow() }
    }

    private val tmp = Files.createTempDirectory(dir.toPath(), "t").toFile()
    private val thesis = File(tmp, "phone/Thesis").apply { mkdirs() }
    private val photos = File(tmp, "phone/Photos").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var readOnly = false
    private var photosSmall = true

    private inner class Disk(val root: File, val name: String, val onChange: (PhoneChange) -> Unit) : HomeFolder {
        override fun files(skip: (String, Boolean) -> Boolean): Map<String, Stamp> = root.walkTopDown().onEnter { it == root || !skip(it.relativeTo(root).path, true) }.filter { it.isFile && !skip(it.relativeTo(root).path, false) }.associate { it.relativeTo(root).path to Stamp(it.length(), it.lastModified()) }
        override fun open(path: String) = File(root, path).inputStream()
        override fun write(path: String, from: File): Stamp {
            val f = File(root, path)
            val had = f.isFile
            f.parentFile!!.mkdirs()
            from.copyTo(f, overwrite = true)
            onChange(PhoneChange("$name/$path", if (had) "kept" else null, "mark"))
            return Stamp(f.length(), f.lastModified())
        }
        override fun delete(path: String) { File(root, path).delete(); onChange(PhoneChange("$name/$path", "kept")) }
    }
    private val copies = mapOf("Thesis" to Workspace(File(tmp, "copies/Thesis")), "Photos" to Workspace(File(tmp, "copies/Photos")))
    private var only: String? = null
    private fun machine(note: String = "n1") = PhoneMachine(box, File(tmp, "notes/$note"), scope, { on ->
        listOf(
            PhoneHome("Photos", true, copies.getValue("Photos"), Disk(photos, "Photos", on)) { photosSmall },
            PhoneHome("Thesis", !readOnly, copies.getValue("Thesis"), Disk(thesis, "Thesis", on)) { true },
        ).filter { only == null || it.name == only }
    })
    private val m = machine()
    private fun sh(command: String, on: PhoneMachine = m, mark: String? = null): ShellOutput = runBlocking {
        var o = on.run(command, 20.0, 60, mark)
        var text = o.text
        while (o.done == null) { o = on.poll(o.job, o.at, 20.0, mark); text += o.text }
        o.copy(text = text)
    }

    @Test fun theShellKeepsItsFolderAndVariables() {
        sh("mkdir -p src && cd src && export NAME='a b' && export TOKEN=\"it's \\\$5\"")
        val o = sh("pwd; echo \"\$NAME|\$TOKEN\"")
        assertEquals("/work/src\na b|it's \$5\n", o.text)
        assertEquals("/work/src", o.cwd)
        // And after the app was closed.
        assertEquals("/work/src\na b\n", sh("pwd; echo \"\$NAME\"", machine()).text)
        assertEquals("/work\n\n", sh("pwd; echo \"\$NAME\"", machine("other")).text) // another note's own
    }

    /** The note and its folder: a command finds the note's files, and what it changes is taken as it goes, not only at its end. */
    @Test fun theNoteIsInStepAroundAndDuringACommand() {
        val dir = File(tmp, "notes/book/work/files")
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val p = PhoneMachine(box, File(tmp, "notes/book"), scope, { emptyList() }, note = {
            val f = File(dir, "cells/train.py")
            if (!f.exists()) { f.parentFile!!.mkdirs(); f.writeText("print(1)\n") } else seen += f.readText().trim()
        })
        assertEquals("print(1)\n", sh("cat cells/train.py", p).text)
        sh("echo 'print(2)' > cells/train.py; sleep 4; echo 'print(3)' > cells/train.py", p)
        assertTrue("$seen", "print(2)" in seen)
        assertEquals("print(3)", seen.last())
        runBlocking { p.write("cells/train.py", "print(4)\n") }
        assertEquals("print(4)", seen.last())
    }

    @Test fun whatACommandOpensOpensOnThePhone() {
        val asked = mutableListOf<List<String>>()
        val sd = File(tmp, "sdcard").apply { mkdirs(); File(this, "a.txt").writeText("on the phone\n") }
        val p = PhoneMachine(box, File(tmp, "notes/bridge"), scope, { emptyList() }, phone = { what, file ->
            asked += what
            if (what.first() == "no") throw app.pervestiga.core.FriendlyException("Not that.")
            PhoneSaid(what.firstOrNull { "://" in it }?.let { "page" } ?: what.joinToString("") { file(it).readText() })
        }, phoneFiles = PhoneFilesHere(sd, { true }))
        val o = sh("echo hi > here.txt; open here.txt /sdcard/a.txt; xdg-open 'https://example.com/?a=1&b=2'; python3 -c 'import webbrowser as w; w.open(\"http://localhost:8000\")'; open no; echo \$?; env -u PV_PHONE xdg-open https://x.y", p)
        assertEquals("hi\non the phone\npage\npage\nNot that.\n1\nOpen this on the phone: https://x.y\n", o.text)
        assertEquals(listOf(listOf("here.txt", "/sdcard/a.txt"), listOf("https://example.com/?a=1&b=2"), listOf("http://localhost:8000"), listOf("no")), asked)
    }

    /** As on a computer: the user's terminal opens where their files are; the Assistant's own work isn't left among them. */
    @Test fun theUsersTerminalOpensInTheirFiles() = runBlocking {
        val sd = File(tmp, "sdcard3").apply { File(this, "Documents/essay").mkdirs(); File(this, "Documents/essay/one.txt").writeText("mine\n") }
        val tty = app.pervestiga.core.Tty(80, 24)
        suspend fun typed(p: PhoneMachine, command: String, tab: Int = 1): ShellOutput { var r = p.run(command, 10.0, tty = tty, tab = tab); while (r.done == null) r = p.poll(r.job, 0, 10.0); return r }
        fun note(name: String) = PhoneMachine(box, File(tmp, "notes/$name"), scope, { emptyList() }, phoneFiles = PhoneFilesHere(sd, { true }))
        val p = note("mine")
        assertEquals("/work\n", sh("pwd", p).text)
        assertEquals("/sdcard", p.jobs().cwd)
        assertEquals(listOf("Documents/"), p.complete("cd Doc").options)
        assertEquals("Documents", typed(p, "ls").text.trim())
        assertEquals("/sdcard/Documents/essay", typed(p, "cd Documents/essay && cat one.txt").cwd)
        // One shell for both from then on, and where the user put it, it stays.
        assertEquals("/sdcard/Documents/essay\n", sh("pwd", p).text)
        assertEquals("/work", typed(p, "cd /work").cwd); assertEquals("/work", typed(note("mine"), "true").cwd)
        assertEquals("/sdcard", typed(p, "true", tab = 2).cwd)
        // Something is there for them in the note's folder: they are where it is.
        val q = note("made"); sh("echo 1 > app.py", q)
        assertEquals("/work", q.jobs().cwd); assertEquals("app.py", typed(q, "ls").text.trim())
    }

    /** Nobody has to know a command for it: looking for the phone's files asks for them, and they are there when it is allowed. */
    @Test fun thePhonesFilesAreAskedForByUsingThem() = runBlocking {
        val sd = File(tmp, "sdcard2/Download").apply { mkdirs(); File(this, "cv.txt").writeText("mine\n") }.parentFile!!
        var open = false; var allow = false
        val asked = mutableListOf<Boolean>()
        val p = PhoneMachine(box, File(tmp, "notes/files"), scope, { emptyList() }, phoneFiles = PhoneFilesHere(sd, { open }) { needed, asking -> asked += needed; if (needed) asking(); if (allow) open = true })
        assertEquals("hi\n", sh("echo hi", p).text); assertEquals(emptyList<Boolean>(), asked)
        // Refused: it says so, and no folder looks empty.
        assertTrue(sh("ls /sdcard/", p).text.trim().endsWith("WAITING FOR ANDROID.txt"))
        assertEquals(listOf(true), asked)
        // A program that is running has them the moment they are opened.
        val going = p.run("while ! cat /sto*age/emulated/0/Download/cv.txt 2>/dev/null; do sleep 0.2; done", 0.5, tty = app.pervestiga.core.Tty(80, 24))
        assertNull(going.done); assertEquals(listOf(true, false), asked)
        open = true; box.phoneFiles(true)
        var o = p.poll(going.job, 0, 10.0); while (o.done == null) o = p.poll(going.job, 0, 10.0)
        assertTrue(o.text, "mine" in o.text)
        assertEquals("mine\n", sh("cd /sdcard/Download && cat cv.txt && echo new > made.txt", p).text)
        assertEquals("new\n", File(sd, "Download/made.txt").readText())
        assertTrue("mine" in p.read("/sdcard/Download/cv.txt").text)
        open = false; allow = true
        assertTrue(sh("cat /sdcard/Download/cv.txt", p).text.endsWith("mine\n")); assertEquals(3, asked.size)
    }

    @Test fun anUpdateOfTheAppBringsNewProgramsToALinuxAlreadySetUp() {
        val tools = File(box.root, "usr/local/lib/pervestiga")
        File(tools, "get").writeText("#!/bin/sh\n# an earlier one\n"); File(tools, "bin/tree").delete()
        File(box.root, "usr/local/installed").writeText("still here")
        assertEquals("/usr/local/lib/pervestiga/bin/tree\nstill here", sh("type -P tree; cat /usr/local/installed").text)
    }

    @Test fun aSignInIsInTheNoteItWasMadeIn() {
        File(box.root, "root/.codex").mkdirs(); File(box.root, "root/.codex/auth").writeText("from before\n") // when the notes shared one
        val one = machine("one"); val two = machine("two")
        assertEquals("from before\n", sh("cat ~/.codex/auth; mkdir -p ~/.config/gh; echo ada > ~/.config/gh/hosts.yml", one).text)
        assertEquals("none\n.bashrc\n", sh("cat ~/.codex/auth ~/.config/gh/hosts.yml 2>/dev/null || echo none; ls -A ~ | head -1", two).text)
        assertTrue("ada" in runBlocking { one.read("~/.config/gh/hosts.yml") }.text)
        // The same one when the app is opened again.
        assertEquals("ada\n", sh("cat ~/.config/gh/hosts.yml", machine("one")).text)
    }

    @Test fun whatTheUserRunsHasTheirOwnSignInAndNothingElseAdded() = runBlocking {
        suspend fun end(command: String, gpuOk: Boolean?): String { var r = m.run(command, 10.0, tty = app.pervestiga.core.Tty(80, 24), gpuOk = gpuOk); while (r.done == null) r = m.poll(r.job, 0, 10.0); return r.text.trim() }
        assertTrue("name = Ada" in end("cat \"\$GIT_CONFIG_SYSTEM\"", null))
        sh("mkdir -p ~/.config/gh; echo x > ~/.config/gh/hosts.yml")
        try {
            assertTrue(end("cat \"\$GIT_CONFIG_SYSTEM\"", null).contains("!gh auth git-credential"))
            assertEquals("none", end("echo \"\${GIT_CONFIG_SYSTEM:-none}\"", false)) // the Assistant's
            assertEquals("", sh("grep -rl 'Kept by Pervestiga' /etc || true").text)
        } finally { sh("rm -rf ~/.config/gh") }
    }

    @Test fun whatIsTypedReachesTheProgram() = runBlocking {
        val first = m.run("read -p 'name? ' n; echo \"hello \$n\"", 1.0, tty = app.pervestiga.core.Tty(80, 24))
        assertNull(first.done)
        m.type(first.job, "Ada\r")
        var o = m.poll(first.job, 0, 10.0)
        while (o.done == null) o = m.poll(first.job, 0, 10.0)
        assertTrue(o.text, "hello Ada" in o.text)
        assertTrue(runCatching { m.type(m.run("sleep 3", 0.1).job, "x") }.isFailure)
    }

    @Test fun tabAndANewSize() = runBlocking {
        sh("cd /tmp && mkdir -p tab && cd tab && touch 'data one.csv' other && PV_LINE_KEPT=1")
        assertEquals(app.pervestiga.core.Completion("da", listOf("data\\ one.csv")), m.complete("cat da"))
        assertTrue("python3" in m.complete("sudo pyth").options)
        assertEquals("/tmp/tab", m.jobs().cwd)
        val first = m.run("trap 'stty size; exit' WINCH; echo ready; while :; do sleep 0.1; done", 0.5, tty = app.pervestiga.core.Tty(80, 24))
        var o = first
        while ("ready" !in o.text) o = m.poll(first.job, 0, 5.0)
        m.type(first.job, "\u001b[8;12;40t")
        while (o.done == null) o = m.poll(first.job, 0, 10.0)
        assertTrue(o.text, "12 40" in o.text)
    }

    @Test fun eachTerminalIsAShellOfItsOwn() = runBlocking {
        suspend fun PhoneMachine.end(o: ShellOutput): ShellOutput { var r = o; while (r.done == null) r = poll(r.job, 0, 10.0); return r }
        val size = app.pervestiga.core.Tty(80, 24)
        sh("cd /tmp && export WHO=one")
        val b = m.end(m.run("pwd; mkdir -p two && cd two && export WHO=two; echo \$WHO", 10.0, tab = 2))
        assertEquals("/work\ntwo\n" to "/work/two", b.text to b.cwd)
        assertEquals("/tmp\none\n", sh("pwd; echo \$WHO").text)
        val going = m.run("sleep 50", 0.3, tty = size, tab = 2)
        assertEquals(listOf(app.pervestiga.core.TerminalTab(2, "/work/two")), m.jobs().tabs)
        assertEquals(listOf(1, 2, 1, 2), m.jobs().jobs.map { it.tab })
        m.clear(1)
        assertEquals(listOf(2, 2) to "/tmp", m.jobs().let { n -> n.jobs.map { it.tab } to n.cwd })
        m.clear(2, close = true)
        assertEquals("stopped", m.poll(going.job, 0, 0.0).done?.why)
        assertEquals(emptyList<Int>() to emptyList<Any>(), m.jobs().let { n -> n.jobs.map { it.tab } to n.tabs })
        assertEquals("/work\n\n", m.end(m.run("pwd; echo \$WHO; cd two", 10.0, tab = 2)).text) // opened again, it is as new
        // The same after the app is closed and opened.
        machine().jobs().let { n -> assertEquals(listOf(2) to listOf(app.pervestiga.core.TerminalTab(2, "/work/two")), n.jobs.map { it.tab } to n.tabs) }
    }

    @Test fun itStartsInTheOneFolderConnected() {
        only = "Thesis"
        File(thesis, "a.txt").writeText("mine\n")
        val one = machine("one")
        assertEquals("/work/Thesis", runBlocking { one.jobs() }.cwd)
        assertEquals("Thesis/a.txt", runBlocking { one.onPhone("a.txt") }) // a file named from there is the user's own
        assertEquals("/work/Thesis\nmine\n", sh("pwd; cat a.txt; echo more >> a.txt", one).text)
        assertEquals("mine\nmore\n", File(thesis, "a.txt").readText())
        // Moved, it stays where it was left.
        sh("cd /work", one)
        assertEquals("/work", runBlocking { machine("one").jobs() }.cwd)
    }

    @Test fun aConnectedFolderIsThereAndChangesAreSavedToIt() {
        File(thesis, "data.csv").writeText("a,b\n1,2\n")
        File(thesis, "old.txt").writeText("x")
        val o = sh("cat Thesis/data.csv && echo 3,4 >> Thesis/data.csv && mkdir -p Thesis/out && echo hi > Thesis/out/r.txt && rm Thesis/old.txt")
        assertEquals("a,b\n1,2\n", o.text)
        assertEquals(0, o.done?.exit)
        assertEquals("a,b\n1,2\n3,4\n", File(thesis, "data.csv").readText())
        assertEquals("hi\n", File(thesis, "out/r.txt").readText())
        assertFalse(File(thesis, "old.txt").exists())
        assertEquals(listOf("Thesis/data.csv" to false, "Thesis/old.txt" to true, "Thesis/out/r.txt" to false), m.changedOnPhone().map { it.path to it.gone }.sortedBy { it.first })
        assertTrue(m.changedOnPhone().isEmpty()) // asking takes them
        // Changed in the phone's own app: there for the next command.
        File(thesis, "data.csv").writeText("new\n")
        assertEquals("new\n", sh("cat Thesis/data.csv").text)
    }

    @Test fun removingTheFolderItselfNeverEmptiesThePhones() {
        File(thesis, "keep.txt").writeText("k")
        sh("ls Thesis")
        copies.getValue("Thesis").files.deleteRecursively()
        assertEquals("keep.txt\n", sh("ls Thesis").text)
        assertTrue(File(thesis, "keep.txt").exists())
    }

    @Test fun aReadOnlyFolderIsSaid() {
        readOnly = true
        File(thesis, "a.txt").writeText("1")
        val o = sh("echo 2 > Thesis/a.txt")
        assertTrue(o.text, "reading only" in o.text && "Thesis/a.txt" in o.text)
        assertEquals("1", File(thesis, "a.txt").readText())
    }

    @Test fun aLargeFolderOpensWhenItIsNamed() {
        photosSmall = false
        File(photos, "p.jpg").writeText("p")
        assertEquals("./Photos\n./Thesis\n", sh("find . -mindepth 1 | sort").text)
        assertEquals("p.jpg\n", sh("ls Photos").text)
        assertEquals("./Photos/p.jpg\n", sh("find . -name '*.jpg'").text) // and it stays open
    }

    @Test fun whatACommandChangedInTheNoteIsKnownAndUndone() = runBlocking {
        sh("echo one > a.txt; echo two > b.txt; echo mine > c.txt")
        val mark = m.mark("before")
        val o = sh("echo ONE > a.txt; rm b.txt; mkdir d; echo new > d/n.txt; echo later > c.txt", mark = mark)
        assertEquals(listOf("a.txt" to "changed", "b.txt" to "deleted", "c.txt" to "changed", "d/n.txt" to "added"), o.files?.map { it.path to it.kind })
        m.undo(mark, listOf("a.txt", "b.txt", "d/n.txt"))
        assertEquals("one\ntwo\nlater\n", sh("cat a.txt b.txt c.txt; ls -d d/n.txt 2>/dev/null").text)
    }

    @Test fun jobsRunSideBySideAndStop() = runBlocking {
        val a = m.run("echo started; sleep 60", 2.0)
        assertNull(a.done)
        assertEquals("started\n", a.text)
        assertEquals("quick\n", sh("echo quick").text)
        assertEquals(listOf(a.job), m.poll(a.job, a.at, 0.0).running)
        val s = m.stop(a.job)
        assertEquals("stopped", s.done?.why)
        assertNull(s.done?.exit)
        assertEquals("limit", m.run("sleep 30", 10.0, limit = 1).done?.why)
        val now = m.jobs()
        assertEquals(listOf("echo started; sleep 60", "echo quick", "sleep 30"), now.jobs.map { it.command })
        assertEquals(3, machine().jobs().jobs.size) // the terminal reads the same when the app is opened again
    }

    @Test fun aProgramIsAnsweredAtOnceAndItsScreenComesBack() = runBlocking {
        val size = app.pervestiga.core.Tty(80, 24)
        // Raw, as such programs read: what this terminal is, its size once it was changed, its ground.
        val first = m.run("stty raw -echo; printf '\\033[c'; head -c 7 | od -An -c; printf '\\033[18t'; head -c 10 | od -An -c; echo ready; read -n 1; printf '\\033[18t'; head -c 10 | od -An -c; printf '\\033[?1049h\\033[?1000h\\033[?1006h\\033[?1007l'; head -c 40000 /dev/zero | tr '\\0' x; sleep 30", 1.0, tty = size)
        var said = first.text
        var at = first.at
        suspend fun until(what: String) { repeat(60) { if (what in said) return; m.poll(first.job, at, 0.5).let { said += it.text; at = it.at } }; throw AssertionError("$what: ${said.take(2_000)}") }
        until("ready")
        assertTrue(said, "[   ?   1   ;   2   c" in said && "8   ;   2   4   ;   8   0   t" in said)
        m.type(first.job, "\u001b[8;12;40t"); delay(300)
        m.type(first.job, "k")
        until("8   ;   1   2   ;   4   0   t")
        repeat(40) { if (m.jobs().jobs.last().cut) return@repeat; delay(100) }
        val now = m.jobs().jobs.last()
        assertEquals(40 to 12, now.columns to now.lines)
        assertTrue(now.text.take(60), now.text.startsWith("\u001b[?1049h\u001b[?1000h\u001b[?1006h\u001b[?1007l"))
        m.stop(first.job); Unit
    }

    @Test fun whatThePhoneEndsIsSaid() = runBlocking {
        val o = sh("sh -c 'kill -9 $$'")
        assertEquals(137, o.done?.exit)
        assertTrue(o.text, "Process killed, most likely by Android's" in o.text)
        // PRoot itself: nothing it ran is left behind, and the next command works.
        val a = m.run("echo on; sleep 61", 2.0)
        fun of(what: String) = ProcessBuilder("pgrep", "-f", what).start().inputStream.bufferedReader().readLines().map(String::toInt)
        val proot = of("^${System.getProperty("linux.proot")}.*${tmp.path}").first()
        ProcessBuilder("kill", "-9", "$proot").start().waitFor()
        var r = m.poll(a.job, a.at, 10.0)
        while (r.done == null) r = m.poll(a.job, r.at, 5.0)
        assertEquals(137, r.done?.exit)
        assertEquals(emptyList<Int>(), of("sleep 61$"))
        assertEquals("fine\n", sh("echo fine").text)
    }

    @Test fun filesAreReadWrittenAndChanged() = runBlocking {
        assertTrue(m.write("src/a.py", "x = 1\ny = 2\n").made)
        assertEquals("1\tx = 1\n2\ty = 2", m.read("src/a.py").text)
        val e = m.edit("/work/src/a.py", "y = 2", "y = 3")
        assertEquals(2, e.line)
        assertEquals("x = 1\ny = 3\n", sh("cat src/a.py").text)
        val no = runCatching { m.edit("src/a.py", "nope", "") }.exceptionOrNull()
        assertTrue(no is FriendlyException && "isn’t in" in no.message!!)
        // Links are followed as in the machine, never out of it.
        sh("ln -s /etc/debian_version rel; ln -s ../../../../../../../../etc/passwd up")
        assertTrue(m.read("rel").text.startsWith("1\t13."))
        assertTrue("root:x:0:0" in m.read("up").text && "debian" !in m.read("up").path)
        assertEquals(File(box.root, "etc/passwd").readText().lines().first(), m.read("up").text.lines().first().substringAfter('\t'))
    }

    @Test fun pathsInAConnectedFolderAreThePhones() = runBlocking {
        assertEquals("Thesis/a.csv", m.onPhone("Thesis/a.csv"))
        assertEquals("Thesis/a.csv", m.onPhone("/work/Thesis/a.csv"))
        assertNull(m.onPhone("notes.txt"))
        assertNull(m.onPhone("/etc/hosts"))
        assertNull(m.onPhone("Thesis/.git/config")) // only in the working copy
        sh("cd Thesis")
        assertEquals("Thesis/a.csv", m.onPhone("a.csv"))
        assertEquals("Thesis/a.csv", m.onPhone("Thesis/a.csv"))
    }

    @Test fun oneThatNeverPausesIsSeenAsItGoes() = runBlocking {
        val first = m.run("while :; do printf .; sleep 0.01; done", 0.5, tty = app.pervestiga.core.Tty(80, 24))
        val began = System.nanoTime()
        assertTrue(m.poll(first.job, first.at, 8.0).text.isNotEmpty())
        assertTrue((System.nanoTime() - began) / 1e9 < 3)
        m.stop(first.job); Unit
    }

    @Test fun whatAProgramToldItsTerminalIsToldAgain() {
        val f = java.io.File.createTempFile("out", "")
        fun modes(s: String) = f.writeText(s).let { PhoneMachine.modesIn(f, f.length()) }
        assertEquals("\u001b[?1049h\u001b[?25l", modes("a\u001b[?1049;2004h\u001b[?25l" + "x".repeat((1 shl 20) - 12) + "\u001b[?2004l"))
        assertEquals("", modes("\u001b[?1049h\u001b[?1h\u001b[?1l\u001b[?1049l"))
        assertEquals("", modes("\u001b[?1049h\u001bc"))
        f.delete()
    }

    @Test fun longOutputComesWholeAndLettersStayWhole() {
        val o = sh("i=0; while [ \$i -lt 9000 ]; do echo \"é日本 \$i\"; i=\$((i+1)); done")
        assertEquals(9000, o.text.trimEnd().lines().size)
        assertFalse('\uFFFD' in o.text)
    }

    @Test fun aSubNoteIsAFolderOfItsNotes() {
        val at = "2026-12-25T10:00:00Z"
        fun note(id: String, title: String, up: String?) = app.pervestiga.core.Note(id, "u", null, up, title, "", null, at, at)
        var d = app.pervestiga.core.LocalData(notes = listOf(note("main", "Main", null), note("sub", "Second try", "main"), note("deep", "Deep", "sub"), note("photos", "Photos", "main")).associateBy { it.id })
        val tree = app.pervestiga.core.SubFolders(File(tmp, "notes"))
        fun step() { for (n in d.notes.values) if (n.deletedAt == null && !tree.lost(n.id)) { File(tree.folder(n.id), "data").mkdirs(); File(tree.folder(n.id), "note.md").let { if (!it.exists()) it.writeText("# ${n.title}\n") }; File(tmp, "notes/${n.id}/note.json").writeText("{}") } }
        val p = PhoneMachine(box, File(tmp, "notes/main"), scope, { on -> listOf(PhoneHome("Photos", true, copies.getValue("Photos"), Disk(photos, "Photos", on)) { true }) },
            { d.subNotesBelow("main").mapValues { tree.folder(it.value) } }, note = { still ->
                if (still) for (op in tree.gather(d, "main", at, "u", { "new" })) d = d.apply(op, at)
                step(); tree.show(d, "main")
            })
        File(photos, "p.txt").writeText("photo\n")
        assertEquals("Photos\nSecond try\ndata\nnote.md\n", sh("cd /work; ls", p).text)
        // What is made in it is the sub-note's, and found from the main note; the user's own folder keeps its name.
        assertEquals("./Second try/Deep/data/y\n./Second try/data/x\nphoto\n", sh("cd /work; echo 1 > 'Second try/data/x'; echo 2 > 'Second try/Deep/data/y'; find . -name x -o -name y | sort; cat Photos/p.txt", p).text)
        assertEquals("1\n", File(tree.folder("sub"), "data/x").readText())
        assertEquals("2\n", File(tree.folder("deep"), "data/y").readText())
        assertEquals("1", runBlocking { p.read("/work/Second try/data/x", null) }.text.trim().substringAfter("\t"))
        // Named again, moved, made and deleted, as folders are.
        sh("cd /work; mv 'Second try' Third; mkdir Made; printf '# Made\\n' > Made/note.md", p)
        assertEquals("Third" to null, d.notes.getValue("sub").let { it.title to it.deletedAt })
        assertEquals("main", d.notes.getValue("new").parentId)
        assertEquals("1\n2\n", sh("cd /work; cat Third/data/x Third/Deep/data/y", p).text)
        sh("cd /work; mv Third/Deep Made/", p)
        assertEquals("new" to "Deep", d.notes.getValue("deep").let { it.parentId to it.title })
        sh("cd /work; rm -r Third", p)
        assertEquals(at, d.notes.getValue("sub").deletedAt)
        assertEquals("Made\nPhotos\ndata\nnote.md\n2\n", sh("cd /work; ls; cat Made/Deep/data/y", p).text)
    }
}
