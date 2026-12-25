package app.pervestiga.core

import kotlinx.serialization.Serializable
import java.io.File

// Results that keep up with the note. A cell that has run runs again when its code changed, when a cell it
// imports changed, or when a file of the note that it names did. Nothing runs before the user has run something
// in the note: a folder from someone else is only opened. Nor while a cell is being written, nor in the cloud.

/** What each cell of a note last ran on. Kept by the app, so that what changed while it was closed is seen. */
@Serializable
data class RanOn(val cells: Map<String, RanWith> = emptyMap())

/** [at]: the run this is about. [files]: what it uses of the note, as it was then. [held]: code that is left as it is, not run. */
@Serializable
data class RanWith(val at: String? = null, val files: Map<String, String> = emptyMap(), val held: String? = null)

/** Looks, again and again, for the cells of the note in [dir] whose results are no longer those of what they run on. */
class AutoRun(var dir: File, kept: RanOn?) {
    /** Null until the user has run something here. */
    var kept: RanOn? = kept; private set
    private var before: Set<String> = emptySet()
    /** How often each cell ran since the last change from outside: cells that change each other's files don't go round for ever. */
    private val wave = HashMap<String, Int>()
    private val started = HashMap<String, String>()
    /** The code from other files that a run began with: it may change before the run ends. */
    private val begun = HashMap<String, Map<String, String>>()

    class Step(val run: List<String> = emptyList(), /** Runs of code that has changed since: they are of no use any more. */ val stop: List<String> = emptyList())

    /** The user runs a cell of the note: from now on it is kept up to date. What was there is left as it is. */
    fun asked(cells: List<Cell>, id: String) {
        started -= id
        if (kept == null) { kept = RanOn(); hold(cells) }
        cells.firstOrNull { it.id == id }?.let { begun[id] = imported(files(it.content)) }
    }

    /** The cell's run has ended, and is about to be saved as the one of [at]: what it ran on is noted before anyone sees it, so that a change right after is seen. */
    fun ended(cells: List<Cell>, id: String, at: String?) {
        val k = kept ?: return
        val c = cells.firstOrNull { it.id == id } ?: return
        kept = RanOn(k.cells + (id to (k.cells[id] ?: RanWith()).copy(at = at, files = ranOn(id, files(c.content)))))
    }

    /** What a run that has ended ran on: the files as they are, but for what it imported before that changed. */
    private fun ranOn(id: String, files: Map<String, String>): Map<String, String> {
        val first = begun.remove(id).orEmpty()
        return files.mapValues { (path, v) -> if (' ' in v) v else first[path] ?: v }
    }

    private fun imported(files: Map<String, String>) = files.filter { (path, v) -> path.endsWith(".py") && ' ' !in v }

    /** What the cell's last run ran on: [files] as they are now, if it isn't known yet. */
    private fun known(c: Cell, k: RanOn, files: Map<String, String>): RanWith {
        val was = k.cells[c.id] ?: RanWith(files = files)
        val at = c.lastRun?.ranAt ?: return was
        if (at == was.at) return was
        return was.copy(at = at, files = ranOn(c.id, files))
    }

    /** These cells are left as they are now: what changed them wasn't the user, or runs them itself. */
    fun hold(cells: List<Cell>, only: Set<String>? = null) {
        val k = kept ?: return
        kept = RanOn(cells.associate { c -> c.id to if (only == null || c.id in only) RanWith(c.lastRun?.ranAt, files(c.content), codeHash(c.content)) else (k.cells[c.id] ?: RanWith()) })
    }

    /**
     * One look. [going]: cells that run now; [editing]: cells the user is in the middle of; [written]: cells whose code
     * came from a file, which run though they never did; [here]: whether a cell runs on this device. What changed must be
     * the same at two looks before anything runs: a program may still be writing.
     */
    fun look(cells: List<Cell>, going: Set<String>, editing: Set<String>, written: Set<String>, here: (Cell) -> Boolean): Step {
        val k = kept ?: return Step()
        if (going.isNotEmpty()) {
            before = emptySet()
            val old = cells.filter { c -> c.id in going && c.id !in editing && started[c.id].let { it != null && it != codeHash(c.content) } }.map { it.id }
            started -= old.toSet()
            for (c in cells) if (c.id in going && c.id !in begun) begun[c.id] = imported(files(c.content))
            kept = RanOn(k.cells + cells.filter { it.id !in going && it.lastRun != null && it.lastRun.ranAt != k.cells[it.id]?.at }.associate { it.id to known(it, k, files(it.content)) })
            return Step(stop = old)
        }
        started.clear()
        val now = LinkedHashMap<String, RanWith>()
        val due = LinkedHashMap<String, String>()
        for (c in cells) {
            val hash = codeHash(c.content)
            val files = files(c.content)
            val last = c.lastRun
            val was = known(c, k, files)
            now[c.id] = was
            val code = hash != was.held && if (last != null) hash != last.codeHash else c.id in written
            if (!code && (last == null || files == was.files)) continue
            if (c.content.isBlank() || last?.where == "server" || !here(c)) continue
            if (c.id in editing || (editing.isNotEmpty() && files.keys.any { it.startsWith("$CELLS_DIR/") })) continue
            val times = wave[c.id] ?: 0
            if (times >= TIMES) { now[c.id] = was.copy(files = files, held = hash); continue }
            due[c.id] = "$hash $files"
        }
        kept = RanOn(now)
        if (due.isEmpty()) wave.clear()
        val seen = due.entries.mapTo(HashSet()) { "${it.key} ${it.value}" }
        if (due.isEmpty() || seen != before) { before = seen; return Step() }
        before = emptySet()
        for (c in cells) if (c.id in due) { wave.merge(c.id, 1, Int::plus); started[c.id] = codeHash(c.content); begun[c.id] = imported(files(c.content)) }
        return Step(run = due.keys.toList())
    }

    /** The note's files this code uses, each with what tells whether it changed: those it imports, and those it names. */
    private fun files(code: String): Map<String, String> {
        val out = sortedMapOf<String, String>()
        fun imports(text: String) {
            for (m in topLevelImports(text)) for (path in listOf("$CELLS_DIR/$m.py", "$m.py", "$CELLS_DIR/$m/__init__.py", "$m/__init__.py")) {
                val f = File(dir, path)
                if (path in out || out.size >= MOST || !f.isFile || f.length() > LONG) continue
                val inside = runCatching { f.readText() }.getOrNull() ?: continue
                out[path] = codeHash(inside.replace("\r\n", "\n"))
                imports(inside)
            }
        }
        imports(code)
        val names = QUOTED.findAll(code).map { it.groupValues[1] + it.groupValues[2] } +
            code.lineSequence().map { it.trim() }.filter { it.startsWith("!") || it.startsWith("%") }.flatMap { it.split(' ', '\t', '=', '\'', '"') }
        for (name in names) {
            val path = name.trim().removePrefix("/work/").removePrefix("./").trimEnd('/')
            if (path in out || out.size >= MOST || path.isEmpty() || path.startsWith("/") || path.any { it in ":*?<>|\\" } || path.split('/').any { it == ".." || it.startsWith(".") || it.isEmpty() }) continue
            val f = File(dir, path)
            if (f.isFile) out[path] = "${f.length()} ${f.lastModified()}"
            // A folder it reads: what came and went in it. Those the app writes in are no sign of anything.
            else if (path.substringBefore('/') !in setOf(CELLS_DIR, RESULTS_DIR) && f.isDirectory) out[path] = f.list().orEmpty().sorted().joinToString("/").let(::codeHash)
        }
        return out
    }

    private companion object {
        const val TIMES = 3
        const val MOST = 60
        const val LONG = 1_048_576L
        val QUOTED = Regex("""'([^'\n]{1,240})'|"([^"\n]{1,240})"""")
    }
}
