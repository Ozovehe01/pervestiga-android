package app.pervestiga.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import app.pervestiga.core.Relief
import app.pervestiga.core.ReliefNet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.pow

/** How long the training run plays, in ms. */
private const val PLAY = 3600f

/**
 * What a small network knows, struck in metal (core's Relief), as on the website's front page: a coil of radius
 * `radius` whose middle is at `x`, `y`, and the edge that runs out of it to both sides. The run that taught it
 * plays once and then it keeps still.
 */
@Composable
fun Metal(x: Dp, y: Dp, radius: Dp, modifier: Modifier = Modifier, moving: Boolean = true) = BoxWithConstraints(modifier) {
    val density = LocalDensity.current
    val dark = t.dark
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val r = with(density) { radius.toPx() }
    val cx = with(density) { x.toPx() }
    val cy = with(density) { y.toPx() }
    var played by rememberSaveable { mutableStateOf(false) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(width, height, r, cx, cy, dark) {
        if (width == 0 || height == 0 || r <= 0f) return@LaunchedEffect
        // Drawn off the screen's own thread: one sheet is shown while the next is drawn.
        val sheets = arrayOfNulls<ImageBitmap>(2)
        var turn = 0
        suspend fun show(at: Double) {
            picture = withContext(Dispatchers.Default) {
                val sheet = sheets[turn] ?: ImageBitmap(width, height).also { sheets[turn] = it }
                strike(sheet, Relief.at(at), dark, cx, cy, r, density.density)
                sheet
            }
            turn = 1 - turn
        }
        val last = Relief.run.lastIndex.toDouble()
        if (moving && !played) {
            val from = withFrameMillis { it }
            while (true) {
                val u = (withFrameMillis { it } - from) / PLAY
                if (u >= 1f) break
                show(last * (1 - (1.0 - u).pow(1.5)))
            }
        }
        show(last)
        played = true
    }
    picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
}

private fun strike(sheet: ImageBitmap, net: ReliefNet, dark: Boolean, cx: Float, cy: Float, r: Float, density: Float) {
    val f = Relief.facets(net, -cx / r - 0.02, -cy / r - 0.02, (sheet.width - cx) / r + 0.02, (sheet.height - cy) / r + 0.02)
    val canvas = Canvas(sheet)
    canvas.drawRect(0f, 0f, sheet.width.toFloat(), sheet.height.toFloat(), Paint().apply { blendMode = BlendMode.Clear })
    val fill = Paint()
    // A hair of each piece's own colour closes the seams between them.
    val seam = Paint().apply { style = PaintingStyle.Stroke; strokeWidth = 0.6f * density; strokeJoin = StrokeJoin.Round }
    val path = Path()
    for (i in 0 until f.count) {
        path.rewind()
        for (c in f.start[i] until f.start[i + 1] step 2) {
            val px = cx + r * f.xy[c].toFloat()
            val py = cy + r * f.xy[c + 1].toFloat()
            if (c == f.start[i]) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        val colour = Color(Relief.colour(dark, f.gx[i], f.gy[i]))
        fill.color = colour
        seam.color = colour
        canvas.drawPath(path, fill)
        canvas.drawPath(path, seam)
    }
    // It ends without an edge of its own.
    val w = sheet.width.toFloat()
    val h = sheet.height.toFloat()
    canvas.drawRect(0f, 0.8f * h, w, h, Paint().apply {
        blendMode = BlendMode.DstIn
        shader = LinearGradientShader(Offset(0f, 0.8f * h), Offset(0f, h), listOf(Color.Black, Color.Transparent))
    })
}
