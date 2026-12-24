package app.pervestiga.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.pervestiga.core.chart.Camera
import app.pervestiga.core.chart.Chart
import app.pervestiga.core.chart.ChartTheme
import app.pervestiga.core.chart.Hover
import app.pervestiga.core.chart.Op
import app.pervestiga.core.chart.Scene
import app.pervestiga.core.chart.Viewport
import app.pervestiga.core.chart.describe
import app.pervestiga.core.chart.fullRange
import app.pervestiga.core.chart.hitTest
import app.pervestiga.core.chart.layout
import app.pervestiga.core.chart.legendAt
import app.pervestiga.core.chart.pan
import app.pervestiga.core.chart.rotate
import app.pervestiga.core.chart.zoom
import app.pervestiga.core.chart.zoom3d
import kotlin.math.max

// Native interactive charts (no WebView): the core Scene drawn on a canvas, on
// screen and for PNG / JPG / WebP downloads alike. Pinch to zoom and drag to pan the axes,
// tap or long-press a point for its values, tap a legend note to hide / show its series,
// double-tap to reset.

/** Draws scene ops on any canvas: the screen's, or an image's for a download. */
fun drawOps(canvas: Canvas, ops: List<Op>) {
    fun fill(color: Int) = Paint().apply { this.color = Color(color) }
    fun line(color: Int, width: Float) = Paint().apply { style = PaintingStyle.Stroke; this.color = Color(color); strokeWidth = width }
    var clipped = false
    for (op in ops) {
        when (op) {
            is Op.Clip -> { canvas.save(); canvas.clipRect(op.l, op.t, op.r, op.b); clipped = true }
            Op.Unclip -> if (clipped) { canvas.restore(); clipped = false }
            is Op.Line -> {
                val paint = line(op.color, op.width).apply { strokeJoin = StrokeJoin.Round; strokeCap = StrokeCap.Round }
                if (op.pts.size == 4) canvas.drawLine(Offset(op.pts[0], op.pts[1]), Offset(op.pts[2], op.pts[3]), paint)
                else canvas.drawPath(polyline(op.pts, close = false), paint)
            }
            is Op.Fill -> canvas.drawPath(polyline(op.pts, close = true), fill(op.color))
            is Op.Rect -> {
                canvas.drawRoundRect(op.l, op.t, op.r, op.b, op.radius, op.radius, fill(op.color))
                op.stroke?.let { canvas.drawRoundRect(op.l, op.t, op.r, op.b, op.radius, op.radius, line(it, 1f)) }
            }
            is Op.Circle -> canvas.drawCircle(Offset(op.x, op.y), op.r, fill(op.color))
            is Op.Text -> {
                if (op.rotate) { canvas.save(); canvas.translate(op.x, op.y); canvas.rotate(-90f); canvas.translate(-op.x, -op.y) }
                canvas.write(op)
                if (op.rotate) canvas.restore()
            }
            is Op.Wedge -> {
                fun around(r: Float) = Rect(op.cx - r, op.cy - r, op.cx + r, op.cy + r)
                val path = Path().apply {
                    if (op.hole > 0) {
                        arcTo(around(op.r), op.start - 90, op.sweep, true)
                        arcTo(around(op.hole), op.start - 90 + op.sweep, -op.sweep, false)
                    } else { moveTo(op.cx, op.cy); arcTo(around(op.r), op.start - 90, op.sweep, false) }
                    close()
                }
                canvas.drawPath(path, fill(op.color))
                op.gap?.let { canvas.drawPath(path, line(it, 2f)) }
            }
        }
    }
    if (clipped) canvas.restore()
}

private fun polyline(pts: FloatArray, close: Boolean) = Path().apply {
    if (pts.size >= 2) moveTo(pts[0], pts[1])
    var i = 2
    while (i + 1 < pts.size) { lineTo(pts[i], pts[i + 1]); i += 2 }
    if (close) close()
}

/** What the viewer needs to export the chart as the user sees it (hidden series, zoom). */
class ChartState(val chart: Chart) {
    var hidden by mutableStateOf(chart.hidden)
    var view by mutableStateOf<Viewport?>(null)
    var hover by mutableStateOf<Hover?>(null)
    /** 3D charts: where they're seen from (drag turns it). */
    var camera by mutableStateOf(Camera())
}

/**
 * A chart from the normalized model. `interactive` false: drawn still (inline in a note,
 * where taps go to the viewer). True: zoom, pan, tooltips, legend toggles, double-tap reset.
 */
@Composable
fun ChartCanvas(state: ChartState, interactive: Boolean, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    val theme = ChartTheme(t.bg.toArgb(), t.fg.toArgb(), t.muted.toArgb(), t.line.toArgb())
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth.toFloat()
        val h = if (constraints.hasBoundedHeight) constraints.maxHeight.toFloat() else w * 0.66f
        val chart = state.chart
        val scene = remember(chart, w, h, theme, state.view, state.hidden, state.hover, state.camera) {
            layout(chart, w, h, theme, density, state.view, state.hidden, state.hover, compact = !interactive, camera = state.camera)
        }
        val gestures = if (!interactive) Modifier else Modifier
            .pointerInput(chart, w, h) {
                detectTransformGestures { centroid, panBy, zoomBy, _ ->
                    if (chart.isPie) return@detectTransformGestures
                    val s = layout(chart, w, h, theme, density, state.view, state.hidden, camera = state.camera)
                    if (chart.is3d) {
                        // 3D: drag turns the camera, pinch moves it closer.
                        var c = rotate(state.camera, panBy.x, panBy.y, s.plot)
                        if (zoomBy != 1f) c = zoom3d(c, zoomBy.toDouble())
                        state.camera = c
                        state.hover = null
                        return@detectTransformGestures
                    }
                    var v = state.view ?: fullRange(chart, state.hidden)
                    if (zoomBy != 1f) v = zoom(v, s.plot, zoomBy.toDouble(), centroid.x, centroid.y)
                    v = pan(v, s.plot, panBy.x, panBy.y, chart.x.reversed, chart.y.reversed)
                    state.view = v
                    state.hover = null
                }
            }
            .pointerInput(chart, w, h) {
                fun tap(x: Float, y: Float) {
                    val s = layout(chart, w, h, theme, density, state.view, state.hidden, camera = state.camera)
                    val legend = legendAt(s, x, y, density)
                    if (legend != null) {
                        state.hidden = if (legend in state.hidden) state.hidden - legend else state.hidden + legend
                        state.hover = null
                        return
                    }
                    state.hover = hitTest(chart, s, state.view, state.hidden, x, y, density, state.camera)
                }
                detectTapGestures(
                    onTap = { tap(it.x, it.y) },
                    onLongPress = { tap(it.x, it.y) },
                    onDoubleTap = { state.view = null; state.camera = Camera(); state.hover = null },
                )
            }
        Box(
            Modifier.fillMaxSize().then(gestures).testTag("chart")
                .semantics {
                    contentDescription = describe(chart, state.hidden)
                    stateDescription = state.hover?.lines?.joinToString(", ") ?: ""
                }
                .drawBehind { drawIntoCanvas { drawOps(it, scene.ops) } },
        )
    }
}

/** Inline height for a chart: two thirds of the width, at most 320 dp. */
fun inlineChartHeight(widthDp: Float) = max(200f, minOf(widthDp * 0.66f, 320f))
