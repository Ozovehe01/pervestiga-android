package app.pervestiga.core

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Writing to the Assistant while it works (the web's tests/steer.test.ts). */
class SteerTest {
    private class Queue : Steer {
        val texts = mutableListOf<String>()
        var cut: (() -> Unit)? = null
        var offered = 0
        override fun waiting() = texts.isNotEmpty()
        override fun take() = texts.toList().also { texts.clear() }
        override fun call(cut: (() -> Unit)?) { this.cut = cut; if (cut != null) offered++ }
    }

    private class Plain(val onWrite: () -> Unit = {}) : AgentNote {
        var body = ""
        var trying = false
        override suspend fun read() = Triple("T", body, emptyList<Cell>())
        override suspend fun add(language: String, code: String) = "x"
        override suspend fun setCode(id: String, code: String) {}
        override suspend fun run(id: String, where: String?, gpuOk: Boolean) {}
        override suspend fun remove(id: String) {}
        override suspend fun setBody(text: String) { body = text; onWrite() }
        override suspend fun scratch(language: String, code: String, where: String): ScratchRun? { trying = true; awaitCancellation() }
    }

    private fun write(text: String) = AgentCall.write("", text)
    private val done = AgentReply("Done.", emptyList(), done = true, finished = true)

    @Test fun readBeforeTheNextCallSoTheRestOfTheStepIsNotMade() = runTest {
        val q = Queue()
        val note = Plain { q.texts += "only one line, please" }
        val asked = mutableListOf<AgentRequest>()
        val points = mutableListOf<AgentCheckpoint>()
        val replies = ArrayDeque(listOf(AgentReply("Writing.", listOf(write("one"), write("two")), done = false), done))
        val end = runAgent("write lines", note, { asked += it; replies.removeFirst() }, {}, AgentUndo(), onCheckpoint = { points += it }, steer = q)
        assertTrue(end is AgentState.Done)
        assertTrue(note.body.contains("one"))
        assertFalse(note.body.contains("two"))
        assertEquals(listOf(NOT_MADE), asked[1].steps[0].results.drop(1))
        assertEquals(listOf(wroteNote("only one line, please")), asked[1].steps[1].results)
        assertEquals(listOf("only one line, please"), asked[1].said)
        assertEquals("write lines\n\nonly one line, please", asked[1].request)
        assertEquals(listOf("only one line, please"), points.last().said)
        assertEquals(points.last(), points.last().kept().shown())
    }

    @Test fun writtenWhileItThinksNoneOfItsCallsIsMade() = runTest {
        val q = Queue()
        val note = Plain()
        val asked = mutableListOf<AgentRequest>()
        runAgent("write", note, { asked += it; if (asked.size == 1) { q.texts += "stop, use R"; AgentReply("", listOf(write("one")), done = false) } else done }, {}, AgentUndo(), steer = q)
        assertEquals("", note.body)
        assertTrue(asked[1].request.endsWith("stop, use R"))
    }

    @Test fun notReadBeforeItFinishedItIsLeftForTheNextRequest() = runTest {
        val q = Queue()
        runAgent("write", Plain(), { q.texts += "and plot it"; done }, {}, AgentUndo(), steer = q)
        assertEquals(listOf("and plot it"), q.texts)
    }

    @Test fun readNowCutsTheCallShortAndTheRequestGoesOn() = runTest {
        val q = Queue()
        val note = Plain()
        val asked = mutableListOf<AgentRequest>()
        val replies = ArrayDeque(listOf(AgentReply("Trying.", listOf(AgentCall("try_code", language = "python", code = "print(1)")), done = false), done))
        var end: AgentState? = null
        val work = launch { end = runAgent("try it", note, { asked += it; replies.removeFirst() }, {}, AgentUndo(), steer = q) }
        testScheduler.runCurrent()
        assertTrue(note.trying)
        q.texts += "never mind"
        q.cut!!()
        work.join()
        assertEquals(CUT_SHORT, asked[1].steps[0].results[0])
        val action = (end as AgentState.Done).steps[0].actions.single()
        assertEquals("plain", action.tone)
        assertTrue(action.text, action.text.endsWith("ended early"))
        assertNull(q.cut)
    }

    @Test fun stopStillEndsTheWholeRequestWhileACallCanBeCut() = runTest {
        val states = mutableListOf<AgentState>()
        val note = Plain()
        val work = launch { runAgent("try it", note, { AgentReply("", listOf(AgentCall("try_code", language = "python", code = "print(1)")), done = false) }, { states += it }, AgentUndo(), steer = Queue()) }
        testScheduler.runCurrent()
        work.cancel()
        work.join()
        assertTrue(states.last() is AgentState.Stopped)
    }

    @Test fun aChangeToTheNoteIsNotOfferedToBeCut() = runTest {
        val q = Queue()
        val replies = ArrayDeque(listOf(AgentReply("", listOf(write("one")), done = false), done))
        runAgent("write", Plain(), { replies.removeFirst() }, {}, AgentUndo(), steer = q)
        assertEquals(0, q.offered)
    }

    @Test fun anEditThatWasNotMadeCanBeMadeLater() {
        val g = LoopGuard()
        val edit = listOf(AgentCall.edit(1, "x = 1"))
        assertNull(g.before(edit))
        g.unmade(edit)
        assertNull(g.before(edit))
        assertTrue(g.before(edit)!!.contains("set back"))
    }
}
