package app.pervestiga.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID

// The notes where uninstalling the app leaves them. Android erases an app's own files with the app, so
// all of them are also in the phone's Documents, and an app installed again takes them from there:
//
//   Pervestiga/<project>/<note>/     the note's folder (NoteBook.kt): note.md, cells/, data/, results/
//   Pervestiga/Notes/<note>/         a note in no project
//   Pervestiga/<project>/<note>/<sub-note>/   a sub-note, in the folder of its note
//   Pervestiga/.pervestiga/notes/<id>/note.json   the app's record of it: the note, its cells, their runs
//   Pervestiga/.pervestiga/notes/<id>/app/        what else the app has of it: figures, the Assistant's chat
//   Pervestiga/.pervestiga/projects.json          the projects without a note
//
// The app works in its own copy, where programs can run, and brings this one up to date after each
// change. A folder in notes/ is there exactly as long as its note is: Android shows an app the folders
// another left, not the files in them, so that much can be told before the user is asked for anything.
// Pure files: app/data/NoteFolder.kt says when.

const val RECORDS_DIR = ".pervestiga"

private val keptJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** A note as its record has it. */
@Serializable
data class KeptNote(
    val note: Note,
    val cells: List<Cell> = emptyList(),
    /** The project it is in, and whether that is on this phone alone. */
    val project: Project? = null,
    val projectHere: Boolean = true,
    /** Where its folder is, from Pervestiga/; null when it has none. */
    val folder: String? = null,
    /** Whose account it was synced with; null for a note on this phone alone. */
    val account: String? = null,
    /** Until when the account's copy was known. */
    val since: String? = null,
    /** The files that can be run, the links, and the files whose name shared storage doesn't take (as they are there, to their own). */
    val programs: List<String> = emptyList(),
    val links: Map<String, String> = emptyMap(),
    val names: Map<String, String> = emptyMap(),
)

/** Every project, those without a note too, and whose account every note syncs with, when that is on. */
@Serializable
data class KeptProjects(val projects: List<Project> = emptyList(), val phone: Set<String> = emptySet(), val all: String? = null)

/**
 * [root]: Documents/Pervestiga. [app]: the app's own files. [state]: a folder of the app's own, where it
 * remembers what is in [root] from it. [reserve]: how much of the phone's room is never used for this.
 */
class NoteKeeper(private val root: File, private val app: File, private val state: File, private val reserve: Long = 200L * 1024 * 1024) {
    /** What was put in [root] for a note: its folder, its record, and each file with how the app's own looked. */
    @Serializable
    private data class Put(val folder: String? = null, val record: Int? = null, val files: Map<String, String> = emptyMap(), val own: Map<String, String> = emptyMap(), /** Files there was no room for. */ val left: Int = 0)

    private val records = File(root, RECORDS_DIR)
    private val notes = File(records, "notes")
    private val puts: HashMap<String, Put> by lazy {
        val out = HashMap<String, Put>()
        for (f in state.listFiles().orEmpty()) if (f.name.endsWith(".json") && isId(f.name.removeSuffix(".json"))) read<Put>(f)?.let { out[f.name.removeSuffix(".json")] = it }
        out
    }
    private var projects: String? = null

    /** Notes deleted here whose folder may still be there: never brought back. */
    private val gone: MutableSet<String> by lazy { File(state, "gone").takeIf { it.isFile }?.readLines()?.filterTo(LinkedHashSet(), ::isId) ?: LinkedHashSet() }

    /** How many files there was no room for. */
    val left: Int get() = puts.values.sumOf { it.left }

    // ------------------------------------------------------------------ putting them there

    /**
     * Brings what is there of a note up to date with it. [account]: who is signed in. False when Android lets the
     * app no longer write there: installed again within seconds, it has its old files as its own until Android has
     * taken note that they were left behind.
     */
    fun keep(d: LocalData, id: String, account: String?): Boolean {
        val note = d.notes[id] ?: return true.also { forget(id) }
        val record = File(notes, id)
        // From before the app was installed again, and not brought back yet: it isn't written over.
        if (id !in puts && id !in gone && record.exists()) return true
        if (id in puts && barred(File(record, NOTE_RECORD))) return false
        if (gone.remove(id)) saveGone()
        ready()
        val had = puts[id] ?: Put().also { save(id, it) }
        val work = work(id)
        val plain = note.deletedAt == null && !isMemoryNote(note.title, note.parentId)
        // A folder the app has lost is no reason to lose the one that is there.
        val folder = if (!work.isDirectory) had.folder else if (plain) placeOf(d, note, had.folder) else "$RECORDS_DIR/notes/$id/folder"
        val look = if (work.isDirectory) look(work, d.subNotes(id).keys) else Look(had.files.keys.associateWith { File(work, it) })
        val names = named(look.files.keys)
        val kept = KeptNote(note, d.cellsOf(id), note.projectId?.let { p -> d.projects.firstOrNull { it.id == p } }, note.projectId == null || note.projectId in d.phone, folder,
            account.takeIf { !d.onPhone(id) || id in d.apart }, if (d.onPhone(id)) d.apart[id] else d.syncedAt, look.programs, look.links, names.entries.filter { it.key != it.value }.associate { it.value to it.key })
        // When the account was last read changes by the minute, and is no reason to write.
        val hash = keptJson.encodeToString(KeptNote.serializer(), kept.copy(since = null)).hashCode()
        var now = had
        if (hash != had.record || !File(record, NOTE_RECORD).isFile) {
            put(File(record, NOTE_RECORD), keptJson.encodeToString(KeptNote.serializer(), kept))
            now = now.copy(record = hash).also { save(id, it) }
        }
        if (had.folder != folder) {
            // Its sub-notes go with it, but not when it is deleted: they stay notes.
            val inside = had.folder?.let { at -> puts.filter { it.value.folder?.startsWith("$at/") == true } }.orEmpty()
            val moved = had.folder != null && folder != null && (plain || inside.isEmpty()) && File(root, folder).let { to -> to.parentFile.mkdirs(); !to.exists() && File(root, had.folder).renameTo(to) }
            if (moved) for ((other, p) in inside) save(other, p.copy(folder = folder + p.folder!!.removePrefix(had.folder!!), record = null))
            if (had.folder != null) { if (!moved) drop(had.folder, had.files.keys); emptied(File(root, had.folder).parentFile, root) } // the project's, once it is empty
            now = now.copy(folder = folder, files = if (moved) now.files else emptyMap()).also { save(id, it) }
        }
        val files = if (folder == null || !work.isDirectory) Done(now.files, now.left) else mirror(look.files, names, File(root, folder), now.files)
        val mine = ownFiles(id, kept.cells)
        val own = mirror(mine, mine.keys.associateWith { it }, File(record, OWN_DIR), now.own)
        now = now.copy(files = files.put, own = own.put, left = files.left + own.left)
        if (now != puts[id]) save(id, now)
        return true
    }

    /** The notes whose folder isn't where it belongs any more, or whose record doesn't say where it is: [keep] puts that right. A note before its sub-notes. */
    fun misplaced(d: LocalData): List<String> = puts.entries.filter { (id, p) ->
        val note = d.notes[id]?.takeIf { it.deletedAt == null }
        note != null && p.folder != null && work(id).isDirectory && (p.record == null || ((d.mainOf(id) != null || p.folder.count { it == '/' } > 1) && placeOf(d, note, p.folder) != p.folder))
    }.map { it.key }.sortedBy { id -> generateSequence(d.mainOf(id)) { d.mainOf(it.id) }.count() }

    /** Whether a note that is in the app can't be kept up to date there, as [keep] says of one. */
    fun barred(): Boolean = puts.keys.any { barred(File(notes, "$it/$NOTE_RECORD")) }
    private fun barred(f: File) = f.exists() && runCatching { f.inputStream().close() }.isFailure

    /** The projects, whose notes may be few or none. */
    fun keepProjects(d: LocalData, account: String?) {
        val text = keptJson.encodeToString(KeptProjects.serializer(), KeptProjects(d.projects, d.phone.filterTo(HashSet()) { id -> d.projects.any { it.id == id } }, account.takeIf { d.all }))
        if (text == projects || barred(File(records, PROJECTS))) return
        ready()
        put(File(records, PROJECTS), text)
        projects = text
    }

    /** The note is no more: nothing of it stays, and it is never brought back. */
    fun forget(id: String) {
        if (!isId(id)) return
        if (gone.add(id)) saveGone()
        val had = puts.remove(id)
        had?.folder?.let { drop(it, had.files.keys); emptied(File(root, it).parentFile, root) }
        if (!File(notes, id).exists() || File(notes, id).deleteRecursively()) { gone.remove(id); saveGone() }
        File(state, "$id.json").delete()
    }

    /** What couldn't be deleted when its note was. */
    fun tidy() = gone.toList().forEach(::forget)

    /** A note's folder goes, but for what the app never put there. */
    private fun drop(folder: String, files: Set<String>) {
        val dir = File(root, folder)
        for (f in named(files).values) File(dir, f).delete()
        dir.walkBottomUp().filter { it.isDirectory }.forEach { it.delete() } // each once it is empty
    }

    private fun ready() {
        if (!notes.isDirectory && !notes.mkdirs() && !notes.isDirectory) throw IOException("no room for the notes in ${root.path}")
        // The figures in the notes' folders aren't the phone's photos.
        File(root, ".nomedia").let { if (!it.exists()) runCatching { it.createNewFile() } }
    }

    private fun work(id: String) = File(app, "machines/$id/work/files")

    /** What the app keeps of a note outside its folder, by where it is in the app's files. */
    private fun ownFiles(id: String, cells: List<Cell>): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        for (path in ownPaths(id, cells)) {
            val f = File(app, path)
            if (f.isDirectory) f.walkTopDown().filter { it.isFile }.forEach { out[it.relativeTo(app).invariantSeparatorsPath] = it } else if (f.isFile) out[path] = f
        }
        return out
    }

    private fun ownPaths(id: String, cells: List<Cell>) = listOf("machines/$id/note.json", "assistant-here/$id.json", "experiment-runs/$id.json") +
        cells.filter { isPlain(it.id) }.flatMap { listOf("run-outputs/$PHONE_OWNER/${it.id}", "run-code/${it.id}.json", "pending-outputs/${it.id}") }

    /** The note's folder: in that of the note it is under, or its project's, and its title; told apart by its id when there is another of that name. */
    private fun placeOf(d: LocalData, note: Note, had: String?): String {
        val main = d.mainOf(note.id)
        val up = main?.let { puts[it.id]?.folder }?.takeIf { !it.startsWith("$RECORDS_DIR/") }
        val dir = up ?: note.projectId?.let { p -> d.projects.firstOrNull { it.id == p } }?.let { safeName(it.name, "Project") } ?: "Notes"
        val name = if (up != null) d.subNotes(main.id).entries.first { it.value == note.id }.key else safeName(note.title, "Untitled")
        val names = listOf("$dir/$name", "$dir/$name ${note.id.take(6)}", "$dir/$name ${note.id}")
        if (had != null && had in names) return had
        val taken = puts.entries.filter { it.key != note.id }.mapNotNullTo(HashSet()) { it.value.folder?.lowercase() }
        // One that is there and isn't this app's is someone's: it is left alone.
        return names.firstOrNull { it.lowercase() !in taken && !File(root, it).exists() } ?: names.last()
    }

    private class Look(val files: Map<String, File> = emptyMap(), val programs: List<String> = emptyList(), val links: Map<String, String> = emptyMap())

    /** What is in a note's folder, but for what tools make again, and the [others] in it. */
    private fun look(dir: File, others: Set<String>): Look {
        val files = LinkedHashMap<String, File>()
        val programs = mutableListOf<String>()
        val links = LinkedHashMap<String, String>()
        fun into(at: File, path: String) {
            for (f in at.listFiles().orEmpty().sortedBy { it.name }) {
                val rel = path + f.name
                if (Files.isSymbolicLink(f.toPath())) { links[rel] = Files.readSymbolicLink(f.toPath()).toString(); continue }
                if (f.isDirectory) { if (!madeAgain(f) && (path.isNotEmpty() || f.name !in others)) into(f, "$rel/") }
                else if (f.isFile) { files[rel] = f; if (f.canExecute()) programs += rel }
            }
        }
        into(dir, "")
        return Look(files, programs, links)
    }

    private fun madeAgain(dir: File) = (dir.name in MADE_BY_TOOLS && dir.name != ".git") || File(dir, "pyvenv.cfg").isFile || File(dir, "CACHEDIR.TAG").isFile

    private class Done(val put: Map<String, String> = emptyMap(), val left: Int = 0)

    /** Each file's name on shared storage, which refuses some signs and takes a.py and A.py for one file. */
    private fun named(paths: Collection<String>): Map<String, String> {
        val taken = HashSet<String>()
        return paths.sorted().associateWith { p -> shown(p).let { s -> generateSequence(1) { it + 1 }.map { n -> if (n == 1) s else "$s%$n" }.first { taken.add(it.lowercase()) } } }
    }

    /** Makes [to] what [files] are, each by its name in [names], writing only what changed since [was]. */
    private fun mirror(files: Map<String, File>, names: Map<String, String>, to: File, was: Map<String, String>): Done {
        val put = LinkedHashMap<String, String>()
        var left = 0
        // First what goes: its room, and its name, may be what the rest needs.
        val old = named(was.keys)
        for (path in was.keys) if (old[path] != names[path]) File(to, old.getValue(path)).let { f -> f.delete(); emptied(f.parentFile, to) }
        for ((path, f) in files) {
            val stamp = "${f.length()} ${f.lastModified()}"
            val there = File(to, names.getValue(path))
            if (was[path] == stamp && there.isFile) { put[path] = stamp; continue }
            try {
                there.parentFile.mkdirs()
                if (root.usableSpace < f.length() + reserve) { left++; if (there.isFile) put[path] = OLD; continue }
                copy(f, there)
                put[path] = stamp
            } catch (e: IOException) {
                if (f.isFile) left++ // else it went meanwhile
                if (there.isFile) put[path] = OLD // what is there is still the note's, and goes with it
            }
        }
        return Done(put, left)
    }

    private fun emptied(dir: File, upTo: File) { var at = dir; while (at != upTo && at.path.length > upTo.path.length && at.delete()) at = at.parentFile }

    private fun copy(from: File, to: File) {
        val part = File(to.parentFile, "${to.name}.part")
        try {
            from.inputStream().use { i -> part.outputStream().use { i.copyTo(it, 1 shl 16) } }
            Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally { part.delete() }
    }

    private fun put(f: File, text: String) {
        f.parentFile.mkdirs()
        val part = File(f.parentFile, "${f.name}.part")
        part.writeText(text)
        Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun save(id: String, p: Put) { puts[id] = p; put(File(state, "$id.json"), keptJson.encodeToString(Put.serializer(), p)) }
    private fun saveGone() = put(File(state, "gone"), gone.joinToString("\n"))

    // ------------------------------------------------------------------ and taking them back

    /**
     * The notes there that aren't [here], in the app, or whose files aren't: one that synced may have come from
     * its account before. Only the names of folders are read, which needs no permission.
     */
    fun found(here: Set<String>): List<String> = notes.list().orEmpty().filter { isId(it) && (it !in here || it !in puts) && it !in gone }

    /** Its record is no record: if the note is in the app, it is written anew. */
    fun unreadable(id: String) { if (id !in puts) save(id, Put()) }

    /** A note's record; null when it can't be read, or isn't one. */
    fun read(id: String): KeptNote? = read<KeptNote>(File(notes, "$id/$NOTE_RECORD"))?.takeIf { k -> k.note.id == id && k.cells.all { it.noteId == id && isPlain(it.id) } }

    fun readProjects(): KeptProjects = read<KeptProjects>(File(records, PROJECTS)) ?: KeptProjects()

    /** Where the notes that are there have their folders. */
    fun folders(): Set<String> = notes.list().orEmpty().filter(::isId).mapNotNullTo(HashSet()) { read<KeptNote>(File(notes, "$it/$NOTE_RECORD"))?.folder }

    /** Puts a note's files back where the app works with them. What the app has already stays as it is. [folders]: those of all notes, for one's may be in another's. */
    fun bring(k: KeptNote, folders: Set<String> = folders()) {
        val id = k.note.id
        val work = work(id)
        val folder = k.folder?.let { File(root, it) }?.takeIf { it.isDirectory && inRoot(it) }
        val brought = HashMap<String, String>()
        if (folder != null) {
            for (f in folder.walkTopDown().onEnter { it == folder || it.relativeTo(root).invariantSeparatorsPath !in folders }) if (f.isFile && !Files.isSymbolicLink(f.toPath()) && !f.name.endsWith(".part")) {
                val rel = f.relativeTo(folder).invariantSeparatorsPath
                val path = k.names[rel] ?: rel
                back(f, inside(work, path) ?: continue)
                brought[path] = OLD
            }
            for (p in k.programs) inside(work, p)?.takeIf { it.isFile }?.setExecutable(true)
            for ((p, to) in k.links) inside(work, p)?.let { at ->
                if (!Files.exists(at.toPath(), LinkOption.NOFOLLOW_LINKS)) runCatching { at.parentFile.mkdirs(); Files.createSymbolicLink(at.toPath(), File(to).toPath()) }
            }
        }
        val own = File(notes, "$id/$OWN_DIR")
        for (path in ownPaths(id, k.cells)) File(own, path).walkTopDown().filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && !it.name.endsWith(".part") }.forEach { f ->
            // Without its folder, the record of what was in it would have every cell's file deleted.
            if (path == "machines/$id/note.json" && !work.isDirectory) return@forEach
            back(f, File(app, f.relativeTo(own).invariantSeparatorsPath))
        }
        // Android took them away meanwhile (see keep), so some may be missing here: the rest comes another time.
        if (barred(File(notes, "$id/$NOTE_RECORD"))) return
        // Its folder there goes on being its folder, and is written again: until then the files are nobody's to Android.
        save(id, Put(k.folder.takeIf { folder != null }, files = brought))
    }

    private fun back(from: File, to: File) {
        if (to.exists()) return
        to.parentFile.mkdirs()
        copy(from, to)
        // As old as it was: the app tells a changed file by it.
        to.setLastModified(from.lastModified())
    }

    /** A path of the note's folder, never one out of it. */
    private fun inside(dir: File, path: String): File? = File(dir, path).takeIf { path.isNotEmpty() && path.split('/').none { it == ".." || it.isEmpty() } }
    private fun inRoot(f: File) = f.relativeTo(root).invariantSeparatorsPath.split('/').none { it == ".." }

    // ------------------------------------------------------------------ from versions before this one

    /** A note as earlier versions left it: one Markdown file. */
    class Old(val file: File, val project: String?, val note: Note, val cells: List<Cell>)

    /** The notes earlier versions left as one Markdown file each, in a folder for each project. */
    fun old(newId: () -> String = { UUID.randomUUID().toString() }): List<Old> = root.listFiles().orEmpty().filter { it.isDirectory && it.name != RECORDS_DIR }.sortedBy { it.name }.flatMap { dir ->
        dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".md") }.sortedBy { it.lastModified() }.mapNotNull { f ->
            val at = java.time.Instant.ofEpochMilli(f.lastModified()).toString()
            runCatching { f.readText() }.getOrNull()?.let { fromMarkdown(it, newId, at) }?.let { (note, cells) -> Old(f, dir.name.takeIf { it != "Notes" }, note, cells) }
        }
    }

    /** It is in the app now: the file is put aside, so it isn't taken for a note again. */
    fun taken(o: Old) {
        val to = File(records, "before/${o.file.relativeTo(root).invariantSeparatorsPath}")
        to.parentFile.mkdirs()
        if (!o.file.renameTo(to)) { copy(o.file, to); o.file.delete() }
        o.file.parentFile.delete()
    }

    private inline fun <reified T> read(f: File): T? = runCatching { keptJson.decodeFromString<T>(f.readText()) }.getOrNull()

    private companion object {
        const val NOTE_RECORD = "note.json"
        const val PROJECTS = "projects.json"
        const val OWN_DIR = "app"
        /** In place of a file's stamp: one from before, still to be written. */
        const val OLD = ""
        val ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        fun isId(s: String) = ID.matches(s)
        /** Fit for a file's name: letters, digits and dashes. */
        fun isPlain(s: String) = s.isNotEmpty() && s.all { it.isLetterOrDigit() || it == '-' }

        /** A path as shared storage takes it: the signs it refuses are written as their numbers. */
        fun shown(path: String) = if (path.none { it in REFUSED || it < ' ' || it == '\u007f' }) path else buildString { for (c in path) if (c in REFUSED || c < ' ' || c == '\u007f') append("%%%02X".format(c.code)) else append(c) }
        const val REFUSED = "\\:*?\"<>|"
    }
}

/**
 * The notes found on the phone, in the app again. One that was synced is on this phone alone until its
 * account is signed in to, and joins it then as any note that left it does.
 */
fun LocalData.withKept(kept: List<KeptNote>, there: KeptProjects): LocalData {
    val new = kept.filter { it.note.id !in notes }
    val had = projects.mapTo(HashSet()) { it.id }
    val filed = new.filter { it.project != null && it.note.projectId == it.project.id }.map { it.project!! }
    val more = (there.projects + filed).distinctBy { it.id }.filter { p -> p.id !in had }
    if (new.isEmpty() && more.isEmpty()) return this
    return copy(
        notes = notes + new.associate { it.note.id to it.note },
        cells = cells + new.flatMap { it.cells }.associateBy { it.id },
        projects = (projects + more).sortedBy { it.name.lowercase() },
        phone = phone + new.map { it.note.id } + more.map { it.id },
        apart = apart + new.filter { it.account != null }.associate { it.note.id to (it.since ?: it.note.updatedAt) },
    ).settled()
}

/** Reads a note back from the Markdown earlier versions kept of it (NoteExport.kt's markdownFiles); null for any other file. */
fun fromMarkdown(text: String, newId: () -> String, at: String): Pair<Note, List<Cell>>? {
    val lines = text.trimEnd().lines()
    if (!lines.first().startsWith("# ") || !Regex("""_Exported from Pervestiga on \d{4}-\d\d-\d\d\._""").matches(lines.last())) return null
    val body = lines.subList(1, lines.size - 1).dropLastWhile { it.isBlank() }.dropLastWhile { it == "---" }
    val outcome = body.firstOrNull { it.isNotBlank() }?.takeIf { it.startsWith("**Outcome:** ") }?.removePrefix("**Outcome:** ")
    // A cell is a heading, perhaps its note before the run, and then its code.
    class Found(val at: Int, val name: String, val before: String, val language: String, val code: String, val end: Int)
    val cells = mutableListOf<Found>()
    var fenced = false
    var i = 0
    fun next(from: Int): Int { var k = from; while (k < body.size && body[k].isBlank()) k++; return k }
    while (i < body.size) {
        val line = body[i]
        if (!fenced && line.startsWith("## ")) {
            var k = next(i + 1)
            var before = ""
            if (body.getOrNull(k) == "**Before run**") {
                val s = k + 1
                k = s; while (k < body.size && !body[k].startsWith("```")) k++
                before = body.subList(s, k).joinToString("\n").trim()
            }
            if (body.getOrNull(k)?.startsWith("```") == true) {
                val s = k + 1
                k = s; while (k < body.size && body[k] != "```") k++
                cells += Found(i, line.removePrefix("## "), before, body[s - 1].removePrefix("```"), body.subList(s, k).joinToString("\n"), k + 1)
                i = k + 1
                continue
            }
        }
        if (line.startsWith("```")) fenced = !fenced
        i++
    }
    val id = newId()
    val said = body.subList(0, cells.firstOrNull()?.at ?: body.size).joinToString("\n").trim().let { if (outcome != null) it.removePrefix("**Outcome:** $outcome").trim() else it }
    val note = Note(id, PHONE_OWNER, null, null, lines.first().removePrefix("# ").trim().takeIf { it != "Untitled" }.orEmpty().take(200), said,
        Outcome.entries.firstOrNull { it.label == outcome }?.value, at, at)
    return note to cells.mapIndexed { n, c ->
        val rest = body.subList(c.end.coerceAtMost(body.size), cells.getOrNull(n + 1)?.at ?: body.size)
        val after = rest.lastIndexOf("**After run**").let { if (it < 0) "" else rest.drop(it + 1).joinToString("\n").trim() }
        val name = c.name.takeIf { !Regex("Cell \\d+").matches(it) }.orEmpty()
        Cell(newId(), PHONE_OWNER, id, name, c.language.ifEmpty { "text" }, c.code, n, noteBefore = c.before, noteAfter = after, createdAt = at, updatedAt = at)
    }
}
