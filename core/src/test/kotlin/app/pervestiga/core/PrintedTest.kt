package app.pervestiga.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Printed output laid out exactly as the web lays it out (fixture printed.json, from src/lib/run/printed.ts). */
class PrintedTest {
    private fun s(v: String) = JsonPrimitive(v)
    private fun list(v: List<String>) = JsonArray(v.map(::s))

    private fun json(b: PrintedBlock): JsonElement = when (b) {
        is PrintedBlock.Heading -> JsonObject(mapOf("kind" to s("heading"), "text" to s(b.text)))
        is PrintedBlock.Table -> JsonObject(
            mapOf("kind" to s("table"), "columns" to list(b.columns), "rows" to JsonArray(b.rows.map(::list)), "index" to JsonPrimitive(b.index), "numeric" to JsonArray(b.numeric.map { JsonPrimitive(it) })),
        )
        is PrintedBlock.Pairs -> JsonObject(mapOf("kind" to s("pairs"), "rows" to JsonArray(b.rows.map { list(it.toList()) })))
        is PrintedBlock.Passage -> JsonObject(mapOf("kind" to s("passage"), "label" to s(b.label), "text" to s(b.text)))
        is PrintedBlock.Text -> JsonObject(mapOf("kind" to s("text"), "text" to s(b.text)))
        is PrintedBlock.Pre -> JsonObject(mapOf("kind" to s("pre"), "text" to s(b.text)))
    }

    @Test fun laysOutAsTheWebDoes() {
        val samples = Fixtures.json("printed.json").jsonArray
        assertTrue(samples.size > 25)
        for (sample in samples.map { it.jsonObject }) {
            val name = sample.getValue("name").jsonPrimitive.content
            val blocks = layoutPrinted(sample.getValue("out").jsonPrimitive.content)
            sample.getValue("blocks").jsonArray.forEachIndexed { i, want -> assertEquals("$name, block $i", want.toString(), blocks.getOrNull(i)?.let(::json).toString()) }
            assertEquals(name, sample.getValue("blocks").jsonArray.size, blocks.size)
            val want = sample.getValue("messages").jsonObject
            val got = sortMessages(sample.getValue("err").jsonPrimitive.content)
            assertEquals(name, want.getValue("ours").jsonArray.map { it.jsonPrimitive.content }, got.ours)
            assertEquals(name, want.getValue("others").jsonArray.map { it.jsonObject.getValue("text").jsonPrimitive.content to it.jsonObject.getValue("times").jsonPrimitive.int }, got.others)
            assertEquals(name, want.getValue("lines").jsonPrimitive.int, got.lines)
        }
    }

    @Test fun plainTextHasNothingToSwitch() {
        assertEquals(false, laidOut(layoutPrinted("Hello, world!\n")))
        assertEquals(true, laidOut(layoutPrinted("accuracy: 0.9\n")))
    }
}
