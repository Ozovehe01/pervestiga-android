package app.pervestiga.core

// The experiment tree, pure (the web's lib/notes/attempts.ts): a note and its attempts (derived_from),
// each with the one change it tries and its score against the note it came from.

data class Branch(val note: NoteIndexItem, val depth: Int)

/** The whole family of a note, from its first ancestor down: each note before its own attempts, oldest first. */
fun family(id: String, notes: List<NoteIndexItem>): List<Branch> {
    val byId = notes.associateBy { it.id }
    var root = byId[id] ?: return emptyList()
    val seen = mutableSetOf(root.id)
    while (true) {
        val up = root.derivedFrom?.let { byId[it] } ?: break
        if (!seen.add(up.id)) break
        root = up
    }
    val kids = notes.filter { it.derivedFrom != null }.groupBy { it.derivedFrom }
    val out = mutableListOf<Branch>()
    val done = mutableSetOf<String>()
    fun walk(n: NoteIndexItem, depth: Int) {
        if (!done.add(n.id)) return
        out += Branch(n, depth)
        kids[n.id].orEmpty().sortedWith(compareBy({ it.createdAt }, { it.id })).forEach { walk(it, depth + 1) }
    }
    walk(root, 0)
    return out
}

/** The tree's lines beside one row: at which depths a line goes past it, at which one its own comes from, and whether one starts at it. */
data class TreeLines(val past: Set<Int>, val from: Int?, val starts: Boolean)

/** Every row's lines: each note is joined to the one it came from, further up. */
fun treeLines(rows: List<Branch>): List<TreeLines> {
    val at = rows.withIndex().associate { (i, b) -> b.note.id to i }
    val from = rows.mapIndexed { i, b -> b.note.derivedFrom?.let(at::get)?.takeIf { it < i } }
    return rows.indices.map { i ->
        val past = (i + 1..rows.lastIndex).mapNotNull { j -> from[j]?.takeIf { it < i } }.map { rows[it].depth }.toSet()
        TreeLines(past, from[i]?.let { rows[it].depth }, starts = from.drop(i + 1).any { it == i })
    }
}

private val CHANGE = Regex("""^\*\*Change:\*\*[ \t]*(.*)$""", RegexOption.MULTILINE)

/** The change an attempt says it tries: the note's "**Change:** …" line; "" when it has none. */
fun changeOf(body: String): String = CHANGE.find(body)?.groupValues?.get(1)?.trim().orEmpty()

/** The text of a new attempt: its own change on top, in place of the one copied from the note it came from. */
fun withChange(body: String, change: String): String {
    val rest = Regex("""^\*\*Change:\*\*.*\n*""", RegexOption.MULTILINE).replaceFirst(body, "")
    val said = change.replace(Regex("""\s+"""), " ").trim()
    return if (said.isEmpty()) rest else "**Change:** $said\n" + if (rest.isBlank()) "" else "\n" + rest.trimStart('\n')
}

/** How an attempt's code differs from the code it started from, cell by cell in order: "3 lines changed in cell 2"; "" when it doesn't. */
fun codeChange(from: List<String>, to: List<String>): String {
    var lines = 0
    val cells = mutableListOf<Int>()
    for (i in 0 until maxOf(from.size, to.size)) {
        val a = from.getOrElse(i) { "" }
        val b = to.getOrElse(i) { "" }
        if (a == b) continue
        val ops = lineDiff(a, b)
        val n = maxOf(ops.count { it.kind == DiffKind.Add && (a.isNotEmpty() || it.text.isNotEmpty()) }, ops.count { it.kind == DiffKind.Del && (b.isNotEmpty() || it.text.isNotEmpty()) })
        if (n == 0) continue
        lines += n
        cells += i + 1
    }
    if (cells.isEmpty()) return ""
    val where = if (cells.size > 3) "${cells.size} cells" else "cell${if (cells.size == 1) "" else "s"} ${cells.joinToString(", ")}"
    return "$lines line${if (lines == 1) "" else "s"} changed in $where"
}

/** A run of a family's note, as its score needs it. */
data class AttemptRun(val noteId: String, val ranAt: String, val outcome: String, val logged: Logged)

/** The numbers the family's finished runs logged, which it can be scored by; the one to open on first. */
fun metricsOf(runs: List<AttemptRun>): List<String> {
    val ok = runs.filter { it.outcome == "ok" }.map { it.logged }
    val all = loggedColumns(ok).filter { numericColumn(ok, it) }
    val first = chartDefault(all) ?: return emptyList()
    return listOf(first) + (all - first)
}

/** A note's score: what its newest finished run logged under that name; null when none did. */
fun scoreOf(noteId: String, runs: List<AttemptRun>, metric: String): Double? =
    runs.filter { it.noteId == noteId && it.outcome == "ok" && loggedNumber(it.logged[metric]) != null }.maxByOrNull { it.ranAt }?.let { loggedNumber(it.logged[metric]) }

private val LOWER = Regex("^(loss|err|error|errors|rmse|mse|mae|mape|perplexity|ppl|wer|cer|fid|nll|logloss|brier|latency|seconds|regret)$")
private val HIGHER = Regex("^(acc|accuracy|f1|auc|auroc|auprc|score|r2|precision|recall|sensitivity|specificity|bleu|rouge|dice|iou|map|ndcg|reward|psnr|ssim|correct)$")

/** Whether a score going up is better, by the name's own words; null when the name doesn't say. */
fun higherIsBetter(metric: String): Boolean? {
    val w = metric.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase().split(Regex("[^a-z0-9]+"))
    return if (w.any { LOWER.matches(it) }) false else if (w.any { HIGHER.matches(it) }) true else null
}
