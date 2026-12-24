package app.pervestiga.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import app.pervestiga.core.chart.Camera
import app.pervestiga.core.chart.Chart
import app.pervestiga.core.chart.ChartTheme
import app.pervestiga.core.chart.Scene
import app.pervestiga.core.chart.Viewport
import app.pervestiga.core.chart.layout

/** The chart drawn into a bitmap (PNG / JPG / WebP downloads): light colours on white, like the web's downloads. */
fun renderChart(chart: Chart, width: Int, height: Int, density: Float, hidden: Set<Int>, view: Viewport?, background: Int = 0xffffffff.toInt(), camera: Camera = Camera()): Pair<Bitmap, Scene> {
    val theme = ChartTheme(background, 0xff0b0d0f.toInt(), 0xff434d53.toInt(), 0xffccd5d9.toInt())
    val scene = layout(chart, width.toFloat(), height.toFloat(), theme, density, view, hidden, camera = camera)
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp).apply { drawColor(background) }
    drawOps(androidx.compose.ui.graphics.Canvas(canvas), scene.ops)
    return bmp to scene
}
