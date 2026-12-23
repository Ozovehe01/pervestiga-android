package app.pervestiga

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES30
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.core.strikeOn
import app.pervestiga.ui.Moment
import app.pervestiga.ui.PervestigaTheme
import app.pervestiga.ui.StormGl
import app.pervestiga.ui.Strike
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import kotlin.math.abs

/** The storm on this phone's own graphics: its shaders compile, and a strike lights the screen from where it came down. */
@RunWith(AndroidJUnit4::class)
class StormTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Typing on the sign-in screen: the keyboard takes half of it while the lightning is still coming down. */
    @Test fun theKeyboardLeavesTheLightningAsItIs() {
        var typing by mutableStateOf(false)
        var turn by mutableIntStateOf(0)
        rule.setContent {
            PervestigaTheme { Box(Modifier.size(280.dp, if (typing) 180.dp else 420.dp)) { key(turn) { Strike(at = 0.9, spread = 0.42, seed = 4, modifier = Modifier.fillMaxSize(), moving = true) {} } } }
        }
        fun sheet(v: View): TextureView? = v as? TextureView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { sheet(g.getChildAt(it)) } }
        fun seen(): Pair<Bitmap, Int>? { var r: Pair<Bitmap, Int>? = null; rule.runOnUiThread { sheet(rule.activity.window.decorView)?.let { v -> v.getBitmap(140, 210)?.let { r = it to v.height } } }; return r }
        fun settled(): Pair<Bitmap, Int>? { // drawn, and no longer moving
            var last: Bitmap? = null
            var same = 0
            repeat(40) {
                Thread.sleep(700); rule.waitForIdle()
                val now = seen() ?: return@repeat
                same = if (now.first.getPixel(5, 5) != 0 && last?.sameAs(now.first) == true) same + 1 else 0
                if (same == 3) return now
                last = now.first
            }
            return null
        }
        val before = settled()
        assumeTrue("this graphics chip can't hold light brighter than white", before != null)
        rule.runOnUiThread { turn++ } // it strikes again
        rule.waitForIdle()
        Thread.sleep(400)
        rule.runOnUiThread { typing = true }
        val during = settled()!!
        assertEquals("the keyboard doesn't resize it", before!!.second, during.second)
        rule.runOnUiThread { typing = false }
        val after = settled()!!
        for ((what, b) in listOf("while typing" to during.first, "after" to after.first)) {
            var off = 0
            for (y in 0 until 210) for (x in 0 until 140) if (abs(Color.green(b.getPixel(x, y)) - Color.green(before.first.getPixel(x, y))) > 24) off++
            assertTrue("the same picture $what: $off of 29400 points differ", off < 300)
        }
    }

    @Test fun aStrikeLightsTheScreen() {
        val (w, h) = 200 to 320
        val storm = StormGl.open(null, w, h)
        assumeTrue("this graphics chip can't hold light brighter than white", storm != null)
        storm!!
        storm.stage(w.toFloat(), h.toFloat(), 1f)
        storm.figure(strikeOn(w.toDouble(), h.toDouble(), 0.5, emptyList(), 0.42, seed = 4))
        storm.look(floatArrayOf(11 / 255f, 13 / 255f, 15 / 255f), floatArrayOf(238 / 255f, 242 / 255f, 244 / 255f), day = false)
        storm.draw(Moment(1f, 0f, 0.95f))
        val px = ByteBuffer.allocateDirect(w * h * 4)
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
        assertEquals("nothing went wrong on the way", GLES30.GL_NO_ERROR, GLES30.glGetError())
        storm.end()
        fun light(x: Int, y: Int) = px.get((x + (h - 1 - y) * w) * 4 + 1).toInt() and 0xff
        val top = (0 until 60).maxOf { y -> (0 until w).maxOf { x -> light(x, y) } }
        assertTrue("the channel is white-hot where it comes down: $top", top > 200)
        val near = (90 until 110).sumOf { light(it, 40) }
        val far = (0 until 20).sumOf { light(it, 300) }
        assertTrue("near it is brighter than far off: $near, $far", near > far)
    }
}
