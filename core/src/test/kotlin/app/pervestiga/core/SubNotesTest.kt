package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A sub-note is a folder in its note's folder. */
class SubNotesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val t0 = "2026-12-25T10:00:00Z"
    private val now = "2026-12-25T11:00:00Z"
    private val tree by lazy { SubFolders(tmp.root) }
    private fun note(id: String, title: String, up: String? = null, at: String = t0) = Note(id, "u", null, up, title, "", null, at, at)
    private fun data(vararg n: Note) = LocalData(notes = n.associateBy { it.id })
    private val d = data(note("main", "Main"), note("sub", "Sub", "main"), note("deep", "Deep", "sub"))
    private fun File.write(path: String, text: String, at: Long = 1_000_000L) = File(this, path).apply { parentFile.mkdirs(); writeText(text); setLastModified(at) }
    /** In step: its folder and its record are there. */
    private fun there(d: LocalData) = d.notes.values.forEach { n -> tree.folder(n.id).write(NOTE_FILE, "# ${n.title}\n"); tmp.root.write("${n.id}/note.json", "{}") }
    private fun LocalData.after(ops: List<Op>) = ops.fold(this) { a, op -> a.apply(op, now) }
    private fun gather(d: LocalData, held: Boolean = false) = d.after(tree.gather(d, "main", now, "me", { "new" }, setOf("Photos"), held))
    private fun File.files() = walkTopDown().filter { it.isFile }.associate { it.relativeTo(this).path to it.readText() }.toSortedMap()

    @Test fun eachHasItsOwnName() {
        val d = data(note("m", "Main"), note("bbbbbbbbb", "Try", "m", "2026-01-02"), note("aaaaaaaaa", "try", "m", "2026-01-03"), note("ccccccccc", "Data", "m"), note("ddddddddd", MEMORY_TITLE, "m"), note("eeeeeeeee", "Gone", "m").copy(deletedAt = t0), note("fffffffff", "Under", "ddddddddd"))
        assertEquals(mapOf("Try" to "bbbbbbbbb", "try aaaaaa" to "aaaaaaaaa", "Data cccccc" to "ccccccccc"), d.subNotes("m"))
        assertEquals(emptyMap<String, String>(), d.subNotes("bbbbbbbbb"))
        assertNull(d.mainOf("fffffffff"))
        assertEquals(mapOf("Sub" to "sub", "Sub/Deep" to "deep"), this.d.subNotesBelow("main"))
        // Two notes under each other are in no folder of a note.
        assertNull(data(note("x", "X", "y"), note("y", "Y", "x")).mainOf("x"))
    }

    @Test fun aPlaceForEachAndOnlyForThem() {
        there(d); tree.show(d, "main")
        assertTrue(File(tree.folder("main"), "Sub").isDirectory && File(tree.folder("sub"), "Deep").isDirectory)
        assertEquals(File(tree.folder("deep"), "data/x"), tree.at(d, "main", "Sub/Deep/data/x"))
        assertEquals(File(tree.folder("main"), "data/x"), tree.at(d, "main", "data/x"))
        tree.show(d.copy(notes = d.notes - "sub"), "main")
        assertEquals(listOf(NOTE_FILE), tree.folder("main").list()!!.toList())
        // One without sub-notes has nothing for them.
        tree.show(d, "deep")
        assertEquals(listOf(NOTE_FILE), tree.folder("deep").list()!!.toList())
    }

    @Test fun aFolderWithANoteInItIsASubNote() {
        there(d); tree.show(d, "main")
        tree.folder("main").write("Made/note.md", "# By hand\n\nHello\n"); tree.folder("main").write("Made/cells/a.py", "1\n")
        tree.folder("main").write("papers/a.txt", "x"); tree.folder("main").write("data/note.md", "x"); tree.folder("main").write("Photos/note.md", "x")
        val after = gather(d)
        assertEquals(d.notes.keys + "new", after.notes.keys)
        after.notes.getValue("new").let { assertEquals(listOf("By hand", "Hello", "main"), listOf(it.title, it.notes, it.parentId)) }
        assertEquals("1\n", File(tree.folder("new"), "cells/a.py").readText())
        assertFalse(File(tree.folder("main"), "Made").exists())
        assertEquals(after, gather(after)) // nothing more
    }

    @Test fun movedNamedAgainAndDeleted() {
        val d = data(*d.notes.values.toTypedArray(), note("other", "Other", "main"))
        there(d); tree.show(d, "main")
        assertEquals(d, gather(d))
        // Into another sub-note, under another name.
        tree.folder("sub").renameTo(File(tree.folder("other"), "Second"))
        val moved = gather(d)
        assertEquals(listOf("other", "Second", null), moved.notes.getValue("sub").let { listOf(it.parentId, it.title, it.deletedAt) })
        assertTrue(File(tree.folder("sub"), NOTE_FILE).isFile)
        assertEquals("sub", moved.notes.getValue("deep").parentId)
        // Deleted: the note is in Recently deleted, with its cells.
        tree.folder("sub").deleteRecursively()
        val gone = gather(moved)
        assertEquals(now, gone.notes.getValue("sub").deletedAt)
        assertNull(gone.notes.getValue("deep").deletedAt)
    }

    @Test fun whatIsWrittenWhereItIsShownGoesToIt() {
        there(d); tree.show(d, "main")
        val main = tree.folder("main"); val sub = tree.folder("sub")
        sub.write("data/same", "1"); sub.write("data/old", "old", 1_000_000); sub.write("data/late", "late", 9_000_000)
        main.write("Sub/data/same", "1"); main.write("Sub/data/old", "new", 5_000_000); main.write("Sub/data/late", "early", 5_000_000); main.write("Sub/more/x", "x")
        assertEquals(d, gather(d, held = true)); assertTrue(File(main, "Sub/more/x").isFile)
        gather(d)
        assertEquals(sortedMapOf("data/same" to "1", "data/old" to "new", "data/late" to "late", "more/x" to "x", "note.md" to "# Sub\n", "kept/2026-12-25 11.00.00 old" to "old", "kept/2026-12-25 11.00.00 late" to "early"), sub.files())
        assertEquals(emptyList<String>(), File(main, "Sub").list()!!.toList())
    }

    @Test fun aRunIsLentWhatItNames() {
        there(d); tree.show(d, "main")
        val main = tree.folder("main"); val sub = tree.folder("sub"); val deep = tree.folder("deep")
        sub.write("data/a.csv", "a"); sub.write("data/b.csv", "b"); sub.write("data/.x", "x"); deep.write("out/c", "c")
        assertNull(tree.lend(d, "main", "open('data/a.csv')"))
        val l = tree.lend(d, "main", "open('Sub/data/a.csv')\nglob('Sub/Deep/out/*')\nopen(f\"Sub/new/{i}.txt\", 'w')")!!
        assertEquals(setOf("Sub/data/a.csv", "Sub/Deep/out/c"), main.files().keys - NOTE_FILE)
        File(main, "Sub/data/a.csv").writeText("changed"); main.write("Sub/new/1.txt", "1")
        tree.takeBack(d, l, whole = true)
        assertEquals("changed", File(sub, "data/a.csv").readText()); assertEquals("1", File(sub, "new/1.txt").readText())
        assertEquals(listOf(NOTE_FILE), main.files().keys.toList())
        // Stopped half way, what it was writing isn't kept.
        val half = tree.lend(d, "main", "open('Sub/data')")!!
        main.write("Sub/data/b.csv", "ha")
        tree.takeBack(d, half, whole = false)
        assertEquals("b", File(sub, "data/b.csv").readText())
        assertEquals(listOf(NOTE_FILE), main.files().keys.toList())
        assertEquals(1, tree.lend(d, "main", "'Sub/data'", mostFiles = 1)!!.left)
    }

    @Test fun aCellRunsAgainWhenASubNotesFileChanged() {
        there(d); tree.show(d, "main")
        val f = tree.folder("sub").write("data/a.csv", "a")
        val auto = AutoRun(tree.folder("main"), null) { tree.at(d, "main", it) }
        val code = "open('Sub/data/a.csv')"
        val cells = listOf(Cell("c", "u", "main", "", "python", code, 0, LastRun(RunOutcome.Ok, "", "", null, null, 1, "browser", codeHash(code), "t1"), createdAt = t0, updatedAt = t0))
        auto.asked(cells, "c"); auto.ended(cells, "c", "t1")
        fun look() = auto.look(cells, emptySet(), emptySet(), emptySet()) { true }.run
        assertEquals(emptyList<String>(), look() + look())
        f.writeText("other")
        assertEquals(listOf("c"), look() + look())
    }
}
