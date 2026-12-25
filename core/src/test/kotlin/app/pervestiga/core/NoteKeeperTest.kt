package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** The app uninstalled and installed again: its own files are gone, and the notes are all there. */
class NoteKeeperTest {
    @get:Rule val tmp = TemporaryFolder()
    private val t0 = "2026-12-24T10:00:00Z"
    private val a = "aaaaaaaa-0000-4000-8000-000000000001"
    private val b = "bbbbbbbb-0000-4000-8000-000000000002"
    private val p = Project("cccccccc-0000-4000-8000-000000000003", "Vision / CNNs")
    private val root by lazy { File(tmp.root, "Documents/Pervestiga") }
    private var app = 0
    private val own get() = File(tmp.root, "app$app").apply { mkdirs() }
    private fun keeper() = NoteKeeper(root, own, File(own, "kept"), reserve = 0)
    private fun note(id: String, title: String, project: String? = null) = Note(id, "u", project, null, title, "Does it help?", null, t0, t0)
    private fun cell(id: String, note: String, name: String, code: String, at: Int = 0) = Cell(id, "u", note, name, "python", code, at, LastRun(RunOutcome.Ok, "1", "", null, null, 12, "browser", "h", t0), "before", "after", t0, t0)
    private val data = LocalData(
        notes = mapOf(a to note(a, "Warmup sweep", p.id), b to note(b, "Loose")),
        cells = listOf(cell("$a-1", a, "train.py", "print(1)"), cell("$a-2", a, "", "print(2)", 1)).associateBy { it.id },
        projects = listOf(Project("empty", "Empty"), p), phone = setOf(a, b, p.id, "empty"),
    )
    private fun write(path: String, text: String) = File(own, path).apply { parentFile.mkdirs(); writeText(text) }
    private fun folder(id: String) = "machines/$id/work/files"
    private fun tree(dir: File) = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readText() }.toSortedMap()

    private fun files() {
        write("${folder(a)}/note.md", "# Warmup sweep"); write("${folder(a)}/cells/train.py", "print(1)"); write("${folder(a)}/data/x.csv", "1,2")
        write("${folder(a)}/results/train.txt", "1"); write("${folder(b)}/note.md", "# Loose")
        write("machines/$a/note.json", "{}"); write("run-outputs/$PHONE_OWNER/$a-1/r/fig.png", "png"); write("assistant-here/$a.json", "chat")
        write("run-code/$a-1.json", "codes"); write("experiment-runs/$a.json", "runs")
    }

    private fun NoteKeeper.all(d: LocalData, account: String? = null) { d.notes.keys.forEach { keep(d, it, account) }; keepProjects(d, account) }
    /** Uninstalled, and installed again: what it finds. */
    private fun again(into: LocalData = LocalData()): LocalData {
        app++
        val k = keeper()
        val kept = k.found(into.notes.keys).mapNotNull(k::read)
        kept.forEach(k::bring)
        return into.withKept(kept, k.readProjects())
    }

    @Test fun everythingIsBack() {
        files()
        keeper().all(data)
        assertEquals("1,2", File(root, "Vision - CNNs/Warmup sweep/data/x.csv").readText())
        assertTrue(File(root, "Notes/Loose/note.md").isFile)
        val before = tree(own).filterKeys { !it.startsWith("kept") }
        assertEquals(data, again())
        assertEquals(before, tree(own).filterKeys { !it.startsWith("kept") })
        // It goes on in the same folders.
        val k = keeper(); k.all(data)
        assertEquals(setOf("Warmup sweep"), File(root, "Vision - CNNs").list()!!.toSet())
        write("${folder(a)}/data/x.csv", "3,4,5"); k.keep(data, a, null)
        assertEquals("3,4,5", File(root, "Vision - CNNs/Warmup sweep/data/x.csv").readText())
        assertEquals(emptyList<String>(), k.found(data.notes.keys))
    }

    @Test fun aNoteItIsAboutToFindIsntWrittenOver() {
        files(); keeper().all(data)
        // Installed again, and a note of the same name made before the old ones could be opened.
        app++
        val c = "dddddddd-0000-4000-8000-000000000004"
        val fresh = LocalData(notes = mapOf(c to note(c, "Loose").copy(notes = "New")), phone = setOf(c))
        write("${folder(c)}/note.md", "# New")
        val k = keeper(); k.keep(fresh, c, null)
        assertEquals("# Loose", File(root, "Notes/Loose/note.md").readText())
        assertEquals("# New", File(root, "Notes/Loose dddddd/note.md").readText())
        val kept = k.found(fresh.notes.keys); assertEquals(setOf(a, b), kept.toSet())
        val all = fresh.withKept(kept.mapNotNull(k::read), k.readProjects())
        assertEquals(setOf(a, b, c), all.notes.keys)
        assertEquals("New", all.notes[c]!!.notes)
    }

    @Test fun aNoteItsAccountBroughtFirstStillGetsItsFiles() {
        files()
        val synced = data.copy(phone = emptySet(), syncedAt = t0)
        keeper().all(synced, "me")
        app++
        val k = keeper()
        k.keep(synced, a, "me") // before its files could be read: nothing there is touched
        assertEquals("1,2", File(root, "Vision - CNNs/Warmup sweep/data/x.csv").readText())
        assertEquals(listOf("Warmup sweep"), File(root, "Vision - CNNs").list()!!.toList())
        assertEquals(setOf(a, b), k.found(synced.notes.keys).toSet())
        val kept = k.found(synced.notes.keys).mapNotNull(k::read); kept.forEach(k::bring)
        assertEquals(synced, synced.withKept(kept, k.readProjects()))
        assertEquals("1,2", File(own, "${folder(a)}/data/x.csv").readText())
        assertEquals(emptyList<String>(), k.found(synced.notes.keys))
        k.keep(synced, a, "me"); assertEquals(listOf("Warmup sweep"), File(root, "Vision - CNNs").list()!!.toList())
    }

    @Test fun itFollowsTheNote() {
        files()
        val k = keeper(); k.all(data)
        val named = data.copy(notes = data.notes + (a to data.notes[a]!!.copy(title = "Cosine", projectId = null)))
        k.keep(named, a, null)
        assertFalse(File(root, "Vision - CNNs").exists())
        assertEquals("1,2", File(root, "Notes/Cosine/data/x.csv").readText())
        // In Recently Deleted it is in no folder of the user's, and comes back whole.
        val binned = named.copy(notes = named.notes + (a to named.notes[a]!!.copy(deletedAt = t0)))
        k.keep(binned, a, null)
        assertFalse(File(root, "Notes/Cosine").exists())
        assertEquals(binned.notes[a], again().notes[a])
        assertEquals("1,2", File(own, "${folder(a)}/data/x.csv").readText())
    }

    @Test fun whatAndroidTookAwayIsSaidAndLeftAlone() {
        files()
        val k = keeper(); k.all(data)
        assertFalse(k.barred())
        val record = File(root, ".pervestiga/notes/$a/note.json")
        val text = record.readText()
        record.delete(); record.mkdirs() // there, and not to be opened
        write("${folder(a)}/data/x.csv", "3,4,5")
        assertFalse(k.keep(data, a, null)); assertTrue(k.keep(data, b, null)); assertTrue(k.barred())
        assertEquals("1,2", File(root, "Vision - CNNs/Warmup sweep/data/x.csv").readText())
        record.delete(); record.writeText(text) // Android has the user's yes
        assertFalse(k.barred()); assertTrue(k.keep(data, a, null))
        assertEquals("3,4,5", File(root, "Vision - CNNs/Warmup sweep/data/x.csv").readText())
    }

    @Test fun aFolderTheAppLostStaysThere() {
        files()
        val k = keeper(); k.all(data)
        File(own, folder(a)).deleteRecursively()
        k.keep(data.copy(notes = data.notes + (a to data.notes[a]!!.copy(notes = "More"))), a, null)
        assertEquals("1,2", File(root, "Vision - CNNs/Warmup sweep/data/x.csv").readText())
        assertEquals("More", again().notes[a]!!.notes)
        assertEquals("1,2", File(own, "${folder(a)}/data/x.csv").readText())
    }

    @Test fun deletedForGoodStaysDeleted() {
        files()
        val k = keeper(); k.all(data)
        File(root, "Vision - CNNs/Warmup sweep/mine.txt").writeText("put there by hand")
        k.forget(a)
        assertEquals(listOf("mine.txt"), File(root, "Vision - CNNs/Warmup sweep").list()!!.toList())
        assertEquals(setOf(b), again().notes.keys)
    }

    @Test fun deletedAsSoonAsItIsBack() {
        files(); keeper().all(data)
        app++
        val k = keeper(); k.found(emptySet()).mapNotNull(k::read).forEach(k::bring)
        k.forget(a)
        assertFalse(File(root, "Vision - CNNs").exists())
        k.keep(data, b, null)
        // Its files go while they are written there.
        val c = keeper(); File(own, "${folder(b)}/note.md").run { delete(); mkdirs() }
        c.keep(data, b, null); c.forget(b)
        assertFalse(File(root, "Notes").exists())
    }

    @Test fun onlyWhatChangedIsWritten() {
        files()
        val k = keeper(); k.all(data)
        val there = File(root, "Vision - CNNs/Warmup sweep")
        val was = File(there, "data/x.csv").apply { setLastModified(1_000_000) }
        write("${folder(a)}/results/train.txt", "changed"); File(own, "${folder(a)}/cells/train.py").delete()
        k.keep(data, a, null)
        assertEquals(1_000_000, was.lastModified())
        assertEquals("changed", File(there, "results/train.txt").readText())
        assertFalse(File(there, "cells").exists())
        // A copy deleted by hand is made again.
        was.delete(); keeper().keep(data, a, null); assertTrue(was.isFile)
    }

    @Test fun namesLinksAndProgramsComeBackAsTheyWere() {
        files()
        write("${folder(a)}/runs/10:30?.txt", "odd"); write("${folder(a)}/A.py", "big"); write("${folder(a)}/a.py", "small")
        write("${folder(a)}/go.sh", "echo").setExecutable(true); Files.createSymbolicLink(File(own, "${folder(a)}/latest").toPath(), File("runs").toPath())
        write("${folder(a)}/.venv/lib/x.py", "x"); write("${folder(a)}/env/pyvenv.cfg", ""); write("${folder(a)}/env/bin/python", "x"); write("${folder(a)}/.git/HEAD", "ref")
        keeper().all(data)
        val there = File(root, "Vision - CNNs/Warmup sweep")
        assertTrue(File(there, "runs/10%3A30%3F.txt").isFile)
        assertFalse(File(there, ".venv").exists() || File(there, "env").exists())
        again()
        val f = File(own, folder(a))
        assertEquals("odd", File(f, "runs/10:30?.txt").readText())
        assertEquals("big" to "small", File(f, "A.py").readText() to File(f, "a.py").readText())
        assertTrue(File(f, "go.sh").canExecute()); assertFalse(File(f, "note.md").canExecute())
        assertEquals("runs", Files.readSymbolicLink(File(f, "latest").toPath()).toString())
        assertEquals("ref", File(f, ".git/HEAD").readText())
    }

    @Test fun aSyncedNoteJoinsItsAccountAgain() {
        val d = LocalData(notes = mapOf(a to note(a, "Synced", p.id)), projects = listOf(p), syncedAt = "2026-12-25T00:00:00Z", all = true)
        keeper().all(d, "me")
        val k = NoteKeeper(root, own, File(tmp.root, "elsewhere"), 0)
        assertEquals("me", k.read(a)!!.account); assertEquals("me", k.readProjects().all)
        val back = again()
        assertTrue(back.onPhone(a)); assertEquals("2026-12-25T00:00:00Z", back.apart[a])
        val joined = back.toAccount(a)
        assertEquals(listOf(Op.CreateProject(p), Op.JoinNote(a, "2026-12-25T00:00:00Z")), joined.outbox)
    }

    @Test fun nothingOutsideTheNoteIsTouched() {
        files(); keeper().all(data)
        val record = File(root, "$RECORDS_DIR/notes/$b/note.json")
        record.writeText(record.readText().replace("\"folder\":\"Notes/Loose\"", "\"folder\":\"Notes/Loose\"").replace("\"names\":{}", "\"names\":{\"note.md\":\"../../../../evil\"}").replace("\"programs\":[]", "\"programs\":[\"../x\"]"))
        File(root, "$RECORDS_DIR/notes/$a/note.json").writeText("not a record")
        val back = again()
        assertEquals(setOf(b), back.notes.keys)
        assertFalse(own.walkTopDown().any { it.name == "evil" })
    }

    @Test fun earlierVersionsNotesComeBack() {
        val cells = listOf(cell("x-1", a, "train.py", "a = 1\n\nprint(a)"), cell("x-2", a, "", "print(2)", 1).copy(noteBefore = "", noteAfter = "", lastRun = null))
        val d = LocalData(notes = mapOf(a to note(a, "Warmup sweep", p.id).copy(notes = "Does it help?\n\n## Plan\n\nTry both.", outcome = OUTCOME)), cells = cells.associateBy { it.id }, projects = listOf(p))
        val md = markdownFiles(ExportNote("Warmup sweep", d.notes[a]!!.notes, OUTCOME, cells.map { ExportCell(it.filename, it.language, it.content, it.noteBefore, it.noteAfter, it.lastRun, emptyMap()) }, t0)).first().second
        File(root, "Vision - CNNs/Warmup sweep.md").apply { parentFile.mkdirs(); writeBytes(md) }
        File(root, "Notes").mkdirs(); File(root, "Notes/mine.md").writeText("# Mine\n\nNot the app's")
        val k = keeper()
        val old = k.old().single()
        assertEquals("Vision - CNNs", old.project)
        assertEquals("Warmup sweep" to "Does it help?\n\n## Plan\n\nTry both.", old.note.title to old.note.notes)
        assertEquals(OUTCOME, old.note.outcome)
        assertEquals(listOf("train.py", ""), old.cells.map { it.filename })
        assertEquals(listOf("a = 1\n\nprint(a)", "print(2)"), old.cells.map { it.content })
        assertEquals(listOf("before", ""), old.cells.map { it.noteBefore }); assertEquals(listOf("after", ""), old.cells.map { it.noteAfter })
        k.taken(old)
        assertEquals(0, k.old().size)
        assertTrue(File(root, "$RECORDS_DIR/before/Vision - CNNs/Warmup sweep.md").isFile)
        assertNull(fromMarkdown("# Mine\n\nNot the app's", { "x" }, t0))
    }

    private companion object { val OUTCOME = Outcome.entries.first().value }

    // ------------------------------------------------------------------ sub-notes

    private val s = "eeeeeeee-0000-4000-8000-000000000005"
    private val u = "ffffffff-0000-4000-8000-000000000006"
    private val nested = data.copy(notes = data.notes + (s to note(s, "Longer").copy(parentId = a)) + (u to note(u, "Longest").copy(parentId = s)), phone = data.phone + s + u)
    private val at = "Vision - CNNs/Warmup sweep"
    private fun subFiles() { files(); for (id in listOf(s, u)) { write("${folder(id)}/note.md", "# $id"); write("${folder(id)}/data/x.csv", id) } }
    /** As the app does it: what changed, and then what isn't where it belongs. */
    private fun NoteKeeper.settle(d: LocalData, vararg ids: String) { ids.forEach { keep(d, it, null) }; val done = HashSet<String>(); while (true) keep(d, misplaced(d).firstOrNull(done::add) ?: break, null); assertEquals(emptyList<String>(), misplaced(d)) }
    private fun there() = tree(root).filterKeys { !it.startsWith(".") && it.endsWith(".csv") }

    @Test fun aSubNoteIsInItsNotesFolder() {
        subFiles()
        // As earlier versions had them: beside each other.
        val flat = nested.copy(notes = nested.notes.mapValues { it.value.copy(parentId = null) })
        val k = keeper(); k.all(flat)
        assertTrue(File(root, "Notes/Longer/data/x.csv").isFile)
        k.settle(nested, u, s)
        assertEquals(sortedMapOf("$at/data/x.csv" to "1,2", "$at/Longer/data/x.csv" to s, "$at/Longer/Longest/data/x.csv" to u), there())
        assertEquals(setOf("Loose"), File(root, "Notes").list()!!.toSet())
        // Installed again: each note has its own files, and only those.
        val before = tree(own).filterKeys { !it.startsWith("kept") }
        assertEquals(nested, again())
        assertEquals(before, tree(own).filterKeys { !it.startsWith("kept") })
        keeper().let { it.all(nested); it.settle(nested) }
        assertEquals(3, there().size)
    }

    @Test fun theyGoWhereTheirNoteGoes() {
        subFiles()
        val k = keeper(); k.all(nested); k.settle(nested)
        val named = nested.copy(notes = nested.notes + (a to nested.notes.getValue(a).copy(title = "Renamed", projectId = null)))
        k.settle(named, a)
        assertEquals(sortedMapOf("Notes/Renamed/data/x.csv" to "1,2", "Notes/Renamed/Longer/data/x.csv" to s, "Notes/Renamed/Longer/Longest/data/x.csv" to u), there())
        assertFalse(File(root, "Vision - CNNs").exists())
        assertEquals(named.notes, again().notes)
    }

    @Test fun theyStayWhenTheirNoteIsDeleted() {
        subFiles()
        val k = keeper(); k.all(nested); k.settle(nested)
        val trash = nested.copy(notes = nested.notes + (a to nested.notes.getValue(a).copy(deletedAt = t0)))
        k.settle(trash, a)
        assertEquals(sortedMapOf("Notes/Longer/data/x.csv" to s, "Notes/Longer/Longest/data/x.csv" to u), there())
        assertFalse(File(root, "Vision - CNNs").exists())
        // Restored, they are in it again.
        k.settle(nested, a)
        assertEquals(setOf("$at/data/x.csv", "$at/Longer/data/x.csv", "$at/Longer/Longest/data/x.csv"), there().keys)
        // And deleted for good.
        val gone = nested.apply(Op.DeleteNote(s), t0)
        k.forget(s); k.settle(gone, u)
        assertEquals(sortedMapOf("$at/data/x.csv" to "1,2", "Notes/Longest/data/x.csv" to u), there())
    }
}
