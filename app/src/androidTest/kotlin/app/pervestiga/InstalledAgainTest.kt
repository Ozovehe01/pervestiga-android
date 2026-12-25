package app.pervestiga

import android.os.Build
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pervestiga.core.Cell
import app.pervestiga.core.LastRun
import app.pervestiga.core.Note
import app.pervestiga.core.OutputItem
import app.pervestiga.core.PHONE_OWNER
import app.pervestiga.core.Project
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.SavedHistory
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.cellsOf
import app.pervestiga.core.onPhone
import app.pervestiga.data.AssistantCache
import app.pervestiga.data.NoteBooks
import app.pervestiga.data.NoteFolder
import app.pervestiga.data.Offline
import app.pervestiga.run.PhoneActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The app uninstalled and installed again, on real Android: scripts/reinstall.sh runs these one at a time and
 * does that between them, so each starts as a fresh installation with only what the one before left behind.
 */
@RunWith(AndroidJUnit4::class)
class InstalledAgainTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val a = "aaaaaaaa-0000-4000-8000-000000000001"
    private val b = "bbbbbbbb-0000-4000-8000-000000000002"
    private val c = "cccccccc-0000-4000-8000-000000000003"
    private val p = Project("dddddddd-0000-4000-8000-000000000004", "Vision / CNNs")
    private val t0 = "2026-12-24T10:00:00Z"
    @Suppress("DEPRECATION")
    private val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Pervestiga")
    private val note = Note(a, PHONE_OWNER, p.id, title = "Warmup sweep", notes = "Does it help?", createdAt = t0, updatedAt = t0)
    private val outputs = SavedOutputs(items = listOf(OutputItem("image", source = "matplotlib", files = mapOf("png" to "fig.png"))), dir = "$PHONE_OWNER/$a-1/run")
    private val cell = Cell("$a-1", PHONE_OWNER, a, "train.py", "python", "print(1)", 0, LastRun(RunOutcome.Ok, "1\n", "", null, null, 12, "browser", "h", t0, outputs), "before", "after", t0, t0)
    /** Names shared storage refuses or takes for one, and one a tool would make again. */
    private val files = mapOf("data/x.csv" to "1,2", "runs/10:30?.txt" to "odd", "A.py" to "big", "a.py" to "small", ".git/HEAD" to "ref", "go.sh" to "echo")

    private fun step(name: String) = assumeTrue(InstrumentationRegistry.getArguments().getString("step") == name)
    private suspend fun until(what: String, f: suspend () -> Boolean) { repeat(300) { if (f()) return; delay(100) }; throw AssertionError("$what never happened; there: ${root.walkTopDown().joinToString(" ") { it.relativeTo(root).path }}") }

    @Test fun step1_someoneWorksInIt() = runBlocking {
        step("leave")
        val dir = NoteBooks.folder(context, a)
        for ((name, text) in files) File(dir, name).apply { parentFile!!.mkdirs(); writeText(text) }
        File(dir, "go.sh").setExecutable(true)
        File(dir, ".venv/lib").mkdirs(); File(dir, ".venv/lib/x.py").writeText("x")
        File(context.filesDir, "run-outputs/${outputs.dir}/fig.png").apply { parentFile!!.mkdirs(); writeText("a figure") }
        Offline.update { d ->
            d.copy(notes = d.notes + (a to note) + (b to Note(b, PHONE_OWNER, title = "Loose", createdAt = t0, updatedAt = t0)), cells = d.cells + (cell.id to cell),
                projects = d.projects + p + Project("empty", "Nothing in it"), phone = d.phone + setOf(a, b, p.id, "empty"))
        }
        AssistantCache.keepHere(a, SavedHistory(summary = "What was said"))
        val there = File(root, "Vision - CNNs/Warmup sweep")
        until("The folder in Documents") { File(there, "runs/10%3A30%3F.txt").isFile && File(there, "cells/train.py").isFile && File(root, "Notes/Loose/note.md").isFile }
        until("The app's own part") { File(root, ".pervestiga/notes/$a/app/assistant-here/$a.json").isFile && File(root, ".pervestiga/projects.json").isFile }
        delay(4_000)
        assertFalse(File(there, ".venv").exists())
    }

    @Test fun step2_itSaysThatTheyAreThere() = runBlocking {
        step("installed")
        assertFalse(PhoneActions.allFiles(context))
        if (Build.VERSION.SDK_INT < 30) { until("Saying so") { NoteFolder.waiting.value == NoteFolder.SOME }; return@runBlocking }
        // Installed again within seconds it may still have them as its own, and loses them once Android has seen to the uninstall.
        until("Saying so") { NoteFolder.look(); NoteFolder.waiting.value == 2 || NoteFolder.barred.value }
        val back = NoteFolder.barred.value
        println("They were ${if (back) "open for a moment" else "waiting"}")
        // A note of the same name, made meanwhile, leaves the other alone.
        Offline.update { d -> d.copy(notes = d.notes + (c to Note(c, PHONE_OWNER, title = "Loose", notes = "New", createdAt = t0, updatedAt = t0)), phone = d.phone + c) }
        until("The new note's folder") { File(root, "Notes/Loose cccccc/note.md").isFile }
        if (!back) assertEquals(2, NoteFolder.waiting.value)
    }

    @Test fun step3_theyAreBack() = runBlocking {
        step("allowed")
        assertTrue(PhoneActions.allFiles(context))
        until("The notes") { Offline.read().notes.keys.containsAll(listOf(a, b)) }
        val d = Offline.read()
        assertEquals(note, d.notes[a]); assertEquals(listOf(cell), d.cellsOf(a)); assertTrue(d.onPhone(a))
        assertEquals(setOf("Nothing in it", p.name), d.projects.map { it.name }.toSet())
        if (Build.VERSION.SDK_INT >= 30) assertEquals("New", d.notes[c]?.notes)
        val dir = NoteBooks.folder(context, a)
        for ((name, text) in files) assertEquals(text, File(dir, name).readText())
        assertTrue(File(dir, "go.sh").canExecute())
        assertEquals("a figure", app.pervestiga.data.OutputStore.bytes(outputs, "fig.png").decodeToString())
        assertEquals("What was said", AssistantCache.here(a)?.summary)
        until("Nothing left to open") { NoteFolder.waiting.value == 0 && !NoteFolder.barred.value }
        // Its folder in Documents goes on being its folder.
        File(dir, "data/x.csv").writeText("3,4,5"); NoteBooks.inStep(a)
        until("The change") { File(root, "Vision - CNNs/Warmup sweep/data/x.csv").readText() == "3,4,5" }
        assertEquals(listOf("Warmup sweep"), File(root, "Vision - CNNs").list()!!.toList())
        // And goes with it.
        app.pervestiga.data.Backend.deleteNotesForever(listOf(a))
        assertFalse(File(root, "Vision - CNNs").exists()); assertFalse(File(root, ".pervestiga/notes/$a").exists())
    }
}
