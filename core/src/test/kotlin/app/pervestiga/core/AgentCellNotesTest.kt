package app.pervestiga.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Assistant's write_cell_note does and says what the web's does (agent_cell_notes.json, made by the web's makeCall on the same note). */
class AgentCellNotesTest {
    private val f = Fixtures.json("agent_cell_notes.json").jsonObject
    private val json = Json { ignoreUnknownKeys = true }

    private fun cell(id: String, code: String, after: String = "") = Cell(id = id, userId = "u", noteId = "n", createdAt = "", updatedAt = "", position = 0, language = "python", content = code, noteAfter = after)

    private inner class FakeNote(val cells: MutableList<Cell>) : AgentNote {
        override suspend fun read() = Triple("T", "", cells.toList())
        override suspend fun add(language: String, code: String): String { cells += cell("new", code); return "new" }
        override suspend fun setCode(id: String, code: String) {}
        override suspend fun run(id: String, where: String?, gpuOk: Boolean) = change(id) { it.copy(lastRun = LastRun(outcome = RunOutcome.Ok, stdout = "1\n", stderr = "", errorLine = null, line = null, ms = 10, where = "browser", codeHash = codeHash(it.content), ranAt = "2026-12-22T00:00:00.000Z")) }
        override suspend fun remove(id: String) { cells.removeAll { it.id == id } }
        override suspend fun setBody(text: String) {}
        override val writesCellNotes get() = true
        override suspend fun setCellNote(id: String, side: CellNoteSide, text: String) = change(id) { if (side == CellNoteSide.Before) it.copy(noteBefore = text) else it.copy(noteAfter = text) }
        private fun change(id: String, f: (Cell) -> Cell) { val i = cells.indexOfFirst { it.id == id }; cells[i] = f(cells[i]) }
        fun shown() = cells.map { it.noteBefore to it.noteAfter }
    }

    private fun notes(v: kotlinx.serialization.json.JsonElement) = v.jsonArray.map { it.jsonObject["before"]!!.jsonPrimitive.content to it.jsonObject["after"]!!.jsonPrimitive.content }

    @Test
    fun eachCallDoesAndSaysWhatTheWebsDoes() = runBlocking {
        val note = FakeNote(mutableListOf(cell("mine", "print(1)", "Mine.")))
        val undo = AgentUndo()
        f["calls"]!!.jsonArray.map { it.jsonObject }.forEachIndexed { i, c ->
            val call = json.decodeFromJsonElement(AgentCall.serializer(), c["call"]!!)
            assertEquals("missing before $i", c["missing"]!!.jsonPrimitive.contentOrNull, cellsWithoutNotes(note.cells, undo.added))
            val (result, action) = makeCall(call, note, undo)
            assertEquals("result $i", c["result"]!!.jsonPrimitive.content, result)
            assertEquals("text $i", c["text"]!!.jsonPrimitive.content, action.text)
            assertEquals("tone $i", c["tone"]!!.jsonPrimitive.content, action.tone)
            assertEquals("notes $i", notes(c["notes"]!!), note.shown())
        }
        assertEquals(json.decodeFromJsonElement(KeptChanges.serializer(), f["kept"]!!).cellNotes, keptChanges(undo).cellNotes)
        // Undone from what was kept with the turn; what the user added since stays.
        note.cells[0] = note.cells[0].copy(noteAfter = note.cells[0].noteAfter + "\n\nAnd this.")
        val back = undoFromKept(keptChanges(undo))
        assertFalse(back.isEmpty)
        undoAgent(note, back)
        assertEquals(notes(f["undone"]!!), note.shown())
        assertTrue(back.isEmpty)
        assertEquals(f["due"]!!.jsonPrimitive.content, NOTE_AFTER_DUE)
        assertEquals(f["again"]!!.jsonPrimitive.content, NOTE_AFTER_AGAIN)
    }

    @Test
    fun missingNotesAreAskedForOnceBeforeTheRequestEnds() = runBlocking {
        val note = FakeNote(mutableListOf())
        val asked = mutableListOf<AgentRequest>()
        val done = AgentReply("Done early.", finished = true)
        val replies = ArrayDeque(listOf(
            AgentReply("Adding.", listOf(AgentCall.add("python", "print(1)"), AgentCall.run(1)), false),
            done,
            AgentReply("Writing.", listOf(AgentCall.cellNote(1, "before", "Prints one."), AgentCall.cellNote(1, "after", "It printed one.")), false),
            AgentReply("Done.", finished = true),
        ))
        val end = runAgent("go", note, { asked += it; replies.removeFirst() }, {}, AgentUndo())
        assertEquals(true, asked[0].cellNotes)
        assertTrue(asked[2].steps.last().results.last().contains("cell 1 has no Note before run and no Note after run"))
        assertEquals(listOf("Prints one." to "It printed one."), note.shown())
        assertTrue(end is AgentState.Done)
        assertFalse((end as AgentState.Done).steps.any { it.message == "Done early." })
    }
}
