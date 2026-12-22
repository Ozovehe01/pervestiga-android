package app.pervestiga.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Lightning, as numbers (the web's src/lib/ui/trace.ts and components/ui/conductor.tsx): the way a
// discharge takes between two points, the figure it leaves when it spreads, and the conductor, one line
// that runs through what happened. Pure and seeded: the same seed gives the same shape on both.

/** Numbers that look random and are the same for the same seed (mulberry32). */
fun seeded(seed: Int): () -> Double {
    var a = seed
    return {
        a += 0x6d2b79f5
        var t = a
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        (t xor (t ushr 14)).toUInt().toDouble() / 4294967296.0
    }
}

/** The way a discharge takes between two points: straight only on average, broken at every scale. */
fun broken(from: Pt, to: Pt, random: () -> Double, step: Double = 5.0, wild: Double = 0.16): List<Pt> {
    var way = listOf(from, to)
    var gap = hypot(to.x - from.x, to.y - from.y)
    while (gap > step) {
        val next = ArrayList<Pt>(way.size * 2)
        for (i in way.indices) {
            val p = way[i]
            next += p
            val q = way.getOrNull(i + 1) ?: continue
            val off = (random() - 0.5) * 2 * wild
            next += Pt((p.x + q.x) / 2 - (q.y - p.y) * off, (p.y + q.y) / 2 + (q.x - p.x) * off)
        }
        way = next
        gap /= 2
    }
    return way
}

/** A grown figure: each point comes after the one it grew from (-1 for the first), `flow` is how many tips lie beyond it, `at` how far along its own way it is, 0 to 1. */
class Trace(val x: FloatArray, val y: FloatArray, val parent: IntArray, val flow: FloatArray, val at: FloatArray) { val length get() = x.size }

/**
 * A Lichtenberg figure, grown the way a discharge spreads: charge lies over the ground, the channel grows
 * toward the nearest of it a step at a time, and what it reaches is spent. `holds` is a place's share of
 * the charge; where it is 0 nothing crosses.
 */
fun grow(width: Double, height: Double, root: Pt, charge: Int, reach: Double = Double.POSITIVE_INFINITY, step: Double = 5.0, seed: Int = 1, holds: (Double, Double) -> Double = { _, _ -> 1.0 }): Trace {
    val random = seeded(seed)
    val cx = ArrayList<Double>(charge)
    val cy = ArrayList<Double>(charge)
    var tries = 0
    while (cx.size < charge && tries < charge * 30) {
        val px = random() * width
        val py = random() * height
        if (random() < holds(px, py)) { cx += px; cy += py }
        tries++
    }
    val x = arrayListOf(root.x)
    val y = arrayListOf(root.y)
    val parent = arrayListOf(-1)
    val near = IntArray(cx.size)
    val far = DoubleArray(cx.size) { (cx[it] - root.x) * (cx[it] - root.x) + (cy[it] - root.y) * (cy[it] - root.y) }
    var left = IntArray(cx.size) { it }
    val spent = (step * 1.6) * (step * 1.6)
    var round = 0
    while (left.isNotEmpty() && round < 900) {
        val pull = LinkedHashMap<Int, DoubleArray>()
        for (i in left) {
            val n = near[i]
            val d = sqrt(far[i]).let { if (it == 0.0) 1.0 else it }
            if (d > reach) continue
            val p = pull.getOrPut(n) { DoubleArray(2) }
            // Nearer charge pulls harder, so side branches leave at a sharp angle instead of a smooth curve.
            val w = 1 / d
            p[0] += (cx[i] - x[n]) / d * w
            p[1] += (cy[i] - y[n]) / d * w
        }
        val from = x.size
        for ((n, p) in pull) {
            val turn = (random() - 0.5) * 0.95
            val l = hypot(p[0], p[1])
            if (l < 1e-9) continue
            val ux = p[0] / l
            val uy = p[1] / l
            val nx = x[n] + (ux * cos(turn) - uy * sin(turn)) * step
            val ny = y[n] + (ux * sin(turn) + uy * cos(turn)) * step
            if (holds(nx, ny) <= 0) continue
            x += nx; y += ny; parent += n
        }
        if (from == x.size) break
        left = left.filter { i ->
            for (n in from until x.size) {
                val d = (cx[i] - x[n]) * (cx[i] - x[n]) + (cy[i] - y[n]) * (cy[i] - y[n])
                if (d < far[i]) { far[i] = d; near[i] = n }
            }
            far[i] > spent
        }.toIntArray()
        round++
    }
    val flow = FloatArray(x.size)
    val kids = BooleanArray(x.size)
    for (i in x.size - 1 downTo 1) {
        if (!kids[i]) flow[i] = 1f
        kids[parent[i]] = true
        flow[parent[i]] += flow[i]
    }
    val at = FloatArray(x.size)
    var most = 1f
    for (i in 1 until x.size) { at[i] = at[parent[i]] + 1; most = max(most, at[i]) }
    for (i in 1 until x.size) at[i] /= most
    return Trace(FloatArray(x.size) { x[it].toFloat() }, FloatArray(x.size) { y[it].toFloat() }, parent.toIntArray(), flow, at)
}

// ------------------------------------------------------------------ the conductor

/** How what hangs from the line went: reached (Ok), broke off (Failed), the charge keeps coming (Running), carries nothing any more (Stale), a hairline (None). */
enum class KnotState { Ok, Failed, Running, Stale, None }

/** One thing on the line: where its first line is (from the line's own top left, in dp), and what it hangs from (null: the line itself). */
data class Knot(val id: String, val state: KnotState, val x: Double, val y: Double, val from: String? = null)

/** A knot as drawn: the line down to where it leaves (`run`), its branch, what is left of one that broke off, how much `run` carries, and the whole way from the top to its end. */
class Strand(val id: String, val state: KnotState, val run: List<Pt>, val branch: List<Pt>, val loose: Boolean, val carries: Int, val way: List<Pt>) {
    val end: Pt get() = branch.last()
}

private fun own(i: Int, part: Int) = seeded(i * 7919 + part * 104729 + 13)

/** The line through `knots` (in the order they come down the page), `trunk` dp from the left edge. `first` is where in the whole list the first of them is. */
fun conduct(knots: List<Knot>, trunk: Double, first: Int = 0): List<Strand> {
    val at = knots.withIndex().associate { (i, k) -> k.id to i }
    val from = IntArray(knots.size) { i -> knots[i].from?.let(at::get)?.takeIf { it < i } ?: -1 }
    val carries = IntArray(knots.size) { 1 }
    for (i in knots.indices.reversed()) if (from[i] >= 0) carries[from[i]] += carries[i]
    // What still hangs from each point of the line, going down it.
    val left = HashMap<Int, Int>()
    for (i in knots.indices) left[from[i]] = (left[from[i]] ?: 0) + carries[i]
    val end = HashMap<Int, List<Pt>>() // the way down to the last place something left
    val drawn = ArrayList<Strand>(knots.size)
    knots.forEachIndexed { i, k ->
        val f = from[i]
        val top = if (f < 0) Pt(trunk, 0.0) else drawn[f].end // a child of one that broke off hangs from where it got to
        val last = end[f] ?: if (f < 0) listOf(top) else drawn[f].way
        val p = last.last()
        // Down the line to just above it, then across to it.
        val reach = min(16.0, max(6.0, k.y - p.y - 4))
        val leave = Pt(top.x, max(p.y + 1, k.y - reach))
        val down = broken(p, leave, own(first + i, 1), step = 17.0, wild = min(0.17, 9 / max(20.0, leave.y - p.y)))
        val across = broken(leave, Pt(k.x, k.y), own(first + i, 2), step = 8.0, wild = 0.24)
        val way = last + down.drop(1)
        end[f] = way
        val carried = left.getValue(f)
        left[f] = carried - carries[i]
        // One that failed gives out part of the way, and what was left of it scatters.
        val stops = if (k.state == KnotState.Failed) max(2, (across.size * 0.62).roundToInt()) else across.size
        val branch = across.take(stops)
        drawn += Strand(k.id, k.state, down, branch, loose = k.state == KnotState.Failed, carries = carried, way = way + branch.drop(1))
    }
    return drawn
}

/**
 * The line in a list whose rows are drawn on their own (only those in view): row `i` of `count`, its own
 * stretch of the line down to its branch, and on to its foot when more follow. `state` null is a row the
 * line only passes (a heading). In dp from the row's top left; the same row always looks the same.
 */
class RowStrand(val strand: Strand?, val below: List<Pt>, val carriesBelow: Int)

fun conductRow(i: Int, state: KnotState?, x: Double, y: Double, height: Double, trunk: Double, carries: Int): RowStrand {
    val foot = Pt(trunk, height)
    if (state == null) return RowStrand(null, broken(Pt(trunk, 0.0), foot, own(i, 3), step = 17.0, wild = min(0.17, 9 / max(20.0, height))), carries)
    val s = conduct(listOf(Knot("", state, x, y)), trunk, first = i).single()
    val leave = s.run.last()
    val rest = carries - 1
    val below = if (rest > 0) broken(leave, foot, own(i, 3), step = 17.0, wild = min(0.17, 9 / max(20.0, height - leave.y))) else emptyList()
    return RowStrand(Strand(s.id, s.state, s.run, s.branch, s.loose, carries, s.way), below, rest)
}

/** How thick a stretch of the line is for what hangs from it, in dp. */
fun weightOf(carries: Int): Double = 0.8 + min(1.1, sqrt(carries.toDouble()) * 0.3)

/** A connection on the Research map, on the way a discharge would take: always the same way between the same two notes. */
fun edgeWay(from: Pt, to: Pt, id: String): List<Pt> {
    var seed = 7
    for (c in id) seed = seed * 31 + c.code
    val far = hypot(to.x - from.x, to.y - from.y)
    return broken(from, to, seeded(seed), step = 18.0, wild = min(0.12, 14 / max(far, 40.0)))
}

/** An even eight-sided cut of half-size `s` around (0, 0): how the map and the small marks cut a dot. */
fun stud(s: Double): List<Pt> { val c = abs(s) * 0.42; return listOf(Pt(-c, -s), Pt(c, -s), Pt(s, -c), Pt(s, c), Pt(c, s), Pt(-c, s), Pt(-s, c), Pt(-s, -c)) }

/** Something the lightning leaves clear, in dp. */
class Clear(val left: Double, val top: Double, val right: Double, val bottom: Double)

/** How a strike on a whole screen is spread (the web's groundOf): most of the charge near where it comes down, less further off, none under the words. */
fun groundOf(width: Double, height: Double, root: Pt, boxes: List<Clear>, spread: Double): (Double, Double) -> Double = fun(x: Double, y: Double): Double {
    var clear = Double.POSITIVE_INFINITY
    for (b in boxes) {
        val d = hypot(max(max(b.left - x, 0.0), x - b.right), max(max(b.top - y, 0.0), y - b.bottom))
        if (d <= 0) return 0.0
        clear = min(clear, d)
    }
    val edge = min(min(x + 40, width - x + 40), height - y) / 50
    return max(1e-6, min(1.0, clear / 70) * min(1.0, max(0.0, edge)) * kotlin.math.exp(-hypot(x - root.x, y - root.y) / spread))
}

/** The place along the top nearest to `want` where it can come down with nothing in the way at first. */
fun clearing(width: Double, want: Double, boxes: List<Clear>): Double {
    fun free(x: Double) = boxes.none { it.top < 90 && x > it.left - 12 && x < it.right + 12 }
    var off = 0.0
    while (off < width) {
        for (x in doubleArrayOf(want - off, want + off)) if (x > 4 && x < width - 4 && free(x)) return x
        off += 8
    }
    return want
}

/** The figure a strike leaves on a screen of this size (the web's Strike). `at` is where along the top, 0 to 1. */
fun strikeOn(width: Double, height: Double, at: Double, boxes: List<Clear>, spread: Double, seed: Int): Trace {
    val root = Pt(clearing(width, width * at, boxes), 1.0)
    val far = max(width, height) * spread
    return grow(width, height, root, charge = min(7000, Math.round(min(width * height, far * far * 5) / 150).toInt()), reach = 130.0, step = 4.0, seed = seed, holds = groundOf(width, height, root, boxes, far))
}
