package app.pervestiga.core

import kotlinx.serialization.json.Json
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

/** The same seed takes the same way, always: against the answers kept in bolt.json. */
class BoltTest {
    private val kept = Json.parseToJsonElement(BoltTest::class.java.getResource("/bolt.json")!!.readText()).jsonObject
    private fun pt(e: JsonElement) = e.jsonArray.let { Pt(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }

    @Test fun sameSeedSameNumbers() {
        for (c in kept["seeded"]!!.jsonArray.map { it.jsonObject }) {
            val r = seeded(c["seed"]!!.jsonPrimitive.long.toInt())
            c["draws"]!!.jsonArray.forEach { assertEquals(it.jsonPrimitive.double, r(), 0.0) }
        }
    }

    @Test fun sameSeedSameWay() {
        for (c in kept["broken"]!!.jsonArray.map { it.jsonObject }) {
            val mine = broken(pt(c["from"]!!), pt(c["to"]!!), seeded(c["seed"]!!.jsonPrimitive.int), c["step"]!!.jsonPrimitive.double, c["wild"]!!.jsonPrimitive.double)
            val answer = c["way"]!!.jsonArray.map(::pt)
            assertEquals(answer.size, mine.size)
            answer.zip(mine).forEach { (a, b) -> assertEquals(a.x, b.x, 0.001); assertEquals(a.y, b.y, 0.001) }
        }
    }

    @Test fun sameSeedSameFigure() {
        val g = kept["grown"]!!.jsonObject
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

    @Test fun aStrikeLeavesTheWordsClear() {
        val words = listOf(Clear(10.0, 20.0, 180.0, 60.0), Clear(20.0, 200.0, 380.0, 700.0))
        val f = strikeOn(400.0, 800.0, 0.2, words, 0.42, seed = 4)
        assertTrue("it grew", f.length > 200)
        assertTrue("it comes down where nothing is in its way", f.x[0] >= 192)
        val on = (1 until f.length).count { i -> words.any { f.x[i] > it.left + 4 && f.x[i] < it.right - 4 && f.y[i] > it.top + 4 && f.y[i] < it.bottom - 4 } }
        assertTrue("$on of ${f.length} pieces are over the words", on < f.length / 20)
    }
}
