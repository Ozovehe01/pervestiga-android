package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class PutInPlaceTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Whoever reads the file meanwhile has the old one or the new one, never none. */
    @Test fun aFileThatIsReplacedIsNeverGone() {
        val f = File(tmp.root, "note.md").apply { writeText("0") }
        val done = AtomicBoolean()
        val gone = AtomicInteger()
        val reader = thread { while (!done.get()) try { f.readText() } catch (_: java.io.IOException) { gone.incrementAndGet() } }
        repeat(20_000) { i -> val part = File(tmp.root, "note.md.part").apply { writeText("$i") }; putInPlace(part, f) }
        done.set(true); reader.join()
        assertEquals("19999", f.readText())
        assertEquals(0, gone.get())
        assertEquals(listOf("note.md"), tmp.root.list()!!.toList())
    }

    @Test fun anEmptyFolderInItsPlaceIsReplaced() {
        val at = File(tmp.root, "a").apply { mkdirs() }
        putInPlace(File(tmp.root, "part").apply { writeText("x") }, at)
        assertTrue(at.isFile)
    }
}
