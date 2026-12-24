package app.pervestiga.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import app.pervestiga.core.AgentFiles
import app.pervestiga.core.DATA_FILE_MAX
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.HomeFolder
import app.pervestiga.core.PhoneChange
import app.pervestiga.core.PhoneEntry
import app.pervestiga.core.PhoneFolder
import app.pervestiga.core.Stamp
import app.pervestiga.core.Workspace
import app.pervestiga.core.cleanDataName
import app.pervestiga.core.folderOf
import app.pervestiga.core.leftOut
import app.pervestiga.core.phonePath
import app.pervestiga.core.phonePathsIn
import app.pervestiga.engine.PhoneHome
import app.pervestiga.engine.deleteRecursivelyNoFollow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * The folders on the phone the user connected (the system's folder chooser, once per folder), which
 * the Assistant works in (core PhoneFiles.kt) and cells open files from. Not the "all files"
 * permission: code run in a note has every permission the app has, so the app holds only these folders.
 *
 * Every file changed here has its original kept on the phone first, so Undo can put it back. For a
 * Python run, only what its code names is copied into Python's working folder ([place]); what the run
 * wrote is saved back to the phone and the copies removed ([collect]), so other code never finds them.
 */
object PhoneStore : AgentFiles {
    @Serializable
    private data class Kept(val name: String, val uri: String)

    private class Folder(val name: String, val tree: Uri, val canEdit: Boolean)

    /** What a Python run was given: the folder it runs in, each file's place in Python's folder, its time and size as given, and what to tell the user. */
    class Placed(internal val work: File, internal val tops: Set<String>, internal val given: Map<String, Pair<Long, Long>>, internal val note: String?)

    private const val PREFS = "phone-folders"
    private const val KEY = "folders"
    private val json = Json { ignoreUnknownKeys = true }
    private val listed = ListSerializer(Kept.serializer())
    private lateinit var app: Context
    val context: Context get() = app
    private val prefs get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val resolver get() = app.contentResolver

    private val _connected = MutableStateFlow<List<PhoneFolder>>(emptyList())
    /** The connected folders, for the screens. */
    val connected: StateFlow<List<PhoneFolder>> = _connected

    /** Document ids of the paths seen, so a deep path isn't looked up from the top every time. */
    private val ids = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** What the last Python run changed on the phone, for the request that ran it to undo. */
    private val byRun = java.util.Collections.synchronizedList(mutableListOf<PhoneChange>())

    /** Called once as the app starts. */
    fun init(context: Context) {
        app = context.applicationContext
        _connected.value = open().map { PhoneFolder(it.name, it.canEdit) }
    }

    // ------------------------------------------------------------------ connecting

    private fun kept(): List<Kept> = prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString(listed, it) }.getOrNull() }.orEmpty()

    private fun keep(all: List<Kept>) {
        prefs.edit().putString(KEY, json.encodeToString(listed, all)).apply()
        ids.clear()
        _connected.value = open().map { PhoneFolder(it.name, it.canEdit) }
    }

    /** The folders the system still lets the app into. */
    private fun open(): List<Folder> {
        val grants = resolver.persistedUriPermissions.filter { it.isReadPermission }.associateBy { it.uri.toString() }
        return kept().mapNotNull { k -> grants[k.uri]?.let { Folder(k.name, it.uri, it.isWritePermission) } }
    }

    /** Keeps the folder the user chose in the system's chooser; its name in every path. */
    suspend fun connect(tree: Uri): String = withContext(Dispatchers.IO) {
        kept().firstOrNull { it.uri == tree.toString() }?.let { again -> if (open().any { it.name == again.name }) return@withContext again.name }
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(tree, both)
        } catch (_: SecurityException) {
            try { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            catch (_: SecurityException) { throw FriendlyException("That folder can’t be connected. Choose a folder stored on this phone.") }
        }
        val shown = entry(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), "")?.second.orEmpty()
        val base = shown.replace(Regex("[/\\\\\"'\\u0000-\\u001f]"), " ").trim().trim('.').ifEmpty { "Phone" }.take(80)
        // A name of its own: two folders can be called the same, and Python may have a folder of that name already.
        val rest = kept().filter { k -> k.uri != tree.toString() }
        val work = DataLibrary.workDir(app)
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> rest.none { it.name == n } && !File(work, n).exists() }
        keep(rest + Kept(name, tree.toString()))
        name
    }

    /** Lets go of a folder; nothing in it changes. */
    fun disconnect(name: String) {
        val all = kept()
        all.firstOrNull { it.name == name }?.let { k -> release(k); synchronized(copies) { copies.remove(k.uri) }; copyDir(k.uri).deleteRecursivelyNoFollow() }
        keep(all.filter { it.name != name })
    }

    private fun release(k: Kept) {
        val uri = Uri.parse(k.uri)
        val held = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
        val flags = (if (held.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or (if (held.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        runCatching { resolver.releasePersistableUriPermission(uri, flags) }
    }

    /** Signing out: every folder is let go and the originals kept for Undo are removed. */
    fun forget() {
        kept().forEach(::release)
        clearPlaced()
        keep(emptyList())
        originals().deleteRecursively()
        synchronized(copies) { copies.clear() }
        File(app.filesDir, COPIES).deleteRecursivelyNoFollow()
    }

    // ------------------------------------------------------------------ the folder's files

    override suspend fun folders(): List<PhoneFolder> = open().map { PhoneFolder(it.name, it.canEdit) }

    private fun <T> asked(work: () -> T): T = try {
        work()
    } catch (e: SecurityException) {
        ids.clear()
        throw FriendlyException("The phone no longer lets the app into that folder. Connect it again under Data.")
    } catch (e: FileNotFoundException) {
        throw FriendlyException("That file is gone, or it can’t be opened.")
    } catch (e: IllegalArgumentException) { // how a storage provider says a document isn't there
        throw FriendlyException("That file is gone, or it can’t be opened.")
    } catch (e: java.io.IOException) {
        throw FriendlyException("The phone couldn’t finish that: ${e.message?.take(120) ?: "its storage gave an error"}")
    }

    private fun folder(path: String): Folder? = path.substringBefore('/').let { top -> open().firstOrNull { it.name == top } }

    private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)

    private fun rows(uri: Uri, each: (id: String, name: String, folder: Boolean, size: Long, modified: Long) -> Unit) {
        resolver.query(uri, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                each(id, c.getString(1) ?: continue, c.getString(2) == Document.MIME_TYPE_DIR, if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
            }
        }
    }

    /** One document as an entry at [path], with the name the phone shows for it; null when it's gone. */
    private fun entry(uri: Uri, path: String): Pair<PhoneEntry, String>? {
        var found: Pair<PhoneEntry, String>? = null
        try { rows(uri) { _, name, folder, size, modified -> found = PhoneEntry(path, folder, size, modified) to name } } catch (_: IllegalArgumentException) {} catch (_: FileNotFoundException) {}
        return found
    }

    private fun children(f: Folder, path: String, id: String): List<PhoneEntry> {
        val out = mutableListOf<PhoneEntry>()
        rows(DocumentsContract.buildChildDocumentsUriUsingTree(f.tree, id)) { child, name, folder, size, modified ->
            // A name that isn't one part of a path (some providers allow it) can't be addressed safely.
            if (phonePath(name) == name && '/' !in name) {
                ids["$path/$name"] = child
                out += PhoneEntry("$path/$name", folder, size, modified)
            }
        }
        return out
    }

    /** The document at a path, looked up part by part from the connected folder. */
    private fun find(f: Folder, path: String): Pair<Uri, PhoneEntry>? {
        fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(f.tree, id)
        ids[path]?.let { id -> entry(uri(id), path)?.let { (e, name) -> if (name == path.substringAfterLast('/')) return uri(id) to e } }
        var at = f.name
        var id = DocumentsContract.getTreeDocumentId(f.tree)
        var e = PhoneEntry(at, true)
        for (part in path.split('/').drop(1)) {
            if (!e.folder) return null
            e = children(f, at, id).firstOrNull { it.name == part } ?: return null
            at = e.path
            id = ids[at] ?: return null
        }
        return uri(id) to e
    }

    override suspend fun list(path: String): List<PhoneEntry>? = withContext(Dispatchers.IO) {
        val f = folder(path) ?: return@withContext null
        asked { find(f, path)?.takeIf { it.second.folder }?.let { (uri, _) -> children(f, path, DocumentsContract.getDocumentId(uri)) } }
    }

    override suspend fun stat(path: String): PhoneEntry? = withContext(Dispatchers.IO) { folder(path)?.let { f -> asked { find(f, path)?.second } } }

    private fun gone(path: String) = FriendlyException("$path isn’t on the phone any more.")

    private fun InputStream.upTo(max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size.toLong(), max - out.size()).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    override suspend fun read(path: String, max: Long): ByteArray = withContext(Dispatchers.IO) {
        val (uri, _) = folder(path)?.let { f -> asked { find(f, path) } } ?: throw gone(path)
        asked { (resolver.openInputStream(uri) ?: throw gone(path)).use { it.upTo(max) } }
    }

    // ------------------------------------------------------------------ writing, with the original kept

    private fun originals() = File(app.filesDir, "phone-originals")
    private const val KEEP_BYTES = 300L * 1024 * 1024
    private const val KEEP_DAYS = 30

    /** Keeps a file's content before it's changed; its id. The oldest ones make room, never one kept today. */
    private fun keepOriginal(uri: Uri, path: String): String {
        val dir = originals().apply { mkdirs() }
        val now = System.currentTimeMillis()
        var held = 0L
        dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.forEach { f ->
            held += f.length()
            val age = now - f.lastModified()
            if (age > KEEP_DAYS * 86_400_000L || (held > KEEP_BYTES && age > 86_400_000L)) f.delete()
        }
        val id = UUID.randomUUID().toString()
        val copy = File(dir, id)
        try {
            (resolver.openInputStream(uri) ?: throw gone(path)).use { i -> copy.outputStream().use { i.copyTo(it) } }
        } catch (e: Exception) {
            copy.delete() // no original, no change
            throw e
        }
        return id
    }

    private fun mark(bytes: ByteArray) = mark { it.update(bytes) }
    private fun mark(feed: (MessageDigest) -> Unit) = MessageDigest.getInstance("SHA-256").also(feed).digest().joinToString("") { "%02x".format(it) }
    private fun markOf(i: InputStream) = mark { d -> val buf = ByteArray(64 * 1024); while (true) { val n = i.read(buf); if (n < 0) break; d.update(buf, 0, n) } }

    private fun put(uri: Uri, from: () -> InputStream) {
        // "wt": the old content is cut first ("w" leaves its end behind a shorter one on some phones).
        (resolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException()).use { o -> from().use { it.copyTo(o) } }
    }

    private fun mimeOf(name: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    /** The folder at [path], made (with those above it) when it isn't there. */
    private fun folderAt(f: Folder, path: String): Uri {
        find(f, path)?.let { (uri, e) -> if (e.folder) return uri else throw FriendlyException("${e.path} is a file, not a folder.") }
        val above = folderAt(f, path.substringBeforeLast('/'))
        return DocumentsContract.createDocument(resolver, above, Document.MIME_TYPE_DIR, path.substringAfterLast('/')) ?: throw java.io.IOException("the folder wasn’t made")
    }

    private fun save(path: String, mark: String, from: () -> InputStream): PhoneChange = asked {
        val f = folder(path) ?: throw gone(path)
        if (!f.canEdit) throw FriendlyException("${f.name} is connected for reading only.")
        val there = find(f, path)
        if (there != null) {
            val (uri, e) = there
            if (e.folder) throw FriendlyException("$path is a folder.")
            val id = keepOriginal(uri, path)
            try {
                put(uri, from)
            } catch (x: Exception) { // never left half written
                runCatching { put(uri) { File(originals(), id).inputStream() } }
                throw x
            }
            return@asked PhoneChange(path, id, mark)
        }
        val name = path.substringAfterLast('/')
        val uri = DocumentsContract.createDocument(resolver, folderAt(f, path.substringBeforeLast('/')), mimeOf(name), name) ?: throw java.io.IOException("the file wasn’t made")
        try {
            put(uri, from)
        } catch (x: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw x
        }
        // The phone may have given it another name (one it can't hold as asked): the path it really has.
        val real = entry(uri, path)?.second ?: name
        PhoneChange(path.substringBeforeLast('/') + "/" + real, null, mark)
    }

    override suspend fun write(path: String, bytes: ByteArray): PhoneChange = withContext(Dispatchers.IO) { save(path, mark(bytes)) { bytes.inputStream() } }

    override suspend fun putBack(change: PhoneChange) = withContext(Dispatchers.IO) {
        val f = folder(change.path) ?: return@withContext // the folder was disconnected, or this is another phone
        asked<Unit> {
            if (change.gone) {
                // It was deleted: made again as it was, unless there is a file of that name now.
                if (find(f, change.path) == null) File(originals(), change.original!!).takeIf { it.isFile }?.let { o -> save(change.path, "") { o.inputStream() } }
                return@asked
            }
            val uri = find(f, change.path)?.first ?: return@asked
            // Changed since (by the user, or another app): theirs stays.
            if ((resolver.openInputStream(uri) ?: return@asked).use(::markOf) != change.wrote) return@asked
            val original = change.original
            if (original == null) { DocumentsContract.deleteDocument(resolver, uri); ids.remove(change.path) }
            else File(originals(), original).takeIf { it.isFile }?.let { o -> put(uri) { o.inputStream() } }
        }
    }

    // ------------------------------------------------------------------ the phone's own machine

    private const val COPIES = "phone-copies"
    /** The most a folder may hold to be gone through: past it, a smaller folder inside it is what to connect. */
    private const val HOME_FILES = 20_000
    private const val SMALL_FILES = 500
    private const val SMALL_BYTES = 50L * 1024 * 1024
    private const val COPY_BYTES = 1024L * 1024 * 1024

    /** Each folder's working copy for the machine, by its address: one for all the notes. */
    private val copies = HashMap<String, Workspace>()
    private fun copyDir(uri: String) = File(File(app.filesDir, COPIES), mark(uri.toByteArray()).take(24))
    private val smallness = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()

    /** The connected folders as the phone's machine works in them; what it changes there is told to [onChange]. */
    suspend fun homes(onChange: (PhoneChange) -> Unit): List<PhoneHome> = withContext(Dispatchers.IO) {
        open().map { f ->
            val dir = copyDir(f.tree.toString())
            val copy = synchronized(copies) { copies.getOrPut(f.tree.toString()) { Workspace(dir, maxTotal = { minOf(COPY_BYTES, app.filesDir.usableSpace / 2) }) } }
            val home = Home(f, onChange)
            PhoneHome(f.name, f.canEdit, copy, home) {
                val key = f.tree.toString()
                smallness[key]?.takeIf { System.currentTimeMillis() - it.first < 300_000 }?.second ?: home.small().also { smallness[key] = System.currentTimeMillis() to it }
            }
        }
    }

    /** A connected folder, its files by their paths inside it. Every change keeps the original first, as [write] does. */
    private class Home(private val f: Folder, private val onChange: (PhoneChange) -> Unit) : HomeFolder {
        /** Goes through its files, folder by folder, for as long as [each] says to go on. */
        private fun walk(skip: (String, Boolean) -> Boolean, each: (String, PhoneEntry) -> Boolean) = asked<Unit> {
            val folders = ArrayDeque(listOf(f.name to DocumentsContract.getTreeDocumentId(f.tree)))
            while (folders.isNotEmpty()) {
                val (at, id) = folders.removeFirst()
                for (e in children(f, at, id)) {
                    val inside = e.path.removePrefix("${f.name}/")
                    if (skip(inside, e.folder)) continue
                    if (!e.folder) { if (!each(inside, e)) return@asked } else ids[e.path]?.let { folders += e.path to it }
                }
            }
        }

        fun small(): Boolean {
            var n = 0
            var bytes = 0L
            walk({ p, _ -> leftOut(p) }) { _, e -> bytes += e.size; ++n <= SMALL_FILES && bytes <= SMALL_BYTES }
            return n <= SMALL_FILES && bytes <= SMALL_BYTES
        }

        override fun files(skip: (path: String, folder: Boolean) -> Boolean): Map<String, Stamp> {
            val out = LinkedHashMap<String, Stamp>()
            walk(skip) { p, e -> out[p] = Stamp(e.size, e.modified); out.size <= HOME_FILES }
            // Never a part of it as if it were all: the rest would read as deleted.
            if (out.size > HOME_FILES) throw FriendlyException("it holds more than ${"%,d".format(java.util.Locale.ENGLISH, HOME_FILES)} files. Connect the folder inside it you want to work in")
            return out
        }

        override fun open(path: String): InputStream = asked { find(f, "${f.name}/$path")?.let { resolver.openInputStream(it.first) } ?: throw gone("${f.name}/$path") }

        override fun write(path: String, from: File): Stamp {
            val c = save("${f.name}/$path", from.inputStream().use(::markOf)) { from.inputStream() }
            onChange(c)
            return asked { find(f, c.path)?.second }?.let { Stamp(it.size, it.modified) } ?: Stamp(from.length(), 0)
        }

        override fun delete(path: String) = asked<Unit> {
            val full = "${f.name}/$path"
            val (uri, _) = find(f, full) ?: return@asked
            if (!f.canEdit) throw FriendlyException("${f.name} is connected for reading only.")
            val id = keepOriginal(uri, full)
            if (!DocumentsContract.deleteDocument(resolver, uri)) throw java.io.IOException("$full wasn’t deleted")
            ids.remove(full)
            onChange(PhoneChange(full, id, ""))
        }
    }

    override suspend fun copyToData(path: String): Pair<String, Long> {
        val e = stat(path) ?: throw gone(path)
        if (e.size > DATA_FILE_MAX) throw FriendlyException("That file is over 50 MB, the most one dataset can be.")
        val bytes = read(path, DATA_FILE_MAX + 1)
        DataLibrary.add(e.name, bytes)
        return cleanDataName(e.name) to bytes.size.toLong()
    }

    // ------------------------------------------------------------------ Python's copies

    /** The most one run is given: files, bytes in all. */
    private const val RUN_FILES = 500
    private const val RUN_BYTES = 400L * 1024 * 1024
    private const val PLACED = "placed"
    private const val PLACED_AT = "placed-at"

    /** Removes the copies a run was given (also those of a run the phone cut short). */
    private fun clearPlaced() {
        val work = prefs.getString(PLACED_AT, null)?.let(::File) ?: DataLibrary.workDir(app)
        for (top in prefs.getStringSet(PLACED, null).orEmpty()) if (phonePath(top) == top && '/' !in top && top.isNotEmpty()) File(work, top).deleteRecursively()
        prefs.edit().remove(PLACED).remove(PLACED_AT).commit()
    }

    /** Copies what [code] names from the phone's folders into [work], where it runs; null when it names nothing. */
    suspend fun place(code: String, work: File, status: (String) -> Unit): Placed? = withContext(Dispatchers.IO) {
        clearPlaced()
        byRun.clear()
        val folders = folders()
        val paths = phonePathsIn(code, folders)
        if (paths.isEmpty()) return@withContext null
        status("Loading phone files…")
        work.mkdirs()
        val tops = paths.map { it.substringBefore('/') }.toSet()
        // The copies are removed after the run, so they never go where the note has files of its own.
        tops.firstOrNull { File(work, it).let { f -> f.isFile || !f.list().isNullOrEmpty() } }?.let {
            throw FriendlyException("this note already has a folder called $it. Rename one of them.")
        }
        prefs.edit().putStringSet(PLACED, tops).putString(PLACED_AT, work.path).commit()
        val given = HashMap<String, Pair<Long, Long>>()
        var bytes = 0L
        var left = 0
        suspend fun give(e: PhoneEntry) {
            currentCoroutineContext().ensureActive()
            if (e.path in given) return
            if (given.size >= RUN_FILES || bytes + e.size > RUN_BYTES) { left++; return }
            val f = folder(e.path) ?: return
            val dest = File(work, e.path).apply { parentFile?.mkdirs() }
            val uri = asked { find(f, e.path) }?.first ?: return
            asked { resolver.openInputStream(uri)?.use { i -> dest.outputStream().use { i.copyTo(it) } } }
            if (e.modified > 0) dest.setLastModified(e.modified)
            given[e.path] = dest.lastModified() to dest.length()
            bytes += dest.length()
        }
        // Files named one by one first, then whole folders, so a big folder never crowds out a named file.
        val wide = mutableListOf<String>()
        for (p in paths) {
            val e = stat(p)
            when {
                e == null -> File(work, p).parentFile?.mkdirs() // about to be written: its folder is there to write in
                e.folder -> { File(work, p).mkdirs(); wide += p }
                else -> give(e)
            }
        }
        val queue = ArrayDeque(wide)
        var opened = 0
        while (queue.isNotEmpty() && opened++ < 300) for (e in list(queue.removeFirst()).orEmpty()) {
            if (e.name.startsWith(".")) continue
            if (e.folder) { File(work, e.path).mkdirs(); queue += e.path } else give(e)
        }
        Placed(work, tops, given, if (left > 0 || queue.isNotEmpty()) "Not every file was given to this run: a run gets up to $RUN_FILES files, ${RUN_BYTES / 1_048_576} MB in all. Name the files it needs one by one." else null)
    }

    /** The run was stopped part way: what it was writing may be half there, so nothing is saved and the copies go. */
    suspend fun discard(placed: Placed): List<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
        val work = placed.work
        val touched = placed.tops.any { top -> File(work, top).walkTopDown().any { it.isFile && placed.given[it.relativeTo(work).path] != it.lastModified() to it.length() } }
        clearPlaced()
        if (touched) listOf("The run was stopped, so files it was writing weren't saved on the phone." to true) else emptyList()
    }

    /** After the run: saves the files it made or changed to the phone, then removes the copies. What to add to its output, and whether that's a problem. */
    suspend fun collect(placed: Placed): List<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Pair<String, Boolean>>()
        placed.note?.let { out += it to true }
        val work = placed.work
        val folders = folders()
        var saved = 0
        for (top in placed.tops) File(work, top).walkTopDown().filter { it.isFile }.forEach { file ->
            val path = file.relativeTo(work).path
            val was = placed.given[path]
            if (was != null && was == file.lastModified() to file.length()) return@forEach
            if (file.name.startsWith(".") || file.name.startsWith("~$") || "/__pycache__/" in path) return@forEach
            if (saved >= RUN_FILES) return@forEach
            try {
                if (folderOf(path, folders) == null) throw FriendlyException("its folder isn’t connected any more")
                val mark = file.inputStream().use(::markOf)
                // Touched but the same: nothing to save.
                if (was != null && runCatching { find(folder(path)!!, path)?.first?.let { u -> resolver.openInputStream(u)?.use(::markOf) } }.getOrNull() == mark) return@forEach
                byRun += save(path, mark) { file.inputStream() }
                saved++
                out += "Saved on the phone: $path" to false
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                out += "Couldn't save $path on the phone: ${(e as? FriendlyException)?.message ?: "it didn’t work"}" to true
            }
        }
        clearPlaced()
        if (out.size > 12) out.take(11) + ("… and ${out.size - 11} more files." to false) else out
    }

    override suspend fun changedByRun(): List<PhoneChange> = synchronized(byRun) { byRun.toList().also { byRun.clear() } }
}
