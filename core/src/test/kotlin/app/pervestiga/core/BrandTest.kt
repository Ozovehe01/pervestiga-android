package app.pervestiga.core

import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class BrandTest {
    private val web = Fixtures.json("brand.json").jsonObject

    @Test fun brandAndMark() {
        val brand = web["brand"]!!.jsonObject
        assertEquals(brand["iron"]!!.jsonPrimitive.content, BrandColors.IRON)
        assertEquals(brand["frost"]!!.jsonPrimitive.content, BrandColors.FROST)
        val mark = web["mark"]!!.jsonObject
        assertEquals(mark["viewBox"]!!.jsonPrimitive.int, Mark.VIEW_BOX)
        assertEquals(mark["path"]!!.jsonPrimitive.content, Mark.PATH)
        val name = web["name"]!!.jsonObject
        assertEquals(name["width"]!!.jsonPrimitive.double, Wordmark.WIDTH, 0.0)
        assertEquals(name["height"]!!.jsonPrimitive.double, Wordmark.HEIGHT, 0.0)
        assertEquals(name["path"]!!.jsonPrimitive.content, Wordmark.PATH)
    }

    @Test fun palettesMatchGlobalsCss() {
        for ((name, palette) in listOf("dark" to DARK, "light" to LIGHT)) {
            val t = web[name]!!.jsonObject.mapValues { it.value.jsonPrimitive.content } - CSS_ONLY_TOKENS
            val mine = mapOf(
                "bg" to palette.bg, "fg" to palette.fg, "muted" to palette.muted, "faint" to palette.faint, "line" to palette.line,
                "tint" to palette.tint, "ok" to palette.ok, "fail" to palette.fail, "hl-keyword" to palette.hlKeyword,
                "hl-string" to palette.hlString, "hl-number" to palette.hlNumber, "hl-comment" to palette.hlComment, "hl-type" to palette.hlType,
                "raise" to palette.raise, "run" to palette.run, "shell" to palette.shell,
            ) + palette.terminal.mapIndexed { i, c -> "t$i" to c }
            assertEquals(name, t, mine)
        }
    }
}
