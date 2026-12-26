package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A note and its folder kept in step both ways, with the app's side played by LocalData as in the app. */
class NoteBookTest {
    @get:Rule val tmp = TemporaryFolder()
    private val t0 = "2026-12-24T10:00:00Z"
    private val dir by lazy { File(tmp.root, "note") }
    private val record by lazy { File(tmp.root, "note.json") }
    private var app = LocalData(
        notes = mapOf("n" to Note("n", "u", title = "Warmup", notes = "Does it help?", createdAt = t0, updatedAt = t0)),
        cells = listOf(cell("a", "train.py", "print(1)", 0), cell("b", "", "x <- 2", 1, "r")).associateBy { it.id },
    )
    private var ids = 0

    private fun cell(id: String, name: String, code: String, at: Int, lang: String = "python") = Cell(id, "u", "n", name, lang, code, at, createdAt = t0, updatedAt = t0)
    private fun file(path: String) = File(dir, path)
    private fun ran(printed: String, at: String = t0) = LastRun(RunOutcome.Ok, printed, "", null, null, 5, "browser", "h", at)
    private fun cellNow(id: String) = app.cells[id]
    private fun edit(id: String, code: String) { app = app.copy(cells = app.cells + (id to app.cells.getValue(id).copy(content = code))) }

    /** One look, as the app does it; by default every file has been quiet for a while. */
    private fun step(later: Long = 60_000, stopBeforeFinish: Boolean = false): NoteBook.Step {
        val s = NoteBook(dir, record).look(app.notes.getValue("n"), app.cellsOf("n"), t0, { "new${++ids}" }, System.currentTimeMillis() + later)
        s.changes.forEach { app = app.apply(it, t0) }
        if (!stopBeforeFinish) s.finish()
        return s
    }
    private fun settled() { val s = step(); assertTrue("still ${s.changes}", s.quiet) }

    @Test fun theNoteIsThereAsFiles() {
        step()
        assertEquals("# Warmup\n\nDoes it help?\n", file("note.md").readText())
        assertEquals("print(1)\n", file("cells/train.py").readText())
        assertEquals("x <- 2\n", file("cells/cell-2.r").readText())
        assertTrue(file("data").isDirectory && file("results").isDirectory)
        settled()
    }

    @Test fun whatAProgramWritesReachesTheNote() {
        step()
        file("note.md").writeText("# Warmup sweep\n\nIt does.\n\n# Not the title\n")
        file("cells/train.py").writeText("print(2)\nprint(3)\n")
        step()
        assertEquals("Warmup sweep", app.notes["n"]!!.title)
        assertEquals("It does.\n\n# Not the title", app.notes["n"]!!.notes)
        assertEquals("print(2)\nprint(3)", cellNow("a")!!.content)
        assertEquals("print(2)\nprint(3)\n", file("cells/train.py").readText())
        settled()
    }

    @Test fun aFolderSomeoneWroteIsTakenAsItIs() {
        dir.mkdirs()
        val theirs = "# Week one\nReadings.\n\n\n"
        file("note.md").writeText(theirs)
        app = LocalData(notes = mapOf("n" to NoteBook.from(dir, Note("n", "u", title = "Week 1", createdAt = t0, updatedAt = t0))))
        assertEquals("Week one" to "Readings.\n\n", app.notes["n"]!!.let { it.title to it.notes })
        assertTrue(step().changes.isEmpty())
        assertEquals(theirs, file("note.md").readText())
        assertFalse(file("kept").exists())
        settled()
    }

    @Test fun linesEndedTheWindowsWayAreTheSameLines() {
        step()
        // As git leaves them there: nothing was changed, so nothing is.
        file("cells/train.py").writeText("print(1)\r\n")
        file("note.md").writeText("# Warmup\r\n\r\nDoes it help?\r\n")
        settled()
        // Changed in an editor that ends them so: the cell has the text without them.
        file("cells/train.py").writeText("print(1)\r\nprint(2)\r\n")
        step()
        assertEquals("print(1)\nprint(2)", cellNow("a")!!.content)
        settled()
        // Pasted into the app: they aren't put in the file.
        edit("a", "print(3)\r\nprint(4)")
        step()
        assertEquals("print(3)\nprint(4)\n", file("cells/train.py").readText())
        settled()
        assertEquals(NoteBook.textOf(app.notes.getValue("n")), NoteBook.textIn(dir))
    }

    @Test fun whatTheAppChangesReachesTheFile() {
        step()
        edit("a", "print(9)")
        step()
        assertEquals("print(9)\n", file("cells/train.py").readText())
        settled()
    }

    @Test fun bothChangedLosesNothing() {
        step()
        edit("a", "print('app')")
        file("cells/train.py").writeText("print('file')\n")
        val s = step()
        assertEquals("print('app')", cellNow("a")!!.content)
        assertEquals("print('app')\n", file("cells/train.py").readText())
        assertEquals("print('file')\n", file(s.kept.values.single()).readText())
        assertEquals(listOf("cells/train.py was changed here and in its file. The app’s version stays, and the file’s is in ${s.kept.values.single()}."), s.said)
        settled()
    }

    @Test fun aFileTooLongIsSaid() {
        step()
        val long = "#".repeat(1_100_000)
        file("cells/train.py").writeText(long)
        file("cells/big.py").writeText(long)
        val s = step()
        assertEquals("print(1)", cellNow("a")!!.content)
        assertEquals(long, file(s.kept.values.single()).readText())
        assertEquals(
            listOf(
                "cells/train.py is too long to show here, so the app’s version stays. What was written in the file is in ${s.kept.values.single()}.",
                "cells/big.py is too long to be a cell. It stays in the folder as a file.",
            ),
            s.said,
        )
        assertEquals(long, file("cells/big.py").readText())
    }

    @Test fun aNewFileIsANewCellAndKeepsItsName() {
        step()
        file("cells/eval.py").writeText("import train\n")
        file("cells/table.csv").writeText("a,b\n")
        file("cells/config.json").writeText("{}")
        file("cells/old.ipynb").writeText("{}")
        step()
        val made = app.cells.values.single { it.filename == "eval.py" }
        assertEquals(2, made.position)
        assertEquals("import train", made.content)
        assertEquals(3, app.cells.size)
        settled()
    }

    @Test fun aRenamedFileIsTheSameCell() {
        step()
        file("cells/train.py").renameTo(file("cells/fit.py"))
        step()
        assertEquals(2, app.cells.size)
        edit("a", "print(5)")
        step()
        assertEquals("print(5)\n", file("cells/fit.py").readText())
        assertFalse(file("cells/train.py").exists())
        settled()
    }

    @Test fun aDeletedFileDeletesItsCellButALostFolderIsWrittenAgain() {
        step()
        file("cells/train.py").delete()
        step()
        assertNull(cellNow("a"))
        settled()
        dir.deleteRecursively()
        step()
        assertEquals(1, app.cells.size)
        assertEquals("x <- 2\n", file("cells/cell-2.r").readText())
        file("cells").deleteRecursively()
        step()
        assertEquals(1, app.cells.size)
        assertTrue(file("cells/cell-2.r").exists())
        settled()
    }

    /** git takes files away and puts them back as it works, and some editors do when they save. */
    @Test fun aFileGoneForAMomentLeavesItsCellAlone() {
        app = app.copy(cells = app.cells + ("a" to cellNow("a")!!.copy(noteBefore = "I expect 1.")))
        step()
        file("cells/train.py").delete()
        file("cells/train.notes.md").delete()
        assertTrue(step(later = 500).again)
        assertFalse(file("cells/train.py").exists()) // nor is it written while git is at work
        assertEquals("print(1)", cellNow("a")!!.content)
        assertEquals("I expect 1.", cellNow("a")!!.noteBefore)
        file("cells/train.py").writeText("print(5)\n")
        file("cells/train.notes.md").writeText("## Before the run\n\nI expect 5.\n")
        step()
        assertEquals("print(5)" to "I expect 5.", cellNow("a")!!.let { it.content to it.noteBefore })
        settled()
        file("cells").listFiles()!!.forEach { it.delete() } // all of them at once, too
        assertTrue(step(later = 500).again)
        assertEquals(0, file("cells").list()!!.size)
        assertEquals(2, app.cells.size)
    }

    /** Everything in the folder can be kept in git, and an older version of it checked out. */
    @Test fun anOlderVersionCheckedOutIsTakenAndNotWrittenOver() {
        step()
        val old = dir.walkTopDown().filter { it.isFile }.associateWith { it.readText() }
        edit("a", "print(2)")
        step()
        old.forEach { (f, text) -> f.writeText(text) }
        step()
        assertEquals("print(1)", cellNow("a")!!.content)
        assertEquals("print(1)\n", file("cells/train.py").readText())
        settled()
    }

    @Test fun aFileDeletedWhileTheAppChangedItsCellComesBack() {
        step()
        file("cells/train.py").delete()
        edit("a", "print('kept')")
        step()
        assertEquals("print('kept')\n", file("cells/train.py").readText())
    }

    @Test fun aCellDeletedInTheAppTakesItsFileUnlessAProgramChangedIt() {
        step()
        file("cells/cell-2.r").writeText("x <- 3\n")
        app = app.copy(cells = emptyMap())
        val s = step()
        assertFalse(file("cells/train.py").exists() || file("cells/cell-2.r").exists())
        assertEquals("x <- 3\n", file(s.kept.values.single()).readText())
        assertTrue(app.cells.isEmpty())
        settled()
    }

    @Test fun cellNotesGoBothWays() {
        app = app.copy(cells = app.cells + ("a" to cellNow("a")!!.copy(noteBefore = "I expect 1.", noteAfter = "It was 1.")))
        step()
        val f = file("cells/train.notes.md")
        assertEquals("## Before the run\n\nI expect 1.\n\n## After the run\n\nIt was 1.\n", f.readText())
        f.writeText(f.readText().replace("It was 1.", "It was 1.\n\nAs planned."))
        file("cells/cell-2.notes.md").writeText("Try R too.\n")
        step()
        assertEquals("I expect 1." to "It was 1.\n\nAs planned.", cellNow("a")!!.let { it.noteBefore to it.noteAfter })
        assertEquals("Try R too.", cellNow("b")!!.noteBefore)
        settled()
        f.delete()
        step()
        assertEquals("", cellNow("a")!!.noteAfter)
        app = app.copy(cells = app.cells + ("b" to cellNow("b")!!.copy(noteBefore = "")))
        step()
        assertFalse(file("cells/cell-2.notes.md").exists())
        settled()
    }

    @Test fun theLastRunIsAFile() {
        app = app.copy(cells = app.cells + ("a" to cellNow("a")!!.copy(lastRun = LastRun(RunOutcome.Ok, "loss 0.1\n", "", null, null, 5, "browser", "h", t0))))
        step()
        assertEquals("loss 0.1\n", file("results/train.txt").readText())
        settled()
        app = app.copy(cells = app.cells + ("a" to cellNow("a")!!.copy(lastRun = null)))
        step()
        assertFalse(file("results/train.txt").exists())
    }

    @Test fun anotherLanguageGivesTheFileAnotherEnding() {
        step()
        app = app.copy(cells = app.cells + ("b" to cellNow("b")!!.copy(language = "julia", content = "x = 2")))
        step()
        assertFalse(file("cells/cell-2.r").exists())
        assertEquals("x = 2\n", file("cells/cell-2.jl").readText())
        file("cells/cell-2.jl").renameTo(file("cells/cell-2.m"))
        step()
        assertEquals("matlab", cellNow("b")!!.language)
        settled()
    }

    @Test fun aFileStillBeingWrittenWaits() {
        step()
        file("cells/train.py").writeText("pri")
        file("cells/new.py").writeText("im")
        val s = step(later = 0)
        assertTrue(s.again && s.changes.isEmpty())
        assertEquals("pri", file("cells/train.py").readText())
        step()
        assertEquals("pri", cellNow("a")!!.content)
        assertEquals(3, app.cells.size)
    }

    @Test fun stoppedHalfwayItFindsItsPlace() {
        step(stopBeforeFinish = true)
        assertFalse(dir.exists())
        step()
        file("cells/train.py").writeText("print(7)\n")
        step(stopBeforeFinish = true)
        step()
        assertEquals("print(7)", cellNow("a")!!.content)
        assertFalse(file("kept").exists())
        settled()
    }

    @Test fun aRecordSomeoneChangedCantReachOutsideTheFolder() {
        val outside = File(tmp.root, "mine.txt").apply { writeText("secret") }
        step()
        record.writeText(record.readText().replace("cells/train.py", "cells/../../mine.txt"))
        app = app.copy(cells = emptyMap())
        step()
        assertEquals("secret", outside.readText())
        java.nio.file.Files.createSymbolicLink(file("cells/link.py").toPath(), outside.toPath())
        step()
        assertTrue(app.cells.values.none { "secret" in it.content })
    }

    @Test fun twoCellsWithOneNameHaveTheirOwnFiles() {
        app = app.copy(cells = listOf(cell("a", "Train.py", "1", 0), cell("b", "train.py", "2", 1), cell("c", "../x.py", "3", 2)).associateBy { it.id })
        step()
        assertEquals("1\n", file("cells/Train.py").readText())
        assertEquals("2\n", file("cells/train-2.py").readText())
        assertEquals(3, file("cells").list()!!.size)
        settled()
    }

    @Test fun cellsOfOneNameInTwoLanguagesKeepTheirOwnNotes() {
        app = app.copy(cells = listOf(
            cell("a", "train.py", "print(1)", 0).copy(noteBefore = "in Python", lastRun = ran("py\n")),
            cell("b", "train.r", "x <- 2", 1, "r").copy(noteBefore = "in R", lastRun = ran("r\n")),
        ).associateBy { it.id })
        step(); step()
        assertEquals("in Python" to "in R", cellNow("a")!!.noteBefore to cellNow("b")!!.noteBefore)
        val printed = File(dir, "results").listFiles().orEmpty().filter { it.isFile }.map { it.readText() }.sorted()
        assertEquals(listOf("py\n", "r\n"), printed)
        settled()
    }

    @Test fun aCellInAnotherLanguageOfTheSameNameMovesTheFilesBesideIt() {
        app = app.copy(cells = app.cells + ("a" to cellNow("a")!!.copy(noteBefore = "why", lastRun = ran("py\n"))))
        step()
        file("cells/train.notes.md").writeText("written by a program")
        file("cells/train.r").writeText("x <- 1\n")
        step(); step()
        assertEquals("py\n", file("results/train.py.txt").readText())
        assertFalse(file("results/train.txt").exists())
        // What the program wrote as the name changed is not lost.
        assertTrue("written by a program" in (file("kept").listFiles().orEmpty().map { it.readText() } + cellNow("a")!!.noteBefore))
        settled()
    }

    @Test fun namesSwappedByAProgramLoseNothing() {
        app = app.copy(cells = listOf(
            cell("a", "one.py", "print(1)", 0).copy(noteBefore = "first", lastRun = ran("1\n")),
            cell("b", "two.py", "print(2)", 1).copy(noteBefore = "second", lastRun = ran("2\n")),
        ).associateBy { it.id })
        step(); keep("a", "f.png" to "of one"); keep("b", "f.png" to "of two")
        file("cells/one.py").renameTo(file("cells/three.py"))
        file("cells/two.py").renameTo(file("cells/one.py"))
        step(); step(); step()
        assertEquals("first" to "second", cellNow("a")!!.noteBefore to cellNow("b")!!.noteBefore)
        assertEquals("1\n" to "2\n", file("results/three.txt").readText() to file("results/one.txt").readText())
        assertEquals("of one" to "of two", file("results/three/f.png").readText() to file("results/one/f.png").readText())
        assertFalse(file("results/two").exists() || file("results/two.txt").exists())
        settled()
    }

    @Test fun filesNumberedAgainKeepTheirCells() {
        app = app.copy(cells = (1..3).map { cell("c$it", "$it.py", "print($it)", it - 1).copy(noteBefore = "note $it") }.associateBy { it.id })
        step()
        for (i in 3 downTo 1) file("cells/$i.py").renameTo(file("cells/${i + 1}.py"))
        step(); step()
        assertEquals((1..3).map { Triple("c$it", "print($it)", "note $it") }, app.cellsOf("n").map { Triple(it.id, it.content, it.noteBefore) })
        assertEquals("## Before the run\n\nnote 3\n", file("cells/4.notes.md").readText())
        assertFalse(file("cells/1.notes.md").exists())
        settled()
    }

    private fun keep(cell: String, vararg files: Pair<String, String>, run: String = t0) = NoteBook(dir, record).keep("n", cell, run, files.mapIndexed { i, (name, text) ->
        NoteBook.Result(name, File(tmp.root, "made$i").apply { writeText(text) })
    })

    @Test fun whatARunMadeIsInResults() {
        fun runs(at: String?) { app = app.copy(cells = app.cells + ("a" to cellNow("a")!!.copy(lastRun = at?.let { ran("ok\n", it) }))) }
        runs(t0); step()
        keep("a", "figure-1.png" to "one", "figure-2.png" to "two", "../../out.png" to "no")
        assertEquals(listOf("figure-1.png", "figure-2.png"), file("results/train").list()!!.sorted())
        assertFalse(File(tmp.root, "out.png").exists())
        assertTrue(NoteBook(dir, record).kept("n", "results/train/figure-1.png"))
        settled()
        // Drawn over by a program: it is the program's now, and no later run takes it away.
        file("results/train/figure-2.png").writeText("mine")
        assertFalse(NoteBook(dir, record).kept("n", "results/train/figure-2.png"))
        val next = "2026-12-24T11:00:00Z"
        runs(next); step()
        assertEquals(listOf("figure-2.png"), file("results/train").list()!!.toList())
        keep("a", "figure-1.png" to "new", "figure-2.png" to "new", run = next)
        assertEquals("new" to "mine", file("results/train/figure-1.png").readText() to file("results/train/figure-2.png").readText())
        settled()
        file("results/train/figure-2.png").delete()
        app = app.copy(cells = app.cells - "a")
        step()
        assertFalse(file("results/train").exists() || file("results/train.txt").exists())
        settled()
    }

    @Test fun aLostRecordMakesNoCellTwice() {
        step()
        record.delete()
        step()
        assertEquals(listOf("a", "b"), app.cellsOf("n").map { it.id })
        assertEquals(setOf("train.py", "cell-2.r"), file("cells").list()!!.toSet())
        // And known from then on: what a program writes there is the cell's.
        file("cells/train.py").writeText("print(2)\n")
        step()
        assertEquals("print(2)", cellNow("a")!!.content)
        assertEquals(2, app.cellsOf("n").size)
        settled()
    }

    @Test fun anAttemptHasTheFilesOfWhereItCameFrom() {
        step()
        file("spirals.py").writeText("def train(): pass\n")
        file("data/deep").mkdirs(); file("data/deep/a.csv").writeText("x\n1\n")
        file("cells/table.csv").writeText("mine")
        file("results/train.txt").writeText("99")
        for (d in listOf(".venv", ".git", "env", "Sub note", "kept", "src/__pycache__")) { file(d).mkdirs(); file("$d/f").writeText("no") }
        file("env/pyvenv.cfg").writeText(""); file("src/lib.py").writeText("1")
        val to = File(tmp.root, "attempt").apply { mkdirs() }
        File(to, "note.md").writeText("# Attempt\n"); File(to, "src").mkdirs(); File(to, "src/lib.py").writeText("its own")
        assertEquals(emptyList<String>(), NoteBook.bring(dir, to, setOf("Sub note")))
        assertEquals(
            mapOf("note.md" to "# Attempt\n", "spirals.py" to "def train(): pass\n", "data/deep/a.csv" to "x\n1\n", "cells/table.csv" to "mine", "src/lib.py" to "its own"),
            to.walk().filter { it.isFile }.associate { it.relativeTo(to).invariantSeparatorsPath to it.readText() },
        )
        // Without the room for them, it says which.
        assertTrue(NoteBook.bring(dir, File(tmp.root, "full").apply { mkdirs() }, reserve = Long.MAX_VALUE / 2).any { it.startsWith("spirals.py") })
    }
}
