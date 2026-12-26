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
import java.util.UUID

// A note as a real folder, the one its cells, its terminal and the Assistant all work in:
//
//   note.md            the title and the text
//   cells/train.py     a file for each cell (cell-1.py when it has no name)
//   cells/train.notes.md   its notes before and after the run, when it has any
//   data/              the note's data
//   results/train.txt  what each cell's last run printed
//   results/train/     its figures, tables and charts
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
    private data class CellFiles(val code: Agreed, val notes: Agreed? = null, val result: Agreed? = null, val made: Made? = null)

    /** What the run of [run] (when it ran) made, as the app put it in results/[folder]/: each file's name and hash. */
    @Serializable
    private data class Made(val run: String, val folder: String, val files: Map<String, String>)

    @Serializable
    private data class Record(val note: String, val text: Agreed? = null, val cells: Map<String, CellFiles> = emptyMap())

    /** A file the app made in results/, to move to [to] or, when that is null, to delete; left alone once it is no longer as the app made it. */
    private class Move(val path: String, val to: String?, val seen: String)

    private class Write(val path: String, val text: String?, /** The file's hash when this was decided; null when there was none. */ val seen: String?)

    /**
     * What to do for both sides to agree. The caller makes [changes] in the app first, then calls
     * [finish]: stopped in between, the next look finds the same changes again.
     */
    class Step internal constructor(
        val changes: List<Op>,
        /** Files whose text was put in kept/, because the app had changed the same thing: each with where it is now. */
        val kept: Map<String, String>,
        /** Files too large to be a cell or a note. */
        val tooBig: List<String>,
        /** A file was still being written: look again in a moment. */
        val again: Boolean,
        /** Null when no file has to change. */
        private val files: (() -> Unit)?,
    ) {
        /** What the user is told of it: what of theirs isn't where they left it, and what the app doesn't show. */
        val said: List<String>
            get() = kept.map { (path, to) ->
                if (path in tooBig) "$path is too long to show here, so the app’s version stays. What was written in the file is in $to."
                else "$path was changed here and in its file. The app’s version stays, and the file’s is in $to."
            } + (tooBig - kept.keys).map { "$it is too long to be a cell. It stays in the folder as a file." }

        /** Nothing to do on either side. */
        val quiet get() = changes.isEmpty() && files == null

        fun finish() { files?.invoke() }
    }

    private fun finish(copies: Map<String, String>, writes: List<Write>, moves: List<Move>, now: Record) {
        listOf(CELLS_DIR, DATA_DIR, RESULTS_DIR).forEach { File(dir, it).mkdirs() }
        for ((path, text) in copies) put(path, text)
        // Two files may have changed names: the one that goes from a name must not take what comes to it.
        val filled = writes.mapNotNull { w -> w.path.takeIf { w.text != null } }.toSet()
        for (w in writes) {
            if (w.text == null && w.path in filled) continue
            // Changed again since it was looked at: it is left as it is, and the next look settles it.
            if (hashOf(w.path) != w.seen) continue
            if (w.text == null) File(dir, w.path).delete() else put(w.path, w.text)
        }
        // All of them out before any is put back, for folders that changed names with each other.
        val going = moves.mapNotNull { m ->
            val from = File(dir, m.path)
            if (bytesOf(m.path) != m.seen) return@mapNotNull null
            val out = if (m.to == null) null else File(record.parentFile, "moving-${UUID.randomUUID()}")
            if (out == null) from.delete() else Files.move(from.toPath(), out.toPath())
            from.parentFile.delete() // once it is empty
            out?.let { it to File(dir, m.to!!) }
        }
        for ((from, to) in going) { to.parentFile.mkdirs(); if (to.exists()) from.delete() else Files.move(from.toPath(), to.toPath()) }
        put(record, json.encodeToString(Record.serializer(), now))
    }

    /**
     * Where the file of a cell whose own is gone went, told by what is in it: a new name, or the name of another
     * cell whose file went on in turn (1 to 2, 2 to 3, when a program numbers them again). Null when it is nowhere.
     */
    private fun follow(id: String, cells: Map<String, CellFiles>, unknown: List<String>): Map<String, String>? {
        val to = LinkedHashMap<String, String>()
        var at = id
        while (true) {
            val had = cells.getValue(at).code.file
            unknown.firstOrNull { hashOf(it) == had }?.let { to[at] = it; return to }
            val next = cells.entries.firstOrNull { (other, f) -> other != id && other !in to && f.code.file != had && hashOf(f.code.path) == had } ?: return null
            to[at] = next.value.code.path
            at = next.key
        }
    }

    /** A file a run made: its [name] in the cell's folder in results/, and where it is now. */
    class Result(val name: String, val file: File)

    /**
     * Puts what a cell's run made in results/, in place of what its run before made. [run] is when it ran,
     * as the cell's last run has it: a look that finds another run there takes these away.
     */
    fun keep(noteId: String, cellId: String, run: String, files: List<Result>) {
        val was = record(noteId)
        val cell = was.cells[cellId] ?: return
        val folder = sides(was.cells.mapValues { it.value.code.path }).getValue(cellId)
        val before = cell.made
        before?.files?.forEach { (name, h) -> "$RESULTS_DIR/${before.folder}/$name".let { if (bytesOf(it) == h) File(dir, it).delete() } }
        val made = LinkedHashMap<String, String>()
        for (f in files) {
            val to = File(dir, "$RESULTS_DIR/$folder/${f.name}")
            // One of that name is someone else's, or was changed since: it stays.
            if (!plain(f.name) || to.exists()) continue
            put(to) { Files.copy(f.file.toPath(), it.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            made[f.name] = bytesOf("$RESULTS_DIR/$folder/${f.name}") ?: continue
        }
        before?.let { File(dir, "$RESULTS_DIR/${it.folder}").delete() } // when it is empty
        put(record, json.encodeToString(Record.serializer(), was.copy(cells = was.cells + (cellId to cell.copy(made = if (made.isEmpty()) null else Made(run, folder, made))))))
    }

    /** Whether the file at [path] is one [keep] put there, as it was: not something the code now running wrote. */
    fun kept(noteId: String, path: String): Boolean = record(noteId).cells.values.any { c ->
        c.made?.let { m -> m.files.any { (name, h) -> path == "$RESULTS_DIR/${m.folder}/$name" && bytesOf(path) == h } } == true
    }

    /** Lines end one way here: a program on Windows (git, an editor) that ends them its own way has changed nothing. */
    private fun read(path: String): String? = File(dir, path).takeIf { it.isFile && !isLink(it) }?.let { lines(it.readText()) }
    private fun hashOf(path: String): String? = read(path)?.let(::hash)

    private fun bytesOf(path: String): String? = File(dir, path).takeIf { it.isFile && !isLink(it) }?.let { f ->
        val sum = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { from -> val part = ByteArray(1 shl 16); while (true) { val n = from.read(part); if (n < 0) break; sum.update(part, 0, n) } }
        hex(sum)
    }

    private fun put(path: String, text: String) = put(File(dir, path), text)

    /** Whole or not at all. The half-written copy is beside the record, not among the user's files. */
    private fun put(to: File, text: String) = put(to) { it.writeText(text) }

    private fun put(to: File, write: (File) -> Unit) {
        to.parentFile.mkdirs()
        val made = File.createTempFile("saving", null, record.parentFile.apply { mkdirs() })
        try {
            write(made)
            putInPlace(made, to)
        } finally { made.delete() }
    }

    private fun record(noteId: String): Record =
        runCatching { json.decodeFromString(Record.serializer(), record.readText()) }.getOrNull()
            // Only names that are really files of this folder are believed.
            ?.takeIf { r -> r.note == noteId && r.cells.values.all { c -> inFolder(c.code.path, CELLS_DIR) && (c.notes == null || inFolder(c.notes.path, CELLS_DIR)) && (c.result == null || inFolder(c.result.path, RESULTS_DIR)) && (c.made == null || (plain(c.made.folder) && c.made.files.keys.all(::plain))) } }
            ?: Record(noteId)

    /** With the cells whose record was lost but whose file is there, word for word: it is theirs, not a new cell's. */
    private fun Record.knowing(all: List<Cell>): Record {
        val lost = all.filter { it.id !in cells }
        if (lost.isEmpty()) return this
        val known = cells.values.mapTo(HashSet()) { it.code.path }
        val free = File(dir, CELLS_DIR).listFiles().orEmpty().map { "$CELLS_DIR/${it.name}" }.filter { it !in known && isCode(it) }.sorted().toMutableList()
        val found = lost.mapNotNull { c ->
            val h = hash(ended(lines(c.content)))
            val same = free.filter { languageFromFilename(it) == c.language && hashOf(it) == h }
            (same.firstOrNull { it.removePrefix("$CELLS_DIR/") == c.filename } ?: same.firstOrNull())?.let { free -= it; c.id to CellFiles(Agreed(it, h, hash(c.content))) }
        }
        return copy(cells = cells + found)
    }

    private fun inFolder(path: String, folder: String) = path.startsWith("$folder/") && plain(path.removePrefix("$folder/"))

    /** Looks at both sides. [now] is the time for new rows (ISO); [clock] tells which files are still being written. */
    fun look(note: Note, cells: List<Cell>, now: String, newId: () -> String, clock: Long = System.currentTimeMillis()): Step {
        val before = record(note.id)
        val was = before.knowing(cells)
        val ops = mutableListOf<Op>()
        val kept = LinkedHashMap<String, String>()
        val tooBig = mutableListOf<String>()
        val copies = LinkedHashMap<String, String>()
        val writes = mutableListOf<Write>()
        val moves = mutableListOf<Move>()
        var again = false

        fun keep(path: String, text: String) {
            val name = path.substringAfterLast('/')
            val at = now.take(19).replace(':', '.').replace('T', ' ')
            var to = "$KEPT_DIR/$at $name"
            var n = 2
            while (to in copies || File(dir, to).exists()) to = "$KEPT_DIR/$at (${n++}) $name"
            copies[to] = text
            kept[path] = to
        }
        fun writing(path: String) = clock - File(dir, path).lastModified() in 0 until SETTLED_MS

        /** One text on both sides. [take] is given the file's text when only the file changed, and answers what the app then has (null: not taken). */
        fun settle(path: String, before: Agreed?, app: String, asFile: (String) -> String, take: (String) -> String?): Agreed {
            val disk = read(path)
            val seen = disk?.let(::hash)
            val appHash = hash(app)
            val moved = before != null && before.path != path
            if (before != null && !moved && disk != null && seen == before.file && appHash == before.app) return before
            val text = lines(asFile(app))
            val fileChanged = disk != null && seen != before?.file && disk != text
            if (fileChanged && before != null && !moved && writing(path)) { again = true; return before }
            if (fileChanged) {
                if (before != null && !moved && appHash == before.app) take(disk!!)?.let { return Agreed(path, seen!!, hash(it)) }
                keep(path, disk!!)
            }
            if (disk != text) writes += Write(path, text, seen)
            return Agreed(path, hash(text), appHash)
        }

        // The note's text. Where nothing is known of the file yet but it says what the app has, in whatever way, it is left as written.
        val had = was.text ?: read(NOTE_FILE)?.takeIf { readNote(it, note.title) == note.title to note.notes }?.let { Agreed(NOTE_FILE, hash(it), hash(noteText(note.title, note.notes))) }
        val text = settle(NOTE_FILE, had, noteText(note.title, note.notes), { it }) { disk ->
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
            .filter { it !in known && isCode(it) && File(dir, it).let { f -> f.isFile && !isLink(f) } }.sorted().toMutableList()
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
            if (id in renamed) continue
            val followed = follow(id, was.cells.filterKeys { it in live && it !in renamed }, unknown)
            if (followed != null) { renamed += followed; unknown -= followed.values.toSet() }
            else if (!resting) { waiting += id; again = true }
            else if (hash(live.getValue(id).content) == f.code.app) deleted += id // unless the app has changed it since
        }

        val taken = HashSet<String>()
        was.cells.forEach { (id, f) -> if (id in live && id !in deleted) taken += (renamed[id] ?: f.code.path).lowercase() }
        unknown.forEach { taken += it.lowercase() }
        // Its name stays for good, so what a program has open or imports goes on working; only another language gives another ending.
        val paths = LinkedHashMap<String, String>()
        for (c in cells) {
            if (c.id in deleted) continue
            val had = renamed[c.id] ?: was.cells[c.id]?.code?.path
            val language = renamed[c.id]?.let(::languageFromFilename) ?: c.language
            paths[c.id] = if (had != null && (c.id in waiting || languageFromFilename(had) == language)) had else newName(c, language, taken)
        }
        val sides = sides(paths)

        val out = LinkedHashMap<String, CellFiles>()
        for (c in cells) {
            if (c.id in deleted) { ops += Op.DeleteCell(c.id); continue }
            val f = was.cells[c.id]
            if (c.id in waiting) { out[c.id] = f!!; continue }
            var before = f?.code
            renamed[c.id]?.let { to ->
                before = Agreed(to, before!!.file, before!!.app)
                languageFromFilename(to)?.takeIf { it != c.language }?.let { ops += Op.PatchCell(c.id, JsonObject(mapOf("language" to JsonPrimitive(it)))) }
            }
            val had = before?.path
            val path = paths.getValue(c.id)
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
            val side = sides.getValue(c.id)
            out[c.id] = CellFiles(
                code,
                cellNotes(c, f?.notes, "$CELLS_DIR/$side$NOTES_END", ::settle, ops, writes, ::keep) { if (!resting) again = true; resting },
                result(c, f?.result, "$RESULTS_DIR/$side.txt", writes),
                made(c, f?.made, side, moves),
            )
        }

        // Cells deleted in the app: their files go, and one a program had changed since is kept.
        for ((id, f) in was.cells) if (id !in live || id in deleted) {
            for (a in listOfNotNull(f.code, f.notes, f.result)) {
                val disk = read(a.path) ?: continue
                if (out.values.any { it.code.path == a.path }) continue
                if (hash(disk) != a.file && a !== f.result) keep(a.path, disk)
                writes += Write(a.path, null, hash(disk))
            }
            f.made?.let { m -> m.files.forEach { (name, h) -> moves += Move("$RESULTS_DIR/${m.folder}/$name", null, h) } }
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
        val same = next == before && writes.isEmpty() && copies.isEmpty() && moves.isEmpty()
        return Step(ops, kept, tooBig, again, if (same) null else ({ finish(copies, writes, moves, next) }))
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
        val text = lines(printed(r))
        val h = hash(text)
        if (same != null && same.app == h && File(dir, path).exists()) return same
        hashOf(path).let { seen -> if (seen != h) writes += Write(path, text, seen) }
        return Agreed(path, h, h)
    }

    /** What the last run made ([keep]): it goes when the cell has another run, or none, and follows the cell's name. */
    private fun made(c: Cell, before: Made?, folder: String, moves: MutableList<Move>): Made? {
        if (before == null) return null
        val stays = c.lastRun?.ranAt == before.run
        if (stays && before.folder == folder) return before
        for ((name, h) in before.files) moves += Move("$RESULTS_DIR/${before.folder}/$name", if (stays) "$RESULTS_DIR/$folder/$name" else null, h)
        return if (stays) before.copy(folder = folder) else null
    }

    companion object {
        /**
         * What else a new attempt needs of the folder [from] it comes from: the user's own files, beside the cells and
         * in data/. The cells and the text are the app's to write, results are of runs it hasn't had, and what tools
         * make they make again. [others]: folders in it that are sub-notes. [reserve]: room that is left free. Says
         * what couldn't be had.
         */
        fun bring(from: File, to: File, others: Set<String> = emptySet(), reserve: Long = 200L * 1024 * 1024): List<String> {
            val left = mutableListOf<String>()
            fun into(path: String) {
                for (f in File(from, path).listFiles().orEmpty().sortedBy { it.name }) {
                    val rel = if (path.isEmpty()) f.name else "$path/${f.name}"
                    if (leftOut(f.name) || f.name.endsWith(".part") || (path.isEmpty() && (f.name in others || f.name == NOTE_FILE || f.name == RESULTS_DIR || f.name == KEPT_DIR))) continue
                    if (path == CELLS_DIR && (isCode(f.name) || f.name.endsWith(NOTES_END))) continue
                    val at = File(to, rel)
                    if (f.isDirectory && !isLink(f)) { if (!File(f, "pyvenv.cfg").isFile && !File(f, "CACHEDIR.TAG").isFile) { at.mkdirs(); into(rel) }; continue }
                    if (at.exists()) continue
                    try {
                        if (!isLink(f) && to.usableSpace < f.length() + reserve) throw java.io.IOException("no room")
                        if (isLink(f)) Files.copy(f.toPath(), at.toPath(), LinkOption.NOFOLLOW_LINKS)
                        else Files.copy(f.toPath(), at.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
                    } catch (_: java.io.IOException) { left += "$rel wasn’t copied from the note this came from." }
                }
            }
            into("")
            return left
        }

        /** A name in a folder, never a way out of it. */
        private fun plain(name: String) = name.isNotEmpty() && '/' !in name && name != "." && name != ".."

        /**
         * What the files beside each cell's own are called: the cell's name, or with its ending (train.py) where
         * another cell has the same name in another language, or both would write in one file.
         */
        private fun sides(paths: Map<String, String>): Map<String, String> {
            fun stem(path: String) = path.removePrefix("$CELLS_DIR/").substringBeforeLast('.')
            val times = paths.values.groupingBy { stem(it).lowercase() }.eachCount()
            return paths.mapValues { (_, path) -> if (times.getValue(stem(path).lowercase()) > 1) path.removePrefix("$CELLS_DIR/") else stem(path) }
        }

        /** A file changed less than this ago may be half written. */
        const val SETTLED_MS = 700L

        /** A file missing from a folder that changed less than this ago may be on its way back. */
        const val GONE_MS = 3_000L

        private fun hash(s: String): String = hex(MessageDigest.getInstance("SHA-256").apply { update(s.toByteArray()) })
        private fun hex(sum: MessageDigest) = sum.digest().joinToString("") { "%02x".format(it) }.take(32)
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

        private fun lines(s: String) = s.replace("\r\n", "\n")

        /** What note.md says for [note]: how a folder with a new name is known to be the same note. */
        fun textOf(note: Note): String = lines(noteText(note.title, note.notes))

        /** [note] with the title and text that the file in [folder] has: for a folder the app doesn't know yet. */
        fun from(folder: File, note: Note): Note = textIn(folder)?.let { readNote(it, note.title) }?.let { (title, body) -> note.copy(title = title, notes = body) } ?: note

        /** What note.md in [folder] says; null when there is none. */
        fun textIn(folder: File): String? = File(folder, NOTE_FILE).takeIf { it.isFile }?.let { lines(it.readText()) }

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
