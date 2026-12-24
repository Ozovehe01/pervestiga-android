package app.pervestiga.data

import android.content.Context
import app.pervestiga.core.DATA_BUCKET
import app.pervestiga.core.datasetsIn
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The user's Data library (the web's Data page): files any cell opens by name. Before a phone run,
 * the files its code names are downloaded into Python's working folder (PythonService's
 * python-home), unless the same size is already there. Best effort: a file that can't be fetched is
 * said in the run's status and the run goes on (its open() then says the file is missing).
 */
/** One file in the library. */
data class Dataset(val name: String, val size: Long, val updatedAt: String)

object DataLibrary {
    private val bucket get() = Backend.client.storage.from(DATA_BUCKET)
    private val _files = kotlinx.coroutines.flow.MutableStateFlow<List<Dataset>?>(null)
    /** The library, newest first; null until loaded. */
    val files: kotlinx.coroutines.flow.StateFlow<List<Dataset>?> = _files

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val me = Backend.userId()
        _files.value = bucket.list(me) { limit = 1000 }
            .filter { it.name.isNotBlank() && !it.name.startsWith(".") }
            .map { Dataset(it.name, it.metadata?.get("size")?.toString()?.toLongOrNull() ?: 0L, (it.updatedAt ?: it.createdAt)?.toString().orEmpty()) }
            .sortedByDescending { it.updatedAt }
    }

    /** Adds (or replaces) a file under its own name; throws with words for the user. */
    suspend fun add(name: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val clean = app.pervestiga.core.cleanDataName(name)
        if (!app.pervestiga.core.validDataName(clean)) throw app.pervestiga.core.FriendlyException("Give the file a plain name with an extension, like iris.csv.")
        if (bytes.size > app.pervestiga.core.DATA_FILE_MAX) throw app.pervestiga.core.FriendlyException("That file is over 50 MB, the most one dataset can be.")
        try {
            bucket.upload("${Backend.userId()}/$clean", bytes) { upsert = true }
        } catch (e: Exception) {
            if (Regex("row-level security|policy", RegexOption.IGNORE_CASE).containsMatchIn(e.message.orEmpty())) throw app.pervestiga.core.FriendlyException("Your data library is full (250 MB). Remove a dataset to make room.")
            throw e
        }
        refresh()
    }

    suspend fun remove(name: String) = withContext(Dispatchers.IO) {
        bucket.delete(listOf("${Backend.userId()}/$name"))
        refresh()
    }

    /** Python's own folder on the phone (PythonService), where code that isn't a note's runs. */
    fun workDir(context: Context) = File(context.filesDir, "python-home")

    /** Puts the library's files [code] names in [dir], where it runs. */
    suspend fun place(context: Context, code: String, dir: File, status: (String) -> Unit) = withContext(Dispatchers.IO) {
        // Files a cell wrote before each note had a folder are all in Python's own: the ones this names come along.
        val old = workDir(context)
        if (dir != old) for (name in datasetsIn(code, old.listFiles { f -> f.isFile && !f.name.startsWith(".") }.orEmpty().map { it.name })) {
            val dest = File(dir, name)
            if (!dest.exists()) runCatching { File(old, name).copyTo(dest) }
        }
        val me = runCatching { Backend.userId() }.getOrNull() ?: return@withContext
        val items = runCatching { bucket.list(me) { limit = 1000 } }.getOrNull() ?: return@withContext
        val sizes = items.associate { it.name to ((it.metadata?.get("size")?.toString()?.toLongOrNull()) ?: -1L) }
        val names = datasetsIn(code, sizes.keys.filter { it.isNotBlank() && !it.startsWith(".") })
        if (names.isEmpty()) return@withContext
        dir.mkdirs()
        for (name in names) {
            val dest = File(dir, File(name).name)
            if (dest.isFile && dest.length() == sizes[name]) continue
            status("Loading $name…")
            runCatching { dest.writeBytes(bucket.downloadAuthenticated("$me/$name")) }
                .onFailure { status("Couldn't get $name from your Data library.") }
        }
    }
}
