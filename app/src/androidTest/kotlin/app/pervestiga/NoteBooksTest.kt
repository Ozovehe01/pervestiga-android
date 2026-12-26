package app.pervestiga

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pervestiga.core.Cell
import app.pervestiga.core.Note
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.cellsOf
import app.pervestiga.data.LocalOutputs
import app.pervestiga.data.NoteBooks
import app.pervestiga.data.Offline
import app.pervestiga.run.AutoRuns
import app.pervestiga.run.CellRun
import app.pervestiga.run.CellRuns
import app.pervestiga.run.DeviceRunner
import app.pervestiga.run.LinuxRun
import app.pervestiga.run.PhoneMachines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** One folder for a note: its cells run in it with the phone's Python, its terminal opens in it, and a file changed there changes the note. */
@RunWith(AndroidJUnit4::class)
class NoteBooksTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = UUID.randomUUID().toString()
    private val dir = NoteBooks.folder(context, id)
    private val t0 = "2026-12-24T10:00:00Z"

    @Before fun aNote() = runBlocking {
        Offline.update { d ->
            d.copy(
                notes = d.notes + (id to Note(id, "u", title = "Warmup", notes = "Does it help?", createdAt = t0, updatedAt = t0)),
                cells = d.cells + ("$id-a" to Cell("$id-a", "u", id, "train.py", "python", "def loss(): return 0.25", 0, createdAt = t0, updatedAt = t0)),
            )
        }
        NoteBooks.inStep(id)
    }

    @After fun gone() = runBlocking {
        Offline.update { d -> d.copy(notes = d.notes - id, cells = d.cells.filterValues { it.noteId != id }) }
        NoteBooks.forget(id)
        assertFalse(dir.exists())
    }

    @Test fun anAttemptRunsWithTheNotesOwnFiles() = runBlocking {
        File(dir, "helper.py").writeText("rate = 0.5")
        File(dir, "data/in.csv").apply { parentFile!!.mkdirs() }.writeText("x")
        File(dir, "results/train.txt").writeText("old")
        val new = app.pervestiga.data.Backend.newAttempt(id, "Lower the rate")
        try {
            val to = NoteBooks.folder(context, new)
            assertEquals("rate = 0.5" to "x", File(to, "helper.py").readText() to File(to, "data/in.csv").readText())
            assertFalse(File(to, "results/train.txt").exists())
            assertEquals(1, Offline.read().cellsOf(new).size)
        } finally {
            Offline.update { d -> d.copy(notes = d.notes - new, cells = d.cells.filterValues { it.noteId != new }) }
            NoteBooks.forget(new)
        }
    }

    private fun cell(code: String): String = runBlocking {
        val out = StringBuilder()
        val r = withContext(Dispatchers.Main) {
            DeviceRunner.run(context, this, "python", code, onStatus = {}, onOutput = { _, s -> out.append(s) }, timeoutMs = 90_000, noteId = id).done.await()
        }
        assertEquals(r.error?.text ?: "$out", RunOutcome.Ok, r.outcome)
        out.toString()
    }

    // The CI's 32-bit run is ARM code translated on an x86 machine, where the phone's Linux can't run (LinuxTest).
    private fun shell(command: String): String = runBlocking {
        assumeTrue("translated ARM", !(Build.SUPPORTED_ABIS[0].startsWith("x86") && context.applicationInfo.nativeLibraryDir.endsWith("arm")))
        val m = PhoneMachines.of(context, id)!!
        var o = m.run(command, 50.0, 300)
        var text = o.text
        while (o.done == null) { o = m.poll(o.job, o.at, 50.0); text += o.text }
        text
    }

    @Test fun cellsShareTheNotesFolder() {
        assertEquals("def loss(): return 0.25\n", File(dir, "cells/train.py").readText())
        assertEquals("0.25\n", cell("import train\nopen('data/loss.txt', 'w').write(str(train.loss()))\nprint(train.loss())"))
        assertEquals("0.25", File(dir, "data/loss.txt").readText())
        // Changed since: the Python that ran before takes it as it is now.
        File(dir, "cells/train.py").writeText("def loss(): return 0.75\n")
        assertEquals("0.75\n", cell("import train; print(train.loss())"))
    }

    /** A cell uses another cell and writes a file; the terminal reads it, and leaves one for the next cell. */
    @Test fun cellsAndTheTerminalShareTheNotesFolder() {
        assertEquals("0.25\n", cell("import train\nopen('data/loss.txt', 'w').write(str(train.loss()))\nprint(train.loss())"))
        assertTrue(shell("pwd; cat data/loss.txt; echo from-the-terminal > data/said.txt").contains("/work\n0.25"))
        assertEquals("from-the-terminal\n\n", cell("print(open('data/said.txt').read())"))
    }

    /** A sub-note is a folder in the note's: a cell uses its files there, and in Documents it is really in it. */
    @Test fun aSubNoteIsAFolderInTheNotes() = runBlocking {
        val sub = UUID.randomUUID().toString()
        val its = NoteBooks.folder(context, sub)
        Offline.update { d -> d.copy(notes = d.notes + (sub to Note(sub, "u", parentId = id, title = "Second try", createdAt = t0, updatedAt = t0))) }
        try {
            NoteBooks.inStep(sub)
            File(its, "data/x.txt").writeText("ten")
            assertEquals("ten\n", cell("open('Second try/data/y.txt', 'w').write('made')\nprint(open('Second try/data/x.txt').read())"))
            assertEquals("made", File(its, "data/y.txt").readText())
            assertEquals(emptyList<String>(), File(dir, "Second try").walkTopDown().filter { it.isFile }.map { it.path }.toList())
            if (Build.VERSION.SDK_INT >= 30) {
                @Suppress("DEPRECATION")
                val notes = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS), "Pervestiga/Notes")
                withTimeout(60_000) { while (notes.listFiles().orEmpty().none { File(it, "Second try/data/y.txt").isFile && File(it, "cells/train.py").isFile }) delay(300) }
            }
        } finally {
            Offline.update { d -> d.copy(notes = d.notes - sub) }
            NoteBooks.forget(sub)
        }
    }

    /** A program changes the note's folder: the cell that changed runs again, and so do those that import it or read a file that changed. */
    @Test fun whatChangesInTheFolderRunsByItself() = runBlocking {
        fun cells() = Offline.data.value.cellsOf(id)
        fun said(cell: String) = cells().firstOrNull { it.id == cell }?.lastRun?.stdout.orEmpty().trim()
        suspend fun press(cell: String, auto: Boolean) = withContext(Dispatchers.Main) { cells().first { it.id == cell }.let { CellRun(context, it).runNow(it.language, it.content, null, auto) } }
        suspend fun until(what: String, sees: () -> Boolean) = try { withTimeout(60_000) { while (!sees()) delay(200) } }
            catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("$what: ${cells().map { it.content to it.lastRun }}") }
        File(dir, "data").mkdirs()
        val data = File(dir, "data/x.txt").apply { writeText("ten") }
        Offline.update { d -> d.copy(cells = d.cells + listOf("import train; print('loss', train.loss())", "print(open('data/x.txt').read())", "print('alone')").mapIndexed { i, c -> "$id-$i" to Cell("$id-$i", "u", id, "", "python", c, i + 1, createdAt = t0, updatedAt = t0) }) }
        NoteBooks.inStep(id)
        val open = launch(Dispatchers.Main) { AutoRuns.follow(id, { false }, { press(it, true) }, { CellRuns.of(it)?.stop() }) }
        try {
            delay(3_000)
            assertEquals("nothing runs before the user has run something", emptyList<String>(), cells().filter { it.lastRun != null }.map { it.id })
            for (i in 0..2) assertEquals(RunOutcome.Ok, press("$id-$i", false))
            assertEquals(listOf("loss 0.25", "ten", "alone"), (0..2).map { said("$id-$it") })
            val alone = cells().first { it.id == "$id-2" }.lastRun!!.ranAt
            File(dir, "cells/train.py").writeText("def loss(): return 0.5\n")
            until("what imports a changed cell") { said("$id-0") == "loss 0.5" }
            data.writeText("eleven")
            until("what reads a changed file") { said("$id-1") == "eleven" }
            AutoRuns.set(id, false)
            data.writeText("twelve")
            delay(5_000)
            assertEquals("eleven", said("$id-1"))
            AutoRuns.set(id, true)
            until("turned on again") { said("$id-1") == "twelve" }
            assertEquals(alone, cells().first { it.id == "$id-2" }.lastRun!!.ranAt)
        } finally { open.cancel() }
    }

    /** The cell run as Run does it: where it runs is the app's to find. What it showed, and how it ended. */
    private fun press(code: String): Pair<RunOutcome, String> = runBlocking {
        withContext(Dispatchers.Main) {
            val run = CellRun(context, Cell("$id-b", "u", id, "", "python", code, 1, createdAt = t0, updatedAt = t0))
            run.runNow("python", code, null) to run.output.joinToString("") { it.text } + run.result?.error?.text.orEmpty()
        }
    }

    /** What is installed in the terminal a cell imports, and a command in a cell runs as there: nothing goes to the server. */
    @Test fun whatIsInstalledInTheTerminalWorksInACell() {
        // Another cell of the note is no library to look for elsewhere.
        assertEquals(RunOutcome.Ok to "0.25\n", press("import train; print(train.loss())"))
        val installed = shell("pip install -q einops && echo installed")
        assertTrue(installed, installed.trimEnd().endsWith("installed"))
        assertEquals(RunOutcome.Ok to "(3, 2)\n0.25\n", press("import einops, train\nimport numpy as np\nprint(einops.rearrange(np.zeros((2, 3)), 'a b -> b a').shape)\nprint(train.loss())").let { (end, said) -> end to said.removePrefix("Installing numpy (first use only)…\n") })
        // The built-in Python hasn't it, and finds that out as it runs: the cell is run again where it is.
        val late = press("m = __import__('ein' + 'ops')\nprint(m.__name__)")
        assertEquals(late.second, RunOutcome.Ok to true, late.first to late.second.endsWith("Running again with the terminal’s Python (requires einops).\neinops\n"))
        // What no one installed, beside the note's own file: it stays here, and says what to do.
        val lacks = press("import train, pvnothere")
        assertTrue(lacks.second, lacks.first == RunOutcome.Error && "Install pvnothere in the Terminal" in lacks.second && "No module named 'pvnothere'" in lacks.second)
        val command = press("!cat cells/train.py; pwd")
        assertEquals(RunOutcome.Ok to "def loss(): return 0.25\n/work\n", command)
        // A figure made there is kept as ever.
        val out = File(context.cacheDir, "py-out/$id")
        val said = StringBuilder()
        val r = runBlocking { withContext(Dispatchers.Main) {
            DeviceRunner.run(context, this, "python", "import einops\nimport matplotlib.pyplot as plt\nplt.plot([1, 3, 2])\nplt.show()", onStatus = {}, onOutput = { _, s -> said.append(s) }, timeoutMs = 600_000, outDir = out, noteId = id, linux = LinuxRun(byUser = true)).done.await()
        } }
        assertEquals(r.error?.text ?: "$said", RunOutcome.Ok, r.outcome)
        val kinds = LocalOutputs.read(out)!!.manifest.items.flatMap { it.files.values }.map { it.substringAfterLast('.') }
        assertTrue("$kinds", kinds.containsAll(listOf("png", "svg", "pdf")))
    }

    /** A run's figures and tables are files in the note's folder, in place of the run's before; what the code wrote there itself stays. */
    @Test fun whatARunMadeIsInTheFolder() {
        fun results() = File(dir, "results").walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path }.sorted().toList()
        fun run(code: String) = runBlocking { withContext(Dispatchers.Main) {
            val r = CellRun(context, Offline.data.value.cells.getValue("$id-a"))
            assertEquals(r.output.joinToString("") { it.text }, RunOutcome.Ok, r.runNow("python", code, null))
        } }
        run("import matplotlib.pyplot as plt, pandas as pd\nplt.plot([1, 3, 2])\nplt.show()\nplt.plot([2, 1])\nplt.savefig('results/mine.png')\nplt.close()\nprint('done')\npd.DataFrame({'a': [1, 2]})")
        assertEquals(listOf("results/mine.png", "results/train.txt", "results/train/figure-1.png", "results/train/table-1.csv"), results())
        assertTrue(File(dir, "results/train/table-1.csv").readText().contains("a"))
        run("print('nothing drawn')")
        runBlocking { NoteBooks.inStep(id) }
        assertEquals(listOf("results/mine.png", "results/train.txt"), results())
        assertEquals("nothing drawn\n", File(dir, "results/train.txt").readText())
    }

    @Test fun aFileChangedInTheTerminalChangesTheNote() = runBlocking {
        shell("echo 'def loss(): return 0.5' > cells/train.py; echo 'print(7)' > cells/eval.py; printf '# Warmup sweep\\n\\nIt helps.\\n' > note.md")
        withTimeout(15_000) { while (Offline.data.value.cellsOf(id).size < 2) delay(100) }
        val d = Offline.data.value
        assertEquals("Warmup sweep" to "It helps.", d.notes.getValue(id).let { it.title to it.notes })
        assertEquals(listOf("def loss(): return 0.5", "print(7)"), d.cellsOf(id).map { it.content })
        // The Python that ran before knows the module as it is now.
        assertEquals("0.5\n", cell("import train; print(train.loss())"))
    }
}
