package app.pervestiga.ui

import android.content.Context
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * The height of a drawer (the terminal, the Assistant), as a share of the screen (the web's use-drawer.ts).
 * It stays exactly where it is let go, and is the same next time; let go below [least] it goes to that, and
 * near the bottom it closes. A tap on its bar is full height and back.
 */
internal class Drawer(first: Float, private val least: Float, private val keep: (Float) -> Unit) {
    private var chosen by mutableFloatStateOf(first)
    private var filled by mutableStateOf(false)
    private var before = MIDDLE
    /** Where it was when the drag began; null when there is none. */
    private var from: Float? = null
    /** The most there is room for now: less with the keyboard up. */
    internal var room by mutableFloatStateOf(1f)

    private val height get() = if (filled) MOST else chosen
    /** The height to draw. */
    val shown get() = minOf(height, room)
    val tall get() = height > MOST - 0.05f
    /** Given by [rememberDrawer]. */
    var drag: Modifier = Modifier
        internal set

    fun fill() { filled = true }

    fun toggle() {
        if (!tall) before = height
        else if (filled && chosen <= MOST - 0.05f) { filled = false; return }
        settle(if (tall) before else MOST)
    }

    /** It follows the finger from where it is seen, down by [share] of the screen. */
    fun pull(share: Float) {
        val at = shown
        if (from == null) from = height
        filled = false
        chosen = (at - share).coerceIn(0.08f, MOST)
    }

    /** Let go: true when it was pulled down far enough to close. */
    fun drop(): Boolean {
        val was = from ?: return false
        from = null
        if (chosen < least * 0.6f) { chosen = was; return true }
        settle(chosen)
        return false
    }

    private fun settle(h: Float) { filled = false; chosen = h.coerceIn(least, MOST); keep(chosen) }

    companion object {
        /** At its tallest only an edge of the note is left, to pull it down by. */
        const val MOST = 0.98f
        private const val MIDDLE = 0.48f
    }
}

/** The drawer kept under [key]; [room]: the height there is for it, and the edge above it. */
@Composable
internal fun rememberDrawer(key: String, first: Float, least: Float, room: Dp, onClose: () -> Unit): Drawer {
    val context = LocalContext.current
    val screen = LocalConfiguration.current.screenHeightDp.dp
    val density = LocalDensity.current.density
    val close by rememberUpdatedState(onClose)
    val drawer = remember(key) {
        val kept = context.getSharedPreferences("pervestiga", Context.MODE_PRIVATE)
        Drawer(kept.getFloat(key, first).coerceIn(least, Drawer.MOST), least) { kept.edit().putFloat(key, it).apply() }
    }
    drawer.room = (room - 8.dp) / screen
    drawer.drag = Modifier.pulled({ drawer.pull(it / density / screen.value) }) { if (drawer.drop()) close() }
    return drawer
}

/**
 * Pulled up or down by the finger. The bar moves as it is pulled, so where the finger is, is measured on the
 * window: measured on the bar itself (as draggable does), half of a pull upwards was lost.
 */
@Composable
private fun Modifier.pulled(by: (Float) -> Unit, end: () -> Unit): Modifier {
    val moved by rememberUpdatedState(by)
    val ended by rememberUpdatedState(end)
    val bar = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { bar[0] = it }.pointerInput(Unit) {
        fun height(at: Offset) = bar[0]?.takeIf { it.isAttached }?.localToRoot(at)?.y
        awaitEachGesture {
            val finger = awaitFirstDown(requireUnconsumed = false)
            var at = height(finger.position) ?: return@awaitEachGesture
            var going = false
            while (true) {
                val now = awaitPointerEvent().changes.firstOrNull { it.id == finger.id } ?: break
                if (!going && now.isConsumed) break // a tap on a button, or the tabs scrolled sideways
                val y = height(now.position) ?: break
                if (!going && abs(y - at) > viewConfiguration.touchSlop) going = true
                if (going) {
                    if (y != at) moved(y - at)
                    at = y
                    now.consume()
                }
                if (!now.pressed) break
            }
            if (going) ended()
        }
    }
}
