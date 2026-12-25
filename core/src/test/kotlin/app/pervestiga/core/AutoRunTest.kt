package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AutoRunTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { tmp.newFolder("note") }
    private var cells = listOf<Cell>()
    private var clock = 0
    private var old = 1_000_000L
    private val auto by lazy { AutoRun(dir, null) }

    private fun write(path: String, text: String) = File(dir, path).run { parentFile.mkdirs(); writeText(text); old += 10_000; setLastModified(old) }
    private fun cell(id: String, code: String) { cells = cells + Cell(id, "u", "n", "$id.py", "python", code, cells.size, createdAt = "t", updatedAt = "t"); write("cells/$id.py", code) }
    private fun edit(id: String, code: String) { cells = cells.map { if (it.id == id) it.copy(content = code) else it }; write("cells/$id.py", code) }
    private fun ran(id: String, code: String = cells.first { it.id == id }.content, outcome: RunOutcome = RunOutcome.Ok, where: String = "computer") {
        cells = cells.map { if (it.id == id) it.copy(lastRun = LastRun(outcome, "", "", null, null, 1, where, codeHash(code), "t${clock++}")) else it }
    }
    private fun look(editing: Set<String> = emptySet(), going: Set<String> = emptySet(), written: Set<String> = emptySet()) = auto.look(cells, going, editing, written) { it.language == "python" }
    /** What runs, once it has rested; each of them has run then. */
    private fun next(editing: Set<String> = emptySet(), written: Set<String> = emptySet(), does: (String) -> Unit = {}): List<String> {
        assertEquals(emptyList<String>(), look(editing, written = written).run)
        return look(editing, written = written).run.also { for (id in it) { does(id); ran(id) } }
    }
    private fun userRan(vararg ids: String) { ids.forEach { auto.asked(cells, it); ran(it) }; assertEquals(emptyList<String>(), next()) }

    @Test fun changedCodeRunsAgainOnce() {
        cell("a", "x = 1"); cell("b", "y = 1"); userRan("a", "b")
        edit("a", "x = 2")
        assertEquals(listOf("a"), next())
        assertEquals(emptyList<String>(), next())
    }

    @Test fun nothingRunsBeforeTheUserHasRunSomething() {
        cell("a", "x = 1"); ran("a", "x = 0"); cell("b", "y")
        assertEquals(emptyList<String>(), next(written = setOf("a", "b")))
        assertNull(auto.kept)
        // Then what was there stays as it is, until it changes.
        auto.asked(cells, "b"); ran("b")
        assertEquals(emptyList<String>(), next(written = setOf("a", "b")))
        edit("a", "x = 3")
        assertEquals(listOf("a"), next())
    }

    @Test fun aNewCellFromAFileRunsAndOneBeingTypedDoesnt() {
        cell("a", "x = 1"); userRan("a")
        cell("typed", "import"); cell("file", "print(1)")
        assertEquals(listOf("file"), next(written = setOf("file")))
        assertEquals(emptyList<String>(), next(written = setOf("file")))
    }

    @Test fun nothingRunsWhileItIsWritten() {
        cell("a", "x = 1"); cell("b", "from a import x"); userRan("a", "b")
        edit("a", "x = ")
        assertEquals(emptyList<String>(), next(editing = setOf("a")))
        edit("a", "x = 2"); look(); edit("a", "x = 23") // not at rest yet
        assertEquals(emptyList<String>(), look().run)
        assertEquals(listOf("a", "b"), look().run)
    }

    @Test fun aCellRunsAgainForWhatItImportsAndReads() {
        write("data/x.csv", "1"); write("data/other.csv", "1")
        cell("train", "lr = 1"); cell("plot", "import train"); cell("deep", "import plot"); cell("load", "open('data/x.csv')"); cell("all", "!cat data/x.csv")
        userRan("train", "plot", "deep", "load", "all")
        edit("train", "lr = 2")
        assertEquals(listOf("train", "plot", "deep"), next())
        write("data/x.csv", "2")
        assertEquals(listOf("load", "all"), next())
        write("data/other.csv", "2")
        assertEquals(emptyList<String>(), next())
    }

    @Test fun aChangeRightAfterARunIsSeen() {
        cell("m", "x = 1"); cell("a", "import m"); cell("b", "open('data/x.csv')"); write("data/x.csv", "1")
        for (id in listOf("m", "a", "b")) { auto.asked(cells, id); auto.ended(cells, id, "t$clock"); if (id == "b") write("data/x.csv", "2"); ran(id) }
        write("cells/m.py", "x = 2")
        assertEquals(listOf("a", "b"), next().sorted())
        assertEquals(emptyList<String>(), next())
    }

    @Test fun aFileThatChangesAgainAtOnceIsRunAgain() {
        cell("b", "open('data/x.csv')"); write("data/x.csv", "1"); userRan("b")
        write("data/x.csv", "2"); look(); assertEquals(listOf("b"), look().run)
        auto.ended(cells, "b", "t$clock"); ran("b"); write("data/x.csv", "3")
        assertEquals(listOf("b"), next())
        assertEquals(emptyList<String>(), next())
    }

    @Test fun aChangeWhileCellsRunIsSeen() {
        cell("m", "x = 1"); cell("a", "import m"); cell("b", "open('data/x.csv')"); cell("long", "import m"); write("data/x.csv", "1"); userRan("m", "a", "b", "long")
        // The user runs two; the first has ended when its file changes, and the second is still going when what it imports does.
        auto.asked(cells, "b"); auto.asked(cells, "long"); ran("b"); look(going = setOf("long"))
        write("data/x.csv", "2"); write("cells/m.py", "x = 2"); look(going = setOf("long"))
        ran("long")
        assertEquals(listOf("a", "b", "long"), next().sorted())
        assertEquals(emptyList<String>(), next())
    }

    @Test fun whatAnAutomaticRunImportsChangesWhileItRuns() {
        cell("m", "x = 1"); cell("a", "import m"); userRan("m", "a"); write("cells/m.py", "x = 2")
        assertEquals(listOf("a"), next { look(going = setOf("a")); write("cells/m.py", "x = 3") })
        assertEquals(listOf("a"), next())
        assertEquals(emptyList<String>(), next())
    }

    @Test fun whatACellMakesIsPassedOn() {
        cell("make", "open('data/x.csv', 'w')"); cell("use", "open(\"data/x.csv\")"); write("data/x.csv", "0"); userRan("make", "use")
        edit("make", "open('data/x.csv', 'w')  # 2")
        assertEquals(listOf("make"), next { write("data/x.csv", "1") })
        assertEquals(listOf("use"), next())
        assertEquals(emptyList<String>(), next())
    }

    @Test fun cellsThatChangeEachOthersFilesEnd() {
        cell("a", "'data/a' 'data/b'"); cell("b", "'data/a' 'data/b'"); write("data/a", ""); write("data/b", ""); userRan("a", "b")
        write("data/a", "2")
        var runs = 0
        repeat(20) { runs += next { write("data/$it", "more $runs") }.size }
        assertTrue("$runs runs", runs in 2..6)
        // And from then on it is as before.
        edit("a", "'data/a' ")
        assertEquals(listOf("a"), next())
    }

    @Test fun aCellThatWritesItselfEnds() {
        cell("a", "0"); userRan("a"); edit("a", "1")
        var runs = 0
        repeat(20) { n -> assertEquals(emptyList<String>(), look().run); look().run.forEach { id -> val had = cells.first { it.id == id }.content; edit(id, "again $n"); ran(id, had); runs++ } }
        assertEquals(3, runs)
    }

    @Test fun aRunOfOldCodeIsStopped() {
        cell("a", "1"); userRan("a"); edit("a", "2"); look()
        assertEquals(listOf("a"), look().run)
        assertEquals(emptyList<String>(), look(going = setOf("a")).stop)
        edit("a", "3")
        assertEquals(listOf("a"), look(going = setOf("a")).stop)
        assertEquals(emptyList<String>(), look(going = setOf("a")).stop)
        ran("a", "2", RunOutcome.Stopped)
        assertEquals(listOf("a"), next())
        // One the user started, or stopped, is theirs.
        edit("a", "4"); auto.asked(cells, "a"); assertEquals(emptyList<String>(), look(going = setOf("a")).stop)
        ran("a", outcome = RunOutcome.Stopped); assertEquals(emptyList<String>(), next())
    }

    @Test fun otherMachinesAndHeldCellsAreLeftAlone() {
        cell("a", "1"); cell("cloud", "2"); cell("r", "3"); userRan("a", "r"); ran("cloud", where = "server"); next()
        cells = cells.map { if (it.id == "r") it.copy(language = "r") else it }
        for (id in listOf("a", "cloud", "r")) edit(id, "new")
        auto.hold(cells, setOf("a"))
        assertEquals(emptyList<String>(), next())
        edit("a", "newer")
        assertEquals(listOf("a"), next())
    }

    @Test fun whatChangedWhileTheAppWasClosedIsSeen() {
        cell("a", "open('data/x.csv')"); cell("b", "1"); write("data/x.csv", "1"); userRan("a", "b")
        write("data/x.csv", "2"); edit("b", "2")
        val again = AutoRun(dir, auto.kept)
        again.look(cells, emptySet(), emptySet(), emptySet()) { true }
        assertEquals(listOf("a", "b"), again.look(cells, emptySet(), emptySet(), emptySet()) { true }.run)
    }
}
