package app.pervestiga.ui

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.TextureView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import app.pervestiga.core.Clear
import app.pervestiga.core.strikeOn
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// Lightning, lit for real (StormGl), behind what is around it. For the front door only (signing in):
// inside the app the storm is how things work (Charge.kt), never a picture of itself. The leader comes
// down once, the discharge runs back through it, one flash, and then it rests and draws nothing more. A
// tap on the bare ground strikes there. With animations off it is simply there; without a graphics chip
// that can do it, the screen is its words.

private const val GROW_MS = 1100L
private const val FLASH_MS = 90L
private const val REST_MS = 1900L
private const val REST = 0.95f

/** What is to be left clear, in pixels from the top left of the screen. */
private class Sky {
    val clear = HashMap<Any, Rect>()
    var origin = androidx.compose.ui.geometry.Offset.Zero
    /** The sky's own size: the tallest the screen has been at this width. The keyboard passes over it. */
    var size = IntSize.Zero
}

private val LocalSky = staticCompositionLocalOf<Sky?> { null }

/** The lightning goes round this. */
fun Modifier.insulates(): Modifier = composed {
    val sky = LocalSky.current ?: return@composed this
    val key = remember { Any() }
    DisposableEffect(key) { onDispose { sky.clear.remove(key) } }
    onGloballyPositioned { sky.clear[key] = it.boundsInRoot() }
}

/** `at`: where along the top it comes down, 0 to 1. `spread`: how far it reaches, against the longer side. */
@Composable
fun Strike(at: Double, spread: Double, seed: Int, modifier: Modifier = Modifier, moving: Boolean = motionAllowed(), content: @Composable BoxScope.() -> Unit) {
    val sky = remember { Sky() }
    val density = LocalDensity.current.density
    val moves by rememberUpdatedState(moving)
    val ground = t.bg
    val ink = t.fg
    val storm = remember { StormThread() }
    DisposableEffect(storm) { onDispose { storm.end() } }
    SideEffect { storm.look(ground, ink) }

    fun strike(where: Double, turn: Int, width: Int, height: Int, move: Boolean) {
        val boxes = sky.clear.values.filter { it.width > 0 && it.height > 0 }.map {
            val r = it.translate(-sky.origin.x, -sky.origin.y)
            Clear(r.left / density - 14.0, r.top / density - 6.0, r.right / density + 18.0, r.bottom / density + 6.0)
        }
        storm.strike(width / density, height / density, min(2f, density), move) { strikeOn((width / density).toDouble(), (height / density).toDouble(), where, boxes, spread, seed + turn) }
    }

    CompositionLocalProvider(LocalSky provides sky) {
        Box(
            modifier.onGloballyPositioned { sky.origin = it.positionInRoot() }.pointerInput(Unit) {
                var turn = 0
                detectTapGestures { p ->
                    val here = p + sky.origin
                    if (sky.clear.values.none { it.contains(here) }) strike((p.x / size.width).toDouble().coerceIn(0.02, 0.98), ++turn, sky.size.width, sky.size.height, moves)
                }
            },
        ) {
            AndroidView(
                factory = { context ->
                    TextureView(context).apply {
                        isOpaque = false // nothing until the first frame, never a black box
                        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            private var width = 0
                            private var height = 0
                            private fun size(s: SurfaceTexture, w: Int, h: Int, first: Boolean) {
                                if (w == width && h == height) return
                                width = w; height = h
                                val scale = min(2f, density) / density
                                s.setDefaultBufferSize((w * scale).roundToInt(), (h * scale).roundToInt())
                                storm.on(s) // a drawing surface of the new size: an old one would leave part of it torn
                                // After this layout, so it knows where the words are.
                                post { strike(at, 0, w, h, first && moves) }
                            }
                            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { width = 0; size(s, w, h, true) }
                            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = size(s, w, h, false)
                            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { storm.off(s); return false }
                            override fun onSurfaceTextureUpdated(s: SurfaceTexture) = Unit
                        }
                    }
                },
                // Never resized by the keyboard: a resized surface is torn until it is drawn again, and the
                // lightning would jump each time someone starts to type.
                modifier = Modifier.matchParentSize().layout { sheet, space ->
                    if (space.maxWidth != sky.size.width || space.maxHeight > sky.size.height) sky.size = IntSize(space.maxWidth, space.maxHeight)
                    val whole = sheet.measure(Constraints.fixed(sky.size.width, sky.size.height))
                    layout(space.maxWidth, space.maxHeight) { whole.place(0, 0) }
                },
            )
            content()
        }
    }
}

/** The storm's own thread: everything it draws, so the screen never waits for it. */
private class StormThread {
    private val thread = HandlerThread("storm").apply { start() }
    private val hand = Handler(thread.looper)
    private var gl: StormGl? = null
    private var staged: Triple<Float, Float, Float>? = null
    private var from = 0L
    private var colours: Pair<Color, Color>? = null
    private var there = false

    private val tick = object : Runnable {
        override fun run() {
            val g = gl ?: return
            val ms = SystemClock.uptimeMillis() - from
            val after = ms - GROW_MS
            val flash = when { after < 0 -> 0f; after < FLASH_MS -> after / FLASH_MS.toFloat(); else -> exp(-(after - FLASH_MS) / 330f) }
            val over = (after / REST_MS.toFloat()).coerceIn(0f, 1f)
            g.draw(Moment(min(1f, 0.01f + 0.99f * (ms / GROW_MS.toFloat()).pow(1.7f)), flash * (1 - over.pow(3)), if (after < 0) 0.1f else 0.1f + (REST - 0.1f) * min(1f, after / 300f)))
            g.show()
            if (ms < GROW_MS + REST_MS) hand.postDelayed(this, 4) else { rest() }
        }
    }

    private fun rest() { there = true; gl?.run { draw(Moment(1f, 0f, REST)); show() } }

    fun on(s: SurfaceTexture) { hand.post { stop(); gl = StormGl.open(s); staged = null; paint() } }

    /** The view's surface is gone; it is let go once nothing draws to it. */
    fun off(s: SurfaceTexture) { if (!hand.post { stop(); s.release() }) s.release() }

    fun look(ground: Color, ink: Color) { hand.post { if (colours != ground to ink) { colours = ground to ink; paint(); if (there) rest() } } }

    private fun paint() { colours?.let { (g, i) -> gl?.look(floatArrayOf(g.red, g.green, g.blue), floatArrayOf(i.red, i.green, i.blue), g.luminance() > 0.5f) } }

    fun strike(width: Float, height: Float, scale: Float, move: Boolean, figure: () -> app.pervestiga.core.Trace) {
        hand.post {
            val g = gl ?: return@post
            hand.removeCallbacks(tick)
            try {
                val size = Triple(width, height, scale)
                if (staged != size) { g.stage(width, height, scale); staged = size }
                g.figure(figure())
            } catch (e: IllegalStateException) { // a chip that promised more than it can do
                android.util.Log.w("Storm", e)
                stop()
                return@post
            }
            if (!move) return@post rest()
            there = false
            from = SystemClock.uptimeMillis()
            tick.run()
        }
    }

    private fun stop() { hand.removeCallbacks(tick); gl?.end(); gl = null; there = false }

    fun end() { hand.post { stop(); thread.quitSafely() } }
}
