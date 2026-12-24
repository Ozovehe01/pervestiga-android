package app.pervestiga.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

// What a small neural network knows, struck in metal: the front door's picture, as on the website's front page
// (its lib/ui/relief.ts). The network tells two spirals of points apart. Its answer over the plane is the height:
// high where it is sure of one spiral, low where it is sure of the other, and sloped only along the edge between
// them. Its units are ReLUs, so the answer is made of flat pieces, and each is worked out exactly. Where the metal
// is flat it is the page itself.

/** Three layers of units, each unit's incoming weights and then its bias; `last` reads them out. */
class ReliefNet(val width: Int, val layers: List<DoubleArray>, val last: DoubleArray)

/** One kept training step: how far, and how many of the points it never saw it gets right. */
class ReliefStep(val step: Int, val right: Double, val net: ReliefNet)

/** Flat pieces of the slope: corners in `xy` from `start(i)` to `start(i + 1)`, and each piece's slope. */
class Facets(val count: Int, val start: IntArray, val xy: DoubleArray, val gx: DoubleArray, val gy: DoubleArray)

object Relief {
    /** The answer at which the network counts as sure: from there on the metal is flat. */
    const val SURE = 8.0
    /** How high the relief stands, for a coil of radius 1. */
    private const val HEIGHT = 0.03
    /** How far above the coil's middle the edge runs out to the left, for a coil of radius 1. */
    const val EDGE = -0.08

    /** The training run, kept a step at a time: the last one knows best. */
    val run: List<ReliefStep> by lazy { read(Relief::class.java.getResourceAsStream("/relief.bin")!!.use { it.readBytes() }) }

    fun read(data: ByteArray): List<ReliefStep> {
        val v = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val count = v.short.toInt()
        val width = v.short.toInt()
        return List(count) {
            val step = v.short.toInt() and 0xffff
            val right = v.short / 1000.0
            val layers = listOf(2, width, width).map { inputs -> DoubleArray(width * (inputs + 1)) { v.get() / 127.0 } }
            ReliefStep(step, right, ReliefNet(width, layers, DoubleArray(width + 1) { v.float.toDouble() }))
        }
    }

    /** The network `at` a step of the run, between two kept ones too. */
    fun at(at: Double): ReliefNet {
        val k = floor(at).toInt().coerceIn(0, run.lastIndex)
        val a = run[k].net
        val b = run[min(run.lastIndex, k + 1)].net
        val t = at - k
        if (t <= 0 || a === b) return a
        fun mix(p: DoubleArray, q: DoubleArray) = DoubleArray(p.size) { p[it] + (q[it] - p[it]) * t }
        return ReliefNet(a.width, a.layers.mapIndexed { i, l -> mix(l, b.layers[i]) }, mix(a.last, b.last))
    }

    /** The network's answer at one point. */
    fun answer(net: ReliefNet, x: Double, y: Double): Double {
        var from = doubleArrayOf(x, y)
        for (layer in net.layers) {
            val below = from
            val row = below.size + 1
            from = DoubleArray(net.width) { u ->
                var s = layer[u * row + row - 1]
                for (i in below.indices) s += below[i] * layer[u * row + i]
                max(0.0, s)
            }
        }
        var s = net.last[net.width]
        for (i in from.indices) s += from[i] * net.last[i]
        return s
    }

    /** Cuts a convex shape along ax + by + c = 0 into its low and high side (null: nothing there). */
    private fun cut(shape: DoubleArray, a: Double, b: Double, c: Double): Pair<DoubleArray?, DoubleArray?> {
        val n = shape.size
        var low = false
        var high = false
        for (i in 0 until n step 2) {
            val d = a * shape[i] + b * shape[i + 1] + c
            if (d < -1e-9) low = true else if (d > 1e-9) high = true
        }
        if (!low) return null to shape
        if (!high) return shape to null
        val under = DoubleArray(n + 4)
        val over = DoubleArray(n + 4)
        var nu = 0
        var no = 0
        var x = shape[n - 2]
        var y = shape[n - 1]
        var d = a * x + b * y + c
        for (i in 0 until n step 2) {
            val nx = shape[i]
            val ny = shape[i + 1]
            val nd = a * nx + b * ny + c
            if ((d < 0 && nd > 0) || (d > 0 && nd < 0)) {
                val t = d / (d - nd)
                val px = x + t * (nx - x)
                val py = y + t * (ny - y)
                under[nu++] = px; under[nu++] = py
                over[no++] = px; over[no++] = py
            }
            if (nd <= 0) { under[nu++] = nx; under[nu++] = ny }
            if (nd >= 0) { over[no++] = nx; over[no++] = ny }
            x = nx; y = ny; d = nd
        }
        return under.copyOf(nu) to over.copyOf(no)
    }

    private class Doubles(var a: DoubleArray = DoubleArray(4096), var n: Int = 0) {
        fun add(v: Double) { if (n == a.size) a = a.copyOf(2 * n); a[n++] = v }
        fun done() = a.copyOf(n)
    }

    private class Piece(val shape: DoubleArray, val on: IntArray)

    /** Every flat piece of the slope in the box. A layer at a time, each unit's crease cuts the pieces it crosses. */
    fun facets(net: ReliefNet, left: Double, top: Double, right: Double, bottom: Double): Facets {
        val xy = Doubles()
        val gxs = Doubles()
        val gys = Doubles()
        val start = ArrayList<Int>().apply { add(0) }
        val width = net.width

        fun emit(shape: DoubleArray, gx: Double, gy: Double, c: Double) {
            val high = cut(shape, gx, gy, c + SURE).second ?: return
            val slope = cut(high, gx, gy, c - SURE).first ?: return
            if (slope.size < 6) return
            for (v in slope) xy.add(v)
            gxs.add(gx / SURE)
            gys.add(gy / SURE)
            start.add(xy.n)
        }

        // `from`: what the layer below says across this shape, as a·x + b·y + c for each unit; `on`: the units that say anything.
        fun visit(shape: DoubleArray, depth: Int, from: DoubleArray, on: IntArray) {
            if (depth == net.layers.size) {
                var gx = 0.0
                var gy = 0.0
                var c = net.last[width]
                for (i in on) { val w = net.last[i]; gx += w * from[3 * i]; gy += w * from[3 * i + 1]; c += w * from[3 * i + 2] }
                return emit(shape, gx, gy, c)
            }
            val layer = net.layers[depth]
            val row = layer.size / width
            val says = DoubleArray(3 * width)
            for (u in 0 until width) {
                var gx = 0.0
                var gy = 0.0
                var c = layer[u * row + row - 1]
                for (i in on) { val w = layer[u * row + i]; gx += w * from[3 * i]; gy += w * from[3 * i + 1]; c += w * from[3 * i + 2] }
                says[3 * u] = gx; says[3 * u + 1] = gy; says[3 * u + 2] = c
            }
            var pieces = listOf(Piece(shape, IntArray(0)))
            for (u in 0 until width) {
                val next = ArrayList<Piece>(pieces.size + 8)
                for (p in pieces) {
                    val (low, high) = cut(p.shape, says[3 * u], says[3 * u + 1], says[3 * u + 2])
                    if (low != null) next.add(if (high == null) p else Piece(low, p.on))
                    if (high != null) next.add(Piece(high, p.on + u))
                }
                pieces = next
            }
            for (p in pieces) visit(p.shape, depth + 1, says, p.on)
        }

        visit(doubleArrayOf(left, top, right, top, right, bottom, left, bottom), 0, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), intArrayOf(0, 1))
        return Facets(start.size - 1, start.toIntArray(), xy.done(), gxs.done(), gys.done())
    }

    /** A light: its half-way direction to the eye, how tight it shines, how strong it is. */
    private class Light(x: Double, y: Double, z: Double, val tight: Double, val strong: Double) {
        private val l = sqrt(x * x + y * y + z * z)
        private val h = sqrt((x / l).pow(2) + (y / l).pow(2) + (z / l + 1).pow(2))
        val x = x / l / h
        val y = y / l / h
        val z = (z / l + 1) / h
        val flat = this.z.pow(tight)
    }
    /** From above on the left, with a little back from the right and from below. */
    private val lights = listOf(Light(-0.62, -0.66, 0.42, 28.0, 1.0), Light(0.8, 0.55, 0.45, 40.0, 0.24), Light(-0.55, 0.8, 0.45, 30.0, 0.13))

    /** How much light a slope sends to the eye: none where the metal is flat, 1 at most. */
    fun shine(gx: Double, gy: Double): Double {
        val x = -gx * HEIGHT
        val y = -gy * HEIGHT
        val n = sqrt(x * x + y * y + 1)
        return min(1.0, lights.sumOf { l -> l.strong * max(0.0, (max(0.0, (x * l.x + y * l.y + l.z) / n).pow(l.tight) - l.flat) / (1 - l.flat)) })
    }

    private fun linear(hex: String) = DoubleArray(3) { (hex.substring(1 + 2 * it, 3 + 2 * it).toInt(16) / 255.0).pow(2.2) }
    private val iron = linear(BrandColors.IRON)
    private val steel = linear("#d3dce1")
    private val frost = linear(BrandColors.FROST)
    /** The same metal set into a pale page: iron where it turns from the light, nearly the page where it faces it. */
    private val pale = listOf(0.0 to "#2c353b", 0.05 to "#5a676f", 0.16 to "#8b98a0", 0.4 to "#b7c2c8", 0.75 to "#d8dfe3", 1.0 to "#fbfcfd").map { (at, hex) -> at to linear(hex) }

    /** A piece's colour (0xAARRGGBB) from its slope. A slope of nothing is exactly the page's own colour. */
    fun colour(dark: Boolean, gx: Double, gy: Double): Int {
        val steep = hypot(gx, gy) * HEIGHT
        val v = shine(gx, gy)
        fun channel(i: Int): Int {
            val c = if (dark) iron[i] * (1 - min(1.0, steep * 1.6) * 0.45) + v * 0.82 * steel[i] else {
                val k = pale.indices.first { it > 0 && (v <= pale[it].first || it == pale.lastIndex) }
                val (from, a) = pale[k - 1]
                val (to, b) = pale[k]
                val m = min(1.0, steep / 0.16)
                frost[i] * (1 - m) + (a[i] + (b[i] - a[i]) * ((v - from) / (to - from)).coerceIn(0.0, 1.0)) * m
            }
            return (c.coerceIn(0.0, 1.0).pow(1 / 2.2) * 255).roundToInt()
        }
        return (0xff shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
    }
}
