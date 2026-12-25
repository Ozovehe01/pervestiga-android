package app.pervestiga.data

import app.pervestiga.core.MIME
import app.pervestiga.core.Manifest
import app.pervestiga.core.OUTPUTS_BUCKET
import app.pervestiga.core.PHONE_OWNER
import app.pervestiga.core.madeHere
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.checkManifest
import app.pervestiga.core.checkedOutputFileName
import app.pervestiga.core.outputDir
import app.pervestiga.core.outputPath
import app.pervestiga.core.outputPaths
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

// Run outputs in Supabase Storage (the web's src/lib/run/output-store.ts): upload a finished
// run's files into {user}/{cell}/{run}/, read them back (cached on the phone), delete a
// replaced run's, and every file of cells that are gone (notes deleted for good). The only module
// that talks to the run-outputs bucket. What a run made in a note on this phone alone is kept on the
// phone instead, under a folder name no account has ([PHONE_OWNER]), until the note syncs.

/** A run's outputs before upload: the manifest pv_capture wrote and the folder holding its files. */
class LocalOutputs(val manifest: Manifest, val dir: File) {
    fun file(name: String) = File(dir, checkedOutputFileName(name))

    companion object {
        /** What the run logged with log() (experiment tracking), from `dir`/manifest.json; null when nothing. */
        fun readLogged(dir: File): app.pervestiga.core.Logged? = runCatching {
            val f = File(dir, "manifest.json")
            if (!f.isFile) null else app.pervestiga.core.cleanLogged(Backend.json.decodeFromString(Manifest.serializer(), f.readText()).logged)
        }.getOrNull()

        /** The files a phone run passed to save_data(), from `dir`/manifest.json; empty when none. */
        fun readSaved(dir: File): List<app.pervestiga.core.SavedFile> = runCatching {
            val f = File(dir, "manifest.json")
            if (!f.isFile) emptyList() else Backend.json.decodeFromString(Manifest.serializer(), f.readText()).saved.orEmpty().take(8)
        }.getOrDefault(emptyList())

        /** Reads `dir`/manifest.json if the run made any outputs. */
        fun read(dir: File): LocalOutputs? {
            val f = File(dir, "manifest.json")
            if (!f.isFile) return null
            val m = checkManifest(Backend.json.decodeFromString(Manifest.serializer(), f.readText()))
            return if (m.items.isEmpty()) null else LocalOutputs(m, dir)
        }

        /** A server run's outputs (manifest + base64 files) written into `dir`. */
        fun fromServer(o: app.pervestiga.core.ServerOutputs, dir: File): LocalOutputs? {
            val m = checkManifest(o.manifest)
            dir.mkdirs()
            // Kept even without outputs: what the run logged is read from it (readLogged).
            File(dir, "manifest.json").writeText(Backend.json.encodeToString(Manifest.serializer(), m))
            if (m.items.isEmpty()) return null
            for (name in m.items.flatMap { it.files.values }) {
                val b64 = o.files[name] ?: throw IllegalStateException("Output file $name is missing")
                File(dir, name).writeBytes(java.util.Base64.getDecoder().decode(b64))
            }
            return LocalOutputs(m, dir)
        }
    }
}

object OutputStore {
    private val bucket get() = Backend.client.storage.from(OUTPUTS_BUCKET)
    private var cacheRoot: File? = null

    /** The files of notes on this phone alone: not in the cache, which Android may clear. */
    private var hereRoot: File? = null

    fun init(context: android.content.Context) {
        cacheRoot = File(context.cacheDir, "run-outputs")
        hereRoot = File(context.filesDir, "run-outputs")
    }

    private fun isHere(dir: String) = dir.startsWith("$PHONE_OWNER/")

    /** Keeps what a run made on this phone. */
    suspend fun keepHere(cellId: String, local: LocalOutputs): SavedOutputs = withContext(Dispatchers.IO) {
        val dir = outputDir(PHONE_OWNER, cellId, UUID.randomUUID().toString())
        for (name in local.manifest.items.flatMap { it.files.values }) local.file(name).copyTo(cached(dir, name), overwrite = true)
        SavedOutputs(local.manifest.version, local.manifest.items, local.manifest.notes, dir)
    }

    /** Copies a stored run's files from the account to this phone. */
    suspend fun bringHere(cellId: String, o: SavedOutputs): SavedOutputs {
        val dir = outputDir(PHONE_OWNER, cellId, UUID.randomUUID().toString())
        for (name in o.items.flatMap { it.files.values }) { val data = bytes(o, name); withContext(Dispatchers.IO) { cached(dir, name).apply { parentFile?.mkdirs() }.writeBytes(data) } }
        return o.copy(dir = dir)
    }

    /** Deletes what the runs of these cells made on this phone. */
    suspend fun forgetHere(cellIds: List<String>) = withContext(Dispatchers.IO) { hereRoot?.let { root -> cellIds.forEach { File(root, "$PHONE_OWNER/$it").deleteRecursively() } }; Unit }

    /**
     * Notes that sync now: what their runs made on this phone follows them to the account. Throws when it
     * can't for now; one the account has no room for stays as it is here, and is tried again.
     */
    suspend fun uploadMade() {
        val d = Offline.read()
        for (cell in d.cells.values) {
            val run = cell.lastRun?.takeIf { it.madeHere() && cell.noteId !in d.phone } ?: continue
            val o = run.outputs ?: continue
            try {
                val dir = File(requireNotNull(hereRoot), o.dir)
                val there = upload(cell.id, LocalOutputs(Manifest(version = o.version, items = o.items, notes = o.notes), dir))
                if (Offline.read().cells[cell.id]?.lastRun?.ranAt == run.ranAt) { Backend.saveLastRun(cell.id, run.copy(outputs = there)); delete(o) } else delete(there)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (app.pervestiga.core.isTransient(Accounts.facts(e))) throw e
                android.util.Log.w("OutputStore", "a run's files couldn't be saved in the account", e)
            }
        }
    }

    suspend fun upload(cellId: String, local: LocalOutputs): SavedOutputs = withContext(Dispatchers.IO) {
        val dir = outputDir(Backend.userId(), cellId, UUID.randomUUID().toString())
        coroutineScope {
            local.manifest.items.flatMap { it.files.values }.map { name ->
                async {
                    val data = local.file(name).readBytes()
                    bucket.upload(outputPath(dir, name), data) {
                        upsert = false
                        contentType = ContentType.parse(MIME[name.substringAfterLast('.')] ?: "application/octet-stream")
                    }
                    // Keep a copy in the cache, so showing the saved run needs no download.
                    cached(dir, name).apply { parentFile?.mkdirs() }.writeBytes(data)
                }
            }.awaitAll()
        }
        SavedOutputs(local.manifest.version, local.manifest.items, local.manifest.notes, dir)
    }

    private fun cached(dir: String, name: String) =
        File(requireNotNull(if (isHere(dir)) hereRoot else cacheRoot) { "OutputStore.init first" }, "$dir/$name").apply { parentFile?.mkdirs() }

    /** One stored file's bytes, from the phone's cache or Storage. */
    suspend fun bytes(o: SavedOutputs, name: String): ByteArray = withContext(Dispatchers.IO) {
        val f = cached(o.dir, name)
        if (f.isFile) return@withContext f.readBytes()
        if (isHere(o.dir)) throw app.pervestiga.core.FriendlyException("This file isn’t on this phone any more. Run the cell again.")
        val data = bucket.downloadAuthenticated(outputPath(o.dir, name))
        f.parentFile?.mkdirs(); f.writeBytes(data)
        data
    }

    private const val LIST_PAGE = 1000
    private const val REMOVE_BATCH = 100

    /** One level of a folder (files have an id, sub-folders don't), every page of it. */
    private suspend fun listAll(prefix: String): List<io.github.jan.supabase.storage.FileObject> {
        val out = mutableListOf<io.github.jan.supabase.storage.FileObject>()
        var offset = 0
        while (true) {
            val page = bucket.list(prefix) { limit = LIST_PAGE; this.offset = offset }
            out += page
            if (page.size < LIST_PAGE) return out
            offset += LIST_PAGE
        }
    }

    /** The cells that have run files in the user's folder (their folder names). */
    suspend fun listOutputCells(): List<String> = withContext(Dispatchers.IO) {
        listAll(Backend.userId()).filter { it.id == null }.map { it.name }
    }

    /**
     * Deletes every run file of these cells (every run, stored and cached), for notes deleted for good.
     * With olderThanMs, only files at least that old go, so a run still uploading is never touched.
     * Returns how many stored files were removed.
     */
    suspend fun removeCellOutputs(cellIds: List<String>, olderThanMs: Long = 0): Int = withContext(Dispatchers.IO) {
        val uid = Backend.userId()
        val cutoff = System.currentTimeMillis() - olderThanMs
        val paths = mutableListOf<String>()
        for (cell in cellIds) {
            for (run in listAll("$uid/$cell")) {
                if (run.id != null) continue // a stray file directly in the cell's folder isn't a run's
                for (f in listAll("$uid/$cell/${run.name}")) {
                    if (f.id == null) continue
                    if (olderThanMs > 0 && (f.createdAt?.toEpochMilliseconds() ?: Long.MAX_VALUE) > cutoff) continue
                    paths += "$uid/$cell/${run.name}/${f.name}"
                }
            }
            if (olderThanMs == 0L) cacheRoot?.let { File(it, "$uid/$cell").deleteRecursively() }
        }
        paths.chunked(REMOVE_BATCH).forEach { bucket.delete(it) }
        paths.size
    }

    /** Best effort: a replaced or cleared run's files (stored and cached). */
    suspend fun delete(o: SavedOutputs?) {
        if (o == null) return
        if (isHere(o.dir)) return withContext(Dispatchers.IO) { hereRoot?.let { File(it, o.dir).deleteRecursively() }; Unit }
        withContext(Dispatchers.IO) { cacheRoot?.let { File(it, o.dir).deleteRecursively() } }
        runCatching { bucket.delete(outputPaths(o)) }
    }
}
