package app.pervestiga.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

// A workspace: the working copy of one of the user's folders, where the Assistant and the terminal work
// (engine LinuxBox). The user's own folder changes only when changes are saved to it, and never over
// something that was changed there meanwhile. Before each request a checkpoint is kept, so everything
// a request did, by editing or by any command, can be taken back at once. Needs no git and no phone.

/** A file in the user's folder as its storage describes it: enough to know it changed without reading it. */
@Serializable
data class Stamp(val size: Long, val modified: Long)

/** The user's folder. Paths are inside it, with "/" ("data/a.csv"). */
interface HomeFolder {
    /** Every file in it except those [skip] says to leave (asked for folders too, so they aren't opened). */
    fun files(skip: (path: String, folder: Boolean) -> Boolean): Map<String, Stamp>
    fun open(path: String): InputStream
    /** Creates or replaces the file (with the folders it needs); its new stamp. */
    fun write(path: String, from: File): Stamp
    fun delete(path: String)
}

enum class ChangeKind { Added, Changed, Deleted }

/** A file that differs between the working copy and the user's folder. [clash]: it was changed in both. */
data class FileChange(val path: String, val kind: ChangeKind, val clash: Boolean = false)

/** What bringing the user's folder in did: [brought] files; [tooBig] were left out, and [clashes] were changed in both, so the working copy was kept. */
data class Brought(val brought: List<String>, val removed: List<String>, val clashes: List<String>, val tooBig: List<String>)
data class Saved(val saved: List<String>, val deleted: List<String>, val clashes: List<String>)

/** Rebuilt by tools, often huge: stays in the working copy, never copied either way. */
internal val MADE_BY_TOOLS = setOf(".git", "node_modules", ".venv", "venv", "__pycache__", ".pytest_cache", ".mypy_cache", ".ruff_cache", ".gradle", ".next", ".cache", ".ipynb_checkpoints", "target")
private val SYSTEM_FILES = setOf(".DS_Store", "Thumbs.db", ".nomedia")

fun leftOut(path: String): Boolean = path.split('/').let { parts -> parts.any { it in MADE_BY_TOOLS } || parts.last() in SYSTEM_FILES || parts.last().startsWith("~$") }

class Workspace(
    /** The app's own folder for it: files/ (the working copy, /work in Linux), kept/ (checkpoints), state.json. */
    private val dir: File,
    /** A file larger than this isn't copied in. */
    private val maxFile: Long = 200L * 1024 * 1024,
    /** The most copied in at once, all files together: the smallest first, the rest left out and said. */
    private val maxTotal: () -> Long = { Long.MAX_VALUE },
    /** A file larger than this isn't kept in checkpoints: made since, it goes; changed since, it stays changed. */
    private val maxKept: Long = 50L * 1024 * 1024,
    /** The most one checkpoint keeps, all files together: the smallest first; of the rest only how they looked. */
    private val maxPoint: Long = Long.MAX_VALUE,
    /** The folder worked in: a copy of its own, or a folder that is there already (a note's, on a computer). */
    val files: File = File(dir, "files"),
    /** What is no part of it: made by tools, or kept by the app another way. */
    private val leaves: (String) -> Boolean = ::leftOut,
) {
    /** It is the user's own folder: another program may hold a file in it open, and that one is passed over. */
    private val theirs = files != File(dir, "files")
    private val objects = File(dir, "kept/objects")
    private val points = File(dir, "kept/points")
    private val stateFile = File(dir, "state.json")

    /** A file both sides had alike: its stamp in the user's folder, its content's mark. */
    @Serializable
    private data class Base(val stamp: Stamp, val hash: String)
    @Serializable
    private data class State(val base: Map<String, Base> = emptyMap())
    @Serializable
    private data class Entry(val hash: String, val exec: Boolean = false, val link: String? = null, /** Too large to keep: only how it looked. */ val large: Stamp? = null)
    @Serializable
    private data class Point(val id: Long, val label: String, val files: Map<String, Entry>, /** Folders that had nothing in them. */ val empty: Set<String> = emptySet())

    data class Checkpoint(val id: Long, val label: String)

    private var state: State = runCatching { json.decodeFromString(State.serializer(), stateFile.readText()) }.getOrDefault(State())
    /** Each file's content mark, trusted while its size and time stay the same: a large folder isn't read whole after every command. */
    private val marks = HashMap<String, Pair<Stamp, String>>()
    private fun hash(f: File): String {
        val now = Stamp(f.length(), f.lastModified())
        marks[f.path]?.let { (was, mark) -> if (was == now) return mark }
        val mark = hashOf(f)
        // Written within the last seconds, it can change again without its time showing it.
        if (System.currentTimeMillis() - now.modified > 3_000) marks[f.path] = now to mark else marks.remove(f.path)
        return mark
    }

    init { mend() }

    /** The working copy gone while what it held is remembered (a command removed the folder itself): begun again, never taken for every file deleted. */
    private fun mend() {
        if (!files.isDirectory) {
            files.delete()
            if (state.base.isNotEmpty()) save(State())
            files.mkdirs()
        }
    }

    private fun save(s: State) { state = s; put(stateFile, json.encodeToString(State.serializer(), s)) }

    // ------------------------------------------------------------------ the working copy

    /** The working copy's own files (not links, not what tools made), by path. */
    private fun mine(all: Boolean = false): Map<String, File> {
        val out = sortedMapOf<String, File>()
        fun walk(folder: File, at: String) {
            for (f in folder.listFiles().orEmpty()) {
                val path = if (at.isEmpty()) f.name else "$at/${f.name}"
                if (leaves(path)) continue
                if (f.isDirectory && isJunction(f)) continue
                val link = Files.isSymbolicLink(f.toPath())
                if (link) { if (all) out[path] = f } else if (f.isDirectory) walk(f, path) else if (f.isFile) out[path] = f
            }
        }
        walk(files, "")
        return out
    }

    /** A place in the working copy that is really in it: not through a link a program made to somewhere else. */
    private fun inside(path: String): File {
        val f = File(files, path)
        val root = real(files).path
        var up: File = f.parentFile!!
        while (!up.exists() && up.path.length > files.path.length) up = up.parentFile!!
        val real = real(up).path
        if (path.split('/').any { it == ".." || it.isEmpty() } || (real != root && !real.startsWith(root + File.separator))) throw IOException("$path isn’t inside the workspace")
        return f
    }

    // ------------------------------------------------------------------ to and from the user's folder

    /** Brings in what is new in the user's folder. A file changed on both sides keeps the working copy's version and is reported. */
    @Synchronized
    fun bring(home: HomeFolder): Brought {
        mend()
        val there = home.files { p, _ -> leftOut(p) }
        val here = mine()
        var room = maxTotal()
        val base = state.base.toMutableMap()
        val brought = mutableListOf<String>(); val removed = mutableListOf<String>(); val clashes = mutableListOf<String>(); val tooBig = mutableListOf<String>()
        try {
            for ((path, stamp) in there.entries.sortedBy { it.value.size }) {
                val was = base[path]
                if (was?.stamp == stamp) continue
                if (stamp.size > maxFile || stamp.size > room) { tooBig += path; continue }
                room -= stamp.size
                val f = here[path]
                val now = f?.let(::hash)
                val part = File(dir, "incoming").apply { delete() }
                val got = home.open(path).use { input -> part.outputStream().use { input.copyMarked(it) } }
                when {
                    now == got -> base[path] = Base(stamp, got)
                    now == was?.hash -> { // unchanged here (or not here, and never was)
                        val to = inside(path); to.parentFile!!.mkdirs()
                        Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        base[path] = Base(stamp, got); brought += path
                    }
                    was != null && got == was.hash -> base[path] = Base(stamp, got) // only its date changed there
                    else -> clashes += path
                }
                part.delete()
            }
            for ((path, was) in state.base) if (path !in there) {
                val f = here[path]
                if (f == null) base.remove(path)
                else if (hash(f) == was.hash) { f.delete(); base.remove(path); removed += path }
                else base.remove(path) // changed here, deleted there: it stays, as a new file
            }
        } finally { save(State(base)) }
        return Brought(brought, removed, clashes, tooBig)
    }

    /** What differs from the user's folder as it was last seen; with [home], what was changed there since is marked. */
    @Synchronized
    fun changes(home: HomeFolder? = null): List<FileChange> {
        mend()
        val here = mine()
        val there = home?.files { p, _ -> leftOut(p) }
        fun clash(path: String) = there != null && there[path] != state.base[path]?.stamp
        return buildList {
            for ((path, f) in here) {
                val was = state.base[path]
                if (was == null) add(FileChange(path, ChangeKind.Added, there != null && path in there))
                else if (f.length() != was.stamp.size || hash(f) != was.hash) add(FileChange(path, ChangeKind.Changed, clash(path)))
            }
            for (path in state.base.keys) if (path !in here) add(FileChange(path, ChangeKind.Deleted, clash(path) && there?.containsKey(path) == true))
        }.sortedBy { it.path }
    }

    /**
     * Writes [paths] (null: every change) to the user's folder. A file changed there meanwhile is left
     * alone and reported, unless it is in [anyway]. Stopped half way, what was written is remembered.
     * With [before], a file written since that time waits: a program still running may be in the middle of it.
     */
    @Synchronized
    fun saveTo(home: HomeFolder, paths: Set<String>? = null, anyway: Set<String> = emptySet(), before: Long? = null): Saved {
        val base = state.base.toMutableMap()
        val saved = mutableListOf<String>(); val deleted = mutableListOf<String>(); val clashes = mutableListOf<String>()
        try {
            for (c in changes(home)) {
                if (paths != null && c.path !in paths) continue
                if (c.clash && c.path !in anyway) { clashes += c.path; continue }
                if (c.kind == ChangeKind.Deleted) { home.delete(c.path); base.remove(c.path); deleted += c.path; continue }
                val f = File(files, c.path)
                if (before != null && f.lastModified() > before) continue
                val mark = hash(f)
                base[c.path] = Base(home.write(c.path, f), mark); saved += c.path
            }
        } finally { save(State(base)) }
        return Saved(saved, deleted, clashes)
    }

    /** The file as the user's folder had it, for showing what changed; null when it wasn't there or isn't kept. */
    fun before(path: String): File? = state.base[path]?.let { File(objects, it.hash) }?.takeIf { it.isFile }

    // ------------------------------------------------------------------ checkpoints

    /** Keeps the working copy as it is now. Files alike in several checkpoints are kept once. */
    @Synchronized
    fun checkpoint(label: String): Checkpoint {
        objects.mkdirs(); points.mkdirs()
        val all = mine(all = true)
        var room = maxPoint
        val roomFor = if (room == Long.MAX_VALUE) null else all.entries.map { it.key to it.value.length() }.sortedBy { it.second }.takeWhile { (_, size) -> room -= size; room >= 0 }.mapTo(HashSet()) { it.first }
        val entries = all.mapValues { (path, f) ->
            if (Files.isSymbolicLink(f.toPath())) Entry("", link = Files.readSymbolicLink(f.toPath()).toString())
            else if (f.length() > maxKept || (roomFor != null && path !in roomFor)) Entry("", f.canExecute(), large = Stamp(f.length(), f.lastModified()))
            else {
                val h = try { hash(f) } catch (e: IOException) { if (theirs) return@mapValues Entry("", f.canExecute(), large = Stamp(f.length(), f.lastModified())) else throw e }
                val kept = File(objects, h)
                if (!kept.isFile) { val part = File(objects, "$h.part"); f.copyTo(part, overwrite = true); if (hashOf(part) == h) part.renameTo(kept) else { part.delete(); if (theirs) return@mapValues Entry("", f.canExecute(), large = Stamp(f.length(), f.lastModified())); throw IOException("${f.name} was being written while it was kept") } }
                Entry(h, f.canExecute())
            }
        }
        val id = maxOf(System.currentTimeMillis(), (checkpoints().lastOrNull()?.id ?: 0) + 1)
        put(File(points, "$id.json"), json.encodeToString(Point.serializer(), Point(id, label, entries, empty())))
        tidy()
        return Checkpoint(id, label)
    }

    private fun empty(): Set<String> = files.walkTopDown().onEnter { it == files || (!Files.isSymbolicLink(it.toPath()) && !isJunction(it) && !leaves(it.relativeTo(files).invariantSeparatorsPath)) }
        .filter { it != files && it.isDirectory && !Files.isSymbolicLink(it.toPath()) && !isJunction(it) && it.list()?.isEmpty() == true }.mapTo(HashSet()) { it.relativeTo(files).invariantSeparatorsPath }

    /** Oldest first. */
    fun checkpoints(): List<Checkpoint> = points.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull(::point).sortedBy { it.id }.map { Checkpoint(it.id, it.label) }

    private fun point(f: File): Point? = runCatching { json.decodeFromString(Point.serializer(), f.readText()) }.getOrNull()

    /** Puts the working copy back as it was at a checkpoint: files made since go, changed and deleted ones return. What tools made (node_modules, .git) stays. Those that were too large to keep stay as they are now: their paths. */
    @Synchronized
    fun putBack(id: Long, only: Set<String>? = null): List<String> {
        mend()
        val stay = mutableListOf<String>()
        val p = point(File(points, "$id.json")) ?: throw IOException("That checkpoint isn’t kept any more")
        p.files.filterKeys { only == null || it in only }.values.firstOrNull { it.link == null && it.large == null && !File(objects, it.hash).isFile }?.let { throw IOException("That checkpoint isn’t whole any more") }
        for ((path, f) in mine(all = true)) if (path !in p.files && (only == null || path in only)) f.delete()
        for ((path, e) in p.files) {
            if (only != null && path !in only) continue
            if (e.large != null) { File(files, path).let { if (!it.isFile || Stamp(it.length(), it.lastModified()) != e.large) stay += path }; continue }
            val to = File(files, path)
            val isLink = Files.isSymbolicLink(to.toPath())
            if (e.link != null) {
                if (isLink && Files.readSymbolicLink(to.toPath()).toString() == e.link) continue
            } else if (!isLink && to.isFile && hash(to) == e.hash) { if (to.canExecute() != e.exec) to.setExecutable(e.exec, true); continue }
            // A folder made since where a file was, or a file or link where a folder was.
            var up = to.parentFile!!
            while (up != files) { if (Files.exists(up.toPath(), LinkOption.NOFOLLOW_LINKS) && (!up.isDirectory || Files.isSymbolicLink(up.toPath()))) up.delete(); up = up.parentFile!! }
            if (!isLink && to.isDirectory) to.deleteRecursively() else to.delete()
            inside(path).parentFile!!.mkdirs()
            if (e.link != null) Files.createSymbolicLink(to.toPath(), File(e.link).toPath())
            else { File(objects, e.hash).copyTo(to, overwrite = true); to.setExecutable(e.exec, true) }
        }
        // Folders left empty by files made since.
        files.walkBottomUp().onEnter { it == files || !Files.isSymbolicLink(it.toPath()) && !isJunction(it) && !leaves(it.relativeTo(files).invariantSeparatorsPath) }.forEach { d ->
            if (d != files && d.isDirectory && !Files.isSymbolicLink(d.toPath()) && !isJunction(d) && d.list()?.isEmpty() == true && d.relativeTo(files).invariantSeparatorsPath !in p.empty && p.files.keys.none { it.startsWith(d.relativeTo(files).invariantSeparatorsPath + "/") }) d.delete()
        }
        return stay
    }

    /** What was made, changed or deleted since a checkpoint; nothing when it isn't kept any more. */
    @Synchronized
    fun changedSince(id: Long): List<FileChange> {
        mend()
        val p = point(File(points, "$id.json")) ?: return emptyList()
        val here = mine(all = true)
        return buildList {
            for ((path, f) in here) {
                val e = p.files[path]
                val link = Files.isSymbolicLink(f.toPath())
                val same = when {
                    e == null -> { add(FileChange(path, ChangeKind.Added)); true }
                    link || e.link != null -> link && e.link == Files.readSymbolicLink(f.toPath()).toString()
                    e.large != null -> e.large == Stamp(f.length(), f.lastModified())
                    else -> try { hash(f) == e.hash } catch (x: IOException) { if (theirs) true else throw x }
                }
                if (!same) add(FileChange(path, ChangeKind.Changed))
            }
            for (path in p.files.keys) if (path !in here) add(FileChange(path, ChangeKind.Deleted))
        }.sortedBy { it.path }
    }

    /** The newest [KEEP_POINTS] checkpoints stay, and every content they or the user's folder need. */
    private fun tidy() {
        val all = points.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedByDescending { it.name.removeSuffix(".json").toLongOrNull() ?: 0 }
        all.drop(KEEP_POINTS).forEach { it.delete() }
        val used = all.take(KEEP_POINTS).flatMap { point(it)?.files?.values.orEmpty() }.mapTo(HashSet()) { it.hash }
        state.base.values.mapTo(used) { it.hash }
        objects.listFiles().orEmpty().forEach { if (it.name !in used) it.delete() }
    }

    companion object {
        private const val KEEP_POINTS = 30
        private val json = Json { ignoreUnknownKeys = true }

        /** Written whole or not at all, so a phone that dies meanwhile leaves the old one. */
        private fun put(f: File, text: String) {
            f.parentFile!!.mkdirs()
            val part = File(f.path + ".part")
            part.outputStream().use { it.write(text.toByteArray()); it.fd.sync() }
            Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }

        private fun hashOf(f: File): String = f.inputStream().use { it.copyMarked(null) }

        private fun InputStream.copyMarked(to: java.io.OutputStream?): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            while (true) { val n = read(buf); if (n < 0) break; md.update(buf, 0, n); to?.write(buf, 0, n) }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
