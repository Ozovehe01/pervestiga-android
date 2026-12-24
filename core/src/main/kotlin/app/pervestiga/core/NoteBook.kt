package app.pervestiga.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

// A note as a real folder, the one its cells, its terminal and the Assistant all work in:
//
//   note.md            the title and the text
//   cells/train.py     a file for each cell (cell-1.py when it has no name)
//   cells/train.notes.md   its notes before and after the run, when it has any
//   data/              the note's data
//   results/train.txt  what each cell's last run printed
//
// Which file is which cell, and what each said when both sides last agreed, is the app's own record. It
// is kept outside the folder: git would put an old one back with the old files, and the app would then
// take what was checked out for its own old text and write over it.
//
// It goes both ways. A cell changed in the app changes its file; a file changed by a program (an
// editor in the terminal, Claude Code, git) changes the cell; a new code file in cells/ is a new cell.
// When both sides changed the same thing, the app's stays and the file's is put in kept/, so nothing
// written is ever lost. Pure files: it works the same on a phone and on a computer.

const val NOTE_FILE = "note.md"
const val CELLS_DIR = "cells"
const val DATA_DIR = "data"
const val RESULTS_DIR = "results"
const val KEPT_DIR = "kept"
private const val NOTES_END = ".notes.md"
private const val BEFORE = "## Before the run"
private const val AFTER = "## After the run"
private const val MAX_TITLE = 200
private const val MAX_BODY = 200_000
private const val MAX_CODE = 1_048_576
private const val MAX_CELL_NOTE = 100_000

private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

class NoteBook(val dir: File, private val record: File) {
    /** One file as both sides last agreed on it: [file] is a hash of the file, [app] of what the app has for it. */
    @Serializable
    private data class Agreed(val path: String, val file: String, val app: String)

    @Serializable
    private data class CellFiles(val code: Agreed, val notes: Agreed? = null, val result: Agreed? = null)

    @Serializable
    private data class Record(val note: String, val text: Agreed? = null, val cells: Map<String, CellFiles> = emptyMap())

    private class Write(val path: String, val text: String?, /** The file's hash when this was decided; null when there was none. */ val seen: String?)

    /**
     * What to do for both sides to agree. The caller makes [changes] in the app first, then calls
     * [finish]: stopped in between, the next look finds the same changes again.
     */
    class Step internal constructor(
        val changes: List<Op>,
        /** Files whose text was put in kept/, because the app had changed the same thing. */
        val kept: List<String>,
        /** Files too large to be a cell or a note. */
        val tooBig: List<String>,
        /** A file was still being written: look again in a moment. */
        val again: Boolean,
        /** Null when no file has to change. */
        private val files: (() -> Unit)?,
    ) {
        /** Nothing to do on either side. */
        val quiet get() = changes.isEmpty() && files == null

        fun finish() { files?.invoke() }
    }

    private fun finish(copies: Map<String, String>, writes: List<Write>, record: Record) {
        listOf(CELLS_DIR, DATA_DIR, RESULTS_DIR).forEach { File(dir, it).mkdirs() }
        for ((path, text) in copies) put(path, text)
        for (w in writes) {
            // Changed again since it was looked at: it is left as it is, and the next look settles it.
            if (hashOf(w.path) != w.seen) continue
            if (w.text == null) File(dir, w.path).delete() else put(w.path, w.text)
        }
        put(this.record, json.encodeToString(Record.serializer(), record))
    }

    private fun read(path: String): String? = File(dir, path).takeIf { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }?.readText()
    private fun hashOf(path: String): String? = read(path)?.let(::hash)

    private fun put(path: String, text: String) = put(File(dir, path), text)

    /** Whole or not at all. The half-written copy is beside the record, not among the user's files. */
    private fun put(to: File, text: String) {
        to.parentFile.mkdirs()
        val made = File.createTempFile("saving", null, record.parentFile.apply { mkdirs() })
        try {
            made.writeText(text)
            Files.move(made.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally { made.delete() }
    }

    private fun record(noteId: String): Record =
        runCatching { json.decodeFromString(Record.serializer(), record.readText()) }.getOrNull()
            // Only names that are really files of this folder are believed.
            ?.takeIf { r -> r.note == noteId && r.cells.values.all { c -> inFolder(c.code.path, CELLS_DIR) && (c.notes == null || inFolder(c.notes.path, CELLS_DIR)) && (c.result == null || inFolder(c.result.path, RESULTS_DIR)) } }
            ?: Record(noteId)

    private fun inFolder(path: String, folder: String) = path.startsWith("$folder/") && path.removePrefix("$folder/").let { it.isNotEmpty() && '/' !in it && it != "." && it != ".." }

    /** Looks at both sides. [now] is the time for new rows (ISO); [clock] tells which files are still being written. */
    fun look(note: Note, cells: List<Cell>, now: String, newId: () -> String, clock: Long = System.currentTimeMillis()): Step {
        val was = record(note.id)
        val ops = mutableListOf<Op>()
        val kept = mutableListOf<String>()
        val tooBig = mutableListOf<String>()
        val copies = LinkedHashMap<String, String>()
        val writes = mutableListOf<Write>()
        var again = false

        fun keep(path: String, text: String) {
            val name = path.substringAfterLast('/')
            val at = now.take(19).replace(':', '.').replace('T', ' ')
            var to = "$KEPT_DIR/$at $name"
            var n = 2
            while (to in copies || File(dir, to).exists()) to = "$KEPT_DIR/$at (${n++}) $name"
            copies[to] = text
            kept += to
        }
        fun writing(path: String) = clock - File(dir, path).lastModified() in 0 until SETTLED_MS

        /** One text on both sides. [take] is given the file's text when only the file changed, and answers what the app then has (null: not taken). */
        fun settle(path: String, before: Agreed?, app: String, asFile: (String) -> String, take: (String) -> String?): Agreed {
            val disk = read(path)
            val seen = disk?.let(::hash)
            val appHash = hash(app)
            val moved = before != null && before.path != path
            if (before != null && !moved && disk != null && seen == before.file && appHash == before.app) return before
            val text = asFile(app)
            val fileChanged = disk != null && seen != before?.file && disk != text
            if (fileChanged && before != null && !moved && writing(path)) { again = true; return before }
            if (fileChanged) {
                if (before != null && !moved && appHash == before.app) take(disk!!)?.let { return Agreed(path, seen!!, hash(it)) }
                keep(path, disk!!)
            }
            if (disk != text) writes += Write(path, text, seen)
            return Agreed(path, hash(text), appHash)
        }

        // The note's text.
        val text = settle(NOTE_FILE, was.text, noteText(note.title, note.notes), { it }) { disk ->
            val (title, body) = readNote(disk, note.title)
            if (title.length > MAX_TITLE || body.length > MAX_BODY) { tooBig += NOTE_FILE; return@settle null }
            val f = buildMap {
                if (title != note.title) put("title", JsonPrimitive(title))
                if (body != note.notes) put("notes", JsonPrimitive(body))
            }
            if (f.isNotEmpty()) ops += Op.PatchNote(note.id, JsonObject(f))
            noteText(title, body)
        }

        // The files in cells/ the record doesn't know, and the cells whose file is gone.
        val known = was.cells.values.flatMap { listOfNotNull(it.code.path, it.notes?.path) }.toSet()
        val unknown = File(dir, CELLS_DIR).listFiles().orEmpty().map { "$CELLS_DIR/${it.name}" }
            .filter { it !in known && isCode(it) && Files.isRegularFile(File(dir, it).toPath(), LinkOption.NOFOLLOW_LINKS) }.sorted().toMutableList()
        val live = cells.associateBy { it.id }
        val gone = was.cells.filterKeys { it in live }.filterValues { !File(dir, it.code.path).exists() }
        // All of them at once is a folder that was lost or emptied, not cells someone deleted one by one: they are written again.
        val lostAll = gone.isNotEmpty() && gone.size == was.cells.keys.count { it in live } && unknown.isEmpty()
        // Gone only now: git and some editors take a file away and put it back. Nothing is decided until the folder has rested.
        val resting = clock - File(dir, CELLS_DIR).lastModified() !in 0 until GONE_MS
        val waiting = HashSet<String>()
        val renamed = HashMap<String, String>()
        val deleted = HashSet<String>()
        if (!lostAll || !resting) for ((id, f) in gone) {
            val to = unknown.firstOrNull { hashOf(it) == f.code.file }
            if (to != null) { renamed[id] = to; unknown -= to }
            else if (!resting) { waiting += id; again = true }
            else if (hash(live.getValue(id).content) == f.code.app) deleted += id // unless the app has changed it since
        }

        val taken = HashSet<String>()
        was.cells.forEach { (id, f) -> if (id in live && id !in deleted) taken += (renamed[id] ?: f.code.path).lowercase() }
        unknown.forEach { taken += it.lowercase() }
        val out = LinkedHashMap<String, CellFiles>()
        for (c in cells) {
            if (c.id in deleted) { ops += Op.DeleteCell(c.id); continue }
            val f = was.cells[c.id]
            if (c.id in waiting) { out[c.id] = f!!; continue }
            var before = f?.code
            var language = c.language
            renamed[c.id]?.let { to ->
                before = Agreed(to, before!!.file, before!!.app)
                languageFromFilename(to)?.takeIf { it != c.language }?.let { language = it; ops += Op.PatchCell(c.id, JsonObject(mapOf("language" to JsonPrimitive(it)))) }
            }
            // Its name stays for good, so what a program has open or imports goes on working; only another language gives another ending.
            val had = before?.path
            val path = if (had != null && languageFromFilename(had) == language) had else newName(c, language, taken)
            if (had != null && had != path) hashOf(had)?.let { h ->
                if (h != before!!.file) keep(had, read(had)!!)
                writes += Write(had, null, h)
            }
            val code = settle(path, before, c.content, ::ended) { disk ->
                val code = disk.removeSuffix("\n")
                if (code.length > MAX_CODE) { tooBig += path; return@settle null }
                if (code != c.content) ops += Op.PatchCell(c.id, JsonObject(mapOf("content" to JsonPrimitive(code))))
                code
            }
            val stem = path.removePrefix("$CELLS_DIR/").substringBeforeLast('.')
            out[c.id] = CellFiles(code, cellNotes(c, f?.notes, "$CELLS_DIR/$stem$NOTES_END", ::settle, ops, writes, ::keep) { if (!resting) again = true; resting }, result(c, f?.result, "$RESULTS_DIR/$stem.txt", writes))
        }

        // Cells deleted in the app: their files go, and one a program had changed since is kept.
        for ((id, f) in was.cells) if (id !in live || id in deleted) for (a in listOfNotNull(f.code, f.notes, f.result)) {
            val disk = read(a.path) ?: continue
            if (out.values.any { it.code.path == a.path }) continue
            if (hash(disk) != a.file && a !== f.result) keep(a.path, disk)
            writes += Write(a.path, null, hash(disk))
        }

        // New code files are new cells, after the others.
        var position = endPosition(cells)
        val made = mutableListOf<Cell>()
        for (path in unknown) {
            if (File(dir, path).length() > MAX_CODE) { tooBig += path; continue }
            if (writing(path)) { again = true; continue }
            val disk = read(path) ?: continue
            if ('\u0000' in disk) continue
            val name = path.removePrefix("$CELLS_DIR/")
            val c = Cell(newId(), note.userId, note.id, filename = name.take(200), language = languageFromFilename(name)!!, content = disk.removeSuffix("\n"), position = position++, createdAt = now, updatedAt = now)
            made += c
            out[c.id] = CellFiles(Agreed(path, hash(disk), hash(c.content)))
        }
        if (made.isNotEmpty()) ops += Op.CreateCells(made)

        val next = Record(note.id, text, out)
        val same = next == was && writes.isEmpty() && copies.isEmpty()
        return Step(ops, kept, tooBig, again, if (same) null else ({ finish(copies, writes, next) }))
    }

    private fun cellNotes(
        c: Cell, before: Agreed?, path: String,
        settle: (String, Agreed?, String, (String) -> String, (String) -> String?) -> Agreed,
        ops: MutableList<Op>, writes: MutableList<Write>, keep: (String, String) -> Unit, goneForGood: () -> Boolean,
    ): Agreed? {
        if (before != null && before.path != path) read(before.path)?.let { old ->
            if (hash(old) != before.file) keep(before.path, old)
            writes += Write(before.path, null, hash(old))
        }
        val app = notesText(c.noteBefore, c.noteAfter)
        val same = before?.takeIf { it.path == path }
        // None on either side, or the file was deleted and the app hasn't written there since.
        if (app.isEmpty() && !File(dir, path).exists()) return null
        if (same != null && !File(dir, path).exists() && hash(app) == same.app) {
            if (!goneForGood()) return same
            ops += Op.PatchCell(c.id, JsonObject(mapOf("note_before" to JsonPrimitive(""), "note_after" to JsonPrimitive(""))))
            return null
        }
        // Emptied in the app: the file goes, unless a program has written in it.
        if (app.isEmpty() && same != null && hashOf(path) == same.file && hash(app) != same.app) { writes += Write(path, null, same.file); return null }
        // A file made beside a cell that had no notes is taken as its notes.
        val from = same ?: Agreed(path, "", hash(app)).takeIf { app.isEmpty() }
        return settle(path, from, app, { it }) { disk ->
            val (b, a) = readNotes(disk)
            val f = buildMap {
                if (b != c.noteBefore) put("note_before", JsonPrimitive(b))
                if (a != c.noteAfter) put("note_after", JsonPrimitive(a))
            }
            if (b.length > MAX_CELL_NOTE || a.length > MAX_CELL_NOTE) null
            else { if (f.isNotEmpty()) ops += Op.PatchCell(c.id, JsonObject(f)); notesText(b, a) }
        }
    }

    /** What the last run printed: written by the app only. */
    private fun result(c: Cell, before: Agreed?, path: String, writes: MutableList<Write>): Agreed? {
        if (before != null && before.path != path) hashOf(before.path)?.let { writes += Write(before.path, null, it) }
        val r = c.lastRun
        val same = before?.takeIf { it.path == path }
        if (r == null) { if (same != null) hashOf(path)?.let { writes += Write(path, null, it) }; return null }
        val text = printed(r)
        val h = hash(text)
        if (same != null && same.app == h && File(dir, path).exists()) return same
        hashOf(path).let { seen -> if (seen != h) writes += Write(path, text, seen) }
        return Agreed(path, h, h)
    }

    companion object {
        /** A file changed less than this ago may be half written. */
        const val SETTLED_MS = 700L

        /** A file missing from a folder that changed less than this ago may be on its way back. */
        const val GONE_MS = 3_000L

        private fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
        private fun ended(s: String) = if (s.isEmpty() || s.endsWith("\n")) s else "$s\n"

        /** Languages a new file in cells/ makes a cell of: code and writing, not data or settings a program keeps there. */
        private val NOT_CELLS = setOf("text", "json", "yaml")
        private fun isCode(path: String): Boolean =
            !path.endsWith(NOTES_END) && !path.substringAfterLast('/').startsWith(".") && !path.endsWith(".ipynb", true) && languageFromFilename(path)?.let { it !in NOT_CELLS } == true

        /** The file of a cell that has none yet: the cell's own name when it has one, else its place. */
        private fun newName(c: Cell, language: String, taken: MutableSet<String>): String {
            val ext = languageConfig(language).ext.first()
            val stem = safeName(c.filename.trim().substringBeforeLast('.').removeSuffix(".notes"), "").trimStart('.').ifEmpty { "cell-${c.position + 1}" }
            val own = c.filename.substringAfterLast('.', "").takeIf { it.isNotEmpty() && languageFromFilename(c.filename) == language } ?: ext
            var name = "$CELLS_DIR/$stem.$own"
            var n = 2
            while (!taken.add(name.lowercase())) name = "$CELLS_DIR/$stem-${n++}.$own"
            return name
        }

        private fun noteText(title: String, body: String) = "# ${title.ifBlank { UNTITLED }}\n" + if (body.isEmpty()) "" else "\n${ended(body)}"
        private const val UNTITLED = "Untitled"

        /** The title and text in note.md. With no title on its first line, the title stays as it was. */
        private fun readNote(s: String, title: String): Pair<String, String> {
            val first = s.substringBefore('\n').trimEnd('\r')
            if (!first.startsWith("# ")) return title to s.removeSuffix("\n")
            val said = first.removePrefix("# ").trim()
            return (if (title.isBlank() && said == UNTITLED) title else said) to s.substringAfter('\n', "").removePrefix("\n").removeSuffix("\n")
        }

        private fun notesText(before: String, after: String): String = buildString {
            if (before.isNotEmpty()) append(BEFORE).append("\n\n").append(ended(before))
            if (after.isNotEmpty()) { if (isNotEmpty()) append('\n'); append(AFTER).append("\n\n").append(ended(after)) }
        }

        /** What comes before any heading of ours is the note before the run. */
        private fun readNotes(s: String): Pair<String, String> {
            val lines = s.lines()
            val at = lines.indexOf(AFTER)
            fun text(l: List<String>) = l.joinToString("\n").trim('\n', '\r')
            val first = if (at < 0) lines else lines.take(at)
            return text(if (first.firstOrNull { it.isNotBlank() } == BEFORE) first.dropWhile { it.isBlank() }.drop(1) else first) to (if (at < 0) "" else text(lines.drop(at + 1)))
        }

        private fun printed(r: LastRun): String = ended(listOf(cleanStream(r.stdout), cleanStream(r.stderr)).filter { it.isNotBlank() }.joinToString("\n"))
    }
}
