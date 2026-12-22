package app.pervestiga

import android.opengl.GLES30
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.core.strikeOn
import app.pervestiga.ui.Moment
import app.pervestiga.ui.StormGl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** The storm on this phone's own graphics: its shaders compile, and a strike lights the screen from where it came down. */
@RunWith(AndroidJUnit4::class)
class StormTest {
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
