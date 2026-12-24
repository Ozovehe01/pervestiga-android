package app.pervestiga.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.pervestiga.core.SavedOutputs
import app.pervestiga.data.LocalOutputs
import app.pervestiga.data.OutputStore
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The files of the run that just finished, on the phone. */
data class LiveFiles(val local: LocalOutputs) : OutputFiles {
    override suspend fun bytes(name: String) = withContext(Dispatchers.IO) { local.file(name).readBytes() }
}

/** The files of a saved run. */
data class SavedFiles(val saved: SavedOutputs) : OutputFiles {
    override suspend fun bytes(name: String) = OutputStore.bytes(saved, name)
}

suspend fun decodeImage(bytes: ByteArray, format: String, maxPx: Int): ImageBitmap? = decodeBitmap(bytes, format, maxPx)?.asImageBitmap()

/** Decodes PNG / JPG / WebP / GIF / BMP, or draws an SVG, scaled down to at most `maxPx` on its longer side. */
suspend fun decodeBitmap(bytes: ByteArray, format: String, maxPx: Int): Bitmap? = withContext(Dispatchers.Default) {
    if (format == "svg") {
        val svg = runCatching { SVG.getFromString(bytes.decodeToString()) }.getOrNull() ?: return@withContext null
        val w0 = svg.documentWidth.takeIf { it > 0 } ?: svg.documentViewBox?.width() ?: 800f
        val h0 = svg.documentHeight.takeIf { it > 0 } ?: svg.documentViewBox?.height() ?: 600f
        val scale = minOf(maxPx / maxOf(w0, h0), 3f)
        val bmp = Bitmap.createBitmap((w0 * scale).toInt().coerceAtLeast(1), (h0 * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        svg.setDocumentWidth(bmp.width.toFloat()); svg.setDocumentHeight(bmp.height.toFloat())
        svg.renderToCanvas(Canvas(bmp))
        return@withContext bmp
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
