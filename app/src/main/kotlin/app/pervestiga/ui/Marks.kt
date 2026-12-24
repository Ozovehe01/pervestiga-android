package app.pervestiga.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.pervestiga.core.EdgeState
import app.pervestiga.core.Pt
import app.pervestiga.core.stud
import kotlin.math.max
import kotlin.math.min

// The small parts everything is made of: how it is cut, how it moves, and the marks that say how something
// went. Straight lines and cut corners, as the hammer has them. Colour is only in what it means.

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

/** How long a press takes to fade. It shows in no time. */
const val FADE_MS = 420

/** 1 the moment `on`, then away over FADE_MS: what a press lights. */
@Composable
fun fading(on: Boolean): Float {
    val v by animateFloatAsState(if (on) 1f else 0f, if (on) snap() else tween(FADE_MS, easing = CubicBezierEasing(0.2f, 0.7f, 0.2f, 1f)), label = "press")
    return v
}

/** A tap that lights what it is on. For the app's own small buttons. */
fun Modifier.pressable(enabled: Boolean = true, role: Role = Role.Button, color: Color? = null, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val lit = fading(pressed)
    val ink = color ?: t.fg
    clickable(interactionSource = source, indication = null, enabled = enabled, role = role, onClick = onClick)
        .drawWithContent { drawContent(); if (lit > 0f) drawRect(ink, alpha = 0.16f * lit) }
}

// ------------------------------------------------------------------ marks

private fun path(d: String) = PathParser().parsePathString(d).toPath()

internal fun List<Pt>.toPath(): Path = Path().also { p -> forEachIndexed { i, q -> if (i == 0) p.moveTo(q.x.toFloat(), q.y.toFloat()) else p.lineTo(q.x.toFloat(), q.y.toFloat()) } }

/** The eight-sided cut around `c`: what elsewhere is a dot or a ring. */
fun studAt(c: Offset, r: Float): Path = stud(r.toDouble()).toPath().apply { close(); translate(c) }

/** Working right now: a stretch of light goes round the stud. The words beside it say what is being done. */
@Composable
fun Busy(color: Color = t.muted, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    val at = if (motionAllowed()) rememberInfiniteTransition(label = "busy").animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "busy") else null
    Canvas(modifier.size(size)) {
        val w = this.size.minDimension * 0.11f
        val ring = studAt(center, this.size.minDimension / 2 - w)
        drawPath(ring, color, alpha = 0.28f, style = Stroke(w))
        val m = PathMeasure().also { it.setPath(ring, false) }
        val from = (at?.value ?: 0f) * m.length
        val to = from + 0.3f * m.length
        val lit = Path()
        m.getSegment(from, min(to, m.length), lit, true)
        if (to > m.length) m.getSegment(0f, to - m.length, lit, true)
        drawPath(lit, color, style = Stroke(w))
    }
}

private val WORKED = path("M2.6 8.6 6.2 12.2 13.6 4.4")
private val FAILED = path("M3.8 3.8 12.2 12.2M12.2 3.8 3.8 12.2")

/** How something ended: it worked, it failed, or nobody has said yet. */
@Composable
fun Ended(worked: Boolean?, modifier: Modifier = Modifier, size: Dp = 14.dp, color: Color = when (worked) { true -> t.ok; false -> t.fail; null -> t.faint }) {
    Canvas(modifier.size(size)) {
        val k = this.size.width / 16
        if (worked == null) drawPath(studAt(center, 5.2f * k), color, style = Stroke(1.8f * k))
        else scale(k, k, Offset.Zero) { drawPath(if (worked) WORKED else FAILED, color, style = Stroke(1.9f, join = StrokeJoin.Miter)) }
    }
}

/** A note as a dot, on the map and in the tree: full (successful), cut through (failed, so it reads without its colour too), hollow (unmarked). */
fun DrawScope.outcomeStud(worked: Boolean?, c: Offset, r: Float, color: Color, ground: Color) {
    if (worked == null) {
        val w = 1.5.dp.toPx()
        drawPath(studAt(c, r - w / 2), ground)
        return drawPath(studAt(c, r - w / 2), color, style = Stroke(w))
    }
    drawPath(studAt(c, r), color)
    if (!worked) drawLine(ground, Offset(c.x + 0.8f * r, c.y - 1.2f * r), Offset(c.x - 0.8f * r, c.y + 1.2f * r), max(1.3.dp.toPx(), 0.3f * r))
}

/**
 * A cell's own edge, in the page's margin from its first line to its last: where one cell ends and the next
 * begins, and how this one's last run went. Still, except while the cell runs. The words beside the output say
 * the same.
 */
fun Modifier.cellEdge(state: EdgeState): Modifier = composed {
    val moves = motionAllowed()
    val running = state == EdgeState.Running
    val flash = remember { Animatable(0f) }
    val was = remember { arrayOf(state) }
    LaunchedEffect(state) {
        val ended = was[0] == EdgeState.Running && (state == EdgeState.Ok || state == EdgeState.Failed)
        was[0] = state
        if (ended && moves) { flash.snapTo(1f); flash.animateTo(0f, tween(900, easing = CubicBezierEasing(0.05f, 0.8f, 0.2f, 1f))) }
    }
    val live = if (running && moves) rememberInfiniteTransition(label = "edge").animateFloat(0f, 1.25f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "edge") else null
    val color = when (state) { EdgeState.Ok -> t.ok; EdgeState.Failed -> t.fail; EdgeState.Running -> t.run; EdgeState.Stale -> t.faint; EdgeState.None -> t.line }
    val bright = t.fg
    drawBehind {
        val x = -11.dp.toPx()
        val w = 3.dp.toPx()
        val dash = if (state == EdgeState.Stale) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) else null
        drawLine(color, Offset(x, 0f), Offset(x, size.height), w, pathEffect = dash)
        live?.let { drawLine(bright, Offset(x, size.height * (it.value - 0.25f).coerceIn(0f, 1f)), Offset(x, size.height * it.value.coerceIn(0f, 1f)), w) }
        if (flash.value > 0f) drawLine(bright, Offset(x, 0f), Offset(x, size.height), w, alpha = flash.value)
    }
}

/** How far something has got. The numbers beside it say it in words. */
@Composable
fun Channel(part: Float, modifier: Modifier = Modifier, color: Color = t.fg) {
    val ground = t.line
    val lit by animateFloatAsState(part.coerceIn(0f, 1f), tween(FADE_MS), label = "channel")
    Canvas(modifier.height(12.dp)) {
        val y = size.height / 2
        drawLine(ground, Offset(0f, y), Offset(size.width, y), 3.dp.toPx())
        if (lit > 0f) drawLine(color, Offset(0f, y), Offset(size.width * lit, y), 3.dp.toPx())
    }
}
