package app.pervestiga.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The terminal's screen, on the web's own cases (tests/screen.test.ts).
class ScreenTest {
    @Serializable private data class Place(val row: Int, val column: Int)
    @Serializable private data class Case(val name: String, val columns: Int, val lines: Int, val feed: List<String>, val whole: Boolean, val asked: String?, val cursor: Place, val show: List<List<TextRun>>, val caret: List<List<TextRun>>, val fit: List<Int>? = null)
    private val cases: List<Case> = Json.decodeFromString(ScreenTest::class.java.getResource("/web/screen.json")!!.readText())

    @Test fun everyCaseShowsAsOnTheWeb() {
        assertTrue(cases.size > 10)
        for (c in cases) for (feed in listOf(c.feed, c.feed.joinToString("").map(Char::toString))) {
            val s = Screen(c.columns, c.lines)
            feed.forEach(s::feed)
            c.fit?.let { s.resize(it[0], it[1]) }
            assertEquals(c.name, c.show, s.show())
            assertEquals(c.name, c.caret, s.show(true))
            assertEquals(c.name, c.asked, s.asked)
            assertEquals(c.name, c.whole to c.cursor, s.whole to Place(s.cursorRow, s.cursorColumn))
        }
    }

    @Test fun answersWhatProgramsAsk() {
        val s = Screen(20, 5)
        s.feed("ab\u001b[6n\u001b[c\u001b[?1h\u001b[?2004h")
        assertEquals("\u001b[1;3R\u001b[?1;2c", s.replies)
        assertTrue(s.appKeys && s.marksPaste)
        assertEquals("a\nbb\n100%", screenOf("a\nbb\n10%\r100%\n").text())
    }

    @Test fun aLotOfOutputIsBounded() {
        val s = Screen(100, 30)
        repeat(20_000) { s.feed("\u001b[3${it % 8}mline $it\u001b[0m\r\n") }
        assertTrue(s.show().size < 3_100)
    }
}
