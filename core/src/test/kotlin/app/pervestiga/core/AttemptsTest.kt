package app.pervestiga.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** The experiment tree against the web's own cases (tests/fixtures/attempts.ts). */
class AttemptsTest {
    private val fx = Fixtures.json("attempts.json").jsonObject
    private fun list(k: String) = fx[k]!!.jsonArray
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.contentOrNull
    private fun JsonObject.all(k: String) = this[k]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test fun everyAttemptIsJoinedToTheOneItCameFrom() {
        fun note(id: String, from: String?) = NoteIndexItem(id = id, title = id, derivedFrom = from, createdAt = "2026-01-0${id[0] - 'a' + 1}")
        // a, with b (and c from b) and then d from it.
        val rows = family("a", listOf(note("a", null), note("b", "a"), note("c", "b"), note("d", "a")))
        assertEquals(listOf("a", "b", "c", "d"), rows.map { it.note.id })
        assertEquals(
            listOf(
                TreeLines(emptySet(), null, starts = true),
                TreeLines(setOf(0), 0, starts = true), // d's line goes on past b
                TreeLines(setOf(0), 1, starts = false),
                TreeLines(emptySet(), 0, starts = false),
            ),
            treeLines(rows),
        )
    }

    @Test fun families() {
        val notes = list("notes").map { it.jsonObject }.map { NoteIndexItem(id = it.s("id")!!, title = it.s("title")!!, derivedFrom = it.s("derived_from"), createdAt = it.s("created_at")!!) }
        for (c in list("families").map { it.jsonObject })
            assertEquals(c["want"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.int }, family(c.s("id")!!, notes).map { it.note.id to it.depth })
        val loop = listOf(notes[0].copy(id = "p", derivedFrom = "q"), notes[0].copy(id = "q", derivedFrom = "p"))
        assertEquals(setOf("p", "q"), family("p", loop).map { it.note.id }.toSet())
    }

    @Test fun theOneChange() {
        for (c in list("changes").map { it.jsonObject }) assertEquals(c.s("want"), withChange(c.s("body")!!, c.s("change")!!))
        for (c in list("said").map { it.jsonObject }) assertEquals(c.s("want"), changeOf(c.s("body")!!))
        for (c in list("code").map { it.jsonObject }) assertEquals(c.s("want"), codeChange(c.all("from"), c.all("to")))
    }

    @Test fun scores() {
        val runs = list("runs").map { it.jsonObject }.map { r -> AttemptRun(r.s("noteId")!!, r.s("ranAt")!!, r.s("outcome")!!, r["logged"]!!.jsonObject.mapValues { it.value.jsonPrimitive }) }
        assertEquals(list("metrics").map { it.jsonPrimitive.content }, metricsOf(runs))
        for (c in list("scores").map { it.jsonObject }) assertEquals(c["want"].takeIf { it !is JsonNull }?.jsonPrimitive?.double, scoreOf(c.s("id")!!, runs, c.s("metric")!!))
        for (c: JsonArray in list("higher").map { it.jsonArray }) assertEquals(c[1].takeIf { it !is JsonNull }?.jsonPrimitive?.boolean, higherIsBetter(c[0].jsonPrimitive.content))
    }
}
