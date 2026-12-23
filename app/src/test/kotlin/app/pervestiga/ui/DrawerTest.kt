package app.pervestiga.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerTest {
    private var kept = 0f
    private fun drawer(first: Float = Drawer.MOST) = Drawer(first, 0.35f) { kept = it }

    @Test fun itStaysWhereItIsLetGo() {
        val d = drawer()
        for (at in listOf(0.8f, 0.63f, 0.41f, 0.72f)) {
            d.pull(d.shown - at)
            assertFalse(d.drop())
            assertEquals(at, d.shown, 0.001f)
            assertEquals(at, kept, 0.001f)
        }
        d.pull(0.45f); assertFalse(d.drop())
        assertEquals("never too short to use", 0.35f, d.shown, 0.001f)
    }

    @Test fun pulledToTheBottomItClosesAndOpensAsItWas() {
        val d = drawer(0.6f)
        repeat(5) { d.pull(0.1f) }
        assertTrue(d.drop())
        assertEquals(0.6f, d.shown, 0.001f)
    }

    @Test fun aTapIsFullHeightAndBack() {
        val d = drawer(0.6f)
        d.toggle(); assertEquals(Drawer.MOST, d.shown, 0.001f)
        d.toggle(); assertEquals(0.6f, d.shown, 0.001f)
        d.fill(); assertTrue(d.tall)
        d.toggle(); assertEquals(0.6f, d.shown, 0.001f)
    }

    @Test fun withTheKeyboardUpItMovesFromWhereItIsSeen() {
        val d = drawer()
        d.room = 0.55f
        assertEquals(0.55f, d.shown, 0.001f)
        d.pull(0.1f); assertEquals(0.45f, d.shown, 0.001f)
    }
}
