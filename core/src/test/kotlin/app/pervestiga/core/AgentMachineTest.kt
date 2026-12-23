package app.pervestiga.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentMachineTest {
    private open class Fake(val name: String) : Machine {
        val asked = mutableListOf<String>()
        val agreed = mutableListOf<Boolean?>()
        var out = ShellOutput("1", "hello\n", 6, JobEnd(0, "", 1.2), "/work", emptyList(), listOf(MachineFileChange("a.txt", "added")))
        var more = out
        override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?) = out.also { asked += "run $command $limit $mark"; agreed += gpuOk }
        override suspend fun poll(job: String, at: Long, wait: Double, mark: String?) = more.also { asked += "poll $job $at" }
        override suspend fun type(job: String, text: String) { asked += "type $job $text" }
        override suspend fun stop(job: String) = more.also { asked += "stop $job" }
        override suspend fun jobs() = TerminalNow()
        override suspend fun read(path: String, line: Int?) = MachineText("1\tx", 1, "/work/$path").also { asked += "read $path" }
        override suspend fun write(path: String, text: String) = MachineWrote("/work/$path", true, "", text, 1).also { asked += "write $path" }
        override suspend fun edit(path: String, find: String, replace: String, all: Boolean) = MachineEdited("/work/$path", 1, 3, find, replace)
        override suspend fun mark(label: String) = "m-$name"
        override suspend fun undo(mark: String, only: List<String>) { asked += "undo $mark $only" }
    }
    private class FakePhone : Fake("phone"), PhoneShell {
        val changes = mutableListOf<PhoneChange>()
        override suspend fun onPhone(path: String) = path.takeIf { it.startsWith("Thesis/") }
        override fun changedOnPhone() = changes.toList().also { changes.clear() }
        override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?): ShellOutput {
            if ("Thesis" in command) changes += listOf(PhoneChange("Thesis/a.csv", "o1", "w1"), PhoneChange("Thesis/b.csv", "o2"))
            return super.run(command, wait, limit, mark, tty, tab, gpuOk)
        }
    }
    private class Note(override val machines: Machines?) : AgentNote {
        override suspend fun read() = Triple("t", "", emptyList<Cell>())
        override suspend fun add(language: String, code: String) = "c"
        override suspend fun setCode(id: String, code: String) {}
        override suspend fun run(id: String, where: String?, gpuOk: Boolean) {}
        override suspend fun remove(id: String) {}
        override suspend fun setBody(text: String) {}
    }
    private val cloud = Fake("cloud")
    private val phone = FakePhone()
    private val both = Note(Machines(cloud, phone))

    @Test fun aProgramThatAsksIsTypedTo() = runBlocking {
        val undo = AgentUndo()
        phone.out = ShellOutput("p1", "name? \u001b[6n", 6, null, "/work", listOf("p1"))
        phone.more = ShellOutput("p1", "", 6, null, "/work", listOf("p1"))
        val opened = makeCall(AgentCall("shell", command = "ask", about = "Asking", where = "phone", interactive = true), both, undo).first
        assertTrue(opened, opened.startsWith("Open in a terminal as job p1.") && opened.endsWith("name?"))
        assertTrue("type p1 \u001b[1;7R" in phone.asked)
        phone.more = ShellOutput("p1", "Ada\r\nhello Ada\r\n", 20, JobEnd(0, "", 2.0), "/work")
        val then = makeCall(AgentCall("shell_type", job = "p1", text = "Ada", keys = listOf("enter")), both, undo).first
        assertTrue(then, then.startsWith("Exit code 0") && then.endsWith("name? Ada\nhello Ada"))
        assertTrue("type p1 Ada\r" in phone.asked)
        assertEquals("a\rb\r\u0003\u001b[A\tx", typed("a\nb", listOf("enter", "Ctrl+C", "up", "tab", "x")))
        assertEquals("\u001bOB\u001b", typed("", listOf("down", "Esc"), true))
        assertEquals("\u001b[Z\u001b\r\u001b[1;5D\u001b[F\u001b[5~\u001b[15~\u001b[1;6A\u001bb A", typed("", listOf("shift-tab", "Alt+Enter", "ctrl-left", "End", "PgUp", "F5", "ctrl shift up", "alt-b", "space", "shift-a")))
        assertTrue("There is no key “continue”" in runCatching { typed("", listOf("continue")) }.exceptionOrNull()?.message.orEmpty())
        // Scrolled and clicked as the program takes it.
        val s = Screen(20, 5)
        fun of(key: String) = typed("", listOf(key), false, s)
        fun refused(key: String) = runCatching { of(key) }.exceptionOrNull()?.message.orEmpty()
        assertEquals("\u001b[5~", of("scroll-up"))
        s.feed("\u001b[?1049h\u001b[2;3H日 Yes, go")
        assertEquals("\u001b[B".repeat(10), of("Scroll-Down"))
        assertTrue("doesn’t take clicks" in refused("click:Yes, go"))
        s.feed("\u001b[?1000h\u001b[?1006h")
        assertEquals("\u001b[<0;6;2M\u001b[<0;6;2m", of("click:Yes, go"))
        assertTrue("isn’t on its screen" in refused("click:No"))
    }

    @Test fun whatAPersonWouldSeeIsTold() = runBlocking {
        val undo = AgentUndo()
        // The user's own terminal made it 30 wide: the picture is that wide too.
        phone.out = ShellOutput("p1", "\u001b[?1049h\u001b[1;29Hab\u001b[3;1H\u001b[7m Yes \u001b[m No\u001b]777;open;https://example.com/a\u0007\u001b]52;c;aGVsbG8=\u0007", 6, null, "/work", listOf("p1"), columns = 30, lines = 10)
        phone.more = ShellOutput("p1", "", 6, null, "/work", listOf("p1"))
        val opened = makeCall(AgentCall("shell", command = "ask", about = "Asking", where = "phone", interactive = true), both, undo).first
        assertTrue(opened, "Highlighted: \"Yes\"" in opened && "It asks to open https://example.com/a." in opened && "It copied: hello" in opened && "Cursor: line 3, column 9" in opened)
    }

    @Test fun aProgramThatAsksItsTerminalIsAnswered() {
        val a = TerminalAnswers()
        val size = Tty(80, 24)
        assertEquals("\u001b[?1;2c\u001b[>0;277;0c\u001b[0n\u001b[8;24;80t", a.to("x\u001b[c\u001b[>c\u001b[5n\u001b[18t", size))
        assertEquals("\u001bP>|Pervestiga\u001b\\\u001b[?1000;2\$y\u001b[?999;0\$y", a.to("\u001b[>q\u001b[?1000\$p\u001b[?999\$p", size))
        assertEquals("", a.to("half \u001b]1", size))
        assertEquals("\u001b]11;rgb:0808/0a0a/0b0b\u001b\\", a.to("1;?\u001b\\", size))
        assertEquals("\u001b]11;rgb:e3e3/e9e9/ecec\u001b\\", a.to("\u001b]11;?\u0007", size.copy(light = true)))
        assertEquals("", a.to("\u001b[6n\u001b[31mred\u001b[m", size))
    }

    @Test fun aCommandGoesWhereItIsAsked() = runBlocking {
        val undo = AgentUndo()
        makeCall(AgentCall("shell", command = "ls", about = "Looking", where = "cloud"), both, undo)
        makeCall(AgentCall("shell", command = "pwd", about = "Looking"), both, undo) // the phone when it doesn't say
        assertEquals(listOf("run ls null m-cloud"), cloud.asked)
        assertEquals(listOf("run pwd null m-phone"), phone.asked)
        makeCall(AgentCall("shell_more", job = "p3"), both, undo)
        makeCall(AgentCall("shell_more", job = "4"), both, undo)
        assertEquals("poll p3 0", phone.asked.last())
        assertEquals("poll 4 0", cloud.asked.last())
        makeCall(AgentCall("read_file", path = "/lab/x"), both, undo)
        makeCall(AgentCall("read_file", path = "notes.txt"), both, undo)
        assertEquals("read /lab/x" to "read notes.txt", cloud.asked.last() to phone.asked.last())
        makeCall(AgentCall("shell", command = "ls", where = "phone"), Note(Machines(cloud, null)), undo)
        assertEquals("run ls null m-cloud", cloud.asked.last()) // cloud only: there is one place
    }

    @Test fun whatItSaysOfACommand() = runBlocking {
        val undo = AgentUndo()
        val (result, action) = makeCall(AgentCall("shell", command = "make\nmore", about = "Building it"), both, undo)
        assertEquals("Exit code 0 after 1.2 s.\nFolder: /work\nFiles: added a.txt\nOutput:\nhello", result)
        assertEquals("Building it · 1.2 s · 1 file changed", action.text)
        assertEquals(ActionDetail("terminal", "hello", command = "make\nmore", exit = 0, cwd = "/work"), action.detail)
        assertEquals(KeptMachine("m-phone", listOf("a.txt")), undo.machines["phone"])
        phone.out = ShellOutput("2", "Traceback\nValueError: no\n", 9, JobEnd(1, "", 75.0), "/work")
        assertEquals("make · failed: ValueError: no", makeCall(AgentCall("shell", command = "make"), both, undo).second.text)
    }

    @Test fun changesInAConnectedFolderAreUndoneByTheirOriginals() = runBlocking {
        val undo = AgentUndo()
        val (result, _) = makeCall(AgentCall("shell", command = "tidy Thesis"), both, undo)
        assertTrue(result, "changed Thesis/a.csv, deleted Thesis/b.csv" in result)
        assertEquals(listOf("Thesis/a.csv", "Thesis/b.csv"), undo.files.map { it.path })
        val kept = keptChanges(undo)
        assertEquals(KeptMachine("m-phone", listOf("a.txt")), kept.phoneMachine)
        assertNull(kept.machine)
        assertFalse(kept.isEmpty)
        assertEquals(undo.machines, undoFromKept(kept).machines)
    }

    @Test fun aFileChangedManyTimesIsKeptOnce() {
        val undo = AgentUndo().apply { files += listOf(PhoneChange("a", "first", "1"), PhoneChange("b", null, "2"), PhoneChange("a", "second", "3"), PhoneChange("b", "x", "")) }
        assertEquals(listOf(PhoneChange("a", "first", "3")), keptChanges(undo).files) // b was made and deleted again: nothing to undo
    }

    @Test fun undoPutsBackOnTheMachineItWasOn() = runBlocking {
        val undo = AgentUndo().apply { machines["cloud"] = KeptMachine("m1", listOf("x")); machines["phone"] = KeptMachine("m2", listOf("y")) }
        undoAgent(both, undo)
        assertEquals(listOf("undo m1 [x]") to listOf("undo m2 [y]"), cloud.asked to phone.asked)
        assertTrue(undo.isEmpty)
    }

    @Test fun stoppingStopsTheCommand() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val m = object : Fake("cloud") {
            override suspend fun poll(job: String, at: Long, wait: Double, mark: String?): ShellOutput { waiting.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        }.apply { out = out.copy(done = null) }
        val lives = mutableListOf<LiveCommand>()
        val work = async(Dispatchers.Default) { makeCall(AgentCall("shell", command = "sleep 99"), Note(Machines(m, null)), AgentUndo()) { lives += it } }
        waiting.await(); work.cancel(); work.join()
        assertEquals("stop 1", m.asked.last())
        assertEquals(LiveCommand("sleep 99", "hello\n"), lives.first())
    }

    @Test fun anotherMachineIsTheClouds() = runBlocking {
        makeCall(AgentCall("shell", command = "gpu 2h python3 train.py"), both, AgentUndo(), gpuOk = true)
        makeCall(AgentCall("shell", command = "on test1 make"), both, AgentUndo())
        makeCall(AgentCall("shell", command = "gpustat"), both, AgentUndo())
        assertEquals(listOf<Boolean?>(true, false), cloud.agreed)
        assertEquals(listOf<Boolean?>(false), phone.agreed)
        val sent = mutableListOf<JsonObject>()
        val m = CloudMachine("n1") { b -> sent += b; buildJsonObject { put("job", "3@gpu"); put("text", ""); put("at", 1); put("cwd", ""); put("done", buildJsonObject { put("exit", 0) }) } as JsonElement }
        m.run("gpu ls", 1.0, gpuOk = true)
        m.jobs()
        assertEquals(JsonPrimitive(true), sent[0]["gpuOk"])
        assertEquals(JsonPrimitive(true), sent[1]["fresh"]) // what it wrote is read again
    }

    @Test fun theCloudIsAskedAsTheServerReadsIt() = runBlocking {
        val sent = mutableListOf<JsonObject>()
        val m = CloudMachine("n1") { b -> sent += b; if (sent.size == 2) throw FriendlyException("no"); buildJsonObject { put("job", "7"); put("text", "x"); put("at", 1); put("cwd", "/lab/work/n1"); put("extra", 1) } as JsonElement }
        m.cellRan()
        assertEquals("7", m.run("ls", 20.0, null, "abc").job)
        assertEquals(Json.parseToJsonElement("""{"note":"n1","op":"run","command":"ls","wait":20.0,"mark":"abc","fresh":true}"""), sent[0])
        m.cellRan()
        runCatching { m.poll("7", 1, 1.0) }
        m.poll("7", 1, 1.0) // the one that failed didn't count
        assertEquals(JsonPrimitive(true), sent[2]["fresh"])
        m.poll("7", 1, 1.0)
        assertFalse("fresh" in sent[3])
    }

    @Test fun outputReadsAsAPersonSeesIt() {
        assertEquals("red\n100%\nend", plainOutput("\u001b[31mred\u001b[0m\r\n10%\r50%\r100%\nend"))
        assertEquals("~/src", shortFolder("/lab/work/abc-1/src"))
        assertEquals("~/Thesis", shortFolder("/work/Thesis"))
        val cut = middleCut((1..500).joinToString("\n") { "line $it" }, 1_000)
        assertTrue(cut.length <= 1_000 && cut.startsWith("line 1\n") && cut.endsWith("line 500") && "lines not shown" in cut)
    }

    @Test fun wordsAndDeedsReadInOrder() {
        val a = AgentAction("a"); val b = AgentAction("b"); val c = AgentAction("c")
        val (said, did) = toldInOrder(AgentState.Done(listOf(AgentDone("", listOf(a)), AgentDone("First", listOf(b)), AgentDone("", listOf(c)), AgentDone("Then", emptyList()), AgentDone("Answer", emptyList()))))
        assertEquals(listOf("First", "Then"), said)
        assertEquals(listOf(null, 0, 0), did.map { it.after })
        assertEquals(listOf(ToldPart.Did(listOf(did[0])), ToldPart.Words("First"), ToldPart.Did(did.drop(1)), ToldPart.Words("Then")), toldParts(said, did))
        assertEquals(listOf(ToldPart.Words("x"), ToldPart.Did(listOf(a))), toldParts(listOf("x"), listOf(a)))
    }

    @Test fun whatItDidBetweenItsWordsReadsAsOneLine() {
        fun ran(tone: String) = AgentAction("Look at the data · 2 s", tone, detail = ActionDetail("terminal", ""))
        assertEquals("Ran 2 commands · changed 1 file · 2 other steps · 1 failed", didLine(listOf(ran("ok"), ran("fail"), AgentAction("Changed fit.py · line 3"), AgentAction("Edited cell 2"), AgentAction("Read note Plan"))))
        assertEquals("Ran 2 cells · read 1 file", didLine(listOf(AgentAction("Ran cell 1 · 2 s"), AgentAction("Ran cell 2 · 1 s"), AgentAction("Read data.csv"))))
        assertEquals("2 steps", didLine(listOf(AgentAction("Checked Data library · 2 files"), AgentAction("Added cell 1 · Python"))))
        assertEquals("w0", toldInOrder(AgentState.Working(List(20) { AgentDone("w$it", emptyList()) }, "")).first.first())
    }

    @Test fun workspaceUndoesOnlyWhatItIsTold() {
        val dir = Files.createTempDirectory("ws").toFile()
        val w = Workspace(dir, maxKept = 10)
        fun f(n: String) = File(w.files, n)
        f("a").writeText("1"); f("b").writeText("2"); f("large").writeText("x".repeat(20))
        val at = w.checkpoint("x").id
        f("a").writeText("11"); f("b").writeText("22"); f("c").writeText("3"); f("large").writeText("y".repeat(30))
        assertEquals(listOf("a", "b", "c", "large"), w.changedSince(at).map { it.path })
        w.putBack(at, setOf("a", "c", "large"))
        assertEquals(listOf("1", "22", false, 30), listOf(f("a").readText(), f("b").readText(), f("c").exists(), f("large").readText().length))
        dir.deleteRecursively()
    }
}
