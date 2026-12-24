package app.pervestiga.run

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KeepOnlyTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Signing out: the note's folder and its record stay; the terminal's sign-ins, history and copies go. */
    @Test fun aNotesFilesStayAndTheTerminalsGo() {
        val note = File(tmp.root, "n1")
        for (p in listOf("work/files/cells/train.py", "work/files/data/loss.txt", "work/state.json", "work/kept/objects/ab", "note.json", "home/.config/token", "shell.json", "terminal.json", "jobs/1"))
            File(note, p).apply { parentFile!!.mkdirs(); writeText(p) }
        keepOnly(note, listOf(File(note, "work/files"), File(note, "note.json")))
        assertEquals(setOf("work/files/cells/train.py", "work/files/data/loss.txt", "note.json"), note.walkTopDown().filter { it.isFile }.map { it.relativeTo(note).path }.toSet())
    }
}
