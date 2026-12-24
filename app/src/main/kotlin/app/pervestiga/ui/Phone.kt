package app.pervestiga.ui

import android.graphics.Paint
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.pervestiga.core.chart.Align
import app.pervestiga.core.chart.Op
import ru.noties.jlatexmath.JLatexMathDrawable

// What the shared screens (ui/ at the repository's root) ask of the phone. The desktop app has its own of each.

/** The screen's width in dp, for phone layouts (the web's sm breakpoint is 600). */
@Composable
fun screenWidthDp(): Int = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp

/** The screen's height in dp. */
@Composable
fun screenHeightDp(): Int = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp

/** Whether the phone allows animation (Settings → Accessibility → Remove animations sets the scale to 0). */
@Composable
fun motionAllowed(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f }
}

/** TeX laid out by JLaTeXMath at `px` text size; null when it doesn't parse. */
fun formula(tex: String, px: Float, color: Color): Formula? = runCatching {
    val d = JLatexMathDrawable.builder(tex.ifBlank { " " }).textSize(px).color(color.toArgb()).padding(0).build()
    val w = d.intrinsicWidth.coerceAtLeast(1)
    val h = d.intrinsicHeight.coerceAtLeast(1)
    d.setBounds(0, 0, w, h)
    Formula(w, h) { d.draw(it.nativeCanvas) }
}.getOrNull()

/** A chart's words, in the app's own letters. */
internal fun Canvas.write(op: Op.Text) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = op.color; textSize = op.size }
    Letters.on(paint, strong = op.bold)
    paint.textAlign = when (op.align) {
        Align.Left -> Paint.Align.LEFT
        Align.Center -> Paint.Align.CENTER
        Align.Right -> Paint.Align.RIGHT
    }
    nativeCanvas.drawText(op.text, op.x, op.y, paint)
}
