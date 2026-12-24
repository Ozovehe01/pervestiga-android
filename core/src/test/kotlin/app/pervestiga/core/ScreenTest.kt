package app.pervestiga.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The terminal's screen, on the web's own cases (tests/screen.test.ts).
class ScreenTest {
    @Serializable private data class Place(val row: Int, val column: Int)
    @Serializable private data class Case(val name: String, val columns: Int, val lines: Int, val feed: List<String>, val whole: Boolean, val asked: String?, val cursor: Place, val show: List<List<TextRun>>, val caret: List<List<TextRun>>, val copied: String?, val replies: String, val wheel: String?, val click: String?, val places: Places, val highlighted: List<String>, val found: Found?, val fit: List<Int>? = null)
    @Serializable private data class Places(val caret: Int, val last: Int)
    @Serializable private data class Found(val row: Int, val column: Int)
    private val cases: List<Case> = Json.decodeFromString(ScreenTest::class.java.getResource("/web/screen.json")!!.readText())

    @Test fun everyCaseShowsAsOnTheWeb() {
        assertTrue(cases.size > 10)
        for (c in cases) for (feed in listOf(c.feed, c.feed.joinToString("").map(Char::toString))) {
            val s = Screen(c.columns, c.lines)
            feed.forEach { s.feed(it) }
            c.fit?.let { s.resize(it[0], it[1]) }
            assertEquals(c.name, c.show, s.show())
            assertEquals(c.name, c.caret, s.show(true))
            assertEquals(c.name, c.asked, s.asked)
            assertEquals(c.name, c.whole to c.cursor, s.whole to Place(s.cursorRow, s.cursorColumn))
            assertEquals(c.name, listOf(c.copied, c.replies, c.wheel, c.click), listOf(s.copied, s.replies, s.wheel(-2, 1, 2), s.click(1, 2)))
            assertEquals(c.name, c.highlighted to c.found, s.highlighted to s.find("hello")?.let { Found(it.first, it.second) })
            assertEquals(c.name, c.places, s.places.let { (caret, last) -> Places(caret, last) })
        }
    }

    @Test fun answersWhatProgramsAsk() {
        val s = Screen(20, 5)
        s.feed("ab\u001b[6n\u001b[c\u001b[?1h\u001b[?2004h")
        // What it is, is answered where the program runs.
        assertEquals("\u001b[1;3R", s.replies)
        assertTrue(s.appKeys && s.marksPaste)
        assertEquals("a\nbb\n100%", screenOf("a\nbb\n10%\r100%\n").text())
    }

    @Test fun aDrawingIsShownWholeNeverHalf() {
        val s = Screen(20, 4)
        s.feed("\u001b[?2026hone\u001b[?2026l")
        s.feed("\u001b[?2026h\u001b[2J\u001b[Htw"); assertEquals("one", s.text())
        s.feed("o\u001b[?20"); assertEquals("one", s.text())
        s.feed("26l"); assertEquals("two", s.text())
        // One that never ends isn't waited for long, nor one that asks something, nor past the program's end.
        s.feed("\u001b[?2026h\u001b[2J\u001b[Hx"); repeat(3) { s.feed("") }; assertEquals("x", s.text())
        s.feed("\u001b[?2026h\u001b[6n"); assertEquals("\u001b[1;2R", s.replies)
        s.feed("\u001b[?2026l\u001b[?2026hy", last = true); assertEquals("xy", s.text())
        assertEquals(0 to 0, s.places)
    }

    @Test fun aLotOfOutputIsBounded() {
        val s = Screen(100, 30)
        repeat(20_000) { s.feed("\u001b[3${it % 8}mline $it\u001b[0m\r\n") }
        assertTrue(s.show().size < 3_100)
    }

    @Test fun textTooNearItsGroundCanBeRead() {
        // The same in the web's tests/screen.test.ts.
        assertEquals("\u25b6\u25b6 auto \u25cf ok \u2514", signs("\u23f5\u23f5 auto \u23fa ok \u23bf"))
        assertEquals(listOf("3a444a", "e6e6e7", "686868", "808080", "ffffff"), listOf(0x3a444a to 0xbcbcbc, 0x0b0d0f to 0x1757b0, 0xd0d0d0 to 0xe3e9ec, 0x808080 to 0x808080, 0xffffff to 0x005f87).map { (ink, ground) -> legible(ink, ground).toString(16) })
        assertEquals(listOf(true, true, false), listOf("─ █ ", "⠋", "a─").map(::drawn))
    }

    @Test fun rowsAreSeenAndReadByTheirCells() {
        val s = Screen(10, 3)
        s.feed("one\r\n0123456789abc\r\n日本 x\r\n\u001b[1mend")
        assertEquals(5, s.height)
        assertEquals(4, s.caretRow)
        val rows = s.rows(0, 99)
        assertEquals(listOf("one", "0123456789", "abc", "日本 x", "end"), rows.map { it.ch.joinToString("").trimEnd() })
        assertEquals(listOf(false, true, false, false, false), rows.map { it.on })
        assertEquals(listOf("日", "", "本", ""), rows[3].ch.take(4))
        assertTrue(rows[4].look[0].bold)
        // A line broken only for lack of width is copied as one.
        assertEquals("23456789abc\n日", s.text(1, 2, 3, 2))
        assertEquals("one\n0123456789abc\n日本 x\nend", s.text(0, 0, 99, 0))
        // What goes for good is counted, so a row's number stays its own.
        s.feed((1..3_100).joinToString("") { "\r\n$it" })
        assertEquals(3_003, s.height)
        assertEquals(5L + 3_100 - 3_003, s.lost)
        s.feed("\u001b[?1049h")
        assertEquals(3, s.height)
    }

    @Test fun anAddressIsFoundUnderAnyOfItsCells() {
        val s = Screen(20, 6)
        s.feed("go to https://example.com/a/long/way/to/it now\r\nand \u001b]8;;https://b.example/\u0007here\u001b]8;;\u0007.")
        assertNull(s.linkAt(0, 3))
        assertEquals("https://example.com/a/long/way/to/it", s.linkAt(0, 8))
        assertEquals("https://example.com/a/long/way/to/it", s.linkAt(1, 5))
        assertEquals("https://example.com/a/long/way/to/it", s.linkAt(2, 1))
        assertNull(s.linkAt(2, 4))
        assertEquals("https://b.example/", s.linkAt(3, 5))
        assertNull(s.linkAt(3, 9))
        assertNull(s.linkAt(9, 0))
    }
}
