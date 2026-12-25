package app.pervestiga.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// A sub-note is a folder in its main note's folder, and a note like any other:
//
//   Warmup sweep/note.md, cells/, data/, results/
//   Warmup sweep/Longer warmup/note.md, cells/ …      a sub-note of it
//
// A note without sub-notes has no folder for them. In Documents they are really inside each other
// (NoteKeeper.kt). Where the app works, each note's folder is its own, and a sub-note's is shown inside its
// main note's to whatever runs there: an empty folder of its name, which the note's Linux opens as the sub-note's.

/** In a note's folder, these are the note's own. */
val OWN_FOLDERS = setOf(CELLS_DIR, DATA_DIR, RESULTS_DIR, KEPT_DIR)

private fun Note.hasFolder() = deletedAt == null && !isMemoryNote(title, parentId)

/** The note whose folder this one's is in: the one it is under, while that is there. */
fun LocalData.mainOf(id: String): Note? {
    fun up(n: Note) = n.parentId?.let { notes[it] }?.takeIf { it.hasFolder() }
    val main = notes[id]?.takeIf { it.hasFolder() }?.let(::up) ?: return null
    val seen = hashSetOf(id)
    var at: Note? = main
    while (at != null) { if (!seen.add(at.id)) return null; at = up(at) }
    return main
}

/** A note's sub-notes by the names of their folders in its own. */
fun LocalData.subNotes(id: String): Map<String, String> {
    val taken = (OWN_FOLDERS + NOTE_FILE).toHashSet()
    return notes.values.filter { it.parentId == id && mainOf(it.id) != null }.sortedWith(compareBy({ it.createdAt }, { it.id })).associate { n ->
        val name = safeName(n.title, "Untitled")
        (if (taken.add(name.lowercase())) name else "$name ${n.id.take(6)}".also { taken.add(it.lowercase()) }) to n.id
    }
}

/** Every note below this one, by where its folder is in this one's; each before its own sub-notes. */
fun LocalData.subNotesBelow(id: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    fun into(at: String, path: String) { for ((name, sub) in subNotes(at)) { out[path + name] = sub; into(sub, "$path$name/") } }
    into(id, "")
    return out
}

/** What stands in quotes in this code, and the words of its shell commands: where the names of files are. */
internal fun namesIn(code: String): Sequence<String> = QUOTED.findAll(code).map { it.groupValues[1] + it.groupValues[2] } +
    code.lineSequence().map { it.trim() }.filter { it.startsWith("!") || it.startsWith("%") }.flatMap { it.split(' ', '\t', '=', '\'', '"') }
private val QUOTED = Regex("""'([^'\n]{1,240})'|"([^"\n]{1,240})"""")

/** The notes' folders where the app works with them, in [machines]: each under its note's id. */
class SubFolders(private val machines: File) {
    fun folder(id: String) = File(machines, "$id/work/files")
    private fun record(id: String) = File(machines, "$id/note.json")
    /** The empty folders that are there for sub-notes. */
    private fun shown(id: String) = File(machines, "$id/sub-notes")

    /** Where a path in the note's folder really is: a sub-note's files are in its own. */
    fun at(d: LocalData, id: String, path: String): File {
        val sub = d.subNotes(id)[path.substringBefore('/')] ?: return File(folder(id), path)
        return if ('/' in path) at(d, sub, path.substringAfter('/')) else folder(sub)
    }

    /** The note's folder was there, and a command took it away. */
    fun lost(id: String) = record(id).isFile && !folder(id).isDirectory

    /** Has a place in the folder of the note, and in those of the notes below it, for each sub-note; the places of those that have gone go. */
    fun show(d: LocalData, id: String) {
        for (note in listOf(id) + d.subNotesBelow(id).values) {
            val now = d.subNotes(note).keys
            val was = shown(note).takeIf { it.isFile }?.readLines().orEmpty()
            for (n in was) if (n !in now) File(folder(note), n).delete() // only when it is empty
            for (n in now) File(folder(note), n).mkdirs()
            if (was != now.toList()) if (now.isEmpty()) shown(note).delete() else shown(note).run { parentFile.mkdirs(); writeText(now.joinToString("\n")) }
        }
    }

    /**
     * What commands did to the folders below this note, now that none is running. A folder with a note.md is a sub-note:
     * a new one, or one that has another name or place now; one that has gone is a deleted note, whose cells the app
     * still has. What was written where a sub-note is shown goes to it. The caller makes the changes that come back.
     * [busy]: names that are other folders'. [held]: a run has files where the sub-notes are shown ([lend]).
     */
    fun gather(d: LocalData, id: String, now: String, owner: String, newId: () -> String, busy: Set<String> = emptySet(), held: Boolean = false): List<Op> {
        val ops = mutableListOf<Op>()
        var data = d
        fun change(op: Op) { ops += op; data = data.apply(op, now) }
        val lost = d.subNotesBelow(id).entries.filter { lost(it.value) }.associateTo(LinkedHashMap()) { it.value to it.key.substringAfterLast('/') }
        val seen = HashSet<String>()
        fun into(note: String) {
            if (!seen.add(note)) return
            for (f in folder(note).listFiles().orEmpty().sortedBy { it.name }) {
                val name = f.name
                if (!f.isDirectory || Files.isSymbolicLink(f.toPath()) || name.startsWith(".") || name.lowercase() in OWN_FOLDERS || leftOut(name) || (note == id && name in busy)) continue
                val shown = data.subNotes(note)[name]
                if (shown != null && shown !in lost) { if (!held) merge(f, folder(shown), now); continue }
                val text = NoteBook.textIn(f) ?: continue
                val back = shown ?: lost.keys.firstOrNull { NoteBook.textOf(data.notes.getValue(it)) == text }
                if (back != null) {
                    val was = lost.remove(back)!!
                    put(f, folder(back))
                    val n = data.notes.getValue(back)
                    val fields = LinkedHashMap<String, JsonElement>()
                    if (n.parentId != note) fields["parent_id"] = JsonPrimitive(note)
                    // It was named again by its folder: that is its title now.
                    if (name != was && NoteBook.textOf(n) == text) fields["title"] = JsonPrimitive(name)
                    if (fields.isNotEmpty()) change(Op.PatchNote(back, JsonObject(fields)))
                } else {
                    val new = NoteBook.from(f, Note(newId(), owner, data.notes[note]?.projectId, note, name, "", null, now, now)).let { it.copy(title = it.title.take(200)) }
                    put(f, folder(new.id))
                    change(Op.CreateNote(new))
                }
            }
            data.subNotes(note).values.forEach(::into)
        }
        into(id)
        for (gone in lost.keys) change(Op.PatchNote(gone, JsonObject(mapOf("deleted_at" to JsonPrimitive(now)))))
        return ops
    }

    private fun put(from: File, to: File) { to.parentFile.mkdirs(); Files.move(from.toPath(), to.toPath()) }

    /** Files written where a sub-note is only shown go to its folder. Where both have one, the later stays, and the other is kept. */
    private fun merge(from: File, to: File, now: String) {
        for (f in from.walkTopDown().filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }.toList()) {
            val there = File(to, f.relativeTo(from).path)
            when {
                !there.exists() -> put(f, there)
                there.isFile && same(f, there) -> f.delete()
                else -> {
                    val late = there.isFile && f.lastModified() > there.lastModified()
                    val name = "${now.take(19).replace(':', '.').replace('T', ' ')} ${f.name}"
                    val aside = generateSequence(1) { it + 1 }.map { File(to, "$KEPT_DIR/${if (it == 1) name else "($it) $name"}") }.first { !it.exists() }
                    put(if (late) there else f, aside)
                    if (late) put(f, there)
                }
            }
        }
        from.walkBottomUp().filter { it.isDirectory && it != from }.forEach { it.delete() }
    }

    private fun same(a: File, b: File) = a.length() == b.length() && a.inputStream().buffered().use { x -> b.inputStream().buffered().use { y -> generateSequence { x.read() to y.read() }.first { (p, q) -> p != q || p < 0 }.let { (p, q) -> p == q } } }

    /** Copies of sub-notes' files, where the note's folder shows the sub-notes: [given] by path, each as it was. */
    class Lent internal constructor(val id: String, internal val tops: List<File>, internal val given: Map<String, String>, /** Files that were too many. */ val left: Int)

    /**
     * For a run that isn't in the Linux, and so sees only the folder itself: the sub-notes' files that [code] names are
     * put where it looks for them. Null when it names none. [takeBack] ends it.
     */
    fun lend(d: LocalData, id: String, code: String, mostFiles: Int = 500, mostBytes: Long = 500L shl 20): Lent? {
        val subs = d.subNotes(id)
        if (subs.isEmpty()) return null
        // "Sub/{name}.csv" and "Sub/*.csv" are files of the folder before.
        val named = namesIn(code).map { it.trim().removePrefix("./") }.filter { it.substringBefore('/') in subs }
            .map { p -> p.indexOfAny(charArrayOf('*', '?', '{', '[')).let { if (it < 0) p else p.take(it).substringBeforeLast('/', "") } }.map { it.trimEnd('/') }
            .filter { p -> p.isNotEmpty() && p.split('/').none { it == ".." || it.isEmpty() } }.distinct().toList()
        if (named.isEmpty()) return null
        val given = LinkedHashMap<String, String>()
        var bytes = 0L
        var left = 0
        fun give(path: String, f: File) {
            if (path in given) return
            if (given.size >= mostFiles || bytes + f.length() > mostBytes) { left++; return }
            val to = File(folder(id), path)
            if (to.exists()) return
            to.parentFile.mkdirs()
            Files.copy(f.toPath(), to.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            given[path] = stamp(f)
            bytes += f.length()
        }
        fun all(path: String) {
            File(folder(id), path).mkdirs()
            for (f in at(d, id, path).listFiles().orEmpty().sortedBy { it.name }) {
                val rel = "$path/${f.name}"
                if (f.name.startsWith(".") || leftOut(f.name) || Files.isSymbolicLink(f.toPath())) continue
                if (f.isDirectory) all(rel) else if (f.isFile) give(rel, f)
            }
        }
        // Files named one by one first, so that a large folder never leaves one of them out.
        val (files, rest) = named.partition { at(d, id, it).isFile }
        files.forEach { give(it, at(d, id, it)) }
        for (p in rest) if (at(d, id, p).isDirectory) all(p) else File(folder(id), p).parentFile.mkdirs() // about to be written
        return Lent(id, named.map { File(folder(id), it.substringBefore('/')) }.distinct(), given, left)
    }

    /** The run has ended: what it wrote goes to the sub-notes, unless it was stopped half way ([whole]), and the copies go. */
    fun takeBack(d: LocalData, l: Lent, whole: Boolean) {
        val dir = folder(l.id)
        for (top in l.tops) {
            for (f in top.walkTopDown().filter { it.isFile }.toList()) {
                val path = f.relativeTo(dir).invariantSeparatorsPath
                val had = l.given[path]
                if (!whole || had == stamp(f)) { f.delete(); continue }
                val to = at(d, l.id, path)
                // Changed there too meanwhile: [gather] settles it, and neither is lost.
                if (to.exists() && had != stamp(to)) continue
                to.parentFile.mkdirs()
                Files.move(f.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            top.walkBottomUp().filter { it.isDirectory && it != top }.forEach { it.delete() }
        }
    }

    private fun stamp(f: File) = "${f.length()} ${f.lastModified()}"
}
