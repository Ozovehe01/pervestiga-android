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
        assertEquals("print('file')\n", file(s.kept.single()).readText())
        settled()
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
        assertEquals("x <- 3\n", file(s.kept.single()).readText())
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
}
