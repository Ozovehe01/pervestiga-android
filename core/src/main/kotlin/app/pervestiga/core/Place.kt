package app.pervestiga.core

// Where a cell runs, in plain words (the web's lib/run/place.ts): automatic, the server, a card of the
// server's, or the user's own Hugging Face account (which they pay for); and the longest it may take. Kept in the cell itself, as the comment lines the server reads
// plus `# where: server`, which the apps read before they run it.

enum class PlaceKind { Auto, Server, Gpu, Own }

/** [gpu]: the card, for Gpu; for Own, the card or null for none. [minutes]: the longest it may run; null when the cell doesn't say (an hour). */
data class Place(val kind: PlaceKind = PlaceKind.Auto, val gpu: String? = null, val minutes: Int? = null)

class PlaceGpu(val id: String, val label: String, val use: String)

/** The cards a person picks from, smallest first: what each is for, in plain words. */
val PLACE_GPUS = listOf(
    PlaceGpu("T4", "T4 · 16 GB", "Most training and pretrained models"),
    PlaceGpu("A10G", "A10G · 24 GB", "Bigger models, about twice as fast"),
    PlaceGpu("A100", "A100 · 40 GB", "Large models"),
    PlaceGpu("H100", "H100 · 80 GB", "The largest models, and the fastest"),
)

/** What a person picks from on their own Hugging Face account ("none": no GPU). */
val OWN_GPUS = listOf(
    PlaceGpu("none", "No GPU", "Data work and scikit-learn, for a few cents an hour"),
    PlaceGpu("T4", "T4 · 16 GB", "Most training and pretrained models"),
    PlaceGpu("A10G", "A10G · 24 GB", "Bigger models, about twice as fast"),
    PlaceGpu("L40S", "L40S · 48 GB", "Large models"),
    PlaceGpu("A100", "A100 · 80 GB", "The largest models, and the fastest"),
)

/** The time limits offered, in minutes. */
val PLACE_MINUTES = listOf(60, 180, 360, 720)

private fun token(language: String) = languageConfig(language).comment ?: "#"
private fun placeLine(language: String) =
    Regex("^[ \\t]*${Regex.escape(token(language))}[ \\t]*(where|gpu|timeout)[ \\t]*:[ \\t]*(.*)$", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

private val TIME = Regex("""^(\d+(?:\.\d+)?)\s*(s|sec|m|min|h|hr|hours?)?$""", RegexOption.IGNORE_CASE)

/** The time a `# timeout:` value stands for, in minutes; null when it can't be read. */
private fun minutesOf(value: String): Int? {
    val m = TIME.find(value.trim()) ?: return null
    val unit = m.groupValues[2].lowercase()
    val each = if (unit.startsWith("h")) 3600 else if (unit.startsWith("m")) 60 else 1
    return kotlin.math.ceil(m.groupValues[1].toDouble() * each / 60).toInt()
}

/** The place a cell's own lines ask for. */
fun readPlace(language: String, code: String): Place {
    var out = Place()
    for (m in placeLine(language).findAll(code)) {
        val v = m.groupValues[2].trim()
        when (m.groupValues[1].lowercase()) {
            "timeout" -> out = out.copy(minutes = minutesOf(v))
            "where" -> if (v.equals("huggingface", ignoreCase = true) && language == "python") out = out.copy(kind = PlaceKind.Own)
                else if (v.equals("server", ignoreCase = true) && out.kind == PlaceKind.Auto) out = out.copy(kind = PlaceKind.Server)
            else -> if (language == "python" && v.isNotEmpty() && v.lowercase() !in setOf("none", "cpu", "off", "no", "auto"))
                out = out.copy(kind = if (out.kind == PlaceKind.Own) PlaceKind.Own else PlaceKind.Gpu, gpu = PLACE_GPUS.firstOrNull { it.id.equals(v, ignoreCase = true) }?.id ?: v)
        }
    }
    return out
}

/** The cell's code with its place written at the top, in place of what it said before. The rest is untouched. */
fun writePlace(language: String, code: String, place: Place): String {
    val c = token(language)
    val line = placeLine(language)
    val rest = code.split("\n").filterNot { line.containsMatchIn(it) }
    val top = buildList {
        if (place.kind == PlaceKind.Gpu) add("$c gpu: ${place.gpu ?: PLACE_GPUS[0].id}")
        if (place.kind == PlaceKind.Server) {
            add("$c where: server")
            if (language == "python") add("$c gpu: none")
        }
        if (place.kind == PlaceKind.Own) { add("$c where: huggingface"); add("$c gpu: ${place.gpu ?: "none"}") }
        place.minutes?.let { add("$c timeout: " + if (it % 60 != 0) "${it}m" else "${it / 60}h") }
    }
    val at = if (rest.firstOrNull().orEmpty().let { it.startsWith("#!") || it.startsWith("<?") }) 1 else 0 // a first line that must stay first
    return (rest.take(at) + top + rest.drop(at)).joinToString("\n")
}

/** What the cell's header says of a place someone chose: "T4 GPU", "Server", "Your Hugging Face · T4"; "" when it's automatic. */
fun placeLabel(p: Place): String = when (p.kind) { PlaceKind.Gpu -> "${p.gpu} GPU"; PlaceKind.Server -> "Server"; PlaceKind.Own -> "Your Hugging Face" + (p.gpu?.let { " · $it" } ?: ""); PlaceKind.Auto -> "" }

/** What a server run would get and cost, in the web's words (/api/runs/plan). [offer]: "hf-jobs", when the user must first allow runs on their own account. */
@kotlinx.serialization.Serializable
data class RunPlan(val machine: String, val why: String = "", val time: String = "", val cost: String = "", val ok: Boolean = true, val offer: String? = null)
