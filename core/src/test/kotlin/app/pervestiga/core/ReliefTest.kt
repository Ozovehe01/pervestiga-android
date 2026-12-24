package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** The front door's picture: what it shows is what the network answers. */
class ReliefTest {
    private val last = Relief.run.last()

    @Test fun aRealRunFromGuessingToSure() {
        assertEquals(0, Relief.run.first().step)
        assertEquals(3000, last.step)
        assertTrue(Relief.run.first().right < 0.6)
        assertTrue(last.right > 0.99)
        assertTrue(Relief.run.zipWithNext().all { (a, b) -> a.step < b.step })
    }

    @Test fun eachSlopeIsDrawnOnceAndNothingWhereItIsFlat() {
        val f = Relief.facets(last.net, -3.4, -1.3, 1.4, 1.3)
        fun under(x: Double, y: Double) = (0 until f.count).filter { i ->
            var left = false
            var right = false
            var b = f.start[i + 1] - 2
            for (a in f.start[i] until f.start[i + 1] step 2) {
                val cross = (f.xy[a] - f.xy[b]) * (y - f.xy[b + 1]) - (f.xy[a + 1] - f.xy[b + 1]) * (x - f.xy[b])
                if (cross > 0) left = true else if (cross < 0) right = true
                b = a
            }
            !(left && right)
        }
        var sloped = 0
        repeat(600) { k ->
            val x = -3.4 + (k * 0.754877666 % 1) * 4.8
            val y = -1.3 + (k * 0.569840291 % 1) * 2.6
            val hit = under(x, y)
            if (abs(Relief.answer(last.net, x, y)) > Relief.SURE) return@repeat assertTrue("$x $y", hit.isEmpty())
            if (hit.size != 1) return@repeat // on a seam between two
            val h = 1e-5
            val gx = (Relief.answer(last.net, x + h, y) - Relief.answer(last.net, x - h, y)) / (2 * h)
            val gy = (Relief.answer(last.net, x, y + h) - Relief.answer(last.net, x, y - h)) / (2 * h)
            assertTrue("$x $y", hypot(f.gx[hit[0]] * Relief.SURE - gx, f.gy[hit[0]] * Relief.SURE - gy) < 0.01 * hypot(gx, gy))
            sloped++
        }
        assertTrue("$sloped", sloped > 80)
    }

    @Test fun whereItIsFlatItIsThePage() {
        fun hex(c: Int) = "#%06x".format(c and 0xffffff)
        assertEquals(BrandColors.IRON, hex(Relief.colour(true, 0.0, 0.0)))
        assertEquals(BrandColors.FROST, hex(Relief.colour(false, 0.0, 0.0)))
    }
}
