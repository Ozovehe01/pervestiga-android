package app.pervestiga.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.pervestiga.core.Knot
import app.pervestiga.core.KnotState
import app.pervestiga.core.Pt
import app.pervestiga.core.Strand
import app.pervestiga.core.Trace
import app.pervestiga.core.broken
import app.pervestiga.core.conduct
import app.pervestiga.core.grow
import app.pervestiga.core.seeded
import app.pervestiga.core.weightOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// The small parts of the storm, and how everything moves (the web's ui/charge.tsx, conductor.tsx,
// press.tsx and globals.css "charge"). Lightning is never a picture here: an arc means it is working right
// now, a channel is lit as far as it has got, a mark says how something ended, and the conductor is one
// line through what happened. Everything answers at once and then dies away.

// ------------------------------------------------------------------ shape

/** Corners are cut, not rounded, as the hammer's head is. The sizes are the web's --cut-*. */
val CutSm = CutCornerShape(3.dp)
val CutMd = CutCornerShape(5.dp)
val CutLg = CutCornerShape(7.dp)
val CutXl = CutCornerShape(10.dp)
val Cut2xl = CutCornerShape(12.dp)
val Cut3xl = CutCornerShape(16.dp)
/** A sheet from the bottom of the screen. */
val CutSheet = CutCornerShape(topStart = CornerSize(16.dp), topEnd = CornerSize(16.dp), bottomEnd = CornerSize(0.dp), bottomStart = CornerSize(0.dp))
/** What elsewhere is a circle or a pill: an even eight-sided stud. */
val Stud = CutCornerShape(29)

// ------------------------------------------------------------------ motion

/** How long anything takes to die away. It appears in no time. */
const val DECAY_MS = 420
val Decay = CubicBezierEasing(0.2f, 0.7f, 0.2f, 1f)

/** 1 the moment `on`, then away over DECAY_MS: what a press or a choice lights. */
@Composable
fun charged(on: Boolean): Float {
    val v by animateFloatAsState(if (on) 1f else 0f, if (on) snap() else tween(DECAY_MS, easing = Decay), label = "charge")
    return v
}

// ------------------------------------------------------------------ arc, mark, struck, channel

private fun path(d: String) = PathParser().parsePathString(d).toPath()

/** The same gap, crossed three different ways: no two sparks take the same path. */
private val ARCS = listOf("M9.6 1 5.4 6.6l4.2 1.2L6.2 15", "M7 1l3.4 4.2-4 3 3.6 2.4L8 15", "M8.4 1 6 4.6 10.4 7 5.8 10.6 9.4 15").map(::path)

/** Brightest at once, then dying until the next one crosses. `x` is where in the 1.5 s it is, 0 to 1. */
private fun arcLight(x: Float): Float = when {
    x < 0.12f -> 1f - 0.45f * (x / 0.12f)
    x < 0.33f -> 0.55f - 0.43f * ((x - 0.12f) / 0.21f)
    else -> 0f
}

/** Working right now: a spark that keeps crossing a gap. The words beside it say what is being done. */
@Composable
fun Arc(color: Color = t.muted, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    val at = if (motionAllowed()) rememberInfiniteTransition(label = "arc").animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "arc") else null
    Canvas(modifier.size(size)) {
        val k = this.size.width / 16
        scale(k, k, Offset.Zero) {
            ARCS.forEachIndexed { i, p ->
                val light = if (at == null) (if (i == 0) 1f else 0f) else arcLight((at.value - i / 3f + 1f) % 1f)
                if (light > 0f) drawPath(p, color, alpha = light, style = Stroke(1.7f, join = StrokeJoin.Bevel))
            }
        }
    }
}

private val WORKED = path("M9.6 1 5.2 7.6h5.4L7 14.4M2.6 14.6h10.8")
private val BROKE = path("M9.6 1 6.4 5.8M4.4 8.2h3.2M9.8 10.2 8.2 12.8")
private val UNSAID = path("M8 3.6 12.4 8 8 12.4 3.6 8Z")

/** How something ended: it reached the ground, it broke off on the way, or nobody has said yet. */
@Composable
fun Ended(worked: Boolean?, modifier: Modifier = Modifier, size: Dp = 14.dp, color: Color = when (worked) { true -> t.ok; false -> t.fail; null -> t.faint }) {
    Canvas(modifier.size(size)) {
        val k = this.size.width / 16
        scale(k, k, Offset.Zero) { drawPath(when (worked) { true -> WORKED; false -> BROKE; null -> UNSAID }, color, style = Stroke(1.8f, join = StrokeJoin.Bevel)) }
    }
}

/**
 * A cell's own edge, in the page's margin from its first line to its last: where one cell ends and the next
 * begins, and how this one's last run went (the web's cell-edge.tsx). Straight and still; while the cell runs
 * the charge goes down it, and as it ends it is struck once. The words beside the output say the same.
 */
fun Modifier.cellEdge(state: KnotState): Modifier = composed {
    val moves = motionAllowed()
    val running = state == KnotState.Running
    val flash = remember { Animatable(0f) }
    val was = remember { arrayOf(state) }
    LaunchedEffect(state) {
        val ended = was[0] == KnotState.Running && (state == KnotState.Ok || state == KnotState.Failed)
        was[0] = state
        if (ended && moves) { flash.snapTo(1f); flash.animateTo(0f, tween(1500, easing = CubicBezierEasing(0.05f, 0.8f, 0.2f, 1f))) }
    }
    val live = if (running && moves) rememberInfiniteTransition(label = "edge").animateFloat(0f, 1.2f, infiniteRepeatable(tween(1400, easing = androidx.compose.animation.core.LinearEasing), RepeatMode.Restart), label = "edge") else null
    val color = when (state) { KnotState.Ok -> t.ok; KnotState.Failed -> t.fail; KnotState.Running -> t.run; KnotState.Stale -> t.faint; KnotState.None -> t.line }
    val bright = t.fg
    val way = remember { arrayOfNulls<Any>(2) }
    drawBehind {
        val x = -11.dp.toPx()
        if (running) {
            if (way[0] != size.height) {
                way[0] = size.height
                way[1] = broken(Pt(-11.0, 0.0), Pt(-11.0, (size.height / density).toDouble()), seeded(29), step = 8.0, wild = min(0.12, 14 / max(40.0, (size.height / density).toDouble()))).toPath(density)
            }
            val p = way[1] as Path
            wire(p, color, 2.0)
            live?.let { wire(p.upTo(it.value, it.value - 0.2f), bright, 2.6) }
        } else {
            val dash = if (state == KnotState.Stale) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) else null
            drawLine(color, Offset(x, 0f), Offset(x, size.height), 3.dp.toPx(), pathEffect = dash)
            if (flash.value > 0f) drawLine(bright, Offset(x, 0f), Offset(x, size.height), (3 + 5 * flash.value).dp.toPx(), alpha = flash.value)
        }
    }
}

/** How far something has got: a channel, lit as far as it has reached. The numbers beside it say it in words. */
@Composable
fun Channel(part: Float, modifier: Modifier = Modifier, color: Color = t.fg) {
    val dark = t.line
    val lit by animateFloatAsState(part.coerceIn(0f, 1f), tween(DECAY_MS, easing = Decay), label = "channel")
    Canvas(modifier.height(12.dp)) {
        val way = remembered(size.width, density) { w, d ->
            broken(Pt(0.0, 6.0), Pt((w / d).toDouble(), 6.0), seeded(41), step = 7.0, wild = 0.035).map { Pt(it.x, it.y.coerceIn(1.5, 10.5)) }.toPath(d)
        }
        val s = Stroke(1.8.dp.toPx(), join = StrokeJoin.Bevel)
        drawPath(way, dark, style = s)
        if (lit > 0f) clipRect(right = size.width * lit) { drawPath(way, color, style = s) }
    }
}

/** One value kept for the last width it was made for (a Canvas has no `remember`). */
private object Kept { val map = object : LinkedHashMap<Pair<Float, Float>, Path>(8, 0.75f, true) { override fun removeEldestEntry(e: Map.Entry<Pair<Float, Float>, Path>?) = size > 12 } }
private fun remembered(w: Float, d: Float, make: (Float, Float) -> Path): Path = Kept.map.getOrPut(w to d) { make(w, d) }

// ------------------------------------------------------------------ paths

internal fun List<Pt>.toPath(k: Float): Path = Path().also { p -> forEachIndexed { i, q -> if (i == 0) p.moveTo((q.x * k).toFloat(), (q.y * k).toFloat()) else p.lineTo((q.x * k).toFloat(), (q.y * k).toFloat()) } }

/** The part of a path from its start (or `from`) as far as `to`, 0 to 1. A path of one line only. */
private fun Path.upTo(to: Float, from: Float = 0f): Path {
    if (to >= 1f && from <= 0f) return this
    val m = PathMeasure().also { it.setPath(this, false) }
    return Path().also { m.getSegment(max(0f, from) * m.length, min(1f, to) * m.length, it, true) }
}

// ------------------------------------------------------------------ the conductor

/** A strand as paths in pixels, made once. */
private class Drawn(val s: Strand, k: Float) {
    val run = s.run.toPath(k)
    val branch = s.branch.toPath(k)
    val way = s.way.toPath(k)
    val loose = if (s.loose) Path().apply {
        val (x, y) = (s.end.x * k).toFloat() to (s.end.y * k).toFloat()
        moveTo(x, y); relativeLineTo(4 * k, -3.4f * k); moveTo(x, y); relativeLineTo(2.2f * k, 4.6f * k)
    } else null
}

private class Ink(val line: Color, val fg: Color, val ok: Color, val fail: Color, val run: Color, val faint: Color) {
    fun of(s: KnotState) = when (s) { KnotState.Ok -> fg; KnotState.Failed -> fail; KnotState.Running -> run; KnotState.Stale, KnotState.None -> faint }
}

@Composable private fun ink() = Ink(t.muted, t.fg, t.ok, t.fail, t.run, t.faint)

private fun DrawScope.wire(p: Path, c: Color, w: Double, alpha: Float = 1f, dash: Boolean = false) =
    drawPath(p, c, alpha = alpha, style = Stroke((w * density).toFloat(), miter = 8f, join = StrokeJoin.Miter, pathEffect = if (dash) PathEffect.dashPathEffect(floatArrayOf(4 * density, 4 * density)) else null))

private fun DrawScope.strand(d: Drawn, ink: Ink, live: Float?) {
    val c = ink.of(d.s.state)
    val quiet = d.s.state == KnotState.None || d.s.state == KnotState.Stale
    wire(d.branch, c, if (quiet) 1.0 else 1.9, dash = d.s.state == KnotState.Stale)
    d.loose?.let { wire(it, c, 1.1) }
    if (d.s.state == KnotState.Running) {
        if (live == null) wire(d.way, c, 2.6)
        else wire(d.way.upTo(live, live - 0.16f), c, 2.6)
    }
}

/** Everything on one line, and where each thing on it is. */
@Stable
class Wire internal constructor() {
    internal class Place(val state: KnotState, val from: String?, val x: Float, val y: Float)
    internal val places = mutableStateMapOf<String, Place>()
    internal var at: LayoutCoordinates? = null
    /** Finds each knot's place again (what holds them all may be placed after them). */
    internal val finds = HashMap<String, () -> Unit>()
    internal var hot by mutableStateOf<String?>(null)
    internal var last by mutableStateOf<String?>(null)
    /** The one that has just ended, and how many have. */
    internal var struck by mutableStateOf<String?>(null)
    internal var strikes by mutableIntStateOf(0)
    private var made = 0
    internal fun name() = "knot-${made++}"
}

private val LocalWire = staticCompositionLocalOf<Wire?> { null }

/**
 * One line that runs through what happened. Everything inside marked `knot` is joined to it, and how its
 * branch ends says how that went (KnotState). It is drawn from where things really are; `indent` is the room
 * it gets at the left, `trunk` where in it the line runs.
 */
@Composable
fun Conductor(modifier: Modifier = Modifier, indent: Dp = 36.dp, trunk: Dp = 9.dp, content: @Composable () -> Unit) {
    val wire = remember { Wire() }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val drawn by remember(density, trunk) {
        derivedStateOf {
            val knots = wire.places.entries.sortedBy { it.value.y }.map { (id, p) -> Knot(id, p.state, (p.x / density - 9).toDouble(), (p.y / density).toDouble(), p.from) }
            conduct(knots, trunk.value.toDouble()).map { Drawn(it, density) }
        }
    }
    val moves = motionAllowed()
    val running = moves && wire.places.values.any { it.state == KnotState.Running }
    val live = if (running) rememberInfiniteTransition(label = "live").animateFloat(0f, 1.16f, infiniteRepeatable(tween(1300, easing = CubicBezierEasing(0.55f, 0f, 0.9f, 0.7f)), RepeatMode.Restart), label = "live") else null
    val come = remember { Animatable(0f) }
    val away = remember { Animatable(0f) }
    LaunchedEffect(wire.hot) {
        if (wire.hot != null) { away.snapTo(0f); come.snapTo(if (moves) 0f else 1f); come.animateTo(1f, tween(170, easing = CubicBezierEasing(0.5f, 0f, 0.9f, 0.6f))) }
        else if (wire.last != null && moves) { away.snapTo(0.85f); away.animateTo(0f, tween(520, easing = CubicBezierEasing(0.1f, 0.7f, 0.2f, 1f))) }
    }
    val flash = remember { Animatable(0f) }
    LaunchedEffect(wire.strikes) { if (wire.strikes > 0 && moves) { flash.snapTo(1f); flash.animateTo(0f, tween(1500, easing = CubicBezierEasing(0.05f, 0.8f, 0.2f, 1f))) } }
    val ink = ink()
    androidx.compose.runtime.CompositionLocalProvider(LocalWire provides wire) {
        Box(
            modifier.onGloballyPositioned { wire.at = it; wire.finds.values.forEach { find -> find() } }.drawBehind {
                val all = drawn
                for (d in all) wire(d.run, ink.line, weightOf(d.s.carries))
                if (away.value > 0f) all.firstOrNull { it.s.id == wire.last }?.let { wire(it.way, ink.fg, 2.2, alpha = away.value) }
                if (wire.hot != null) all.firstOrNull { it.s.id == wire.hot }?.let { wire(it.way.upTo(come.value), ink.fg, 2.2) }
                for (d in all) strand(d, ink, live?.value)
                if (flash.value > 0f) all.firstOrNull { it.s.id == wire.struck }?.let { wire(it.way, ink.of(it.s.state), 2.0 + 4 * flash.value, alpha = flash.value) }
            }.padding(start = indent),
        ) { content() }
    }
}

/**
 * On the conductor around it, at the middle of this element's first line (`line` tall, after `top`).
 * `id` and `from` make a tree of it: a knot then hangs from another.
 */
fun Modifier.knot(state: KnotState, id: String? = null, from: String? = null, line: Dp = 24.dp, top: Dp = 0.dp): Modifier = composed {
    val wire = LocalWire.current ?: return@composed this
    val name = id ?: remember { wire.name() }
    val was = remember { arrayOf(state) }
    SideEffect {
        if (was[0] == KnotState.Running && (state == KnotState.Ok || state == KnotState.Failed)) { wire.struck = name; wire.strikes++ }
        was[0] = state
        wire.places[name]?.let { if (it.state != state || it.from != from) wire.places[name] = Wire.Place(state, from, it.x, it.y) }
    }
    DisposableEffect(name) { onDispose { wire.places.remove(name); wire.finds.remove(name); if (wire.hot == name) wire.hot = null } }
    val half = with(androidx.compose.ui.platform.LocalDensity.current) { top.toPx() + line.toPx() / 2 }
    val now by rememberUpdatedState(state)
    val parent by rememberUpdatedState(from)
    onGloballyPositioned { c ->
        val find = find@{
            val root = wire.at?.takeIf { it.isAttached && c.isAttached } ?: return@find
            val p = root.localPositionOf(c, Offset.Zero)
            val y = p.y + min(half, c.size.height.toFloat())
            val old = wire.places[name]
            if (old == null || kotlin.math.abs(old.x - p.x) > 0.5f || kotlin.math.abs(old.y - y) > 0.5f) wire.places[name] = Wire.Place(now, parent, p.x, y)
        }
        wire.finds[name] = find
        find()
    }
}

/** While a finger is on this, the charge runs down the conductor to `id`. */
fun Modifier.sendsCharge(id: String): Modifier = composed {
    val wire = LocalWire.current ?: return@composed this
    touching { on -> if (on) wire.hot = id else if (wire.hot == id) { wire.last = id; wire.hot = null } }
}

private fun Modifier.touching(tell: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            when {
                e.type == PointerEventType.Press -> tell(true)
                e.type == PointerEventType.Release || e.changes.any { !it.pressed } -> tell(false)
                // The list is being scrolled: this row isn't what is meant.
                e.type == PointerEventType.Move && e.changes.any { hypot(it.position.x - it.previousPosition.x, it.position.y - it.previousPosition.y) > 6 } -> tell(false)
            }
        }
    }
}

// ------------------------------------------------------------------ a press

/** A press goes through a button: from where it was touched, a discharge spreads over its face and fades. */
fun Modifier.discharges(source: InteractionSource, color: Color): Modifier = composed {
    if (!motionAllowed()) return@composed this
    var figure by remember { mutableStateOf<Trace?>(null) }
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val light = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    LaunchedEffect(source) {
        source.interactions.collect { e ->
            if (e !is PressInteraction.Press || size.width <= 0) return@collect
            val at = e.pressPosition
            scope.launch {
                figure = withContext(Dispatchers.Default) { pressed((size.width / density).toDouble(), (size.height / density).toDouble(), Pt((at.x / density).toDouble(), (at.y / density).toDouble())) }
                light.snapTo(0.9f)
                light.animateTo(0f, tween(460, easing = CubicBezierEasing(0f, 0.55f, 0.45f, 1f)))
                figure = null
            }
        }
    }
    clipToBounds().onSizeChanged { size = it }.drawWithContent {
        drawContent()
        val f = figure ?: return@drawWithContent
        if (light.value <= 0f) return@drawWithContent
        val top = f.flow.drop(1).maxOrNull() ?: 1f
        for (i in 1 until f.length) {
            val p = f.parent[i]
            val q = sqrt(f.flow[i] / top)
            drawLine(color, Offset(f.x[p] * density, f.y[p] * density), Offset(f.x[i] * density, f.y[i] * density), (0.5f + 1.9f * q) * density, StrokeCap.Square, alpha = (0.25f + 0.75f * q) * light.value)
        }
    }
}

private fun pressed(width: Double, height: Double, at: Pt): Trace {
    val far = min(width, 190.0)
    return grow(width, height, at, charge = min(420, (far * height / 26).roundToInt()), reach = 40.0, step = 2.5, seed = (at.x * 31 + at.y * 7).roundToInt() + 1) { x, y -> max(0.0, 1 - hypot(x - at.x, (y - at.y) * 1.6) / far) }
}

/** A tap that sends a discharge through what it is on. For the app's own small buttons. */
fun Modifier.chargeClick(enabled: Boolean = true, role: Role = Role.Button, color: Color? = null, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    clickable(interactionSource = source, indication = null, enabled = enabled, role = role, onClick = onClick).discharges(source, color ?: t.fg)
}
