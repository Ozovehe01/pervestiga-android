package app.pervestiga.core

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The Assistant in a note that is a folder on the user's own computer. */
class AgentComputerTest {
    private val tmp = Files.createTempDirectory("computer").toFile()
    @After fun gone() { tmp.deleteRecursively() }
    private val folder = File(tmp, "Note").apply { mkdirs() }
    private fun put(path: String, text: String) = File(folder, path).apply { parentFile!!.mkdirs() }.writeText(text)
    private fun text(path: String) = File(folder, path).takeIf { it.isFile }?.readText()

    private inner class Mine : OwnComputer {
        val space = Workspace(File(tmp, "own"), files = folder, leaves = { leftOut(it) || it.startsWith("results") }, maxPoint = 1_000)
        val ran = mutableListOf<String>()
        private fun since(mark: String?) = mark?.let { m -> space.changedSince(m.toLong()).map { MachineFileChange(it.path, it.kind.name.lowercase()) } }
        override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?): ShellOutput {
            ran += command
            put("made.txt", command)
            return ShellOutput("p1", "ok\n", 3, JobEnd(0, "", 0.1), folder.path, emptyList(), since(mark))
        }
        override suspend fun type(job: String, text: String) {}
        override suspend fun poll(job: String, at: Long, wait: Double, mark: String?) = ShellOutput(job)
        override suspend fun stop(job: String) = ShellOutput(job)
        override suspend fun jobs() = TerminalNow()
        override suspend fun read(path: String, line: Int?) = MachineText("x", 1, path)
        override suspend fun write(path: String, text: String): MachineWrote { put(path, text); return MachineWrote(File(folder, path).path, true, "", text, 1) }
        override suspend fun edit(path: String, find: String, replace: String, all: Boolean) = MachineEdited(path, 1, 1)
        override suspend fun mark(label: String) = space.checkpoint(label).id.toString()
        override suspend fun undo(mark: String, only: List<String>) { space.putBack(mark.toLong(), only.toSet()) }
        override fun inside(path: String) = File(path).takeIf { it.path.startsWith(folder.path + File.separator) }?.relativeTo(folder)?.invariantSeparatorsPath
        override suspend fun during(mark: String?, run: suspend () -> Unit): List<MachineFileChange> { run(); return since(mark).orEmpty() }
    }

    private inner class Note(val yes: Boolean = true) : AgentNote {
        val mine = Mine()
        var cells = listOf<Cell>()
        val asked = mutableListOf<String>()
        var kept: String? = null
        override val machines = Machines(null, mine)
        override suspend fun computer() = ComputerAccess("Windows", "Windows PowerShell", kept)
        override suspend fun standards(card: String) { kept = card }
        override suspend fun allows(call: AgentCall, cell: Cell?, away: Boolean) = yes.also { asked += "${call.tool} ${cell?.id ?: call.command ?: call.path} $away" }
        override val elsewhere get() = "in the cloud"
        override fun runsWhere(language: String, code: String, asked: String?, again: Boolean) = if (language != "python" || (asked == "server" && !again)) "server" else null
        override suspend fun read() = Triple("t", "", cells)
        override suspend fun add(language: String, code: String): String { cells = cells + Cell("c${cells.size + 1}", "", "n", "", language, code, cells.size, createdAt = "", updatedAt = ""); return cells.last().id }
        override suspend fun setCode(id: String, code: String) { cells = cells.map { if (it.id == id) it.copy(content = code) else it } }
        override suspend fun run(id: String, where: String?, gpuOk: Boolean) {
            if (where == null) put("model.bin", "weights")
            cells = cells.map { if (it.id == id) it.copy(lastRun = LastRun(RunOutcome.Ok, "done", "", null, null, 5, where ?: "computer", codeHash(it.content), "")) else it }
        }
        override suspend fun remove(id: String) { cells = cells.filter { it.id != id } }
        override suspend fun setBody(text: String) {}
    }

    @Test fun saysWhatComputerItIsOnAndKeepsWhatTheRefereeFound() = runBlocking {
        val note = Note()
        val asked = mutableListOf<AgentRequest>()
        runAgent("go", note, { r -> asked += r; if (asked.size == 1) AgentReply("", listOf(AgentCall("shell", command = "dir")), done = false, standards = "aim at 0.9") else AgentReply("Done.", finished = true) }, {}, AgentUndo())
        assertEquals(ComputerAccess("Windows", "Windows PowerShell"), asked[0].computer)
        assertEquals("aim at 0.9", asked[1].computer?.memory) // read again for each step
        assertNull(asked[0].machine); assertNull(asked[0].phoneMachine); assertEquals(true, asked[0].typing)
    }

    @Test fun aNoteTheAccountDoesNotHaveBringsItsOwnMemory() = runBlocking {
        var memory: String? = null
        val note = object : AgentNote by Note() {
            override val id = "here"
            override suspend fun keeps() = KeptMemory(memory)
            override suspend fun keep(text: String) { memory = text }
        }
        val asked = mutableListOf<AgentRequest>()
        runAgent("go", note, { r -> asked += r; if (asked.size == 1) AgentReply("", listOf(AgentCall("shell", command = "dir")), done = false, memory = "Goal: x") else AgentReply("Done.", finished = true) }, {}, AgentUndo())
        assertEquals("Goal: x", memory)
        assertEquals(listOf(KeptMemory(null), KeptMemory("Goal: x")), asked.map { it.keeps })
        assertTrue("the account is never asked about it", asked.all { it.noteId == null })
    }

    @Test fun undoPutsTheFolderBackAndLeavesTheRest() = runBlocking {
        put("made.txt", "mine"); put("data/a.csv", "1"); put("results/fig.png", "x"); File(folder, "models").mkdirs()
        val note = Note(); val undo = AgentUndo()
        makeCall(AgentCall("shell", command = "echo"), note, undo)
        makeCall(AgentCall("write_file", path = "models/new.py", text = "print(1)"), note, undo)
        note.add("python", "x"); makeCall(AgentCall("run_cell", cell = 1), note, undo)
        assertEquals(listOf("made.txt", "models/new.py", "model.bin"), undo.machines.getValue(Machines.PHONE).files)
        put("results/fig.png", "y"); put("mine-since.txt", "hello")
        undoAgent(note, undo)
        assertEquals("mine", text("made.txt")); assertNull(text("models/new.py")); assertNull(text("model.bin"))
        assertEquals("y", text("results/fig.png")); assertEquals("hello", text("mine-since.txt"))
        assertTrue("a folder that was there empty stays", File(folder, "models").isDirectory)
    }

    @Test fun nothingRunsThatTheUserDidNotAllow() = runBlocking {
        val note = Note(yes = false); val undo = AgentUndo()
        note.add("python", "x"); note.add("r", "y")
        val (said, shown) = makeCall(AgentCall("shell", command = "del /q *", about = "Clear the folder"), note, undo)
        assertTrue(said, said.startsWith("Not done: the user didn't allow it"))
        assertEquals("Clear the folder · not allowed", shown.text)
        makeCall(AgentCall("run_cell", cell = 1), note, undo); makeCall(AgentCall("run_cell", cell = 2), note, undo)
        assertEquals(listOf("shell del /q * false", "run_cell c1 false", "run_cell c2 true"), note.asked)
        assertTrue(note.mine.ran.isEmpty()); assertTrue(note.cells.all { it.lastRun == null }); assertTrue(undo.isEmpty)
    }

    @Test fun theCloudIsCalledSo() = runBlocking {
        val note = Note(); note.add("r", "y")
        assertTrue(makeCall(AgentCall("run_cell", cell = 1), note, AgentUndo()).second.text.startsWith("Ran cell 1 in the cloud"))
    }

    @Test fun whatIsTooMuchToKeepIsSaidToStay() {
        put("small", "a"); put("big", "b".repeat(2_000))
        val space = Mine().space
        val at = space.checkpoint("x").id
        put("small", "changed"); put("big", "c".repeat(2_001))
        assertEquals(setOf("small", "big"), space.changedSince(at).map { it.path }.toSet())
        assertEquals(listOf("big"), space.putBack(at))
        assertEquals("a", text("small")); assertFalse(text("big")!!.startsWith("b"))
    }
}
