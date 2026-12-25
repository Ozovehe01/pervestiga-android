package app.pervestiga.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class WorkspaceTest {
    private val tmp = Files.createTempDirectory("ws").toFile()
    @After fun gone() { tmp.deleteRecursively() }

    /** The user's folder, on a real disk, with a clock of its own so every write has a new date. */
    private inner class Home : HomeFolder {
        val dir = File(tmp, "home").apply { mkdirs() }
        var clock = 1_000_000L
        var failAfter = Int.MAX_VALUE
        fun put(path: String, text: String) { File(dir, path).apply { parentFile!!.mkdirs(); writeText(text); clock += 2_000; setLastModified(clock) } }
        fun text(path: String) = File(dir, path).takeIf { it.isFile }?.readText()
        private fun stamp(f: File) = Stamp(f.length(), f.lastModified())
        override fun files(skip: (String, Boolean) -> Boolean) = dir.walk().onEnter { it == dir || !skip(it.relativeTo(dir).path, true) }.filter { it.isFile && !skip(it.relativeTo(dir).path, false) }.associate { it.relativeTo(dir).path to stamp(it) }
        override fun open(path: String) = File(dir, path).inputStream()
        override fun write(path: String, from: File): Stamp { if (failAfter-- <= 0) throw IOException("card removed"); put(path, from.readText()); return stamp(File(dir, path)) }
        override fun delete(path: String) { File(dir, path).delete() }
    }

    private val home = Home()
    private var ws = Workspace(File(tmp, "ws"))
    private fun mine(path: String) = File(ws.files, path)
    private fun edit(path: String, text: String) = mine(path).apply { parentFile!!.mkdirs() }.writeText(text)
    private fun kinds(cs: List<FileChange>) = cs.map { "${it.kind} ${it.path}${if (it.clash) " !" else ""}" }

    @Test fun bringsTheFolderInAndSavesChangesBack() {
        home.put("a.txt", "one"); home.put("data/b.csv", "1,2"); home.put("node_modules/x/i.js", "x"); home.put("old.txt", "o")
        assertEquals(setOf("a.txt", "data/b.csv", "old.txt"), ws.bring(home).brought.toSet())
        assertFalse(mine("node_modules").exists())
        assertEquals(emptyList<FileChange>(), ws.changes(home))
        edit("a.txt", "two"); edit("new/c.py", "print(1)"); mine("old.txt").delete(); edit(".git/HEAD", "x"); edit("node_modules/y.js", "y")
        assertEquals(listOf("Changed a.txt", "Added new/c.py", "Deleted old.txt"), kinds(ws.changes(home)))
        assertEquals("one", home.text("a.txt")) // nothing in the user's folder until it's saved
        val s = ws.saveTo(home)
        assertEquals(listOf("a.txt", "new/c.py"), s.saved); assertEquals(listOf("old.txt"), s.deleted)
        assertEquals("two", home.text("a.txt")); assertEquals("print(1)", home.text("new/c.py")); assertEquals(null, home.text("old.txt")); assertEquals(null, home.text(".git/HEAD"))
        assertEquals(emptyList<FileChange>(), Workspace(File(tmp, "ws")).changes(home)) // and it's remembered
    }

    @Test fun neverWritesOverWhatChangedInTheFolder() {
        home.put("a.txt", "one"); home.put("b.txt", "b"); ws.bring(home)
        edit("a.txt", "mine"); mine("b.txt").delete(); edit("n.txt", "mine")
        home.put("a.txt", "theirs"); home.put("b.txt", "b2"); home.put("n.txt", "theirs")
        assertEquals(listOf("Changed a.txt !", "Deleted b.txt !", "Added n.txt !"), kinds(ws.changes(home)))
        assertEquals(Saved(emptyList(), emptyList(), listOf("a.txt", "b.txt", "n.txt")), ws.saveTo(home))
        assertEquals("theirs", home.text("a.txt")); assertEquals("b2", home.text("b.txt")); assertEquals("theirs", home.text("n.txt"))
        assertEquals(listOf("a.txt"), ws.saveTo(home, setOf("a.txt"), anyway = setOf("a.txt")).saved)
        assertEquals("mine", home.text("a.txt")); assertEquals("theirs", home.text("n.txt"))
    }

    @Test fun bringingInKeepsUnsavedWork() {
        home.put("a.txt", "one"); home.put("b.txt", "b"); home.put("c.txt", "c"); home.put("d.txt", "d"); ws.bring(home)
        edit("a.txt", "mine"); edit("c.txt", "mine")
        home.put("a.txt", "theirs"); home.put("b.txt", "b2"); File(home.dir, "c.txt").delete(); File(home.dir, "d.txt").delete()
        val b = ws.bring(home)
        assertEquals(listOf("b.txt"), b.brought); assertEquals(listOf("a.txt"), b.clashes); assertEquals(listOf("d.txt"), b.removed)
        assertEquals("mine", mine("a.txt").readText()); assertEquals("b2", mine("b.txt").readText()); assertEquals("mine", mine("c.txt").readText()); assertFalse(mine("d.txt").exists())
        assertEquals(listOf("Changed a.txt !", "Added c.txt"), kinds(ws.changes(home)))
    }

    @Test fun aDeletedFileThatChangedThereIsNotBroughtBackSilently() {
        home.put("a.txt", "one"); ws.bring(home); mine("a.txt").delete(); home.put("a.txt", "two")
        assertEquals(listOf("a.txt"), ws.bring(home).clashes); assertFalse(mine("a.txt").exists())
    }

    @Test fun onlyADateChangedIsNoClash() {
        home.put("a.txt", "one"); ws.bring(home); edit("a.txt", "mine"); home.put("a.txt", "one")
        assertEquals(emptyList<String>(), ws.bring(home).clashes)
        assertEquals(listOf("a.txt"), ws.saveTo(home).saved)
    }

    @Test fun stoppedHalfWayItGoesOnFromThere() {
        ws.bring(home); edit("a.txt", "a"); edit("b.txt", "b"); home.failAfter = 1
        assertTrue(runCatching { ws.saveTo(home) }.isFailure)
        home.failAfter = Int.MAX_VALUE
        assertEquals(listOf("Added b.txt"), kinds(ws.changes(home))); assertEquals(listOf("b.txt"), ws.saveTo(home).saved)
    }

    @Test fun aLargeFileIsLeftOutAndSaid() {
        home.put("big.bin", "x".repeat(100)); home.put("a.txt", "a")
        ws = Workspace(File(tmp, "ws"), maxFile = 50)
        val b = ws.bring(home)
        assertEquals(listOf("big.bin"), b.tooBig); assertEquals(listOf("a.txt"), b.brought)
        assertEquals(emptyList<FileChange>(), ws.changes(home)) // and isn't taken for a deleted one
    }

    @Test fun aCheckpointTakesBackEverything() {
        edit("a.txt", "one"); edit("d/b.txt", "b"); edit("run.sh", "#!"); mine("run.sh").setExecutable(true)
        Files.createSymbolicLink(mine("l").toPath(), File("a.txt").toPath())
        val p = ws.checkpoint("before")
        edit("a.txt", "two"); mine("d").deleteRecursively(); edit("d", "now a file"); edit("x/y/z.txt", "new"); mine("run.sh").delete(); mine("l").delete(); edit("node_modules/k.js", "k")
        ws.checkpoint("after")
        ws.putBack(p.id)
        assertEquals("one", mine("a.txt").readText()); assertEquals("b", mine("d/b.txt").readText()); assertTrue(mine("run.sh").canExecute())
        assertEquals("one", mine("l").readText()); assertFalse(mine("x").exists()); assertTrue(mine("node_modules/k.js").exists())
        ws.putBack(ws.checkpoints().last().id) // and forward again
        assertEquals("two", mine("a.txt").readText()); assertEquals("now a file", mine("d").readText()); assertEquals("new", mine("x/y/z.txt").readText())
    }

    /** As PRoot has it: each name leads to a name that leads to the file, all kept elsewhere. */
    @Test fun aFileWithTwoNamesIsAFile() {
        home.put("a.txt", "one"); home.put("b.txt", "b"); ws.bring(home)
        val kept = File(tmp, "kept").apply { mkdirs() }
        fun twoNames(vararg paths: String) {
            mine(paths[0]).renameTo(File(kept, ".l2s.x0001.0002"))
            Files.createSymbolicLink(File(kept, ".l2s.x0001").toPath(), File(kept, ".l2s.x0001.0002").toPath())
            for (p in paths) Files.createSymbolicLink(mine(p).toPath(), File(kept, ".l2s.x0001").toPath())
        }
        twoNames("a.txt", "also.txt"); edit(".l2s.y0001.0002", "an earlier version's")
        assertEquals(listOf("Added also.txt"), kinds(ws.changes(home)))
        ws.saveTo(home); assertEquals("one" to "one", home.text("a.txt") to home.text("also.txt"))
        val p = ws.checkpoint("before"); mine("a.txt").writeText("two")
        assertEquals(listOf("Changed a.txt", "Changed also.txt"), kinds(ws.changedSince(p.id)).sorted())
        ws.putBack(p.id); assertEquals("one" to "one", mine("a.txt").readText() to mine("also.txt").readText())
    }

    @Test fun oldCheckpointsMakeRoom() {
        repeat(40) { edit("a.txt", "v$it"); ws.checkpoint("$it") }
        assertEquals(30, ws.checkpoints().size); assertEquals("10", ws.checkpoints().first().label)
        assertEquals(30, File(tmp, "ws/kept/objects").list()!!.size)
        ws.putBack(ws.checkpoints().first().id); assertEquals("v10", mine("a.txt").readText())
    }

    @Test fun aLinkOutOfTheWorkspaceIsNotFollowed() {
        val outside = File(tmp, "outside").apply { mkdirs(); File(this, "s.txt").writeText("secret") }
        Files.createSymbolicLink(mine("out").toPath(), outside.toPath()); Files.createSymbolicLink(mine("s").toPath(), File(outside, "s.txt").toPath())
        assertEquals(emptyList<FileChange>(), ws.changes(home)) // what it points to isn't the workspace's to save
        home.put("out/evil.txt", "x")
        assertTrue(runCatching { ws.bring(home) }.exceptionOrNull() is IOException)
        assertEquals(listOf("s.txt"), outside.list()!!.toList())
        val p = ws.checkpoint("c"); mine("out").delete(); ws.putBack(p.id)
        assertEquals("secret", File(outside, "s.txt").readText())
    }
}
