package app.pervestiga.core

import kotlinx.serialization.Serializable

// What can be found and brought in from outside: datasets on public platforms, and models on Hugging Face, with the
// models of the user's own lab. Each app asks the web's routes its own way.

/** A route's own words that come with something to offer: "hf" (Connect Hugging Face), "hf-jobs" (allow runs on their account there), "spend" (a yes to at most [amount] dollars). */
class OfferException(message: String, val offer: String, val amount: Double? = null) : FriendlyException(message)

@Serializable data class FoundDataset(val source: String, val id: String, val title: String, val detail: String = "", val page: String = "")
@Serializable data class FoundDatasets(val results: List<FoundDataset> = emptyList(), val missed: List<String> = emptyList())
@Serializable data class FoundFile(val name: String, val size: Long = 0, val url: String)
@Serializable data class FoundFiles(val files: List<FoundFile> = emptyList())

/** The platforms Find datasets searches, as the user reads them (the web's SOURCE_NAMES). */
val DATA_SOURCES = linkedMapOf("hf" to "Hugging Face", "zenodo" to "Zenodo", "openml" to "OpenML", "dataverse" to "Harvard Dataverse", "figshare" to "figshare")

/** A try's answer: the model's reply, or why it didn't get one, and how long it took. */
@Serializable data class LabReply(val reply: String? = null, val error: String? = null, val ms: Long = 0)
/** Where a push went: "user/name", and its page on huggingface.co. */
@Serializable data class LabPushed(val repo: String, val url: String)

/** The search across public data platforms (/api/data/search). */
interface DataPlaces {
    suspend fun search(words: String): FoundDatasets
    suspend fun files(source: String, id: String): List<FoundFile>
}

/** The user's lab: the models they trained or got, in the cloud (/api/lab). */
interface Lab {
    suspend fun list(): List<LabEntry>
    /** Hugging Face's public models, most downloaded first. */
    suspend fun models(words: String, task: String?): List<FoundModel>
    /** Copies one of those into the lab. */
    suspend fun get(repo: String)
    /** A link that downloads the model, good for 30 minutes. */
    suspend fun download(path: String, kind: String): String
    /** Runs a text model on a GPU: one of the day's GPU runs. */
    suspend fun ask(path: String, kind: String, base: String?, prompt: String): LabReply
    /** Puts it on the user's Hugging Face account; [OfferException] "hf" when that isn't connected. */
    suspend fun push(e: LabEntry, repo: String, private: Boolean): LabPushed
}

/** A size as people read it. */
fun readableSize(b: Long): String = when {
    b >= 1_073_741_824 -> "%.1f GB".format(java.util.Locale.US, b / 1_073_741_824.0)
    b >= 1_048_576 -> if (b >= 10 * 1_048_576) "${b / 1_048_576} MB" else "%.1f MB".format(java.util.Locale.US, b / 1_048_576.0)
    b >= 1024 -> "${Math.round(b / 1024.0)} KB"
    else -> "$b B"
}
