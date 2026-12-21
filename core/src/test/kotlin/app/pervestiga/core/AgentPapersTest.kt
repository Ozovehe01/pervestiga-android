package app.pervestiga.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** find_papers on the phone, answered as the web answers it (tests/papers.test.ts). */
class AgentPapersTest {
    private fun noteWith(search: (suspend (String, Int?) -> PaperFind)?) = object : AgentNote {
        override suspend fun read() = Triple("t", "body", emptyList<Cell>())
        override suspend fun add(language: String, code: String) = "x"
        override suspend fun setCode(id: String, code: String) {}
        override suspend fun run(id: String, where: String?, gpuOk: Boolean) {}
        override suspend fun remove(id: String) {}
        override suspend fun setBody(text: String) {}
        override val papers = search
    }

    @Test fun abstractsForTheAgentReferencesForTheUser() = runTest {
        val r = makeCall(AgentCall("find_papers", query = " ppg ", since = 2024), noteWith { q, s -> PaperFind(1, "full $q $s", listOf("A (2024). T. https://x.org")) }, AgentUndo())
        assertEquals("full ppg 2024", r.first)
        assertEquals(AgentAction("Found 1 paper on \"ppg\"", "plain", detail = ActionDetail("text", "- A (2024). T. https://x.org")), r.second)
    }

    @Test fun saysSoWhenItCannot() = runTest {
        assertEquals("fail", makeCall(AgentCall("find_papers", query = "x"), noteWith(null), AgentUndo()).second.tone)
        assertTrue(makeCall(AgentCall("find_papers", query = "x"), noteWith { _, _ -> throw Exception("No connection.") }, AgentUndo()).first.contains("No connection. Use web_search instead."))
    }
}
