package app.pervestiga.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The Assistant's work on the phone's files: only in connected folders, nothing lost, Undo puts it back. */
class PhoneFilesTest {
    private class Disk(val files: MutableMap<String, ByteArray>, val open: List<PhoneFolder>) : AgentFiles {
        val originals = mutableMapOf<String, ByteArray>()
        override suspend fun folders() = open
        override suspend fun list(path: String): List<PhoneEntry>? {
            val under = files.keys.filter { it.startsWith("$path/") }
            if (under.isEmpty() && open.none { it.name == path }) return null
            return under.map { it.removePrefix("$path/") }.groupBy { it.substringBefore('/') }.map { (n, all) ->
                val folder = all.any { '/' in it }
                PhoneEntry("$path/$n", folder, if (folder) 0 else files["$path/$n"]!!.size.toLong())
            }
        }
        override suspend fun stat(path: String) = files[path]?.let { PhoneEntry(path, false, it.size.toLong()) } ?: if (files.keys.any { it.startsWith("$path/") }) PhoneEntry(path, true) else null
        override suspend fun read(path: String, max: Long) = files[path]!!.let { it.copyOf(minOf(max, it.size.toLong()).toInt()) }
        override suspend fun write(path: String, bytes: ByteArray): PhoneChange {
            val id = files[path]?.let { "o${originals.size}".also { k -> originals[k] = files[path]!! } }
            files[path] = bytes
            return PhoneChange(path, id, bytes.contentHashCode().toString())
        }
        override suspend fun putBack(change: PhoneChange) {
            if (files[change.path]?.contentHashCode()?.toString() != change.wrote) return
            if (change.original == null) files.remove(change.path) else files[change.path] = originals[change.original]!!
        }
        override suspend fun copyToData(path: String) = path.substringAfterLast('/') to files[path]!!.size.toLong()
    }

    private fun disk(vararg f: Pair<String, String>, readOnly: Boolean = false) =
        Disk(f.associate { it.first to it.second.toByteArray() }.toMutableMap(), listOf(PhoneFolder("Thesis", !readOnly)))

    private fun noteWith(d: AgentFiles?, code: String = "") = object : AgentNote {
        override suspend fun read() = Triple("t", "body", emptyList<Cell>())
        override suspend fun add(language: String, code: String) = "x"
        override suspend fun setCode(id: String, code: String) {}
        override suspend fun run(id: String, where: String?, gpuOk: Boolean) {}
        override suspend fun remove(id: String) {}
        override suspend fun setBody(text: String) {}
        override val files = d
    }

    private fun Disk.text(path: String) = files[path]?.toString(Charsets.UTF_8)

    @Test fun readsCreatesEditsAndUndoes() = runTest {
        val d = disk("Thesis/notes.txt" to "one\ntwo\nthree\n", "Thesis/data/a.csv" to "x,y\n1,2\n")
        val note = noteWith(d)
        val undo = AgentUndo()
        assertTrue(makeCall(AgentCall("list_files"), note, undo).first.contains("- Thesis/"))
        val inside = makeCall(AgentCall("list_files", path = "Thesis"), note, undo).first
        assertTrue(inside, inside.contains("- Thesis/data/ (folder)") && inside.contains("- Thesis/notes.txt (14 B)"))
        assertTrue(makeCall(AgentCall("read_file", path = "Thesis/notes.txt"), note, undo).first.endsWith("Lines 1 to 3 of 3:\n1: one\n2: two\n3: three"))

        val edit = makeCall(AgentCall("edit_file", path = "Thesis/notes.txt", find = "two", replace = "2"), note, undo)
        assertEquals("ok", edit.second.tone)
        assertEquals("two", edit.second.detail!!.before)
        assertEquals("one\n2\nthree\n", d.text("Thesis/notes.txt"))
        makeCall(AgentCall("write_file", path = "Thesis/notes.txt", text = "all new"), note, undo)
        makeCall(AgentCall("write_file", path = "Thesis/out/summary.md", text = "# Done"), note, undo)
        assertEquals("# Done", d.text("Thesis/out/summary.md"))
        assertEquals(3, undo.files.size)
        // Kept over a restart, then put back through every version.
        undoAgent(note, undoFromKept(keptChanges(undo)))
        assertEquals("one\ntwo\nthree\n", d.text("Thesis/notes.txt"))
        assertNull(d.files["Thesis/out/summary.md"])
    }

    @Test fun undoLeavesAFileChangedSince() = runTest {
        val d = disk("Thesis/a.txt" to "a")
        val undo = AgentUndo()
        makeCall(AgentCall("write_file", path = "Thesis/a.txt", text = "b"), noteWith(d), undo)
        d.files["Thesis/a.txt"] = "mine".toByteArray()
        undoAgent(noteWith(d), undo)
        assertEquals("mine", d.text("Thesis/a.txt"))
    }

    @Test fun staysInsideConnectedFolders() = runTest {
        val d = disk("Thesis/a.txt" to "a")
        for (p in listOf("Thesis/../Other/x.txt", "../x.txt", "Other/x.txt", "/data/data/x.txt", "Thesis\\..\\x.txt")) {
            val r = makeCall(AgentCall("write_file", path = p, text = "x"), noteWith(d), AgentUndo())
            assertEquals(p, "fail", r.second.tone)
        }
        assertEquals(setOf("Thesis/a.txt"), d.files.keys.toSet())
        val locked = disk("Thesis/a.txt" to "a", readOnly = true)
        for (c in listOf(AgentCall("write_file", path = "Thesis/a.txt", text = "x"), AgentCall("edit_file", path = "Thesis/a.txt", find = "a", replace = "x")))
            assertEquals("fail", makeCall(c, noteWith(locked), AgentUndo()).second.tone)
        assertEquals("a", locked.text("Thesis/a.txt"))
        assertEquals("fail", makeCall(AgentCall("read_file", path = "Thesis/a.txt"), noteWith(null), AgentUndo()).second.tone)
    }

    @Test fun editNeedsOnePlace() = runTest {
        val d = disk("Thesis/a.txt" to "x x")
        assertTrue(makeCall(AgentCall("edit_file", path = "Thesis/a.txt", find = "x", replace = "y"), noteWith(d), AgentUndo()).first.contains("2 times"))
        assertTrue(makeCall(AgentCall("edit_file", path = "Thesis/a.txt", find = "z", replace = "y"), noteWith(d), AgentUndo()).first.contains("isn't in"))
        assertEquals("x x", d.text("Thesis/a.txt"))
    }

    @Test fun keepsHowAFileWasWritten() = runTest {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val d = disk()
        d.files["Thesis/win.txt"] = bom + "é one\r\ntwo\r\n".toByteArray()
        d.files["Thesis/old.txt"] = "caf\u00e9 one".toByteArray(Charsets.ISO_8859_1)
        makeCall(AgentCall("edit_file", path = "Thesis/win.txt", find = "one\ntwo", replace = "1\n2"), noteWith(d), AgentUndo())
        assertArrayEquals(bom + "é 1\r\n2\r\n".toByteArray(), d.files["Thesis/win.txt"])
        makeCall(AgentCall("edit_file", path = "Thesis/old.txt", find = "one", replace = "1"), noteWith(d), AgentUndo())
        assertArrayEquals("caf\u00e9 1".toByteArray(Charsets.ISO_8859_1), d.files["Thesis/old.txt"])
    }

    @Test fun findsByNameAndText() = runTest {
        val d = disk("Thesis/budget.csv" to "a,b", "Thesis/deep/notes.md" to "first\nThe yield was 42 percent", "Thesis/photo.jpg" to "yield")
        val byText = makeCall(AgentCall("find_files", query = "Yield 42"), noteWith(d), AgentUndo()).first
        assertTrue(byText, byText.contains("Thesis/deep/notes.md") && byText.contains("line 2: The yield was 42 percent") && "photo" !in byText)
        assertTrue(makeCall(AgentCall("find_files", query = "budget"), noteWith(d), AgentUndo()).first.contains("Thesis/budget.csv"))
        assertTrue(makeCall(AgentCall("find_files", query = "nothing"), noteWith(d), AgentUndo()).first.startsWith("No files"))
    }

    @Test fun longFilesComeInParts() {
        val text = (1..3000).joinToString("\n") { "line number $it" }
        val first = numberedPage(text)
        val next = Regex("read on from line (\\d+)").find(first)!!.groupValues[1].toInt()
        assertTrue(first.length < Live.MAX_RESULT_CHARS)
        assertTrue(numberedPage(text, next).contains("\n$next: line number $next\n"))
        assertTrue(numberedPage(text, 3000).endsWith("3000: line number 3000"))
        assertTrue(numberedPage("x".repeat(50_000)).length < Live.MAX_RESULT_CHARS)
        assertEquals("The file is empty.", numberedPage(""))
    }

    @Test fun binaryFilesSayWhatToDo() = runTest {
        val d = disk("Thesis/p.pdf" to "%PDF")
        d.files["Thesis/x.bin"] = byteArrayOf(0, 1, 2, 0)
        val pdf = makeCall(AgentCall("read_file", path = "Thesis/p.pdf"), noteWith(d), AgentUndo())
        assertTrue(pdf.first, pdf.first.contains("pypdf"))
        assertEquals("fail", makeCall(AgentCall("read_file", path = "Thesis/x.bin"), noteWith(d), AgentUndo()).second.tone)
        assertEquals("fail", makeCall(AgentCall("write_file", path = "Thesis/new.xlsx", text = "a"), noteWith(d), AgentUndo()).second.tone)
    }

    @Test fun wordDocuments() = runTest {
        val d = disk()
        val undo = AgentUndo()
        makeCall(AgentCall("write_file", path = "Thesis/r.docx", text = "# Results & more\n\nThe **yield** was <42>.\n- one"), noteWith(d), undo)
        assertEquals("Results & more\n\nThe yield was <42>.\n•  one", Office.text("docx", d.files["Thesis/r.docx"]!!))
        // The text to change runs over a bold run and a plain one.
        makeCall(AgentCall("edit_file", path = "Thesis/r.docx", find = "yield was <42>", replace = "output is 43"), noteWith(d), undo)
        assertEquals("Results & more\n\nThe output is 43.\n•  one", Office.text("docx", d.files["Thesis/r.docx"]!!))
        assertNull(Office.replace(d.files["Thesis/r.docx"]!!, "43.\n•", "x"))
    }

    @Test fun excelAndSlides() {
        fun zip(vararg f: Pair<String, String>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> f.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } } }.toByteArray()
        val x = zip(
            "xl/workbook.xml" to "<workbook><sheets><sheet name=\"Trial &amp; error\" sheetId=\"1\"/></sheets></workbook>",
            "xl/sharedStrings.xml" to "<sst><si><t>dose</t></si><si><r><t>yi</t></r><r><t>eld</t></r></si></sst>",
            "xl/worksheets/sheet1.xml" to "<worksheet><cols><col min=\"1\"/></cols><sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"C1\" t=\"s\"><v>1</v></c></row><row r=\"2\"><c r=\"A2\"><v>1.5</v></c><c r=\"B2\" s=\"1\"/><c r=\"C2\"><f>A2*2</f><v>3</v></c></row></sheetData></worksheet>",
        )
        assertEquals("Sheet: Trial & error\ndose\t\tyield\n1.5\t\t3", Office.text("xlsx", x))
        assertEquals("Slide 1\nHello there", Office.text("pptx", zip("ppt/slides/slide1.xml" to "<p:sld><a:p><a:pPr/><a:r><a:t>Hello </a:t></a:r><a:r><a:t>there</a:t></a:r></a:p></p:sld>")))
    }

    @Test fun pathsACellNames() {
        val folders = listOf(PhoneFolder("Thesis", true), PhoneFolder("My Data", true))
        assertEquals(listOf("Thesis/data/a.csv", "My Data/b.xlsx", "Thesis/out"), phonePathsIn("pd.read_csv(\"Thesis/data/a.csv\"); open('My Data/b.xlsx'); f\"Thesis/out/{n}.csv\"; x = \"Thesisx/a\"", folders))
        assertEquals(listOf("Thesis"), phonePathsIn("glob('Thesis/*.csv')", folders))
        assertEquals(emptyList<String>(), phonePathsIn("open('Thesis/../secret')", folders))
    }

    @Test fun askingForAFolderIsAButton() = runTest {
        val r = makeCall(AgentCall("connect_folder", why = "Your thesis data"), noteWith(disk()), AgentUndo())
        assertEquals("connect_folder", r.second.detail!!.kind)
        assertNull(r.second.kept().detail)
        assertNotNull(r.first)
    }
}
