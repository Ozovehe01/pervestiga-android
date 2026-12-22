package app.pervestiga.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

// Files stored on the phone, as the Assistant works on them (the server's PHONE_TOOLS, web
// lib/ai/agent.ts): list, find, read, create and edit, in the folders the user connected and nowhere
// else. A path starts with the connected folder's name ("Thesis/data/results.csv"); Python cells open
// the same files by the same path (phonePathsIn). The original of every file changed is kept on the
// phone, so Undo puts it back. The app side is data/PhoneStore.kt; this is the part that needs no phone.

/** A connected folder: its name (the first part of every path in it), and whether files in it may be changed. */
@Serializable
data class PhoneFolder(val name: String, val canEdit: Boolean)

/** What the app tells the server it can reach (the web's agentRequest.phone). */
@Serializable
data class PhoneAccess(val folders: List<PhoneFolder>)

/** A file or folder on the phone, by its path from the connected folder's name. */
data class PhoneEntry(val path: String, val folder: Boolean, val size: Long = 0, val modified: Long = 0) {
    val name get() = path.substringAfterLast('/')
}

/** A change made to a file: the original kept for it (null when the file was new), and a mark of what was written, so Undo never overwrites a later version. */
@Serializable
data class PhoneChange(val path: String, val original: String? = null, val wrote: String = "") {
    /** It was deleted: there was an original, and nothing was written. */
    val gone get() = original != null && wrote.isEmpty()
}

/** The connected folders, as the app reaches them. Paths are clean ([phonePath]). Each throws with words for the user. */
interface AgentFiles {
    suspend fun folders(): List<PhoneFolder>
    /** What a folder holds, or null when there's no such folder. */
    suspend fun list(path: String): List<PhoneEntry>?
    suspend fun stat(path: String): PhoneEntry?
    /** The file's bytes, at most [max] of them. */
    suspend fun read(path: String, max: Long): ByteArray
    /** Creates the file (and the folders it needs) or replaces its content; the original is kept. */
    suspend fun write(path: String, bytes: ByteArray): PhoneChange
    /** Puts back what [change] replaced (or removes the file it made), unless the file was changed since. */
    suspend fun putBack(change: PhoneChange)
    /** Copies the file into the Data library; its name there and its size. */
    suspend fun copyToData(path: String): Pair<String, Long>
    /** The files the last Python run made or changed on the phone; asking takes them. */
    suspend fun changedByRun(): List<PhoneChange> = emptyList()
}

object PhoneLimits {
    /** The largest file read as text, and the largest one looked into by find_files. */
    const val READ_BYTES = 8L * 1024 * 1024
    const val FIND_BYTES = 1024L * 1024
    /** One part of a file as the agent reads it. */
    const val PAGE_CHARS = 6_500
    const val LINE_CHARS = 1_500
    const val LISTED = 150
    const val FOUND = 40
    /** How much find_files walks: folders opened, files looked into, and time. */
    const val WALK_FOLDERS = 400
    const val WALK_READS = 400
    const val WALK_MS = 20_000L
}

/** The phone tools (the server's PHONE_TOOLS). */
val PHONE_TOOLS = setOf("list_files", "find_files", "read_file", "write_file", "edit_file", "copy_to_data", "connect_folder")

/** A path made clean: no empty parts, no "." and nothing that climbs out; null when it tries to. */
fun phonePath(path: String): String? {
    val parts = path.trim().replace('\\', '/').split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." }
    return if (parts.any { it == ".." || it.any { c -> c.code < 32 } }) null else parts.joinToString("/")
}

/** The connected folder a path is in, by its first part. */
fun folderOf(path: String, folders: List<PhoneFolder>): PhoneFolder? = path.substringBefore('/').let { top -> folders.firstOrNull { it.name == top } }

/**
 * The phone paths a cell's code names: whole strings that start with a connected folder's name. A
 * pattern ("Thesis/ *.csv") or a string with a value in it ("Thesis/{name}.csv") gives the folder it is
 * in. They are put in Python's working folder before the run, so the code opens them as written.
 */
fun phonePathsIn(code: String, folders: List<PhoneFolder>): List<String> {
    if (folders.isEmpty()) return emptyList()
    val names = folders.map { it.name }.toSet()
    return Regex("""(["'])((?:(?!\1)[^\n\\]){1,400})\1""").findAll(code).mapNotNull { m ->
        val parts = (phonePath(m.groupValues[2]) ?: return@mapNotNull null).split('/')
        if (parts[0] !in names) return@mapNotNull null
        parts.takeWhile { p -> p.none { it in "*?[{%" } }.joinToString("/")
    }.filter { it.isNotEmpty() }.distinct().toList()
}

// ------------------------------------------------------------------ text in files

private val WORDS_IN = setOf("docx", "xlsx", "pptx")
private val NOT_TEXT = setOf(
    "pdf", "doc", "xls", "ppt", "zip", "gz", "rar", "7z", "apk", "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "mp3", "m4a", "ogg", "opus", "wav",
    "mp4", "mkv", "webm", "mov", "3gp", "parquet", "npy", "npz", "pkl", "h5", "hdf5", "pt", "pth", "db", "sqlite", "ttf", "otf", "so", "jar", "odt", "ods", "odp", "epub",
)

private fun ext(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

/** A text file's content with how it was written, so an edit keeps its encoding and line ends. */
class TextFile(val text: String, private val charset: java.nio.charset.Charset, private val bom: ByteArray, private val crlf: Boolean) {
    fun encode(changed: String): ByteArray = bom + (if (crlf) changed.replace("\n", "\r\n") else changed).toByteArray(charset)

    companion object {
        /** null when the bytes aren't text. */
        fun of(bytes: ByteArray, cut: Boolean = false): TextFile? {
            fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
            val (charset, bom) = when {
                starts(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
                starts(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
                starts(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
                else -> null to 0
            }
            val body = bytes.copyOfRange(bom, bytes.size)
            if (charset == null || charset == Charsets.UTF_8) if (body.any { it == 0.toByte() }) return null
            var used = charset
            val raw = if (charset != null) String(body, charset) else try {
                used = Charsets.UTF_8
                // Cut at a limit, the last letter may be half there: its loose bytes go.
                val whole = if (cut) body.copyOf(body.size - (0..3).first { n -> body.size - n <= 0 || (body[body.size - n - 1].toInt() and 0x80) == 0 || n == 3 }) else body
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(whole)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                used = Charsets.ISO_8859_1 // older Windows files
                String(body, Charsets.ISO_8859_1)
            }
            val controls = raw.take(4_000).count { it.code < 32 && it !in "\n\r\t\u000c\u001b" }
            if (controls > raw.take(4_000).length / 50) return null
            val crlf = raw.contains("\r\n")
            return TextFile(if (crlf) raw.replace("\r\n", "\n") else raw, used!!, bytes.copyOf(bom), crlf)
        }
    }
}

/** What a file says, as text the agent reads; throws with what to do instead when it holds none. */
fun phoneText(path: String, bytes: ByteArray, cut: Boolean = false): String {
    val e = ext(path)
    val how = when (e) {
        "pdf" -> "It's a PDF: read it in a Python cell or try_code on the device, with pypdf.PdfReader(\"$path\")."
        "doc", "xls", "ppt" -> "It's an old Office format (.$e) this can't read: ask the user to save it as .${e}x."
        "png", "jpg", "jpeg", "gif", "webp", "bmp" -> "It's a picture: open it in a Python cell on the device with PIL.Image.open(\"$path\")."
        else -> "It isn't a text file. Open it in a Python cell on the device by this same path."
    }
    if (e in WORDS_IN) {
        if (cut) throw FriendlyException("It's too large to read here. Open it in a Python cell on the device by this same path.")
        return try { Office.text(e, bytes) } catch (x: Exception) { throw FriendlyException("It couldn't be read: the file is damaged, or locked with a password.") }
    }
    if (e in NOT_TEXT) throw FriendlyException(how)
    return TextFile.of(bytes, cut)?.text ?: throw FriendlyException(how)
}

/** A part of a file as numbered lines, from line [from], and where to go on when there's more. */
fun numberedPage(text: String, from: Int = 1): String {
    val lines = text.trimEnd('\n').split("\n")
    if (text.isBlank()) return "The file is empty."
    val start = from.coerceIn(1, lines.size)
    val out = StringBuilder()
    var n = start
    while (n <= lines.size) {
        val l = lines[n - 1]
        val shown = "$n: " + (if (l.length > PhoneLimits.LINE_CHARS) l.take(PhoneLimits.LINE_CHARS) + "… (the line goes on: ${l.length} characters)" else l) + "\n"
        if (out.isNotEmpty() && out.length + shown.length > PhoneLimits.PAGE_CHARS) break
        out.append(shown); n++
    }
    val left = lines.size - n + 1
    return "Lines $start to ${n - 1} of ${lines.size}:\n" + out.trimEnd('\n') + if (left > 0) "\n($left more line${if (left == 1) "" else "s"}: read on from line $n.)" else ""
}

// ------------------------------------------------------------------ the calls

private fun kb(b: Long) = when {
    b >= 1_048_576 -> "%.1f MB".format(java.util.Locale.US, b / 1_048_576.0)
    b >= 1024 -> "${Math.round(b / 1024.0)} KB"
    else -> "$b B"
}

private fun day(ms: Long) = if (ms <= 0) "" else java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()

private fun lineOf(e: PhoneEntry) = if (e.folder) "- ${e.path}/ (folder)" else "- ${e.path} (${listOf(kb(e.size), day(e.modified)).filter { it.isNotEmpty() }.joinToString(", ")})"

private const val NO_PLACE = "Nothing on the phone is connected there."

/** list_files … connect_folder: what goes back to the agent, and the line the user reads. */
internal suspend fun phoneCall(call: AgentCall, files: AgentFiles?, undo: AgentUndo): Pair<String, AgentAction> {
    if (files == null) return "Files on the phone can't be reached here." to AgentAction("Phone files not reachable", "fail")
    fun fail(result: String, line: String) = result to AgentAction(line, "fail", detail = ActionDetail("text", result))
    if (call.tool == "connect_folder")
        return "The user sees a button to choose a folder. Finish now and say which folder to choose; what's in it can be reached once they have chosen it and answered." to
            AgentAction("Asked for a folder on the phone", "plain", detail = ActionDetail("connect_folder", headCut(call.why.orEmpty().trim(), 300)))
    val folders = files.folders()
    val names = if (folders.isEmpty()) "No folder is connected: call connect_folder." else "Connected folders: ${folders.joinToString(", ") { it.name }}."
    val path = phonePath(call.path.orEmpty()) ?: return fail("That path isn't allowed. $names", "Not a path on the phone")
    val name = path.substringAfterLast('/')

    if (path.isEmpty() && call.tool == "list_files") return (if (folders.isEmpty()) names else "The connected folders:\n" + folders.joinToString("\n") { "- ${it.name}/${if (it.canEdit) "" else " (read only)"}" }) to
        AgentAction("Looked at the phone’s folders", "plain", detail = if (folders.isEmpty()) null else ActionDetail("text", folders.joinToString("\n") { "- ${it.name}" }))
    if (call.tool == "find_files") return findFiles(call.query.orEmpty().trim(), path, folders, files)
    val folder = folderOf(path, folders) ?: return fail("$NO_PLACE $names", "No “${path.substringBefore('/')}” on the phone")

    if (call.tool == "list_files") {
        val all = files.list(path) ?: return fail("There's no folder \"$path\". List the folder above it for the exact names.", "No folder $name")
        val shown = all.sortedWith(compareBy({ !it.folder }, { it.name.lowercase() }))
        val lines = shown.take(PhoneLimits.LISTED).map(::lineOf)
        val more = if (shown.size > lines.size) "\n(${shown.size - lines.size} more: use find_files with words from the name.)" else ""
        return (if (all.isEmpty()) "$path is empty." else "In $path:\n${lines.joinToString("\n")}$more") to
            AgentAction("Looked in $name · ${all.size} item${if (all.size == 1) "" else "s"}", "plain", detail = if (lines.isEmpty()) null else ActionDetail("text", headCut(lines.joinToString("\n"), 6_000)))
    }

    val entry = files.stat(path)
    if (entry?.folder == true) return fail("$path is a folder, not a file.", "$name is a folder")
    if (call.tool == "write_file") {
        if (!folder.canEdit) return fail("${folder.name} is read only. The user can allow changes under Data, Phone files.", "${folder.name} is read only")
        val e = ext(path)
        if (!path.contains('/') || name.startsWith(".") || e.isEmpty()) return fail("Give the file a place inside a connected folder and a name with an extension, such as ${folder.name}/notes.txt.", "Not a file name")
        if (e in NOT_TEXT || (e in WORDS_IN && e != "docx")) return fail("A .$e file can't be written as text: make it in a Python cell on the device that saves to \"$path\" (openpyxl for Excel, matplotlib's savefig for a PDF or a picture).", "Can't write a .$e as text")
        val text = call.text.orEmpty()
        val before = entry?.let { runCatching { phoneText(path, files.read(path, PhoneLimits.READ_BYTES)) }.getOrNull() }
        val bytes = if (e == "docx") Office.document(text) else entry?.let { TextFile.of(files.read(path, PhoneLimits.READ_BYTES))?.encode(text) } ?: text.toByteArray()
        val change = files.write(path, bytes)
        undo.files += change
        return "${if (entry == null) "Created" else "Replaced"} ${change.path} (${kb(bytes.size.toLong())})." to
            AgentAction("${if (entry == null) "Created" else "Rewrote"} $name on the phone", "ok", detail = ActionDetail("diff", headCut(text, 6_000), before = headCut(before.orEmpty(), 6_000)))
    }
    if (entry == null) return fail("There's no file \"$path\". Use list_files or find_files for its exact name.", "No $name there")
    return when (call.tool) {
        "read_file" -> {
            val cut = entry.size > PhoneLimits.READ_BYTES
            val text = phoneText(path, files.read(path, PhoneLimits.READ_BYTES), cut)
            val page = numberedPage(text, call.line ?: 1)
            "$path (${kb(entry.size)}${if (cut) ", only its first ${kb(PhoneLimits.READ_BYTES)} read here" else ""}). $page" to
                AgentAction("Read $name", "plain", detail = ActionDetail("output", headCut(page, 6_000)))
        }
        "copy_to_data" -> {
            val (kept, size) = files.copyToData(path)
            "Copied to the Data library as $kept (${kb(size)}). Any cell opens it by that name: \"$kept\"." to AgentAction("Copied $name to Data · ${kb(size)}", "plain")
        }
        else -> { // edit_file
            if (!folder.canEdit) return fail("${folder.name} is read only. The user can allow changes under Data, Phone files.", "${folder.name} is read only")
            if (entry.size > PhoneLimits.READ_BYTES) return fail("$path is over ${kb(PhoneLimits.READ_BYTES)}: change it in a Python cell on the device.", "$name is too large to edit here")
            val bytes = files.read(path, PhoneLimits.READ_BYTES)
            val before = phoneText(path, bytes)
            val find = call.find.orEmpty().replace("\r\n", "\n")
            val replace = call.replace.orEmpty().replace("\r\n", "\n")
            val times = if (find.isEmpty()) 0 else before.split(find).size - 1
            if (times != 1) return fail(if (times == 0) "That text isn't in $path. Read it and copy the text exactly, without the line numbers." else "That text is in $path $times times: give a longer piece that appears once.", "Couldn’t find that text in $name")
            val e = ext(path)
            if (e == "xlsx" || e == "pptx") return fail("Change it in a Python cell on the device${if (e == "xlsx") ": openpyxl.load_workbook(\"$path\"), change the cells, then save to the same path" else ""}.", "Can't edit a .$e as text")
            val changed = if (e == "docx") Office.replace(bytes, find, replace) ?: return fail("In a Word document the text must be within one paragraph, without line breaks or tabs. Give a shorter piece.", "Couldn’t change $name")
                else TextFile.of(bytes)!!.encode(before.replaceFirst(find, replace))
            undo.files += files.write(path, changed)
            "Changed $path." to AgentAction("Changed $name on the phone", "ok", detail = ActionDetail("diff", headCut(replace, 6_000), before = headCut(find, 6_000)))
        }
    }
}

/** Files whose name or text has every word asked for, names first; walks the folders within [PhoneLimits]. */
private suspend fun findFiles(query: String, path: String, folders: List<PhoneFolder>, files: AgentFiles): Pair<String, AgentAction> {
    if (folders.isEmpty()) return "No folder is connected: call connect_folder." to AgentAction("No folder is connected", "plain")
    val words = query.lowercase().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return "Give words to look for." to AgentAction("Nothing to look for", "plain")
    val until = System.currentTimeMillis() + PhoneLimits.WALK_MS
    val queue = ArrayDeque(if (path.isEmpty()) folders.map { it.name } else listOf(path))
    val named = mutableListOf<PhoneEntry>()
    val rest = mutableListOf<PhoneEntry>()
    var opened = 0
    while (queue.isNotEmpty() && opened < PhoneLimits.WALK_FOLDERS && System.currentTimeMillis() < until) {
        currentCoroutineContext().ensureActive()
        opened++
        for (e in files.list(queue.removeFirst()).orEmpty()) {
            if (e.folder) { if (!e.name.startsWith(".")) queue += e.path }
            if (words.all { it in e.path.lowercase() }) named += e else if (!e.folder) rest += e
        }
    }
    val inside = mutableListOf<String>()
    var looked = 0
    for (e in rest.filter { it.size in 1..PhoneLimits.FIND_BYTES && ext(it.path) !in NOT_TEXT }.sortedByDescending { it.modified }) {
        if (named.size + inside.size >= PhoneLimits.FOUND || looked >= PhoneLimits.WALK_READS || System.currentTimeMillis() >= until) break
        currentCoroutineContext().ensureActive()
        looked++
        val text = runCatching { phoneText(e.path, files.read(e.path, PhoneLimits.FIND_BYTES)) }.getOrNull() ?: continue
        val low = text.lowercase()
        if (!words.all { it in low }) continue
        val at = text.split("\n").indexOfFirst { l -> l.lowercase().let { x -> words.any { it in x } } }
        inside += lineOf(e) + if (at >= 0) " · line ${at + 1}: ${headCut(text.split("\n")[at].trim(), 160)}" else ""
    }
    val lines = named.take(PhoneLimits.FOUND).map(::lineOf) + inside
    val partly = queue.isNotEmpty() || looked >= PhoneLimits.WALK_READS || System.currentTimeMillis() >= until
    val note = if (partly) "\n(Not everything was looked through: there is a lot here. Look in one folder at a time.)" else ""
    return (if (lines.isEmpty()) "No files with \"$query\" in their name or text.$note" else "Files with \"$query\":\n${lines.joinToString("\n")}$note") to
        AgentAction("Looked for “${headCut(query, 60)}” · ${lines.size} file${if (lines.size == 1) "" else "s"}", "plain", detail = if (lines.isEmpty()) null else ActionDetail("text", headCut(lines.joinToString("\n"), 6_000)))
}
