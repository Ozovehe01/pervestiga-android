package app.pervestiga.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoltTest {
    private val web = Fixtures.json("bolt.json").jsonObject
    private fun pt(e: JsonElement) = e.jsonArray.let { Pt(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }

    @Test fun sameSeedSameNumbersAsTheWeb() {
        for (c in web["seeded"]!!.jsonArray.map { it.jsonObject }) {
            val r = seeded(c["seed"]!!.jsonPrimitive.long.toInt())
            c["draws"]!!.jsonArray.forEach { assertEquals(it.jsonPrimitive.double, r(), 0.0) }
        }
    }

    @Test fun sameWayAsTheWeb() {
        for (c in web["broken"]!!.jsonArray.map { it.jsonObject }) {
            val mine = broken(pt(c["from"]!!), pt(c["to"]!!), seeded(c["seed"]!!.jsonPrimitive.int), c["step"]!!.jsonPrimitive.double, c["wild"]!!.jsonPrimitive.double)
            val theirs = c["way"]!!.jsonArray.map(::pt)
            assertEquals(theirs.size, mine.size)
            theirs.zip(mine).forEach { (a, b) -> assertEquals(a.x, b.x, 0.001); assertEquals(a.y, b.y, 0.001) }
        }
    }

    @Test fun sameFigureAsTheWeb() {
        val g = web["grown"]!!.jsonObject
        val mine = grow(200.0, 260.0, Pt(90.0, 0.0), 60, step = 6.0, seed = 5)
        assertEquals(g["length"]!!.jsonPrimitive.int, mine.length)
        assertEquals(g["parent"]!!.jsonArray.map { it.jsonPrimitive.int }, mine.parent.toList())
        assertEquals(g["flow"]!!.jsonArray.map { it.jsonPrimitive.float }, mine.flow.toList())
        g["x"]!!.jsonArray.forEachIndexed { i, v -> assertEquals(v.jsonPrimitive.float, mine.x[i], 0.01f) }
        g["y"]!!.jsonArray.forEachIndexed { i, v -> assertEquals(v.jsonPrimitive.float, mine.y[i], 0.01f) }
    }

    @Test fun lineReachesWhatWorkedAndBreaksOffFromWhatFailed() {
        val (a, b, c) = conduct(listOf(Knot("a", KnotState.Ok, 24.0, 20.0), Knot("b", KnotState.Failed, 24.0, 80.0), Knot("c", KnotState.None, 46.0, 140.0, from = "b")), 8.0)
        assertEquals(Pt(24.0, 20.0), a.end)
        assertTrue(b.loose && b.end.x < 24.0)
        assertEquals("a child of one that broke off hangs from where it got to", b.end, c.run.first())
        assertEquals(3, a.carries) // everything still hangs from the first stretch
        assertEquals(2, b.carries)
        for (k in listOf(a, b, c)) { assertEquals(Pt(8.0, 0.0), k.way.first()); assertEquals(k.end, k.way.last()) }
    }

    @Test fun aKnotCannotHangFromOneThatIsNotThere() {
        val (a) = conduct(listOf(Knot("a", KnotState.Ok, 24.0, 20.0, from = "gone")), 8.0)
        assertEquals(Pt(8.0, 0.0), a.way.first())
    }

    @Test fun rowsOfALongListJoinUp() {
        val a = conductRow(0, KnotState.Ok, 24.0, 25.0, 70.0, 8.0, carries = 2)
        val b = conductRow(1, KnotState.Failed, 24.0, 25.0, 70.0, 8.0, carries = 1)
        assertEquals("it leaves a row where it enters the next", Pt(8.0, 70.0), a.below.last())
        assertEquals(Pt(8.0, 0.0), b.strand!!.way.first())
        assertTrue("nothing goes on below the last", b.below.isEmpty())
        val heading = conductRow(2, null, 0.0, 0.0, 40.0, 8.0, carries = 3)
        assertTrue(heading.strand == null && heading.below.first() == Pt(8.0, 0.0) && heading.below.last() == Pt(8.0, 40.0))
    }

    @Test fun aStrikeLeavesTheWordsClear() {
        val words = listOf(Clear(10.0, 20.0, 180.0, 60.0), Clear(20.0, 200.0, 380.0, 700.0))
        val f = strikeOn(400.0, 800.0, 0.2, words, 0.42, seed = 4)
        assertTrue("it grew", f.length > 200)
        assertTrue("it comes down where nothing is in its way", f.x[0] >= 192)
        val on = (1 until f.length).count { i -> words.any { f.x[i] > it.left + 4 && f.x[i] < it.right - 4 && f.y[i] > it.top + 4 && f.y[i] < it.bottom - 4 } }
        assertTrue("$on of ${f.length} pieces are over the words", on < f.length / 20)
    }
}
